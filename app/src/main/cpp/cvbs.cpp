// SPDX-License-Identifier: GPL-2.0-or-later
#include "cvbs.h"
#include <cmath>

// Times from the leading edge of the line sync. f1, f2: first line of the picture in each field;
// v1, v2: the line whose start or middle begins the broad pulses.
const Cvbs::Std Cvbs::kStd[2] = {
    {625, 64.0, 10.4, 52.0, 7.0 / 3, 4433618.75, 23, 336, 576, 1, 313},
    {525, 1e6 / (4500000.0 / 286), 9.3, 52.8, 2.5, 315e6 / 88, 23, 286, 480, 4, 266}};

void Cvbs::setRate(double fs) {
    fs_ = fs;
    reset();
}

void Cvbs::reset() {
    b_.clear();
    s_.assign(1, 0.0);
    abs_ = 0;
    lock_ = vLock_ = inV_ = interlaced_ = colour_ = false;
    q_ = 0;
    sign_ = 1;
    lineNo_ = sinceV_ = lastV_ = vBad_ = field_ = first_ = rowsDone_ = 0;
    fscSet_ = 0;
    burst_ = drift_ = sw_ = 0;
    ref_ = bPrev_ = bPrev2_ = cf{};
    work_.assign((size_t)kW * kH, 0xff000000u);
    std::lock_guard<std::mutex> l(mtx_);
    done_ = work_;
    st_ = Status();
    from_ = seq_;
}

Cvbs::Status Cvbs::status() const {
    std::lock_guard<std::mutex> l(mtx_);
    return st_;
}

bool Cvbs::picture(std::vector<uint32_t>& out, int* height, uint32_t* seq) const {
    std::lock_guard<std::mutex> l(mtx_);
    if (*seq == seq_) return false;
    *seq = seq_;
    *height = doneH_;
    out.assign(done_.begin(), done_.begin() + (long)kW * doneH_);
    return true;
}

float Cvbs::mean(double a, double b) const {
    const long i = std::max(0L, std::lround(a)), j = std::min((long)b_.size(), std::max(i + 1, std::lround(b)));
    return i >= j ? 0.f : (float)((s_[(size_t)j] - s_[(size_t)i]) / (double)(j - i));
}

void Cvbs::feed(const float* v, size_t n) {
    const size_t at = b_.size();
    b_.resize(at + n);
    s_.resize(at + n + 1);
    double acc = s_[at];
    for (size_t i = 0; i < n; i++) {
        const float x = std::isfinite(v[i]) ? sign_ * v[i] : 0.f;
        b_[at + i] = x;
        acc += x;
        s_[at + i + 1] = acc;
    }
    for (;;) {
        if (!(lock_ ? line() : acquire())) break;
    }
    // drop what is behind, once it is worth moving
    const long keep = (long)us(40);
    long cut = lock_ ? (long)pos_ - keep : 0;
    cut = std::min(cut, (long)b_.size());
    if (cut > (long)us(1500)) {
        b_.erase(b_.begin(), b_.begin() + cut);
        s_.erase(s_.begin(), s_.begin() + cut);
        const double base = s_[0];
        for (auto& x : s_) x -= base;
        abs_ += (uint64_t)cut;
        pos_ -= (double)cut;
    }
}

bool Cvbs::acquire() {
    constexpr int kLines = 48;
    const size_t need = (size_t)us(64.0 * (kLines + 1)) + 8;
    if (b_.size() < need) return false;
    float best = 0;
    int bestStd = 0;
    double bestAt = 0;
    float bestSign = 1;
    double sq = 0;
    const double m0 = s_[need] / (double)need;
    // spread of the signal, smoothed like the sync windows (0.5 us)
    const double h = us(0.5);
    int cnt = 0;
    for (double p = 0; p + h < (double)need; p += h) { const double d = mean(p, p + h) - m0; sq += d * d; cnt++; }
    const float dev = (float)std::sqrt(sq / std::max(1, cnt)) + 1e-9f;
    for (int s = 0; s < 2; s++) {
        const double T = us(kStd[s].lineUs);
        const int bins = (int)T;
        std::vector<double> f((size_t)bins * 2 + 1, 0.0);  // running sum of two periods
        std::vector<float> m((size_t)bins, 0.f);
        for (int k = 0; k < kLines; k++) {
            const size_t o = (size_t)std::lround(k * T);
            for (int i = 0; i < bins; i++) m[(size_t)i] += b_[o + (size_t)i];
        }
        for (int i = 0; i < 2 * bins; i++) f[(size_t)i + 1] = f[(size_t)i] + m[(size_t)(i % bins)] / kLines;
        const auto avg = [&](double a, double b) {
            int i = (int)std::lround(a), j = std::max(i + 1, (int)std::lround(b));
            while (i < 0) { i += bins; j += bins; }
            while (j > 2 * bins) { i -= bins; j -= bins; }
            return i < 0 ? 0.0 : (f[(size_t)j] - f[(size_t)i]) / (j - i);
        };
        const double w = us(4.6);
        for (int i = 0; i < bins; i++) {
            const double in = avg(i, i + w), before = avg(i - us(1.3), i - us(0.1)), after = avg(i + us(8.0), i + us(9.6));
            const double up = std::min(before, after) - in, down = in - std::max(before, after);
            if (up / dev > best) { best = (float)(up / dev); bestStd = s; bestAt = i; bestSign = 1; }
            if (autoPol_ && down / dev > best) { best = (float)(down / dev); bestStd = s; bestAt = i; bestSign = -1; }
        }
    }
    // Noise alone stays below 0.5 (the highest of thousands of places). A picture's own steps are in the same place in every line too,
    // but the sync is the deepest of them; a wrong choice loses the lock again.
    if (best < 0.6f) {
        const size_t cut = need / 2;
        b_.erase(b_.begin(), b_.begin() + (long)cut);
        s_.assign(b_.size() + 1, 0.0);
        for (size_t i = 0; i < b_.size(); i++) s_[i + 1] = s_[i] + b_[i];
        abs_ += cut;
        return true;
    }
    if (bestSign < 0) {
        sign_ = -sign_;
        for (auto& x : b_) x = -x;
        for (auto& x : s_) x = -x;
    }
    std_ = bestStd;
    nom_ = per_ = us(kStd[std_].lineUs);
    pos_ = bestAt;
    while (pos_ < us(12)) pos_ += per_;
    lock_ = true;
    vLock_ = inV_ = false;
    lineNo_ = 0;
    sinceV_ = lastV_ = vBad_ = 0;
    q_ = 0.6f;
    tip_ = mean(pos_ + us(1), pos_ + us(4));
    blank_ = mean(pos_ + us(8.1), pos_ + us(9.4));
    noise_ = 0;
    const double w = 2 * M_PI * kStd[std_].fsc / fs_;
    colour_ = false;
    burst_ = 0;
    ref_ = bPrev_ = bPrev2_ = cf{};
    drift_ = sw_ = 0;
    fscSet_ = kStd[std_].fsc < 0.42 * fs_ ? w : 0;  // the carrier must be inside the video's band
    if (fscSet_ > 0) {
        const size_t len = (size_t)us(66) + 4;
        cos_.resize(len);
        sin_.resize(len);
        for (size_t i = 0; i < len; i++) { cos_[i] = (float)std::cos(w * (double)i); sin_[i] = (float)std::sin(w * (double)i); }
        const int nt = (int)std::lround(us(1.15)) | 1;  // Hann: 0.9 MHz wide
        taps_.resize((size_t)nt);
        float sum = 0;
        for (int i = 0; i < nt; i++) sum += taps_[(size_t)i] = 0.5f - 0.5f * (float)std::cos(2 * M_PI * (i + 1) / (nt + 1));
        for (auto& t : taps_) t /= sum;
    }
    pu_.assign(kW, 0.f);
    pv_.assign(kW, 0.f);
    std::lock_guard<std::mutex> l(mtx_);
    st_.locked = true;
    st_.fields = false;
    st_.lines = kStd[std_].lines;
    st_.inverted = sign_ < 0;
    return true;
}

// One line, when the buffer holds it completely (and the start of the next).
bool Cvbs::line() {
    const Std& S = kStd[std_];
    if (pos_ + us(70) >= (double)b_.size()) return false;
    // the edge near the place where it is due
    const double win = q_ > 0.8f ? us(1.0) : us(3.0);
    const double wa = us(1.2), wb = us(2.2);
    const long lo = std::max(std::lround(wa) + 1, std::lround(pos_ - win)), hi = std::lround(pos_ + win);
    float bv = -1e30f;
    long bi = lo;
    const auto d = [&](long i) { return mean((double)i - wa, (double)i) - mean((double)i, (double)i + wb); };
    for (long i = lo; i <= hi; i++) { const float x = d(i); if (x > bv) { bv = x; bi = i; } }
    const float height = std::max(1e-9f, blank_ - tip_);
    const bool ok = bv > 0.45f * height && bi > lo && bi < hi;
    if (ok) {
        const float l = d(bi - 1), r = d(bi + 1), den = l - 2 * bv + r;
        const double e = (double)bi + (den < -1e-12f ? 0.5 * (l - r) / den : 0.0) - pos_;
        pos_ += (q_ > 0.8f ? 0.18 : 0.5) * e;
        per_ += (q_ > 0.8f ? 0.004 : 0.02) * e;
        per_ = std::max(nom_ * 0.997, std::min(nom_ * 1.003, per_));
    }
    q_ += 0.02f * ((ok ? 1.f : 0.f) - q_);
    // lost, or held by something that is no line sync: no field sync follows
    if (q_ < 0.3f || (!vLock_ && sinceV_ > 2 * S.lines)) {
        lock_ = false;
        std::lock_guard<std::mutex> l(mtx_);
        st_.locked = st_.fields = st_.colour = false;
        // go on searching from here
        const long cut = std::max(0L, std::min((long)b_.size(), (long)pos_));
        b_.erase(b_.begin(), b_.begin() + cut);
        s_.assign(b_.size() + 1, 0.0);
        for (size_t i = 0; i < b_.size(); i++) s_[i + 1] = s_[i] + b_[i];
        abs_ += (uint64_t)cut;
        if (autoPol_ && sign_ < 0) { sign_ = 1; for (auto& x : b_) x = -x; for (auto& x : s_) x = -x; }
        return true;
    }
    const double p = pos_;
    // broad pulses: at the tip through the middle of a half line
    const float mid = 0.5f * (blank_ + tip_);
    const bool a = mean(p + us(6), p + us(26)) < mid, b = mean(p + us(38), p + us(58)) < mid;
    lineNo_ = lineNo_ >= S.lines ? 1 : lineNo_ + 1;
    sinceV_++;
    sync2(a, b);
    if (!a && !b && ok) {
        const float t = mean(p + us(0.8), p + us(4.0)), k = mean(p + us(8.1), p + us(std_ ? 9.0 : 9.8));
        // outside the vertical interval, whose equalising pulses are shorter
        const bool plain = mean(p + us(2.6), p + us(4.2)) < t + 0.3f * height;
        if (plain) {
            tip_ += 0.05f * (t - tip_);
            blank_ += 0.15f * (k - blank_);
            float sq = 0;
            const long i0 = std::lround(p + us(8.2)), i1 = std::lround(p + us(std_ ? 9.0 : 9.8));
            for (long i = i0; i < i1; i++) { const float x = b_[(size_t)i] - k; sq += x * x; }
            noise_ += 0.01f * (sq / (float)std::max(1L, i1 - i0) - noise_);
        }
    }
    if (vLock_) {
        int row = -1;
        const int n = S.rows / 2;
        if (lineNo_ >= S.f1 && lineNo_ < S.f1 + n) row = 2 * (lineNo_ - S.f1);
        else if (lineNo_ >= S.f2 && lineNo_ < S.f2 + n) row = 2 * (lineNo_ - S.f2) + 1;
        if (row >= 0) render(row, !interlaced_, p);
        else if (fscSet_ > 0 && !inV_) colourLine(p, false);  // keeps the burst's phase running
    }
    pos_ += per_;
    return true;
}

// Where broad pulses begin: a the first half of the line, b the second one.
void Cvbs::sync2(bool a, bool b) {
    const Std& S = kStd[std_];
    const bool v = a || b;
    if (v && !inV_ && sinceV_ > S.lines / 4) {
        const int no = a ? S.v1 : S.v2;
        const bool right = std::abs(lineNo_ - no) == 0;
        const bool steady = std::abs(sinceV_ - lastV_) <= 1 || std::abs(sinceV_ + lastV_ - S.lines) <= 1;
        if (right || !vLock_ || steady || ++vBad_ > 2) {
            if (right || steady) vBad_ = 0;
            if (vLock_) publish();
            vLock_ = vLock_ || steady;
            lineNo_ = no;
        }
        // both kinds of field in turn: interlaced
        const int kind = a ? 1 : 2;
        first_ = kind == field_ ? first_ + 1 : 0;
        interlaced_ = first_ < 3;
        field_ = kind;
        lastV_ = sinceV_;
        sinceV_ = 0;
    } else if (vLock_ && sinceV_ > 3 * S.lines) {
        vLock_ = false;  // no field sync for three pictures
        std::lock_guard<std::mutex> l(mtx_);
        st_.fields = false;
    }
    inV_ = v;
}

void Cvbs::publish() {
    const Std& S = kStd[std_];
    // a picture is full after the second field; without interlace after each
    if (interlaced_ && field_ == 1 && rowsDone_ < S.rows * 3 / 4) return;
    if (rowsDone_ < S.rows / 4) return;
    rowsDone_ = 0;
    std::lock_guard<std::mutex> l(mtx_);
    done_ = work_;
    doneH_ = S.rows;
    seq_++;
    st_.frames = seq_ - from_;
    st_.fields = true;
    st_.colour = colour_;
    st_.interlaced = interlaced_;
    st_.lines = S.lines;
    const double white = (blank_ - tip_) * S.white;
    st_.snrDb = (float)(20 * std::log10(std::max(1e-9, white) / std::sqrt(std::max(1e-12f, noise_))));
}

// The burst of the line at p; with keep also U and V of the picture's kW columns into u_, v_.
void Cvbs::colourLine(double p, bool keep) {
    const Std& S = kStd[std_];
    const long i0 = (long)std::floor(p);
    const float* x = b_.data() + i0;
    const double ph = std::fmod(fscSet_ * (double)((abs_ + (uint64_t)i0) & 0xffffffffffULL), 2 * M_PI);
    const cf rot((float)std::cos(ph), (float)-std::sin(ph));
    // the burst: 2.25 us from 5.6 us (625), 2.5 us from 5.3 us (525); whole periods
    const double per = 2 * M_PI / fscSet_;
    const size_t k0 = (size_t)std::lround(p - (double)i0 + us(5.7)), kn = (size_t)std::lround(8 * per);
    float bi = 0, bq = 0, dc = 0;
    for (size_t k = k0; k < k0 + kn; k++) dc += x[k];
    dc /= (float)kn;
    for (size_t k = k0; k < k0 + kn; k++) { bi += (x[k] - dc) * cos_[k]; bq -= (x[k] - dc) * sin_[k]; }
    cf B = cf(bi, bq) * (2.f / (float)kn) * rot;
    // carrier against the sample clock: turn per line, from bursts two lines apart (same sign of V)
    const cf two = B * std::conj(bPrev2_);
    if (std::abs(two) > 0) {
        const float a = std::arg(two * std::polar(1.f, -2 * drift_));
        drift_ += 0.03f * 0.5f * a;
        drift_ = std::max(-0.8f, std::min(0.8f, drift_));
    }
    bPrev2_ = bPrev_;
    bPrev_ = B;
    ref_ = ref_ * std::polar(0.9f, drift_) + 0.1f * B;
    // PAL: the swing of +-45 degrees averages out and leaves 0.707 of the burst
    const float height = blank_ - tip_;
    const float amp = std::abs(ref_) * (std_ == 0 ? 1.41421356f : 1.f);
    burst_ += 0.05f * (amp - burst_);
    const float rel = burst_ / std::max(1e-9f, height);   // 0.5 as sent
    colour_ = rel > (colour_ ? 0.06f : 0.1f);
    const cf r = std::abs(ref_) > 0 ? ref_ / std::abs(ref_) * cf(0, -1) : cf(1, 0);  // burst at +j
    const float side = (B * std::conj(r)).real();
    sw_ = -0.9f * sw_ + 0.1f * side;
    if (!keep || !colour_) return;
    // mix, low pass, turn into place
    const long nt = (long)taps_.size(), h = nt / 2;
    const long a = (long)(p - (double)i0 + us(S.actUs)) - h - 2, len = (long)us(S.actLenUs) + nt + 6;
    if (a < 0 || a + len > (long)cos_.size()) return;
    mi_.resize((size_t)len);
    mq_.resize((size_t)len);
    const float *c = cos_.data() + a, *s = sin_.data() + a, *xa = x + a;
    const float bl = blank_;
    for (long k = 0; k < len; k++) { mi_[(size_t)k] = (xa[k] - bl) * c[k]; mq_[(size_t)k] = -(xa[k] - bl) * s[k]; }
    const cf g = 2.f * rot * std::conj(r);
    // as sent, the burst is 0.15 of 0.7 V: a weak carrier (a filter's edge) is brought up to that
    const float gain = std::min(6.f, 0.15f / 0.7f / std::max(1e-9f, burst_));
    const float vs = std_ == 0 ? (sw_ > 0 ? 1.f : -1.f) : 1.f;
    const double step = us(S.actLenUs) / kW, start = p - (double)i0 + us(S.actUs) - (double)a;
    u_.resize(kW);
    v_.resize(kW);
    for (int px = 0; px < kW; px += 2) {
        const long m = std::lround(start + (px + 0.5) * step) - h;
        float yi = 0, yq = 0;
        const float *pi = mi_.data() + m, *pq = mq_.data() + m, *t = taps_.data();
        for (long k = 0; k < nt; k++) { yi += t[k] * pi[k]; yq += t[k] * pq[k]; }
        const cf z = cf(yi, yq) * g * gain;
        u_[(size_t)px] = u_[(size_t)px + 1] = -z.imag();
        v_[(size_t)px] = v_[(size_t)px + 1] = vs * z.real();
    }
}

void Cvbs::render(int row, bool twice, double p) {
    const Std& S = kStd[std_];
    if (fscSet_ > 0) colourLine(p, true);
    const bool col = colour_ && u_.size() == (size_t)kW;
    const float g = 1.f / std::max(1e-9f, (float)((blank_ - tip_) * S.white));
    const double step = us(S.actLenUs) / kW, start = p + us(S.actUs) + 0.5 * step;
    y_.resize(kW);
    if (col) {
        // brightness without the colour carrier: mean over one period of it, half a pixel's loss
        const double hp = M_PI / fscSet_;
        const long n0 = (long)std::floor(start - hp);
        (void)n0;
        for (int x = 0; x < kW; x++) {
            // running sum read between samples: exactly one period wide
            const double a = start + x * step - hp + 0.5, b = a + 2 * hp;
            const long ia = (long)a, ib = (long)b;
            const double sa = s_[(size_t)ia] + (a - (double)ia) * b_[(size_t)ia], sb = s_[(size_t)ib] + (b - (double)ib) * b_[(size_t)ib];
            y_[(size_t)x] = (float)((sb - sa) / (2 * hp));
        }
        // give the edges back what the mean took (peaking, two pixels wide)
        mi_.resize(kW);
        for (int x = 0; x < kW; x++) {
            const float l = y_[(size_t)std::max(0, x - 3)], r = y_[(size_t)std::min(kW - 1, x + 3)];
            mi_[(size_t)x] = y_[(size_t)x] + 0.35f * (2 * y_[(size_t)x] - l - r);
        }
        std::copy(mi_.begin(), mi_.begin() + kW, y_.begin());
    } else {
        for (int x = 0; x < kW; x++) {
            const double a = start + x * step;
            const long i = (long)a;
            const float f = (float)(a - (double)i);
            y_[(size_t)x] = b_[(size_t)i] * (1 - f) + b_[(size_t)i + 1] * f;
        }
    }
    uint32_t* o = work_.data() + (size_t)row * kW;
    const auto u8 = [](float v) { return (uint32_t)(v <= 0 ? 0 : v >= 1 ? 255 : (int)(v * 255.f + 0.5f)); };
    for (int x = 0; x < kW; x++) {
        const float Y = (y_[(size_t)x] - blank_) * g;
        float R = Y, G = Y, B = Y;
        if (col) {
            float U = u_[(size_t)x], V = v_[(size_t)x];
            if (std_ == 0) {  // PAL: with the line before
                const float U0 = U, V0 = V;
                U = 0.5f * (U + pu_[(size_t)x]);
                V = 0.5f * (V + pv_[(size_t)x]);
                pu_[(size_t)x] = U0;
                pv_[(size_t)x] = V0;
            }
            R += 1.140f * V;
            G -= 0.395f * U + 0.581f * V;
            B += 2.032f * U;
        }
        o[x] = 0xff000000u | u8(R) << 16 | u8(G) << 8 | u8(B);
    }
    if (twice) {
        uint32_t* o2 = work_.data() + (size_t)(row ^ 1) * kW;
        std::copy(o, o + kW, o2);
        rowsDone_++;
    }
    rowsDone_++;
}
