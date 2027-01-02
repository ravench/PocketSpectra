// SPDX-License-Identifier: GPL-2.0-or-later
#include "dvbt_rx.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include "kiss_fft.h"

namespace dvb {
namespace {
constexpr double kTwoPi = 6.283185307179586;

// EN 300 744, continual pilots and TPS carriers of the 2K mode; 8K repeats them every 1704 carriers
const int kCont[] = {0, 48, 54, 87, 141, 156, 192, 201, 255, 279, 282, 333, 432, 450, 483, 525, 531, 618, 636, 714, 759, 765, 780, 804,
                     873, 888, 918, 939, 942, 969, 984, 1050, 1101, 1107, 1110, 1137, 1140, 1146, 1206, 1269, 1323, 1377, 1491, 1683, 1704};
const int kTpsC[] = {34, 50, 209, 346, 413, 569, 595, 688, 790, 901, 1073, 1219, 1262, 1286, 1469, 1594, 1687};
// bit j of the register goes to this bit of the address
const int kPerm2k[] = {4, 3, 9, 6, 2, 8, 1, 5, 7, 0};
const int kPerm8k[] = {7, 1, 4, 2, 9, 6, 8, 10, 0, 3, 11, 5};
const int kBitShift[] = {0, 63, 105, 42, 21, 84};
constexpr int kGuard[] = {32, 16, 8, 4};

std::vector<int> permutation(bool k8, int nmax) {
    const int nr = k8 ? 13 : 11, bits = nr - 1;
    const int* pm = k8 ? kPerm8k : kPerm2k;
    std::vector<int> h;
    unsigned r = 0;
    for (int i = 0; i < 1 << nr; i++) {
        if (i == 2) r = 1;
        else if (i > 2) {
            unsigned fb = k8 ? (r ^ r >> 1 ^ r >> 4 ^ r >> 6) & 1 : (r ^ r >> 3) & 1;
            r = r >> 1 | fb << (bits - 1);
        }
        int a = (i & 1) << bits;
        for (int j = 0; j < bits; j++) if (r >> j & 1) a |= 1 << pm[j];
        if (a < nmax) h.push_back(a);
    }
    return h;
}

inline cf expj(double ph) { return cf((float)std::cos(ph), (float)std::sin(ph)); }
}  // namespace

DvbtRx::DvbtRx() {
    for (int m = 0; m < 2; m++) {
        const int N = m ? 8192 : 2048, K = m ? 6817 : 1705, nd = m ? 6048 : 1512;
        fftCfg_[(size_t)m] = kiss_fft_alloc(N, 0, nullptr, nullptr);
        delayCfg_[(size_t)m] = kiss_fft_alloc(N / 2, 1, nullptr, nullptr);
        std::vector<uint8_t> used((size_t)K, 0);
        for (int r = 0; r < (m ? 4 : 1); r++) {
            for (int k : kCont) if (!used[(size_t)(k + 1704 * r)]) { used[(size_t)(k + 1704 * r)] = 1; cont_[m].push_back(k + 1704 * r); }
            for (int k : kTpsC) { used[(size_t)(k + 1704 * r)] = 1; tps_[m].push_back(k + 1704 * r); }
        }
        for (int s = 0; s < 4; s++)
            for (int k = 0; k < K; k++) if (!used[(size_t)k] && k % 12 != 3 * s) data_[m][s].push_back(k);
        perm_[m] = permutation(m == 1, nd);
        inv_[m].resize((size_t)nd);
        for (int q = 0; q < nd; q++) inv_[m][(size_t)perm_[m][(size_t)q]] = q;
    }
    sign_.resize(6817);
    unsigned r = 0x7ff;
    for (auto& s : sign_) {  // X^11 + X^2 + 1, all ones at the first carrier; the oldest bit is the output
        s = r >> 10 & 1 ? -1 : 1;
        r = (r << 1 | (r >> 10 ^ r >> 8) % 2) & 0x7ff;
    }
    outer_.onPacket = [this](const uint8_t* p, bool bad) {
        if (!bad) lastGood_.store(1);
        if (onPacket) onPacket(p, bad);
    };
}

DvbtRx::~DvbtRx() {
    stopThread();
    for (auto* c : fftCfg_) kiss_fft_free(c);
    for (auto* c : delayCfg_) kiss_fft_free(c);
}

void DvbtRx::fft(kiss_fft_state* cfg, const cf* in, cf* out) {
    kiss_fft(cfg, reinterpret_cast<const kiss_fft_cpx*>(in), reinterpret_cast<kiss_fft_cpx*>(out));
}

void DvbtRx::setup(double fs, double bw, double offsetHz) {
    fs_ = fs; bw_ = bw; base_ = offsetHz / elementary(bw);
    ratio0_ = fs / elementary(bw);
    // the signal reaches 0.416 of the elementary rate, its images begin at 0.584
    const double wide = std::max(1.0, ratio0_);
    taps_ = ((int)std::ceil(24 * wide) + 7) & ~7;
    bank_.assign((size_t)(kPhases * taps_), 0.f);
    const double fc = 0.5 / ratio0_ * (ratio0_ > 1 ? 1 : ratio0_);
    for (int p = 0; p < kPhases; p++) {
        double sum = 0;
        for (int t = 0; t < taps_; t++) {
            const double x = t - (taps_ / 2 - 1) - (double)p / kPhases;
            const double u = x / (taps_ / 2.0);
            const double win = std::fabs(u) >= 1 ? 0 : 0.42 + 0.5 * std::cos(kTwoPi / 2 * u) + 0.08 * std::cos(kTwoPi * u);
            const double v = (std::fabs(x) < 1e-9 ? 2 * fc : std::sin(kTwoPi * fc * x) / (kTwoPi / 2 * x)) * win;
            bank_[(size_t)(p * taps_ + t)] = (float)v;
            sum += v;
        }
        for (int t = 0; t < taps_; t++) bank_[(size_t)(p * taps_ + t)] /= (float)sum;
    }
    xi_.assign((size_t)taps_, 0.f); xq_.assign((size_t)taps_, 0.f); xn_ = (size_t)taps_;
    inc_ = 0; ncoPh_ = 0; clock_ = 0; rpos_ = 0;
    b_.clear();
    outer_.reset(); vit_.reset(); vitRate_ = -1;
    { std::lock_guard<std::mutex> l(stM_); st_ = Status(); }
    reset();
}

void DvbtRx::reset() {
    state_ = Search;
    pos_ = 0; l_ = 0; phase_ = 0; scat_ = -1; scatMiss_ = 0; bad_ = 0; noise_ = 0; sig_ = 0; sinceMove_ = 0;
    tb_.clear(); tpsOk_ = false; tpsMiss_ = 0; tpsAge_ = 0; cellHalf_[0] = cellHalf_[1] = -1;
    fecReset_.store(true);
    std::lock_guard<std::mutex> l(stM_);
    st_.stage = 0;
}

void DvbtRx::onSamples(const uint8_t* cu8, size_t nBytes) {
    in_.resize(nBytes / 2);
    cu8ToComplex(cu8, in_.data(), in_.size());
    feed(in_.data(), in_.size());
}

void DvbtRx::resample(const cf* x, size_t n) {
    const size_t o = xn_;
    if (xi_.size() < o + n) { xi_.resize(o + n); xq_.resize(o + n); }
    {   // carrier shift, the oscillator started anew every 32 samples
        const double inc = (inc_ + base_) / ratio0_;
        const cf st = expj(-kTwoPi * inc);
        cf step[8];
        step[0] = cf(1, 0);
        for (int i = 1; i < 8; i++) step[i] = step[i - 1] * st;
        size_t i = 0;
        while (i < n) {
            const size_t m = std::min<size_t>(8, n - i);
            const cf w = expj(-kTwoPi * ncoPh_);
            const float wr = w.real(), wi = w.imag();
            for (size_t j = 0; j < m; j++) {
                const float cr = wr * step[j].real() - wi * step[j].imag(), ci = wr * step[j].imag() + wi * step[j].real();
                const float a = x[i + j].real(), b = x[i + j].imag();
                xi_[o + i + j] = a * cr - b * ci;
                xq_[o + i + j] = a * ci + b * cr;
            }
            ncoPh_ += inc * (double)m;
            ncoPh_ -= std::floor(ncoPh_);
            i += m;
        }
    }
    xn_ = o + n;
    const double step = ratio0_ * (1 + clock_);
    const size_t T = (size_t)taps_;
    double p = rpos_;
    while (true) {
        size_t i = (size_t)p;
        int ph = (int)((p - (double)i) * kPhases + 0.5);
        if (ph == kPhases) { ph = 0; i++; }
        if (i + T > xn_) break;
        const float* c = &bank_[(size_t)ph * T];
        const float *a = &xi_[i], *b = &xq_[i];
        float r = 0, q = 0;
        for (size_t t = 0; t < T; t++) { r += c[t] * a[t]; q += c[t] * b[t]; }
        b_.push_back(cf(r, q));
        p += step;
    }
    const size_t drop = std::min((size_t)p, xn_);
    std::memmove(xi_.data(), &xi_[drop], (xn_ - drop) * sizeof(float));
    std::memmove(xq_.data(), &xq_[drop], (xn_ - drop) * sizeof(float));
    xn_ -= drop;
    rpos_ = p - (double)drop;
}

void DvbtRx::feed(const cf* x, size_t n) {
    while (n) {
        const size_t m = std::min<size_t>(n, 4096);
        resample(x, m);
        x += m; n -= m;
        for (bool more = true; more;) {
            more = false;
            if (state_ == Search) {
                if (b_.size() >= 90000) {
                    if (search() && wholeCarriers()) { enterTracking(); more = true; }
                    else b_.erase(b_.begin(), b_.begin() + 60000);
                }
            } else {
                while (state_ == Track && b_.size() >= pos_ + (size_t)(N_ + G_)) symbol();
                if (state_ == Track && pos_ > 20000) {
                    const size_t d = pos_ - 1000;
                    b_.erase(b_.begin(), b_.begin() + (long)d);
                    pos_ -= d;
                }
            }
        }
    }
}

// The guard interval repeats the end of its symbol: folded over the symbol length of every mode and
// guard, the right one stands out. Sets N_, G_, pos_ and takes the fine frequency off.
bool DvbtRx::search() {
    double best = 0, bestPh = 0;
    size_t bestAt = 0;
    int bn = 0, bg = 0;
    std::vector<cf> c, f;
    std::vector<float> e;
    for (int N : {2048, 8192}) {
        const size_t len = 80000;
        c.resize(len);
        double en = 0;
        for (size_t i = 0; i < len; i++) {
            const cf a = b_[i], b = b_[i + (size_t)N];
            c[i] = cf(a.real() * b.real() + a.imag() * b.imag(), a.imag() * b.real() - a.real() * b.imag());
            en += std::norm(a);
        }
        en /= (double)len;
        if (en <= 0) return false;
        for (int gd : kGuard) {
            const int G = N / gd;
            const size_t P = (size_t)(N + G), S = len / P;
            f.assign(P, cf(0, 0));
            for (size_t s = 0; s < S; s++) for (size_t i = 0; i < P; i++) f[i] += c[s * P + i];
            std::complex<double> sum(0, 0);
            for (int i = 0; i < G; i++) sum += std::complex<double>(f[(size_t)i]);
            for (size_t i = 0; i < P; i++) {
                const double v = std::abs(sum) / (en * (double)S * G);
                if (v > best && v * std::sqrt((double)S * G) > 7) { best = v; bestAt = i; bestPh = std::arg(sum); bn = N; bg = G; }
                sum += std::complex<double>(f[(i + (size_t)G) % P]) - std::complex<double>(f[i]);
            }
        }
    }
    if (!bn || best < 0.08) return false;
    N_ = bn; G_ = bg;
    const double df = -bestPh / (kTwoPi * N_);
    for (size_t i = 0; i < b_.size(); i++) b_[i] *= expj(-kTwoPi * df * (double)i);
    inc_ += df;
    pos_ = bestAt + (size_t)(G_ / 2);
    return true;
}

// Continual pilots keep their phase from symbol to symbol: their places tell the whole carriers of the offset.
bool DvbtRx::wholeCarriers() {
    const int m = N_ == 8192, S = N_ / 16;
    K_ = m ? 6817 : 1705;
    const int P = N_ + G_, sym = std::min(8, (int)(b_.size() - pos_ - (size_t)N_) / P);
    std::vector<cf> a((size_t)N_), b((size_t)N_);
    std::vector<cf> d((size_t)N_, cf(0, 0));
    std::vector<double> metric((size_t)(2 * S + 1), 0.0);
    fft(fftCfg_[(size_t)m], &b_[pos_], a.data());
    for (int s = 1; s < sym; s++) {
        fft(fftCfg_[(size_t)m], &b_[pos_ + (size_t)(s * P)], b.data());
        for (int i = 0; i < N_; i++) d[(size_t)i] = b[(size_t)i] * std::conj(a[(size_t)i]);
        for (int o = -S; o <= S; o++) {
            cf z(0, 0);
            for (int k : cont_[m]) z += d[(size_t)((k - (K_ - 1) / 2 + o) & (N_ - 1))];
            metric[(size_t)(o + S)] += std::abs(z);
        }
        a.swap(b);
    }
    size_t at = 0;
    double mean = 0;
    for (size_t i = 0; i < metric.size(); i++) { mean += metric[i]; if (metric[i] > metric[at]) at = i; }
    mean /= (double)metric.size();
    if (metric[at] < 2 * mean) return false;
    const double df = (double)((int)at - S) / N_;
    for (size_t i = 0; i < b_.size(); i++) b_[i] *= expj(-kTwoPi * std::fmod(df * (double)i, 1.0));
    inc_ += df;
    return true;
}

// Interpolation in frequency: the least mean error for echoes spread evenly over the guard interval
void DvbtRx::designInterpolator() {
    const int np = (K_ - 1) / 3 + 1;
    const double w = 1.05 * G_ / N_;
    auto rr = [&](double d) { const double x = kTwoPi / 2 * w * d; return std::fabs(x) < 1e-9 ? 1.0 : std::sin(x) / x; };
    wien_.resize((size_t)K_);
    std::array<std::array<float, kTap>, 3 * (kTap + 1)> have{};
    std::array<bool, 3 * (kTap + 1)> done{};
    for (int k = 0; k < K_; k++) {
        const int first = std::clamp(k / 3 - (kTap / 2 - 1), 0, np - kTap);
        const int off = k - 3 * first;  // 0 .. 3 kTap - 1
        auto& W = wien_[(size_t)k];
        W.first = first;
        if (!done[(size_t)off]) {
            double A[kTap][kTap + 1];
            for (int i = 0; i < kTap; i++) {
                for (int j = 0; j < kTap; j++) A[i][j] = rr(3.0 * (i - j)) + (i == j ? 0.005 : 0);
                A[i][kTap] = rr(off - 3.0 * i);
            }
            for (int i = 0; i < kTap; i++) {
                int pv = i;
                for (int r = i + 1; r < kTap; r++) if (std::fabs(A[r][i]) > std::fabs(A[pv][i])) pv = r;
                std::swap(A[i], A[pv]);
                for (int r = 0; r < kTap; r++) if (r != i) {
                    const double q = A[r][i] / A[i][i];
                    for (int c = i; c <= kTap; c++) A[r][c] -= q * A[i][c];
                }
            }
            for (int i = 0; i < kTap; i++) have[(size_t)off][(size_t)i] = (float)(A[i][kTap] / A[i][i]);
            done[(size_t)off] = true;
        }
        W.w = have[(size_t)off];
    }
}

void DvbtRx::enterTracking() {
    state_ = Track;
    l_ = 0; phase_ = 0; scat_ = -1; bad_ = 0; noise_ = 0;
    nd_ = N_ == 8192 ? 6048 : 1512;
    ramp_.resize((size_t)K_);
    // the window begins in the middle of the guard interval: echoes from -G/2 to G/2 around it
    for (int k = 0; k < K_; k++) ramp_[(size_t)k] = expj(kTwoPi * std::fmod((k - (K_ - 1) / 2) * (G_ / 2.0) / N_, 1.0));
    for (auto& r : ring_) r.assign((size_t)K_, cf(0, 0));
    spec_.resize((size_t)N_);
    h3_.resize((size_t)((K_ - 1) / 3 + 1));
    h_.resize((size_t)K_);
    designInterpolator();
    std::lock_guard<std::mutex> l(stM_);
    st_.stage = 1; st_.fft = N_; st_.guard = N_ / G_;
}

// The window begins d samples later: what is stored is turned as if it always had
void DvbtRx::moveWindow(int d) {
    if ((int64_t)pos_ + d < 0) return;
    pos_ = (size_t)((int64_t)pos_ + d);
    const cf st = expj(kTwoPi * d / N_);
    cf w = expj(-kTwoPi * std::fmod((K_ - 1) / 2 * (double)d / N_, 1.0));
    for (int k = 0; k < K_; k++) {
        if (k % 64 == 0) w = expj(kTwoPi * std::fmod((k - (K_ - 1) / 2) * (double)d / N_, 1.0));
        for (auto& r : ring_) r[(size_t)k] *= w;
        w *= st;
    }
}

// The echoes from the channel (h3_, every third carrier): the window so that they lie around its middle
void DvbtRx::placeWindow(const std::vector<cf>& y) {
    const int M = N_ / 2;
    tmp_.assign((size_t)M, cf(0, 0));
    std::vector<cf> t((size_t)M);
    const int np = (int)h3_.size();
    for (int i = 0; i < np; i++) tmp_[(size_t)i] = h3_[(size_t)i] * (0.5f - 0.5f * (float)std::cos(kTwoPi * (i + 0.5) / np));
    fft(delayCfg_[N_ == 8192], tmp_.data(), t.data());
    float mx = 0;
    std::vector<float> p((size_t)M);
    for (int i = 0; i < M; i++) { p[(size_t)i] = std::norm(t[(size_t)i]); mx = std::max(mx, p[(size_t)i]); }
    // The echoes lie on a circle of N/3 samples. They fit into a guard interval when the circle has
    // a gap of at least N/3 - G; two gaps like that (guard 1/4) leave two ways to lay them out, and
    // the TPS carriers, between the pilots, tell when the wrong one was taken.
    const double per = N_ / 3.0 / M;  // samples per bin
    struct Gap { int from, len; };    // first bin after it, bins
    std::vector<Gap> gaps;
    const double least = std::max(0.0, N_ / 3.0 - 1.05 * G_) / per;
    int run = 0, widest = 0;
    size_t big = 0;
    for (int i = 0; i < 2 * M; i++) {
        if (p[(size_t)(i % M)] <= 0.03f * mx) { run++; continue; }
        if (i >= M && run > 0 && (run >= least || run > widest)) {
            gaps.push_back({i % M, std::min(run, M - 1)});
            if (run > widest) { widest = run; big = gaps.size() - 1; }
        }
        run = 0;
    }
    if (gaps.empty()) return;
    auto middle = [&](const Gap& g) {
        double mid = g.from + (M - 1 - g.len) / 2.0;
        while (mid > M / 2.0) mid -= M;
        return mid;
    };
    if (gaps.size() > 1) {
        const auto& tc = tps_[N_ == 8192];
        double least2 = 1e30;
        for (size_t i = 0; i < gaps.size(); i++) {
            // the interpolation as it would be with the window there, at the TPS carriers
            const double turn = middle(gaps[i]) * per / N_;
            std::complex<double> c(0, 0);
            double a = 0, b = 0;
            for (int k : tc) {
                const auto& W = wien_[(size_t)k];
                cf h(0, 0);
                for (int t2 = 0; t2 < kTap; t2++) h += h3_[(size_t)(W.first + t2)] * expj(kTwoPi * std::fmod((3 * (W.first + t2) - k) * turn, 1.0)) * W.w[(size_t)t2];
                c += std::complex<double>(y[(size_t)k] * std::conj(h)) * (double)sign_[(size_t)k];
                a += std::norm(y[(size_t)k]); b += std::norm(h);
            }
            const double e = a + b - 2 * std::fabs(c.real());  // all TPS carriers have the same sign
            if (e < least2) { least2 = e; big = i; }
        }
    }
    const int span = M - 1 - gaps[big].len;
    const double mid = middle(gaps[big]);
    const int d = (int)std::lround(mid * per);
    if (std::abs(d) > std::max(1, G_ / 32)) moveWindow(d);
    std::lock_guard<std::mutex> l(stM_);
    st_.delayUs = (float)(std::max(0.0, span * per - 3) / elementary(bw_) * 1e6);
}

void DvbtRx::symbol() {
    const int m = N_ == 8192;
    auto& y = ring_[l_ % kRing];
    fft(fftCfg_[(size_t)m], &b_[pos_], spec_.data());
    pos_ += (size_t)(N_ + G_);
    for (int k = 0; k < K_; k++) y[(size_t)k] = spec_[(size_t)((k - (K_ - 1) / 2) & (N_ - 1))] * ramp_[(size_t)k];
    if (l_ == 0) { l_++; return; }
    const auto& prev = ring_[(l_ - 1) % kRing];
    // common phase, frequency and clock from the continual pilots
    cf lo(0, 0), hi(0, 0);
    float pw = 0;
    const cf back = expj(-phase_);
    for (int k : cont_[m]) {
        const cf z = y[(size_t)k] * back * std::conj(prev[(size_t)k]);
        pw += std::abs(z);
        if (k < K_ / 2) lo += z; else hi += z;
    }
    const cf both = lo + hi;
    const double ph = std::arg(both);
    const float coh = pw > 0 ? std::abs(both) / pw : 0;
    phase_ = std::fmod(phase_ + ph, kTwoPi);
    const cf rot = expj(-phase_);
    for (auto& v : y) v *= rot;
    const double quick = l_ < 60 ? 0.3 : 0.05;
    inc_ += 0.5 * quick * ph / (kTwoPi * (N_ + G_));
    // a clock running off turns the outer carriers against each other
    const double sl = std::arg(hi * std::conj(lo)) / (K_ / 2.0);  // per carrier and symbol
    const double tau = sl * N_ / kTwoPi;                          // samples per symbol the signal comes early
    clock_ = std::clamp(clock_ - 0.5 * quick * tau / (N_ + G_), -400e-6, 400e-6);
    bad_ = coh < 0.35f ? bad_ + 1 : 0;
    if (bad_ > 25) { reset(); return; }

    // position of the scattered pilots
    {
        float best = 0, sum = 0;
        int at = 0;
        for (int s = 0; s < 4; s++) {
            cf z(0, 0);
            cf last(0, 0);
            for (int k = 3 * s; k < K_; k += 12) {
                const cf v = y[(size_t)k] * (float)sign_[(size_t)k];
                z += v * std::conj(last);
                last = v;
            }
            const float a = std::abs(z);
            sum += a;
            if (a > best) { best = a; at = s; }
        }
        const int is = (int)((at - l_ % 4 + 4) % 4);
        if (is == scat_) scatMiss_ = 0;
        else if (best > 0.45f * sum && (scat_ < 0 || ++scatMiss_ > 6)) { scat_ = is; scatMiss_ = 0; }
    }
    // TPS: the same bit on all its carriers, as a change of sign
    {
        cf z(0, 0);
        for (int k : tps_[m]) z += y[(size_t)k] * std::conj(prev[(size_t)k]);
        readTps(z.real() < 0);
    }
    if (l_ >= 8 && scat_ >= 0) data(l_ - 3);
    l_++;
}

// 68 symbols: s0 (reference), 16 bits of sync word (inverted every other frame), 37 of data, 14 of BCH
void DvbtRx::readTps(int bit) {
    tb_.push_back((uint8_t)bit);
    if (tb_.size() > 68) tb_.erase(tb_.begin());
    if (tb_.size() < 68) return;
    static const uint8_t sync[16] = {0, 0, 1, 1, 0, 1, 0, 1, 1, 1, 1, 0, 1, 1, 1, 0};
    int d = 0;
    for (int i = 0; i < 16; i++) d += tb_[(size_t)(1 + i)] ^ sync[i];
    if (++tpsAge_ > 68 * 12) { tpsAge_ = 0; tpsOk_ = false; std::lock_guard<std::mutex> l(stM_); st_.stage = std::min(st_.stage, 1); }
    if (d != 0 && d != 16) return;
    // BCH(67,53): x^14 + x^9 + x^8 + x^6 + x^5 + x^4 + x^2 + x + 1
    unsigned r = 0;
    for (int i = 1; i < 68; i++) {
        r = r << 1 | tb_[(size_t)i];
        if (r & 0x4000) r ^= 0x4377;
    }
    if (r) return;
    tpsAge_ = 0;
    applyTps(tb_.data());
}

void DvbtRx::applyTps(const uint8_t* s) {
    auto v = [&](int from, int n) { int x = 0; for (int i = 0; i < n; i++) x = x << 1 | s[from + i]; return x; };
    static const int rates[8] = {R1_2, R2_3, R3_4, R5_6, R7_8, -1, -1, -1};
    Params p;
    const int c = v(25, 2), h = v(27, 3) & 3, rh = rates[v(30, 3)], rl = rates[v(33, 3)];
    if (c == 3 || rh < 0) return;
    p.bits = 2 + 2 * c;
    p.hierarchy = h == 0 ? 0 : 1 << (h - 1);
    p.rateHp = rh;
    p.rateLp = rl < 0 ? R1_2 : rl;
    p.guard = v(36, 2);
    p.mode = v(38, 2);
    if (p.bits == 2) p.hierarchy = 0;
    if (!(p == p_) || !tpsOk_) fecReset_.store(true);
    p_ = p;
    tpsOk_ = true;
    if (v(17, 6) >= 31) cellHalf_[v(23, 2) & 1] = v(40, 8);  // frames 1 and 3: the high byte
    std::lock_guard<std::mutex> l(stM_);
    st_.p = p;
    if (cellHalf_[0] >= 0 && cellHalf_[1] >= 0) st_.cellId = cellHalf_[0] << 8 | cellHalf_[1];
    st_.stage = std::max(st_.stage, 2);
}

// Symbol l, with the pilots of the symbols around it at hand (the newest is l + 3)
void DvbtRx::data(int64_t l) {
    const int m = N_ == 8192, np = (int)h3_.size();
    const int s = (int)((l + scat_) % 4);
    const auto& y = ring_[l % kRing];
    for (int g = 0; g < 4; g++) {  // pilots at 3 g + 12 p were sent in the symbols with l + scat = g mod 4
        const int ago = (s - g + 4) % 4;
        const auto &a = ring_[(l - ago) % kRing], &b = ring_[(l - ago + 4) % kRing];
        const float wb = 0.25f * (float)ago, wa = 1 - wb;
        for (int i = g; i < np; i += 4) {
            const size_t k = (size_t)(3 * i);
            const float sg = 0.75f * (float)sign_[k];
            h3_[(size_t)i] = ago ? (a[k] * wa + b[k] * wb) * sg : a[k] * sg;
        }
    }
    for (int k = 0; k < K_; k++) {
        const auto& W = wien_[(size_t)k];
        const float* p = reinterpret_cast<const float*>(&h3_[(size_t)W.first]);
        float r = 0, q = 0;
        for (int i = 0; i < kTap; i++) { r += W.w[(size_t)i] * p[2 * i]; q += W.w[(size_t)i] * p[2 * i + 1]; }
        h_[(size_t)k] = cf(r, q);
    }
    float e = 0, sg = 0;
    int n = 0;
    for (int k : cont_[m]) {
        if (k % 12 == 3 * s) continue;
        const cf d = y[(size_t)k] - h_[(size_t)k] * (4.f / 3.f * (float)sign_[(size_t)k]);
        e += std::norm(d); n++;
    }
    for (const auto& v : h3_) sg += std::norm(v);
    e /= (float)n; sg /= (float)np;
    if (noise_ <= 0) { noise_ = e; sig_ = sg; }
    noise_ += 0.05f * (e - noise_);
    sig_ += 0.05f * (sg - sig_);
    if (++sinceMove_ >= 24) {
 sinceMove_ = 0; placeWindow(y); }
    if (l % 16 == 0) {
        std::lock_guard<std::mutex> lk(stM_);
        st_.snrDb = 10 * std::log10(std::max(1e-3f, sig_ / std::max(noise_, 1e-12f)));
        st_.offsetHz = inc_ * elementary(bw_);
        st_.clockPpm = -clock_ * 1e6;
    }
    if (!tpsOk_ || p_.mode != m) return;

    // soft bits: a bit's value times the quality of its carrier, 128 = unknown, 255 = sure 1
    const int v = p_.bits;
    const auto& car = data_[m][s];
    const auto& ord = s % 2 == 0 ? perm_[m] : inv_[m];
    llr_.resize((size_t)(nd_ * v));
    const float al = p_.hierarchy ? (float)p_.hierarchy : 1.f;
    // distance unit: 16QAM +-al, +-(al + 2); 64QAM +-al ... al + 6
    const float ms = v == 2 ? 2.f : v == 4 ? al * al + (al + 2) * (al + 2) : (al * al + (al + 2) * (al + 2) + (al + 4) * (al + 4) + (al + 6) * (al + 6)) / 2;
    const float unit = std::sqrt(v == 2 ? 2.f : ms), g = 4.f * 16.f / (ms * std::max(noise_, 1e-12f));
    static thread_local std::vector<float> soft;
    soft.resize((size_t)(nd_ * v));
    const float mid16 = al + 1, mid64 = al + 3;
    for (int i = 0; i < nd_; i++) {
        const size_t k = (size_t)car[(size_t)i];
        const cf h = h_[k], z = y[k];
        // y conj(h) unit = |h|^2 u: the division by |h|^2 is spared
        const float q = std::norm(h);
        const float re = (z.real() * h.real() + z.imag() * h.imag()) * unit, im = (z.imag() * h.real() - z.real() * h.imag()) * unit;
        float* o = &soft[(size_t)(i * v)];
        o[0] = -re * g; o[1] = -im * g;
        if (v >= 4) {
            const float ar = std::fabs(re), ai = std::fabs(im), md = (v == 4 ? mid16 : mid64) * q;
            o[2] = (md - ar) * g; o[3] = (md - ai) * g;
            if (v == 6) { o[4] = (2 * q - std::fabs(ar - md)) * g; o[5] = (2 * q - std::fabs(ai - md)) * g; }
        }
    }
    // symbol deinterleaver, then blocks of 126 with each bit's own shift
    std::vector<uint8_t> out;
    {
        std::lock_guard<std::mutex> lk(qm_);
        if (!spare_.empty()) { out = std::move(spare_.back()); spare_.pop_back(); }
    }
    const bool hier = p_.hierarchy != 0, low = hier && lp_.load(std::memory_order_relaxed);
    // coded bit d of a carrier's group comes from bit number src[d] of the carrier
    static const int s2[] = {0, 1}, s4[] = {0, 2, 1, 3}, s6[] = {0, 2, 4, 1, 3, 5}, l4[] = {2, 3}, l6[] = {2, 4, 3, 5};
    const int* src = v == 2 ? s2 : !hier ? (v == 4 ? s4 : s6) : low ? (v == 4 ? l4 : l6) : s2;
    const int nb = !hier ? v : low ? v - 2 : 2;
    out.resize((size_t)(nd_ * nb));
    for (int bl = 0; bl < nd_; bl += 126)
        for (int d = 0; d < nb; d++) {
            const int e2 = src[d], sh = kBitShift[e2];
            // bit w of the block was number (w + shift) mod 126 before
            for (int w = 0; w < 126; w++) {
                int t = w + sh; if (t >= 126) t -= 126;
                const float x = soft[(size_t)(ord[(size_t)(bl + w)] * v + e2)];
                out[(size_t)((bl + t) * nb + d)] = (uint8_t)std::clamp(128.f + x, 0.f, 255.f);
            }
        }
    deliver(std::move(out), low ? p_.rateLp : p_.rateHp);
}

void DvbtRx::deliver(std::vector<uint8_t>&& soft, int rate) {
    if (!th_.joinable()) { decode(soft, rate); return; }
    {
        std::lock_guard<std::mutex> l(qm_);
        if (q_.size() > 400) {  // too slow: a hole in the stream
            std::lock_guard<std::mutex> s(stM_);
            st_.dropped++;
            return;
        }
        q_.emplace_back(std::move(soft), rate);
    }
    qc_.notify_one();
}

void DvbtRx::decode(const std::vector<uint8_t>& soft, int rate) {
    if (fecReset_.exchange(false) || rate != vitRate_) { vit_.reset(); outer_.reset(); vitRate_ = rate; lastGood_.store(0); }
    const Puncture& pu = puncture(rate);
    const size_t per = soft.size() / (size_t)pu.out;
    xy_.assign(per * (size_t)pu.n * 2, 128);
    for (size_t i = 0; i < per; i++)
        for (int j = 0; j < pu.out; j++) xy_[i * (size_t)pu.n * 2 + (size_t)pu.pos[j]] = soft[i * (size_t)pu.out + (size_t)j];
    hard_.clear();
    vit_.decode(xy_.data(), xy_.size() / 2, hard_);
    outer_.bits(hard_.data(), hard_.size());
    uint64_t c[3];
    outer_.counts(c);
    std::lock_guard<std::mutex> l(stM_);
    st_.corrected = c[0]; st_.packets = c[1]; st_.bad = c[2];
    if (st_.stage >= 2) st_.stage = lastGood_.load() && outer_.locked() ? 3 : 2;
}

std::string DvbtRx::state() const {
    const Status s = status();
    char b[300];
    snprintf(b, sizeof b, "%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%.1f\x1f%.0f\x1f%.1f\x1f%.1f\x1f%llu\x1f%llu\x1f%llu\x1f%llu",
             s.stage, s.fft, s.guard, s.p.bits, s.p.hierarchy, s.p.rateHp, s.p.rateLp, s.cellId, (double)s.snrDb, s.offsetHz, s.clockPpm, (double)s.delayUs,
             (unsigned long long)s.packets, (unsigned long long)s.bad, (unsigned long long)s.corrected, (unsigned long long)s.dropped);
    return b;
}

void DvbtRx::startThread() {
    stopThread();
    run_ = true;
    th_ = std::thread([this] {
        std::pair<std::vector<uint8_t>, int> v;
        for (;;) {
            {
                std::unique_lock<std::mutex> l(qm_);
                if (!v.first.empty()) spare_.push_back(std::move(v.first));
                qc_.wait(l, [this] { return !q_.empty() || !run_; });
                if (!run_) return;
                v = std::move(q_.front());
                q_.pop_front();
            }
            decode(v.first, v.second);
        }
    });
}

void DvbtRx::stopThread() {
    if (!th_.joinable()) return;
    { std::lock_guard<std::mutex> l(qm_); run_ = false; }
    qc_.notify_all();
    th_.join();
    q_.clear();
    spare_.clear();
}

}  // namespace dvb
