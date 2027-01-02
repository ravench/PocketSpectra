// SPDX-License-Identifier: GPL-2.0-or-later
#include "atv_rx.h"
#include <cmath>

namespace {
constexpr int kBlock = 64;       // AM: one phase and one turn per block; sound: windows of 64, step 32
constexpr int kSoundRate = 500000;

// atan2 without branches (error below 0.0003 rad), so that the loop over it can be vectorised
inline float angle(float y, float x) {
    const float ax = std::fabs(x), ay = std::fabs(y);
    const float mx = ax > ay ? ax : ay, mn = ax > ay ? ay : ax;
    const float a = mn / (mx + 1e-20f), s = a * a;
    float r = ((-0.0464964749f * s + 0.15931422f) * s - 0.327622764f) * s * a + a;
    r = ay > ax ? 1.57079637f - r : r;
    r = x < 0 ? 3.14159274f - r : r;
    return y < 0 ? -r : r;
}

std::vector<float> lowPass(int n, double fc) {  // Hamming, fc of the rate, gain 1
    std::vector<float> h((size_t)n);
    double sum = 0;
    for (int i = 0; i < n; i++) {
        const double t = i - 0.5 * (n - 1);
        const double s = std::fabs(t) < 1e-9 ? 2 * fc : std::sin(2 * M_PI * fc * t) / (M_PI * t);
        const double w = 0.54 - 0.46 * std::cos(2 * M_PI * (i + 0.5) / n);
        h[(size_t)i] = (float)(s * w);
        sum += s * w;
    }
    for (auto& x : h) x = (float)(x / sum);
    return h;
}
}  // namespace

void AtvRx::setup(int rate, bool fm) {
    fs_ = rate;
    fm_ = fm;
    video.setRate(rate);
    video.setAutoPolarity(fm);  // AM: always negative; FM is sent both ways round
    last_ = cf(1, 0);
    deX_ = deY_ = 0;
    hz_ = -amBelow(rate);
    phase_ = 0;
    pf_ = (float)(2 * M_PI * hz_ / fs_);
    car_ = cf{};
    found_ = false;
    lostN_ = 0;
    seek_.clear();
    offHz_.store(0);
    // the slope: 0 at -0.75 MHz, 1 at +0.75 MHz, flat to the upper end of the band, by frequency sampling
    const int nt = rate >= 12000000 ? 41 : 25;
    const double hw = rate >= 12000000 ? 0.75e6 : 0.45e6, top = rate >= 12000000 ? 7.2e6 : 1.7e6;
    hr_.assign((size_t)nt, 0.f);
    hi_.assign((size_t)nt, 0.f);
    const int grid = 2048;
    for (int i = 0; i < nt; i++) {
        const double t = i - 0.5 * (nt - 1);
        double a = 0, b = 0;
        for (int k = -grid / 2; k < grid / 2; k++) {
            const double f = (double)k / grid * rate;
            double g = f <= -hw ? 0 : f < hw ? 0.5 + 0.5 * f / hw : f < top ? 1 : 0;
            a += g * std::cos(2 * M_PI * f / rate * t);
            b += g * std::sin(2 * M_PI * f / rate * t);
        }
        const double w = 0.54 - 0.46 * std::cos(2 * M_PI * (i + 0.5) / nt);
        hr_[(size_t)i] = (float)(a / grid * w);
        hi_[(size_t)i] = (float)(b / grid * w);
    }
    xr_.assign((size_t)nt - 1, 0.f);
    xi_.assign((size_t)nt - 1, 0.f);
    pictureFilter(0);
    lx_.assign(lp_.size() - 1, 0.f);
    subs_.clear();
    sub_ = tries_ = 0;
    soundHz_.store(0);
    if (rate >= 12000000)
        for (int hz : {5500000, 6000000, 6500000, 4500000}) {
            Sub s;
            s.hz = hz;
            s.period = 32;  // 11, 12, 13 and 9 periods at 16 MS/s
            for (int i = 0; i < 64; i++) {
                const double w = (0.5 - 0.5 * std::cos(2 * M_PI * (i + 0.5) / 64)) / 32, p = 2 * M_PI * hz / rate * i;
                s.c.push_back((float)(w * std::cos(p)));
                s.s.push_back((float)(-w * std::sin(p)));
            }
            subs_.push_back(s);
        }
    sx_.clear();
    nt_ = lowPass(15, 130000.0 / kSoundRate);
    nb_.assign(nt_.size() - 1, cf{});
    at_ = lowPass(63, 15500.0 / kSoundRate);
    ah_.assign(at_.size() - 1, 0.f);
    sLast_ = cf(1, 0);
    sDe_ = level_ = dcA_ = 0;
    m1_ = m2_ = 0;
    mN_ = 0;
    aPos_ = 0;
}

// Up to 5 MHz, without the sound carrier (and what lies within some 0.5 MHz of it)
void AtvRx::pictureFilter(int sound) {
    lpFor_ = sound;
    if (fs_ < 12000000) { lp_.assign(1, 1.f); return; }
    constexpr int n = 41;
    lp_ = lowPass(n, std::min(5.0e6, sound ? sound - 0.5e6 : 5.0e6) / fs_);
    if (!sound) return;
    double at = 0, g = 0;
    std::vector<double> b((size_t)n);
    for (int i = 0; i < n; i++) {
        const double c = std::cos(2 * M_PI * sound / fs_ * (i - n / 2));
        b[(size_t)i] = c * (0.54 + 0.46 * std::cos(M_PI * (i - n / 2) / (n / 2 + 1)));
        g += b[(size_t)i] * c;
        at += lp_[(size_t)i] * c;
    }
    for (int i = 0; i < n; i++) lp_[(size_t)i] -= (float)(b[(size_t)i] * at / g);
    // the notch must not shift the black level
    double sum = 0;
    for (float x : lp_) sum += x;
    for (float& x : lp_) x = (float)(x / sum);
}

void AtvRx::onSamples(const uint8_t* cu8, size_t nBytes) {
    in_.resize(nBytes / 2);
    cu8ToComplex(cu8, in_.data(), in_.size());
    process(in_.data(), in_.size());
}

void AtvRx::process(const cf* z, size_t n) {
    if (!n) return;
    if (fm_) discriminate(z, n);
    else coherent(z, n);
    if (!subs_.empty()) sound();
    // the picture's band only: the sound carrier would lie over it as a fine pattern
    if (lpFor_ != soundHz_.load(std::memory_order_relaxed)) pictureFilter(soundHz_.load());
    const size_t nt = lp_.size();
    if (nt > 1 && !v_.empty()) {
        lx_.insert(lx_.end(), v_.begin(), v_.end());
        const size_t m = v_.size();
        f_.assign(m, 0.f);
        for (size_t k = 0; k < nt; k++) {
            const float h = lp_[k];
            const float* x = lx_.data() + k;
            float* y = f_.data();
            for (size_t i = 0; i < m; i++) y[i] += h * x[i];
        }
        lx_.erase(lx_.begin(), lx_.end() - (long)(nt - 1));
        picture(f_);
    } else if (!v_.empty()) picture(v_);
}

void AtvRx::startThread() {
    stopThread();
    run_ = true;
    th_ = std::thread([this] {
        std::vector<float> v;
        for (;;) {
            {
                std::unique_lock<std::mutex> l(qm_);
                if (!v.empty()) spare_.push_back(std::move(v));
                qc_.wait(l, [this] { return !q_.empty() || !run_; });
                if (!run_) return;
                v = std::move(q_.front());
                q_.pop_front();
            }
            video.feed(v.data(), v.size());
        }
    });
}

void AtvRx::stopThread() {
    if (!th_.joinable()) return;
    {
        std::lock_guard<std::mutex> l(qm_);
        run_ = false;
    }
    qc_.notify_all();
    th_.join();
    q_.clear();
    spare_.clear();
}

void AtvRx::picture(const std::vector<float>& v) {
    if (!th_.joinable()) { video.feed(v.data(), v.size()); return; }
    std::unique_lock<std::mutex> l(qm_);
    // the picture behind by a tenth of a second: a hole in it rather than one in the samples
    if (q_.size() > 200) return;
    std::vector<float> b;
    if (!spare_.empty()) { b = std::move(spare_.back()); spare_.pop_back(); }
    l.unlock();
    b.assign(v.begin(), v.end());
    l.lock();
    q_.push_back(std::move(b));
    l.unlock();
    qc_.notify_one();
}

void AtvRx::discriminate(const cf* z, size_t n) {
    v_.resize(n);
    f_.resize(n);
    float* o = f_.data();
    {
        const cf d = z[0] * std::conj(last_);
        o[0] = angle(d.imag(), d.real());
    }
    const float* q = reinterpret_cast<const float*>(z);
    for (size_t i = 1; i < n; i++) {
        const float a = q[2 * i], b = q[2 * i + 1], c = q[2 * i - 2], d = q[2 * i - 1];
        o[i] = angle(b * c - a * d, a * c + b * d);
    }
    last_ = z[n - 1];
    if (!deemph_.load(std::memory_order_relaxed)) {
        std::copy(o, o + n, v_.begin());
        return;
    }
    // ITU-R F.405-1: 625 lines (1 + 10.21 f^2) / (1 + 0.4083 f^2), 525 lines (1 + 28.58 f^2) / (1 + 1.81 f^2)
    // (f in MHz); the reverse as one pole and one zero, 1 at low frequencies
    const bool l525 = video.status().lines == 525;
    const double fp = 1e6 / std::sqrt(l525 ? 28.58 : 10.21), fz = 1e6 / std::sqrt(l525 ? 1.81 : 0.4083);
    const double kp = std::tan(M_PI * fp / fs_), kz = std::tan(M_PI * fz / fs_);
    const double g = kp / kz;   // (1 + s/wz) / (1 + s/wp)
    const float b0 = (float)(g * (1 + kz) / (1 + kp)), b1 = (float)(g * (kz - 1) / (1 + kp)), a1 = (float)((kp - 1) / (1 + kp));
    float x1 = deX_, y1 = deY_;
    for (size_t i = 0; i < n; i++) {
        const float x = o[i], y = b0 * x + b1 * x1 - a1 * y1;
        x1 = x;
        v_[i] = y1 = y;
    }
    deX_ = x1;
    deY_ = y1;
}

void AtvRx::coherent(const cf* z, size_t n) {
    v_.clear();
    seek_.insert(seek_.end(), z, z + n);
    // Before the carrier is known: the strongest line within 100 kHz of its place, from 8 ms.
    // (A picture in negative modulation always leaves some carrier, most of the power is in it.)
    if (!found_) {
        const size_t blk = (size_t)fs_ / 250000, want = blk * 2000;
        if (seek_.size() < want) return;
        std::vector<cf> d(2000);
        const cf turn = std::polar(1.f, (float)(-2 * M_PI * -amBelow(fs_) / fs_));
        cf r(1, 0);
        for (size_t k = 0; k < d.size(); k++) {
            cf s{};
            for (size_t i = 0; i < blk; i++) { s += seek_[k * blk + i] * r; r *= turn; }
            r /= std::abs(r);
            d[k] = s;
        }
        double best = 0, at = 0, total = 0;
        for (auto& x : d) total += std::norm(x);
        const double res = 60;
        const auto power = [&](double f) {
            const cf t = std::polar(1.f, (float)(-2 * M_PI * f / 250000));
            cf rr(1, 0), s{};
            for (auto& x : d) { s += x * rr; rr *= t; }
            return (double)std::norm(s);
        };
        for (double f = -100000; f <= 100000; f += res) { const double p = power(f); if (p > best) { best = p; at = f; } }
        if (best < 0.25 * total * (double)d.size()) { seek_.erase(seek_.begin(), seek_.begin() + (long)want / 2); return; }
        const double l = power(at - res / 2), h = power(at + res / 2);
        at += res * 0.5 * (h - l) / (h + l + 1e-30);
        hz_ = -amBelow(fs_) + at;
        pf_ = (float)(2 * M_PI * hz_ / fs_);
        phase_ = 0;
        car_ = cf{};
        found_ = true;
        lostN_ = 0;
    }
    const size_t blocks = seek_.size() / kBlock, m = blocks * kBlock;
    if (!m) return;
    const size_t nt = hr_.size(), h0 = nt - 1;
    xr_.resize(h0 + m);
    xi_.resize(h0 + m);
    float acc = 0;
    for (size_t b = 0; b < blocks; b++) {
        const float* q = reinterpret_cast<const float*>(seek_.data() + b * kBlock);
        float cr[kBlock], ci[kBlock];
        // e^-j(phase + k pf) by doubling
        cr[0] = std::cos(phase_);
        ci[0] = -std::sin(phase_);
        for (int len = 1; len < kBlock; len *= 2) {
            const float a = std::cos(pf_ * len), c = -std::sin(pf_ * len);
            for (int i = 0; i < len; i++) { cr[len + i] = cr[i] * a - ci[i] * c; ci[len + i] = cr[i] * c + ci[i] * a; }
        }
        float *yr = xr_.data() + h0 + b * kBlock, *yi = xi_.data() + h0 + b * kBlock;
        float sr = 0, si = 0;
        for (int i = 0; i < kBlock; i++) {
            const float x = q[2 * i], y = q[2 * i + 1];
            yr[i] = x * cr[i] - y * ci[i];
            yi[i] = x * ci[i] + y * cr[i];
            sr += yr[i];
            si += yi[i];
        }
        phase_ += pf_ * kBlock;
        // the phase loop: the carrier's mean over about a line
        const float al = std::min(1.f, 64.f * kBlock / 16 / (64e-6f * (float)fs_) / 4);
        car_ += al * (cf(sr, si) / (float)kBlock - car_);
        const float e = std::abs(car_) > 0 ? std::arg(car_) : 0.f;
        const float dt = (float)kBlock / (float)fs_;
        const float wn = 2 * (float)M_PI * 120.f;  // 120 Hz: below the lines, above the hum
        phase_ += 1.4f * wn * dt * e;
        pf_ += wn * wn * dt * e / (float)fs_;
        if (phase_ > (float)M_PI) phase_ -= 2 * (float)M_PI;
        if (phase_ < -(float)M_PI) phase_ += 2 * (float)M_PI;
        while (phase_ > (float)M_PI || phase_ < -(float)M_PI) phase_ -= 2 * (float)M_PI * std::round(phase_ / (2 * (float)M_PI));
        acc += std::fabs(e);
    }
    seek_.erase(seek_.begin(), seek_.begin() + (long)m);
    // no steady phase for half a second: look for the carrier again
    if (acc / (float)blocks > 0.8f) lostN_ += (int)m; else lostN_ = 0;
    if (lostN_ > fs_ / 2) { found_ = false; seek_.clear(); }
    offHz_.store((float)(pf_ * fs_ / (2 * M_PI)) + (float)amBelow(fs_));
    v_.assign(m, 0.f);
    for (size_t k = 0; k < nt; k++) {
        const float a = hr_[nt - 1 - k], c = hi_[nt - 1 - k];
        const float *x = xr_.data() + k, *y = xi_.data() + k;
        float* o = v_.data();
        // negative modulation: more carrier is darker
        for (size_t i = 0; i < m; i++) o[i] -= a * x[i] - c * y[i];
    }
    xr_.erase(xr_.begin(), xr_.end() - (long)h0);
    xi_.erase(xi_.begin(), xi_.end() - (long)h0);
}

void AtvRx::sound() {
    sx_.insert(sx_.end(), v_.begin(), v_.end());
    const Sub& S = subs_[(size_t)sub_];
    const size_t n0 = nb_.size();
    size_t at = 0;
    // whole periods of the carrier in 32 samples: the same table for every window
    for (; at + 64 <= sx_.size(); at += 32) {
        const float* x = sx_.data() + at;
        const float *c = S.c.data(), *s = S.s.data();
        float a = 0, b = 0;
        for (int i = 0; i < 64; i++) { a += x[i] * c[i]; b += x[i] * s[i]; }
        nb_.push_back(cf(a, b));
    }
    sx_.erase(sx_.begin(), sx_.begin() + (long)at);
    (void)n0;
    const size_t nt = nt_.size();
    pcm_.clear();
    size_t i = 0;
    for (; i + nt <= nb_.size(); i++) {
        cf y{};
        for (size_t k = 0; k < nt; k++) y += nt_[k] * nb_[i + k];
        const float p = std::abs(y);
        m1_ += p;
        m2_ += (double)p * p;
        mN_++;
        const cf d = y * std::conj(sLast_);
        sLast_ = y;
        ah_.push_back(angle(d.imag(), d.real()) * (kSoundRate / (2 * (float)M_PI * 50000.f)));  // +-50 kHz: full scale
    }
    nb_.erase(nb_.begin(), nb_.begin() + (long)i);
    if (mN_ >= kSoundRate / 8) {
        // constant level: a frequency modulated carrier; noise gives 0.785
        const double r = m2_ > 0 ? (m1_ / mN_) * (m1_ / mN_) / (m2_ / mN_) : 0;
        if (r > 0.93) { soundHz_.store(S.hz); tries_ = 0; }
        else if (soundHz_.load() == 0 || r < 0.86) {
            if (soundHz_.load() == 0 || ++tries_ > 4) {
                soundHz_.store(0);
                sub_ = (sub_ + 1) % (int)subs_.size();
                tries_ = 0;
            }
        }
        m1_ = m2_ = 0;
        mN_ = 0;
    }
    const size_t na = at_.size();
    const double step = (double)kSoundRate / kAudioRate;
    const float de = 1.f - std::exp(-1.f / (kAudioRate * (S.hz == 4500000 ? 75e-6f : 50e-6f)));
    const float want = soundHz_.load() ? 1.f : 0.f;
    while (aPos_ + (double)na < (double)ah_.size()) {
        const size_t k = (size_t)aPos_;
        float y = 0;
        for (size_t j = 0; j < na; j++) y += at_[j] * ah_[k + j];
        aPos_ += step;
        sDe_ += de * (y - sDe_);
        dcA_ += 0.0005f * (sDe_ - dcA_);
        level_ += 0.002f * (want - level_);
        const float o = std::max(-1.f, std::min(1.f, 0.8f * level_ * (sDe_ - dcA_)));
        pcm_.push_back(o);
        pcm_.push_back(o);
    }
    const size_t used = std::min((size_t)aPos_, ah_.size());
    ah_.erase(ah_.begin(), ah_.begin() + (long)used);
    aPos_ -= (double)used;
    if (onAudio && !pcm_.empty()) onAudio(pcm_.data(), pcm_.size() / 2);
}
