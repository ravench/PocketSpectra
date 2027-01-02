// SPDX-License-Identifier: GPL-2.0-or-later
// DVB-S and DVB-S2 demodulators, see dvbs_demod.h.
#include "dvbs_demod.h"
#include "kiss_fft.h"
#include <cmath>
#include <map>

namespace dvb {

void fftInPlace(std::vector<cf>& x) {
    static thread_local std::map<size_t, std::pair<kiss_fft_cfg, std::vector<cf>>> plans;
    auto& p = plans[x.size()];
    if (!p.first) { p.first = kiss_fft_alloc((int)x.size(), 0, nullptr, nullptr); p.second.resize(x.size()); }
    kiss_fft(p.first, (const kiss_fft_cpx*)x.data(), (kiss_fft_cpx*)p.second.data());
    x.swap(p.second);
}

static double i0(double x) {
    double s = 1, t = 1;
    for (int k = 1; k < 40; k++) { t *= (x / (2 * k)) * (x / (2 * k)); s += t; }
    return s;
}

// ---------------------------------------------------------------- front end

void Channel::setup(double fs, double hz, double pass, int decim) {
    fs_ = fs; decim_ = std::max(1, decim);
    ph_ = 1;
    dn_ = dpos_ = 0;
    if (decim_ > 1) {
        const double stop = fs / decim_ - pass;
        const double a = 60, beta = 0.1102 * (a - 8.7), dw = 2 * M_PI * std::max(stop - pass, 0.02 * fs / decim_) / fs;
        const int n = std::max(9, (int)std::ceil((a - 7.95) / (2.285 * dw)) + 1) | 1;
        h_.resize((size_t)n);
        const double fc = 0.5 / decim_, mid = 0.5 * (n - 1);
        double sum = 0;
        for (int i = 0; i < n; i++) {
            const double t = i - mid, r = t / (mid + 1);
            const double v = (t == 0 ? 2 * fc : std::sin(2 * M_PI * fc * t) / (M_PI * t)) * i0(beta * std::sqrt(1 - r * r));
            h_[(size_t)i] = (float)v; sum += v;
        }
        for (auto& v : h_) v = (float)(v / sum);
    } else h_.clear();
    setHz(hz);
}

void Channel::setHz(double hz) {
    hz_ = hz;
    const double w = -2 * M_PI * hz / fs_;
    rot_.resize(kBlock + 1);
    for (size_t i = 0; i < rot_.size(); i++) rot_[i] = cf((float)std::cos(w * (double)i), (float)std::sin(w * (double)i));
}

size_t Channel::feed(const cf* in, size_t m, float* x, float* y) {
    const float pr = ph_.real(), pi = ph_.imag();
    const float* r = (const float*)rot_.data();
    const float* s = (const float*)in;
    for (size_t i = 0; i < m; i++) {
        const float cr = pr * r[2 * i] - pi * r[2 * i + 1], ci = pr * r[2 * i + 1] + pi * r[2 * i];
        x[i] = s[2 * i] * cr - s[2 * i + 1] * ci;
        y[i] = s[2 * i] * ci + s[2 * i + 1] * cr;
    }
    ph_ *= rot_[m];
    ph_ /= std::abs(ph_);
    if (decim_ == 1) return m;
    if (di_.size() < dn_ + m) { di_.resize(2 * (dn_ + m)); dq_.resize(di_.size()); }
    memcpy(&di_[dn_], x, m * sizeof(float));
    memcpy(&dq_[dn_], y, m * sizeof(float));
    dn_ += m;
    const size_t len = h_.size();
    size_t n = 0;
    while (dpos_ + len <= dn_) {
        float a = 0, b = 0;
        const float *h = h_.data(), *u = &di_[dpos_], *v = &dq_[dpos_];
        for (size_t i = 0; i < len; i++) { a += h[i] * u[i]; b += h[i] * v[i]; }
        x[n] = a; y[n++] = b;
        dpos_ += (size_t)decim_;
    }
    const size_t drop = std::min(dpos_, dn_);
    memmove(di_.data(), di_.data() + drop, (dn_ - drop) * sizeof(float));
    memmove(dq_.data(), dq_.data() + drop, (dn_ - drop) * sizeof(float));
    dn_ -= drop; dpos_ -= drop;
    return n;
}

void DvbFront::setup(double fs, double rs, double offsetHz, float alpha) {
    fs_ = fs; rs_ = rs; hz0_ = target_ = offsetHz; alpha_ = alpha;
    ch_.setup(fs, offsetHz, 0.70 * rs, std::max(1, (int)std::floor(fs / (2.3 * rs))));
    fi_ = ch_.rate();
    back_ = 1;
    mn_ = 0; adj_ = 0; half_ = false; mid_ = prev_ = 0; pwr_ = 0;
    design();
    mpos_ = 0;
    setLoop(4e-3);
}

void DvbFront::setRolloff(float alpha) {
    if (std::fabs(alpha - alpha_) < 0.001f) return;
    alpha_ = alpha;
    design();
}

// root raised cosine, t in symbols
static double rrc(double t, double a) {
    if (std::fabs(t) < 1e-8) return 1 + a * (4 / M_PI - 1);
    const double q = 4 * a * t;
    if (std::fabs(std::fabs(q) - 1) < 1e-6)
        return a / std::sqrt(2.0) * ((1 + 2 / M_PI) * std::sin(M_PI / (4 * a)) + (1 - 2 / M_PI) * std::cos(M_PI / (4 * a)));
    return (std::sin(M_PI * t * (1 - a)) + q * std::cos(M_PI * t * (1 + a))) / (M_PI * t * (1 - q * q));
}

void DvbFront::design() {
    const double sps = fi_ / rs_;
    const double span = 10;  // symbols to each side: enough for a roll-off of 0.2
    const int n = ((int)std::ceil(2 * span * sps) + 4) / 4 * 4;
    if (taps_ != n) { taps_ = n; mi_.clear(); mq_.clear(); mn_ = 0; }
    bank_.resize((size_t)((kPhases + 1) * taps_));
    for (int p = 0; p <= kPhases; p++)
        for (int i = 0; i < taps_; i++) {
            const double t = (i - (taps_ / 2 - 1) - (double)p / kPhases) / sps;
            const double w = std::fabs(t) < span + 1 ? 0.5 * (1 + std::cos(M_PI * t / (span + 1))) : 0;
            bank_[(size_t)(p * taps_ + i)] = (float)(rrc(t, alpha_) * std::sqrt(w) / sps);
        }
    step_ = 0.5 * sps;
}

void DvbFront::setLoop(double bn) {
    // Gardner detector on a power of 1: its slope per symbol of delay, by the roll-off
    const double a = alpha_;
    const double kd = 4 * std::sin(M_PI * a / 2) / (1 - a * a / 4);
    const double z = 1.0, th = bn / (z + 0.25 / z);
    kp_ = 4 * z * th / kd * 2;       // in half symbols
    ki_ = 4 * th * th / kd * 2 / 2;  // spread over the two steps of a symbol
}

void DvbFront::feed(const cf* in, size_t n, std::vector<cf>& out) {
    std::vector<float>&mi = mi_, &mq = mq_;
    auto room = [](std::vector<float>& v, size_t k) { if (v.size() < k) v.resize(k * 2); };
    for (size_t at = 0; at < n; at += Channel::kBlock) {
        const size_t m = std::min(Channel::kBlock, n - at);
        const double hz = ch_.hz();
        if (target_ != hz) {
            const double most = 5e-7 * rs_ * (double)m * rs_ / fs_;  // 5e-7 of the symbol rate a symbol
            ch_.setHz(hz + std::max(-most, std::min(most, target_ - hz)));
        }
        // what the mixer was moved, a symbol
        const double w = 2 * M_PI * (ch_.hz() - hz0_) / rs_;
        const cf turn((float)std::cos(w), (float)std::sin(w));
        back_ /= std::abs(back_);
        alignas(32) float px[Channel::kBlock], py[Channel::kBlock];
        const size_t pn = ch_.feed(in + at, m, px, py);
        room(mi, mn_ + pn); room(mq, mn_ + pn);
        if (pn) { memcpy(&mi[mn_], px, pn * sizeof(float)); memcpy(&mq[mn_], py, pn * sizeof(float)); }
        mn_ += pn;
        for (;;) {
            size_t i0 = (size_t)mpos_;
            int ph = (int)((mpos_ - (double)i0) * kPhases + 0.5);
            if (i0 + (size_t)taps_ > mn_) break;
            const float *h = &bank_[(size_t)(ph * taps_)], *u = &mi[i0], *v = &mq[i0];
            float a = 0, b = 0;
            for (int i = 0; i < taps_; i++) { a += h[i] * u[i]; b += h[i] * v[i]; }
            const cf z(a, b);
            double st = step_ * (1 + adj_);
            if (half_) {
                const float e0 = std::norm(z);
                pwr_ = pwr_ == 0 ? e0 : pwr_ + 0.002f * (e0 - pwr_);
                float e = (z.real() - prev_.real()) * mid_.real() + (z.imag() - prev_.imag()) * mid_.imag();
                e /= pwr_ + 1e-12f;
                e = std::max(-2.f, std::min(2.f, e));
                adj_ -= ki_ * e;
                adj_ = std::max(-5e-4, std::min(5e-4, adj_));  // 500 ppm: more than any crystal
                st -= step_ * kp_ * e;
                prev_ = z;
                out.push_back(z * back_);
                back_ *= turn;
            } else mid_ = z;
            half_ = !half_;
            mpos_ += st;
        }
        const size_t drop = std::min((size_t)mpos_, mn_);
        if (drop > 4096 || mn_ > 16384) {
            memmove(mi.data(), &mi[drop], (mn_ - drop) * sizeof(float));
            memmove(mq.data(), &mq[drop], (mn_ - drop) * sizeof(float));
            mn_ -= drop; mpos_ -= (double)drop;
        }
    }
}

// ---------------------------------------------------------------- DVB-S2 tables

const Modcod& modcod(int m) {
    static const Modcod t[32] = {
        {0, 0}, {2, R1_4}, {2, R1_3}, {2, R2_5}, {2, R1_2}, {2, R3_5}, {2, R2_3}, {2, R3_4}, {2, R4_5}, {2, R5_6}, {2, R8_9}, {2, R9_10},
        {3, R3_5}, {3, R2_3}, {3, R3_4}, {3, R5_6}, {3, R8_9}, {3, R9_10},
        {4, R2_3}, {4, R3_4}, {4, R4_5}, {4, R5_6}, {4, R8_9}, {4, R9_10},
        {5, R3_4}, {5, R4_5}, {5, R5_6}, {5, R8_9}, {5, R9_10}, {0, 0}, {0, 0}, {0, 0}};
    return t[m & 31];
}

std::string modcodName(int m) {
    static const char* n[] = {"", "", "QPSK ", "8PSK ", "16APSK ", "32APSK "};
    const Modcod& c = modcod(m);
    return c.bits ? std::string(n[c.bits]) + rateName(c.rate) : "";
}

float s2Threshold(int m) {
    static const float t[32] = {0, -2.35f, -1.24f, -0.30f, 1.00f, 2.23f, 3.10f, 4.03f, 4.68f, 5.18f, 6.20f, 6.42f,
        5.50f, 6.62f, 7.91f, 9.35f, 10.69f, 10.98f, 8.97f, 10.21f, 11.03f, 11.61f, 12.89f, 13.13f,
        12.73f, 13.64f, 14.28f, 15.69f, 16.05f, 0, 0, 0};
    return t[m & 31];
}

const std::vector<cf>& constellation(int bits, int rate) {
    static std::mutex mtx;
    static std::map<int, std::vector<cf>> all;
    std::lock_guard<std::mutex> l(mtx);
    auto& c = all[bits * 16 + rate];
    if (!c.empty()) return c;
    auto p = [](double r, double deg) { return cf((float)(r * std::cos(deg * M_PI / 180)), (float)(r * std::sin(deg * M_PI / 180))); };
    if (bits == 2) for (double a : {45., 315., 135., 225.}) c.push_back(p(1, a));
    if (bits == 3) for (double a : {45., 0., 180., 225., 90., 315., 135., 270.}) c.push_back(p(1, a));
    if (bits == 4) {
        const double g = rate == R2_3 ? 3.15 : rate == R3_4 ? 2.85 : rate == R4_5 ? 2.75 : rate == R5_6 ? 2.70 : rate == R8_9 ? 2.60 : 2.57;
        const double r1 = std::sqrt(4 / (1 + 3 * g * g)), r2 = g * r1;
        for (double a : {45., 315., 135., 225., 15., 345., 165., 195., 75., 285., 105., 255.}) c.push_back(p(r2, a));
        for (double a : {45., 315., 135., 225.}) c.push_back(p(r1, a));
    }
    if (bits == 5) {
        const double g1 = rate == R3_4 ? 2.84 : rate == R4_5 ? 2.72 : rate == R5_6 ? 2.64 : rate == R8_9 ? 2.54 : 2.53;
        const double g2 = rate == R3_4 ? 5.27 : rate == R4_5 ? 4.87 : rate == R5_6 ? 4.64 : rate == R8_9 ? 4.33 : 4.30;
        const double r1 = std::sqrt(8 / (1 + 3 * g1 * g1 + 4 * g2 * g2)), r2 = g1 * r1, r3 = g2 * r1;
        struct P { double r, a; };
        for (const P& q : {P{r2, 45}, {r2, 75}, {r2, 315}, {r2, 285}, {r2, 135}, {r2, 105}, {r2, 225}, {r2, 255},
                           {r3, 22.5}, {r3, 67.5}, {r3, 315}, {r3, 270}, {r3, 135}, {r3, 90}, {r3, 202.5}, {r3, 247.5},
                           {r2, 15}, {r1, 45}, {r2, 345}, {r1, 315}, {r2, 165}, {r1, 135}, {r2, 195}, {r1, 225},
                           {r3, 0}, {r3, 45}, {r3, 337.5}, {r3, 292.5}, {r3, 157.5}, {r3, 112.5}, {r3, 180}, {r3, 225}})
            c.push_back(p(q.r, q.a));
    }
    return c;
}

int s2FrameLen(int pls) {
    const int m = pls >> 2;
    const bool sh = pls & 2, pil = pls & 1;
    if (m == 0) return 90 + 36 * 90;  // dummy frame
    const int bits = modcod(m).bits;
    if (!bits || (sh && modcod(m).rate == R9_10)) return 0;
    const int slots = (sh ? 16200 : 64800) / bits / 90;
    return 90 + slots * 90 + (pil ? (slots - 1) / 16 * 36 : 0);
}

namespace {

// the 90 symbols of the PLHEADER for each PLSCODE, pi/2 BPSK
struct Headers {
    std::vector<cf> h[128];
    float sofd[25];   // expected conj(s[i-1]) s[i] = +-j
    float sg[128][64];  // PLSCODE c against 0
    float plsd[32];   // of the pairs of the PLSCODE, for the pilot bit 0
    Headers() {
        const uint32_t sof = 0x18d2e82;
        const uint64_t scr = 0x719d83c953422dfaull;
        static const uint32_t g[6] = {0x55555555, 0x33333333, 0x0f0f0f0f, 0x00ff00ff, 0x0000ffff, 0xffffffff};
        for (int c = 0; c < 128; c++) {
            uint32_t y = 0;
            for (int r = 0; r < 6; r++) if (c >> (6 - r) & 1) y ^= g[r];
            uint64_t w = 0;
            for (int i = 31; i >= 0; i--) { const uint64_t b = y >> i & 1; w = w << 2 | b << 1 | (b ^ (uint64_t)(c & 1)); }
            w ^= scr;
            for (int i = 0; i < 90; i++) {
                const int b = i < 26 ? (int)(sof >> (25 - i) & 1) : (int)(w >> (89 - i) & 1);
                const float a = (b ? -1.f : 1.f) * (float)std::sqrt(0.5);
                h[c].push_back(i & 1 ? cf(-a, a) : cf(a, a));
            }
        }
        for (int c = 0; c < 128; c++) for (int i = 0; i < 64; i++) sg[c][i] = (h[c][(size_t)(26 + i)] * std::conj(h[0][(size_t)(26 + i)])).real() < 0 ? -1.f : 1.f;
        for (int i = 1; i < 26; i++) sofd[i - 1] = (std::conj(h[0][(size_t)i - 1]) * h[0][(size_t)i]).imag();
        for (int i = 0; i < 32; i++) plsd[i] = (std::conj(h[0][(size_t)(26 + 2 * i)]) * h[0][(size_t)(27 + 2 * i)]).imag();
    }
};
const Headers& hdr() { static const Headers h; return h; }

// physical layer scrambling, Gold code 0: the symbol is turned by R * 90 degrees
const std::vector<uint8_t>& plScramble() {
    static const std::vector<uint8_t> r = [] {
        const int N = (1 << 18) - 1;
        std::vector<uint8_t> x((size_t)N), y((size_t)N), z((size_t)N), o(33282);
        for (int i = 0; i < N; i++) {
            x[(size_t)i] = i < 18 ? i == 0 : x[(size_t)i - 11] ^ x[(size_t)i - 18];
            y[(size_t)i] = i < 18 ? 1 : y[(size_t)i - 8] ^ y[(size_t)i - 11] ^ y[(size_t)i - 13] ^ y[(size_t)i - 18];
            z[(size_t)i] = x[(size_t)i] ^ y[(size_t)i];
        }
        for (int i = 0; i < (int)o.size(); i++) o[(size_t)i] = (uint8_t)(2 * z[(size_t)((i + 131072) % N)] + z[(size_t)i]);
        return o;
    }();
    return r;
}

inline cf cis(double turns) { const double w = 2 * M_PI * turns; return cf((float)std::cos(w), (float)std::sin(w)); }
inline float wrapPi(float a) { return a - 2 * (float)M_PI * std::round(a / (2 * (float)M_PI)); }

}  // namespace

// ---------------------------------------------------------------- DVB-S2 demodulator

void S2Demod::reset(double rs) {
    rs_ = rs;
    b_.clear(); peaks_.clear();
    track_ = false; scanned_ = 0; f_ = 0; fN_ = 0; pls_ = -1; miss_ = 0; n0_ = 0; q_ = 4; snrDb_ = merDb_ = 0;
    points.clear();
}

float S2Demod::metric(size_t i, double* f, bool* inv) const {
    const Headers& h = hdr();
    const cf* s = &b_[i];
    cf a = 0, p = 0;
    float e = 0;
    for (int k = 0; k < 25; k++) a += std::conj(s[k]) * s[k + 1] * h.sofd[k];
    for (int k = 0; k < 32; k++) p += std::conj(s[26 + 2 * k]) * s[27 + 2 * k] * h.plsd[k];
    for (int k = 0; k < 90; k++) e += std::norm(s[k]);
    // a and p both point along +j e^(j w) (the pairs of the PLSCODE also along -j with the pilot
    // bit); in an inverted spectrum along -j: told apart by decodePls()
    const cf q1 = a + p, q2 = a - p;
    const cf q = std::norm(q1) > std::norm(q2) ? q1 : q2;
    if (f) *f = std::arg(q * cf(0, -1)) / (2 * M_PI);
    if (inv) *inv = false;
    return std::abs(q) / (e * 57.f / 90.f + 1e-12f);
}

int S2Demod::decodePls(size_t i, bool inv, double* f, float* score, int only, int reach) const {
    const Headers& h = hdr();
    cf s[90];
    float e = 0;
    for (int k = 0; k < 90; k++) { s[k] = inv ? std::conj(b_[i + (size_t)k]) : b_[i + (size_t)k]; e += std::norm(s[k]); }
    int best = -1;
    float bv = -1;
    double bf = *f;
    for (int d = -reach; d <= reach; d++) {
        const double g = *f + d / 270.0;
        // against the header of PLSCODE 0; what the others differ in is a sign for each symbol
        cf t[90];
        cf r = 1;
        const cf st = cis(-g);
        for (int k = 0; k < 90; k++) { t[k] = s[k] * r * std::conj(h.h[0][(size_t)k]); r *= st; }
        cf c0 = 0;
        for (int k = 0; k < 26; k++) c0 += t[k];
        if (only >= 0) {
            cf v = c0;
            for (int k = 26; k < 90; k++) v += t[k] * h.sg[only][k - 26];
            if (std::norm(v) > bv) { bv = std::norm(v); best = only; bf = g; }
            continue;
        }
        for (int p = 0; p < 2; p++) {
            // 32 pairs; a Walsh-Hadamard transform sums them for the 32 codewords of b1..b5, b6 is
            // the sign of all
            cf u[32];
            for (int k = 0; k < 32; k++) u[k] = p ? t[26 + 2 * k] - t[27 + 2 * k] : t[26 + 2 * k] + t[27 + 2 * k];
            for (int w = 1; w < 32; w *= 2)
                for (int a = 0; a < 32; a += 2 * w)
                    for (int k = a; k < a + w; k++) { const cf x = u[k], y = u[k + w]; u[k] = x + y; u[k + w] = x - y; }
            // row r of the generator alternates with period 2 << r along the pairs: bit r of the index
            for (int k = 0; k < 32; k++)
                for (int q = 0; q < 2; q++) {
                    const cf v = q ? c0 - u[k] : c0 + u[k];
                    if (std::norm(v) <= bv) continue;
                    int m = 0;
                    for (int j = 0; j < 5; j++) if (k >> j & 1) m |= 1 << (4 - j);
                    bv = std::norm(v); best = m << 2 | q << 1 | p; bf = g;
                }
        }
    }
    *score = bv / (90.f * e + 1e-12f);
    // fine offset: the slope over the header's thirds
    if (best >= 0) {
        cf u[3] = {0, 0, 0};
        for (int k = 0; k < 90; k++) u[k / 30] += s[k] * cis(-bf * k) * std::conj(h.h[best][(size_t)k]);
        bf += std::arg(u[1] * std::conj(u[0]) + u[2] * std::conj(u[1])) / (2 * M_PI) / 30;
    }
    *f = bf;
    return best;
}

bool S2Demod::hunt() {
    // score every place, keep the good ones, and believe one when a second header follows it at the
    // distance its own PLSCODE says
    // a low threshold finds headers near 0 dB but costs time on every chance: only where symbols are slow
    const float least = rs_ < 6e5 ? 0.27f : rs_ < 2.1e6 ? 0.32f : 0.40f;
    while (scanned_ + 90 <= b_.size()) {
        const size_t i = scanned_++;
        double f;
        const float m = metric(i, &f, nullptr);
        if (m < least) continue;
        for (int inv = 0; inv < 2; inv++) {
            double g = inv ? -f + 0.5 : f;  // conj turns +j into -j
            if (g > 0.5) g -= 1;
            float sc;
            const int c = decodePls(i, inv, &g, &sc, -1, 12);
            const int len = c < 0 ? 0 : s2FrameLen(c);
            if (!len || sc < 0.18f) continue;
            for (const Peak& p : peaks_)
                if (p.inv == (inv != 0) && p.pls == c && p.pos + (size_t)s2FrameLen(p.pls) == i && std::fabs(p.f - g) < 0.02) {
                    b_.erase(b_.begin(), b_.begin() + (long)p.pos);
                    f_ = fCoarse_ = (p.f + g) / 2;
                    fN_ = 2;
                    sure_ = 0;
                    inv_ = p.inv;
                    track_ = true;
                    miss_ = 0;
                    pls_ = p.pls;
                    q_ = 4;
                    n0_ = 0;
                    peaks_.clear();
                    return true;
                }
            peaks_.push_back({i, c, sc, inv != 0, g});
        }
    }
    // older than the longest frame: not needed any more
    const size_t keep = 33282 + 200;
    if (b_.size() > 2 * keep) {
        const size_t d = b_.size() - keep;
        b_.erase(b_.begin(), b_.begin() + (long)d);
        scanned_ -= std::min(scanned_, d);
        size_t o = 0;
        for (auto& p : peaks_) if (p.pos >= d) { peaks_[o] = p; peaks_[o++].pos -= d; }
        peaks_.resize(o);
    }
    return false;
}

void S2Demod::feed(const cf* s, size_t n) {
    b_.insert(b_.end(), s, s + n);
    for (;;) {
        if (!track_) { if (!hunt()) return; }
        // the header at 0; its frame needs the next header too
        if (b_.size() < 92) return;
        double g = f_;
        float sc;
        int c = decodePls(0, inv_, &g, &sc, -1, 1);
        // a weak header: the PLSCODE of the frames before is more likely
        if (c != pls_ && pls_ >= 0) {
            double g2 = f_;
            float s2;
            decodePls(0, inv_, &g2, &s2, pls_, 1);
            if (s2 > 0.7f * sc || !s2FrameLen(c)) { c = pls_; g = g2; sc = s2; }
        }
        const int len = c < 0 ? 0 : s2FrameLen(c);
        if (!len) { track_ = false; scanned_ = 1; continue; }
        if (b_.size() < (size_t)len + 92) return;
        if (sc < 0.08f) {
            missed_++;
            if (++miss_ > 6) { track_ = false; scanned_ = 0; peaks_.clear(); pls_ = -1; continue; }
        } else {
            if (miss_ > 0) miss_--;
            pls_ = c;
        }
        // the next header may lie a symbol off after a slip of the clock loop
        int off = 0;
        float best = metric((size_t)len, nullptr, nullptr);
        for (int d : {-1, 1}) {
            const float m = metric((size_t)(len + d), nullptr, nullptr);
            if (m > best * 1.5f && m > 0.3f) { best = m; off = d; }
        }
        // the offset from the header alone, averaged: it says which of the frequencies the pilots
        // allow (1/1476 of the symbol rate apart) is the right one
        fN_ = std::min(fN_ + 1, 30.0);
        fCoarse_ += (g - fCoarse_) / fN_;
        frame((size_t)len, c);
        b_.erase(b_.begin(), b_.begin() + len + off);
        scanned_ = 0;
    }
}

void S2Demod::frame(size_t len, int pls) {
    const int m = pls >> 2;
    const bool pil = pls & 1, sh = pls & 2;
    const Headers& H = hdr();
    if (m == 0) { seq_++; return; }
    const Modcod mc = modcod(m);
    const auto& scr = plScramble();
    const std::vector<cf>& con = constellation(mc.bits, mc.rate);
    // the frame and the next header, turned back by the tracked frequency; known symbols marked
    const size_t total = len + 90;
    std::vector<cf> s(total);
    {
        cf r = 1;
        const cf st = cis(-f_);
        for (size_t i = 0; i < total; i++) {
            s[i] = (inv_ ? std::conj(b_[i]) : b_[i]) * r;
            r *= st;
            if ((i & 255) == 255) r /= std::abs(r);
        }
    }
    static const cf turn[4] = {cf(1, 0), cf(0, -1), cf(-1, 0), cf(0, 1)};
    for (size_t i = 90; i < len; i++) s[i] *= turn[scr[i - 90]];
    // knots: phasor sums over known symbols
    struct Knot { size_t at, n; cf z; };
    std::vector<Knot> kn;
    {
        cf z = 0;
        for (int k = 0; k < 90; k++) z += s[(size_t)k] * std::conj(H.h[pls][(size_t)k]);
        kn.push_back({0, 90, z});
        const cf pc((float)std::sqrt(0.5), (float)std::sqrt(0.5));
        if (pil) for (size_t p = 90 + 1440; p + 36 < len; p += 1476) {
            z = 0;
            for (size_t k = 0; k < 36; k++) z += s[p + k] * std::conj(pc);
            kn.push_back({p, 36, z});
        }
        z = 0;
        // the next frame most likely has the same PLSCODE; otherwise its SOF still counts
        cf zs = 0;
        for (int k = 0; k < 26; k++) zs += s[len + (size_t)k] * std::conj(H.h[0][(size_t)k]);
        for (int k = 0; k < 90; k++) z += s[len + (size_t)k] * std::conj(H.h[pls][(size_t)k]);
        if (std::abs(z) > std::abs(zs) * 1.5f) kn.push_back({len, 90, z}); else kn.push_back({len, 26, zs});
    }
    // amplitude and noise from the known symbols
    double A = 0, nk = 0, pw = 0;
    for (auto& k : kn) { A += std::abs(k.z); nk += (double)k.n; }
    for (size_t i = 0; i < total; i++) pw += std::norm(s[i]);
    pw /= (double)total;
    A /= nk;
    double e = 0, ne = 0;
    {
        const cf pc((float)std::sqrt(0.5), (float)std::sqrt(0.5));
        for (auto& k : kn) {
            const cf u = k.z / std::max(1e-9f, std::abs(k.z)) * (float)A;
            const double own = std::abs(k.z) / (double)k.n;  // this knot's own amplitude: fading, offset within it
            for (size_t i = 0; i < k.n; i++) {
                const cf ref = k.at == 0 ? H.h[pls][i] : k.at == len ? H.h[pls][i] : pc;
                e += std::norm(s[k.at + i] - ref * (u * (float)(own / A)));
            }
            ne += (double)k.n - 1;
        }
    }
    double n0 = std::max(e / ne, 1e-4 * pw);
    n0_ = n0_ == 0 ? (float)(n0 / (A * A)) : n0_ + 0.2f * ((float)(n0 / (A * A)) - n0_);
    n0 = n0_;  // relative to the signal's power from here on
    const float inv = (float)(1 / A);
    for (auto& v : s) v *= inv;
    for (auto& k : kn) k.z *= inv;
    const double gam = 1 / n0;
    snrDb_ = (float)(10 * std::log10(gam));

    // How well data symbols fit the constellation when turned by a phase line; more is better.
    auto fit = [&](size_t from, size_t n, double ph, double w) {
        cf r = std::polar(1.f, (float)-ph);
        const cf st = cis(-w / (2 * M_PI));
        float sum = 0;
        for (size_t i = from; i < from + n; i++, r *= st) {
            const cf v = s[i] * r;
            if (mc.bits == 2) { sum += std::fabs(v.real()) + std::fabs(v.imag()); continue; }
            float bd = 1e9f;
            for (const cf& c : con) bd = std::min(bd, std::norm(v - c));
            sum -= bd;
        }
        return sum;
    };
    auto turnAll = [&](double df) {
        const cf st = cis(-df), pc((float)std::sqrt(0.5), (float)std::sqrt(0.5));
        cf r = 1;
        for (size_t i = 0; i < total; i++) { s[i] *= r; r *= st; if ((i & 255) == 255) r /= std::abs(r); }
        for (auto& k : kn) {
            k.z = 0;
            for (size_t i = 0; i < k.n; i++) k.z += s[k.at + i] * std::conj(k.at == 0 || k.at == len ? H.h[pls][i] : pc);
        }
        f_ += df;
    };
    // The first frames: a header alone gives the frequency to some 4e-4 of the symbol rate at 2 dB,
    // the frame needs a hundredth of that. With pilots it is one of the lines 1/1476 apart that
    // join them, without one of a grid from either header into the frame: the data tell which.
    if (sure_ < 3) {
        double df = 0;
        float best = -1e30f;
        if (pil) {
            cf d = 0;
            for (size_t k = 1; k + 2 < kn.size(); k++) d += kn[k + 1].z * std::conj(kn[k].z);
            const double b0 = std::arg(d) / (2 * M_PI) / 1476;
            const size_t gaps = std::min<size_t>(6, kn.size() - 2);
            for (int j = -4; j <= 4; j++) {
                const double g = b0 + j / 1476.0;
                float v = 0;
                for (size_t k = 1; k <= gaps && kn[k].at + 1476 < len; k++) {
                    // the line through this pilot block and the next, with this many turns
                    const double p0 = std::arg(kn[k].z), w = 2 * M_PI * g + wrapPi((float)std::remainder(std::arg(kn[k + 1].z) - p0 - 2 * M_PI * g * 1476, 2 * M_PI)) / 1476;
                    v += k + 2 < kn.size() ? fit(kn[k].at + 36, 1440, p0 + w * 18.5, w) : 0;
                }
                if (v > best) { best = v; df = g; }
            }
        } else {
            const size_t L = 1200;
            const double p0 = std::arg(kn[0].z), p1 = std::arg(kn.back().z), m1 = (double)len + 0.5 * (double)(kn.back().n - 1);
            for (int j = -20; j <= 20; j++) {
                const double g = j * 5e-5, w = 2 * M_PI * g;
                const float v = fit(90, L, p0 + w * 45.5, w) + fit(len - L, L, p1 - w * (m1 - (double)(len - L)), w);
                if (v > best) { best = v; df = g; }
            }
        }
        turnAll(df);
        sure_++;
    }
    // Frequency error against f_: with pilots from block to block, which is exact but has several
    // answers; the header average picks one.
    if (pil) {
        cf d = 0;
        for (size_t k = 1; k + 2 < kn.size(); k++) d += kn[k + 1].z * std::conj(kn[k].z);
        double df = std::arg(d) / (2 * M_PI) / 1476;
        const double want = fCoarse_ - f_;
        // only while the header average is far from what is tracked
        const double jump = std::round((want - df) * 1476);
        if (fN_ > 12 && std::fabs(want - df) > 0.8 / 1476 && jump != 0) { df += jump / 1476; sure_ = 0; }
        if (std::fabs(df) > 0.1 / 1476) turnAll(df);
    }

    // Phase over the frame: a Kalman filter forwards from this header and one backwards from the
    // next, on blocks of symbols decided with the phase predicted for them, then the two combined.
    // Points closer together bear less turning within a block.
    const size_t B = mc.bits < 4 ? 60 : 30;
    struct Blk { size_t at, n; int knot; };
    std::vector<Blk> bl;
    bl.push_back({0, 90, 0});
    {
        size_t k = 1;
        for (size_t p = 90; p < len;) {
            if (k < kn.size() && kn[k].at == p) { bl.push_back({p, kn[k].n, (int)k}); p += kn[k].n; k++; continue; }
            const size_t end = k < kn.size() ? kn[k].at : len;
            const size_t n = std::min(B, end - p);
            bl.push_back({p, n, -1});
            p += n;
        }
        bl.push_back({len, kn.back().n, (int)kn.size() - 1});
    }
    const float edge = 1 / (float)std::sqrt(2.0);
    const float softk = (float)(2 * gam * edge);  // slope of the soft decision
    // sum of s conj(decision) over a block turned by ph (and df per symbol around its middle)
    auto look = [&](const Blk& b, float ph, float w) {
        cf r = std::polar(1.f, -(ph - w * 0.5f * (float)(b.n - 1))), st = std::polar(1.f, -w);
        float zr = 0, zi = 0, en = 0;
        float x[90], y[90], dr[90], di[90];
        for (size_t i = 0; i < b.n; i++) {
            const cf v = s[b.at + i] * r;
            r *= st;
            x[i] = v.real(); y[i] = v.imag();
        }
        if (mc.bits == 2) {
            for (size_t i = 0; i < b.n; i++) {
                const float a = std::max(-1.f, std::min(1.f, x[i] * softk)), c = std::max(-1.f, std::min(1.f, y[i] * softk));
                dr[i] = a * edge; di[i] = c * edge;
            }
        } else {
            for (size_t i = 0; i < b.n; i++) {
                float bd = 1e9f; cf bc = 0;
                for (const cf& c : con) {
                    const float dx = x[i] - c.real(), dy = y[i] - c.imag(), d = dx * dx + dy * dy;
                    if (d < bd) { bd = d; bc = c; }
                }
                dr[i] = bc.real(); di[i] = bc.imag();
            }
        }
        for (size_t i = 0; i < b.n; i++) {
            zr += x[i] * dr[i] + y[i] * di[i];
            zi += y[i] * dr[i] - x[i] * di[i];
            en += dr[i] * dr[i] + di[i] * di[i];
        }
        return std::pair<cf, float>(cf(zr, zi), en);
    };
    // Phase noise allowed: an LNB's oscillator taken as a few hertz wide, scaled by what the
    // measured phases show (q_)
    double qp = 0, qf = 0;  // per symbol; rad^2 and (rad/symbol)^2
    const size_t nb = bl.size();
    struct St { float ph, p; };
    std::vector<St> fw(nb), bw(nb);
    std::vector<float> coh(nb, 1);
    double inn = 0, innS = 0;
    long innN = 0;
    auto pass = [&](bool fwd, std::vector<St>& o) {
        const size_t first = fwd ? 0 : nb - 1;
        const auto& k0 = kn[fwd ? 0 : kn.size() - 1];
        const float slip = mc.bits == 2 ? 0.7f : mc.bits == 3 ? 0.36f : 0.24f;
        double ph = std::arg(k0.z), w = 0;
        double p00 = 1 / (2 * gam * (double)k0.n), p01 = 0, p11;
        // without pilots the frequency comes from the frames before; its error shrinks as they pass
        p11 = std::pow(2 * M_PI * (pil ? 2e-5 : fN_ < 6 ? 4e-5 : 2e-5), 2);
        o[first] = {(float)ph, (float)p00};
        double at = (double)k0.at + 0.5 * (double)(k0.n - 1);
        for (size_t c = 1; c < nb; c++) {
            const size_t i = fwd ? c : nb - 1 - c;
            const Blk& b = bl[i];
            const double mid = (double)b.at + 0.5 * (double)(b.n - 1), dt = mid - at, ad = std::fabs(dt);
            at = mid;
            ph += w * dt;
            p00 += 2 * dt * p01 + dt * dt * p11 + qp * ad;
            p01 += dt * p11;
            p11 += qf * ad;
            float z; double r;
            if (b.knot >= 0) {
                z = wrapPi(std::arg(kn[(size_t)b.knot].z) - (float)ph);
                r = 1 / (2 * gam * (double)b.n);
                // off by near a symmetry of the constellation: slipped since the last pilots, start again from here
                if (std::fabs(z) > slip && z * z > 9 * r) { ph += z; p00 = r; p01 = 0; o[i] = {(float)ph, (float)p00}; continue; }
            } else {
                const auto v = look(b, (float)ph, (float)w);
                z = std::arg(v.first);
                // decisions that are partly wrong weigh less
                r = 1 / (2 * gam * (double)std::max(1.f, v.second)) * (mc.bits == 2 ? 1 + 0.5 / gam : 1.5);
                coh[i] = std::abs(v.first) / (float)b.n;
            }
            const double S = p00 + r, k0g = p00 / S, k1g = p01 / S;
            if (b.knot < 0) { inn += z * z; innS += S; innN++; }
            ph += k0g * z;
            w += k1g * z;
            const double a00 = (1 - k0g) * p00, a01 = (1 - k0g) * p01, a11 = p11 - k1g * p01;
            p00 = a00; p01 = a01; p11 = a11;
            o[i] = {(float)ph, (float)p00};
        }
    };
    for (int again = 0; again < 3; again++) {
        qp = 2 * M_PI * 2.0 / rs_ * q_; qf = qp * 1e-7;
        inn = innS = 0; innN = 0;
        pass(true, fw);
        pass(false, bw);
        if (innN <= 10) break;
        // slipping hides noise from this measure, so upwards fast, and the same frame once more
        const double ratio = inn / innS;
        const bool up = ratio > 1.3 && q_ < 100;
        q_ *= (float)(up ? 2.5 : ratio > 1.1 ? 1.3 : ratio < 0.95 ? 0.85 : 1.0);
        q_ = std::max(3.f, std::min(300.f, q_));
        if (!up) break;
    }
    // where the two disagree by a symmetry of the constellation, one of them slipped in between:
    // forwards holds up to the least certain block, backwards from there
    std::vector<float> ph(nb);
    {
        const float lim = mc.bits == 2 ? 0.7f : mc.bits == 3 ? 0.35f : 0.3f;
        size_t i = 0;
        while (i < nb) {
            const float d = wrapPi(bw[i].ph - fw[i].ph);
            if (std::fabs(d) < lim) {
                const float a = bw[i].p / (fw[i].p + bw[i].p);
                ph[i] = fw[i].ph + (1 - a) * d;
                i++;
                continue;
            }
            size_t j = i, low = i;
            while (j < nb && std::fabs(wrapPi(bw[j].ph - fw[j].ph)) >= lim) { if (coh[j] < coh[low]) low = j; j++; }
            for (size_t k = i; k < j; k++) ph[k] = k < low ? fw[k].ph : bw[k].ph;
            i = j;
        }
    }
    // turn every symbol by the phase interpolated between the blocks' middles
    {
        size_t k = 0;
        std::vector<float> mid(nb);
        for (size_t i = 0; i < nb; i++) mid[i] = (float)bl[i].at + 0.5f * (float)(bl[i].n - 1);
        while (k + 1 < nb) {
            const size_t a = k == 0 ? 0 : (size_t)std::ceil(mid[k]), z = std::min(total, (size_t)std::ceil(mid[k + 1]));
            const float d = wrapPi(ph[k + 1] - ph[k]) / (mid[k + 1] - mid[k]);
            cf r = std::polar(1.f, -(ph[k] + d * ((float)a - mid[k])));
            const cf st = std::polar(1.f, -d);
            for (size_t i = a; i < z; i++) { s[i] *= r; r *= st; }
            k++;
        }
    }
    // the frequency for the next frame
    if (!pil) {
        double sum = 0;
        for (size_t i = 1; i < nb; i++) sum += wrapPi(ph[i] - ph[i - 1]);
        const double df = sum / (2 * M_PI) / (double)len;
        f_ += (fN_ < 8 ? 0.8 : 0.4) * df;
        // caught on a neighbouring frequency (a whole number of quarter turns a frame) the header
        // average shows it
        if (fN_ >= 8 && std::fabs(fCoarse_ - f_) > 1.0e-3) { f_ = fCoarse_; sure_ = 0; }
    } else {
        double sum = 0;
        for (size_t i = 1; i < nb; i++) sum += wrapPi(ph[i] - ph[i - 1]);
        f_ += 0.5 * sum / (2 * M_PI) / (double)len;
    }

    // soft bits: 4 steps per unit of LLR, what the LDPC decoder is made for
    S2Frame o;
    o.modcod = m; o.shortFrame = sh; o.pilots = pil; o.esn0 = snrDb_; o.seq = seq_++;
    const size_t N = sh ? 16200 : 64800, bits = (size_t)mc.bits, rows = N / bits;
    o.llr.resize(N);
    const float k4 = (float)(4 * gam);
    double de = 0;
    points.clear();
    size_t si = 0;
    const size_t every = std::max<size_t>(1, rows / 400);
    auto q8 = [](float v) { return (int8_t)std::max(-120.f, std::min(120.f, v + (v < 0 ? -0.5f : 0.5f))); };
    size_t col[5] = {0, rows, 2 * rows, 3 * rows, 4 * rows};
    if (mc.bits == 3 && mc.rate == R3_5) { col[0] = 2 * rows; col[2] = 0; }
    for (size_t p = 90; p < len; p++) {
        if (pil && (p - 90) % 1476 >= 1440) continue;
        const cf v = s[p];
        if (si % every == 0) points.push_back(v);
        if (mc.bits == 2) {
            const float x = v.real(), y = v.imag(), g = k4 * 4 * edge;
            o.llr[2 * si] = q8(x * g);
            o.llr[2 * si + 1] = q8(y * g);
            const float dx = std::fabs(x) - edge, dy = std::fabs(y) - edge;
            de += dx * dx + dy * dy;
        } else {
            float m0[5], m1[5], bd = 1e9f;
            for (size_t b = 0; b < bits; b++) m0[b] = m1[b] = 1e9f;
            for (size_t c = 0; c < con.size(); c++) {
                const float dx = v.real() - con[c].real(), dy = v.imag() - con[c].imag(), d = dx * dx + dy * dy;
                bd = std::min(bd, d);
                for (size_t b = 0; b < bits; b++) {
                    float& t = (c >> (bits - 1 - b) & 1) ? m1[b] : m0[b];
                    if (d < t) t = d;
                }
            }
            de += bd;
            for (size_t b = 0; b < bits; b++) o.llr[col[b] + si] = q8((m1[b] - m0[b]) * k4);
        }
        si++;
    }
    merDb_ = (float)(-10 * std::log10(std::max(1e-6, de / (double)si)));
    if (onFrame) onFrame(std::move(o));
}

// ---------------------------------------------------------------- DVB-S demodulator

void S1Demod::reset(double rs) {
    rs_ = rs;
    in_.clear(); sym_.clear(); hyps_.clear();
    car_ = false; w_ = th_ = 0; amp_ = 1; lockLp_ = 0; hypAt_ = 0; total_ = base_ = 0; rate_ = -1; since_ = 0; pp_ = 0;
    xy_.clear(); bits_.clear(); prevXy_.clear(); done_ = 0;
    vit_.reset(); outer_.reset();
    outer_.onPacket = [this](const uint8_t* p, bool bad) { if (onPacket) onPacket(p, bad); };
    merDb_ = ber_ = 0; bad_ = 0; rest_ = 0;
    points.clear();
}

// the fourth power of QPSK has a line at four times the carrier offset
bool S1Demod::acquire() {
    constexpr size_t N = 8192;
    std::vector<cf> x(N);
    float e = 0;
    for (size_t i = 0; i < N; i++) e += std::norm(in_[i]);
    const float g = 1 / std::sqrt(e / N + 1e-20f);
    for (size_t i = 0; i < N; i++) { cf v = in_[i] * g; const float a = std::abs(v); if (a > 1.5f) v *= 1.5f / a; v *= v; x[i] = v * v; }
    fftInPlace(x);
    size_t k = 0;
    double sum = 0;
    for (size_t i = 0; i < N; i++) { sum += std::norm(x[i]); if (std::norm(x[i]) > std::norm(x[k])) k = i; }
    if (std::norm(x[k]) < 18 * sum / N) return false;
    double b = (double)k;
    const double l = std::abs(x[(k + N - 1) % N]), r = std::abs(x[(k + 1) % N]), c = std::abs(x[k]);
    b += r > l ? r / (c + r) : -l / (c + l);
    if (b > N / 2) b -= N;
    w_ = 2 * M_PI * b / N / 4;
    amp_ = 1 / g;
    th_ = 0;
    return true;
}

void S1Demod::carrier(const cf* s, size_t n) {
    // second order, decision directed; bandwidth by the symbol rate: an LNB's phase noise needs a
    // thousand hertz or so, a fast signal gets there with a narrower loop
    const double bn = std::max(2e-3, std::min(1e-2, 1500 / rs_)), th = bn / 1.06, z = 0.707;
    const double kp = 4 * z * th, ki = 4 * th * th;
    const float hs = std::sqrt(0.5f);
    double de = 0, dp = 0;
    for (size_t i = 0; i < n; i++) {
        amp_ += 0.001f * (std::abs(s[i]) - amp_);
        const cf v = s[i] / (amp_ + 1e-12f) * cf((float)std::cos(th_), (float)-std::sin(th_));
        const float dx = v.real() < 0 ? -hs : hs, dy = v.imag() < 0 ? -hs : hs;
        double e = v.imag() * dx - v.real() * dy;
        e = std::max(-0.5, std::min(0.5, e));
        w_ += ki * e;
        th_ += w_ + kp * e;
        if (th_ > M_PI) th_ -= 2 * M_PI; else if (th_ < -M_PI) th_ += 2 * M_PI;
        de += std::norm(v - cf(dx, dy)); dp += 1;
        sym_.push_back(v);
        total_++;
        if (points.size() < 500 && (i & 7) == 0) points.push_back(v);
    }
    const double x = de / dp;
    lockLp_ = lockLp_ == 0 ? x : lockLp_ + 0.1 * (x - lockLp_);
    merDb_ = (float)(-10 * std::log10(std::max(1e-6, lockLp_)));
}

void S1Demod::soft(const cf& v, int rot, bool conj, uint8_t o[2]) {
    float a = v.real(), b = conj ? -v.imag() : v.imag();
    if (rot) { const float t = a; a = -b; b = t; }
    auto q = [](float x) { return (uint8_t)std::max(0.f, std::min(255.f, 127.5f - x * 90.f)); };
    o[0] = q(a); o[1] = q(b);
}

// share of the coded bits that the re-encoded decision contradicts
float S1Demod::tryHyp(const std::vector<cf>& s, const Hyp& h) {
    const Puncture& p = puncture(h.rate);
    std::vector<uint8_t> xy;
    std::vector<uint8_t> hard;
    size_t at = (size_t)h.phase;
    std::vector<uint8_t> cur((size_t)(2 * p.n), 128);
    for (size_t i = 0; i < s.size(); i++) {
        uint8_t o[2];
        soft(s[i], h.rot, h.conj, o);
        for (int j = 0; j < 2; j++) {
            cur[(size_t)p.pos[at]] = o[j];
            if (++at == (size_t)p.out) { at = 0; xy.insert(xy.end(), cur.begin(), cur.end()); std::fill(cur.begin(), cur.end(), 128); }
        }
    }
    Viterbi v;
    std::vector<uint8_t> bits;
    v.decode(xy.data(), xy.size() / 2, bits);
    unsigned reg = 0;
    size_t bad = 0, all = 0;
    for (size_t i = 0; i < bits.size(); i++) {
        reg = reg >> 1 | (unsigned)bits[i] << 6;
        if (i < 64) continue;
        for (int j = 0; j < 2; j++) {
            const uint8_t r = xy[2 * i + (size_t)j];
            if (r == 128) continue;
            all++;
            bad += (r > 127) != (Viterbi::parity(reg & (j ? Viterbi::kY : Viterbi::kX)) != 0);
        }
    }
    return all ? (float)bad / (float)all : 1.f;
}

void S1Demod::search() {
    // what random symbols give at each rate: the measure for a try
    static const auto base = [] {
        std::array<float, kRates> b{};
        std::vector<cf> r(6000);
        unsigned x = 12345;
        for (auto& v : r) { x = x * 1103515245u + 12345u; v = cf(x >> 16 & 1 ? 0.7f : -0.7f, x >> 17 & 1 ? 0.7f : -0.7f); }
        for (int q : {R1_2, R2_3, R3_4, R5_6, R7_8}) b[(size_t)q] = tryHyp(r, {q, 0, 0, false, 0});
        return b;
    }();
    const std::vector<cf> s(sym_.end() - 3000, sym_.end());
    base_ = total_ - 3000;
    hyps_.clear();
    for (int q : {R1_2, R2_3, R3_4, R5_6, R7_8})
        for (int ph = 0; ph < puncture(q).out; ph += puncture(q).out % 2 ? 1 : 2)
            for (int rot = 0; rot < 2; rot++)
                for (int cj = 0; cj < 2; cj++) {
                    Hyp h{q, ph, rot, cj != 0, 0};
                    h.score = tryHyp(s, h) / base[(size_t)q];
                    if (h.score < 0.75f) hyps_.push_back(h);
                }
    std::sort(hyps_.begin(), hyps_.end(), [](const Hyp& a, const Hyp& b) { return a.score < b.score; });
    hypAt_ = 0;
}

void S1Demod::feed(const cf* s, size_t n) {
    if (!car_) {
        in_.insert(in_.end(), s, s + n);
        if (in_.size() < 8192) return;
        if (!acquire()) { in_.erase(in_.begin(), in_.begin() + 4096); return; }
        car_ = true;
        lockLp_ = 0;
        sym_.clear();
        const std::vector<cf> x = std::move(in_);
        in_.clear();
        points.clear();
        carrier(x.data(), x.size());
    } else {
        points.clear();
        carrier(s, n);
    }
    if (rest_) { rest_ -= std::min(rest_, n); sym_.clear(); return; }
    decode();
}

void S1Demod::decode() {
    if (rate_ < 0) {
        if (sym_.size() < 6000) return;
        if (hypAt_ >= hyps_.size()) {
            search();
            if (hyps_.empty()) {
                sym_.clear();
                rest_ = 16384;  // a search takes time: not at every chance
                if (++bad_ > 3) { car_ = false; bad_ = 0; }  // locked onto nothing: look at the carrier again
                return;
            }
        }
        const Hyp& h = hyps_[hypAt_++];
        rate_ = h.rate; phase_ = h.phase; rot_ = h.rot; conj_ = h.conj;
        // the place in the puncturing period of the first symbol waiting
        const int out = puncture(rate_).out;
        const long long gone = (long long)(total_ - sym_.size()) - (long long)base_;
        pp_ = (int)(((phase_ + 2 * gone) % out + out) % out);
        xy_.clear(); bits_.clear(); done_ = 0; since_ = 0; bad_ = 0;
        prevXy_.assign((size_t)(2 * puncture(rate_).n), 128);
        vit_.reset(); outer_.reset();
    }
    const Puncture& p = puncture(rate_);
    for (const cf& v : sym_) {
        uint8_t o[2];
        soft(v, rot_, conj_, o);
        for (int j = 0; j < 2; j++) {
            prevXy_[(size_t)p.pos[pp_]] = o[j];
            if (++pp_ == p.out) { pp_ = 0; xy_.insert(xy_.end(), prevXy_.begin(), prevXy_.end()); std::fill(prevXy_.begin(), prevXy_.end(), 128); }
        }
    }
    since_ += sym_.size();
    sym_.clear();
    std::vector<uint8_t> out;
    vit_.decode(xy_.data() + 2 * done_, xy_.size() / 2 - done_, out);
    done_ = xy_.size() / 2;
    // error rate before the decoder: the decided bits encoded again
    bits_.insert(bits_.end(), out.begin(), out.end());
    if (bits_.size() >= 4096) {
        unsigned reg = 0;
        size_t bad = 0, all = 0;
        for (size_t i = 0; i < bits_.size(); i++) {
            reg = reg >> 1 | (unsigned)bits_[i] << 6;
            if (i < 7) continue;
            for (int j = 0; j < 2; j++) {
                const uint8_t r = xy_[2 * i + (size_t)j];
                if (r == 128) continue;
                all++;
                bad += (r > 127) != (Viterbi::parity(reg & (j ? Viterbi::kY : Viterbi::kX)) != 0);
            }
        }
        const float b = (float)bad / (float)std::max<size_t>(all, 1);
        ber_ = ber_ == 0 ? b : ber_ + 0.3f * (b - ber_);
        xy_.erase(xy_.begin(), xy_.begin() + (long)(2 * bits_.size()));
        done_ -= bits_.size();
        bits_.clear();
    }
    const bool was = outer_.locked();
    outer_.bits(out.data(), out.size());
    if (outer_.locked()) since_ = 0;
    // no sync bytes in 40 packets: the next try (a slip of the carrier loop ends up here too)
    else if (was || since_ > (size_t)(40 * 204 * 8 * p.out / p.n / 2)) { rate_ = -1; ber_ = 0; if (was) hypAt_ = hyps_.size(); }
}

}  // namespace dvb
