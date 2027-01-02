// SPDX-License-Identifier: GPL-2.0-or-later
#include "bpsk.h"
#include <algorithm>
#include <cmath>
#include <cstring>

static constexpr double kPi = 3.14159265358979323846;

// ------------------------------------------------------------------ AO-40 FEC

int Ao40Fec::syncBit(int i) {
    // the sync vector: a 7 bit shift register with the feedback x^7 + x^4 + 1 (taps 0x48), from all ones
    static const std::array<uint8_t, kSync> v = [] {
        std::array<uint8_t, kSync> r{};
        int sr = 0x7F;
        for (auto& b : r) {
            b = (uint8_t)(sr >> 6 & 1);
            sr = (sr << 1 | (__builtin_popcount((unsigned)(sr & 0x48)) & 1)) & 0x7F;
        }
        return r;
    }();
    return v[(size_t)i];
}

uint8_t Ao40Fec::scrambler(int i) {
    static const std::array<uint8_t, 255> v = [] {
        std::array<uint8_t, 255> r{};
        int sr = 0xFF;  // the next eight bits, the first one on top
        for (auto& b : r) {
            b = (uint8_t)sr;
            for (int k = 0; k < 8; k++) sr = (sr << 1 | (__builtin_popcount((unsigned)(sr & 0x95)) & 1)) & 0xFF;
        }
        return r;
    }();
    return v[(size_t)i % 255];
}

namespace {
// GF(256) over x^8 + x^7 + x^2 + x + 1; roots of the generator: a^(11 (112 + i)), i = 0..31
struct Gf {
    uint8_t exp[512];
    int log[256];
    Gf() {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            exp[i] = exp[i + 255] = (uint8_t)x;
            log[x] = i;
            x <<= 1;
            if (x & 0x100) x ^= 0x187;
        }
        exp[510] = exp[511] = 0;
        log[0] = -1;
    }
    uint8_t mul(uint8_t a, uint8_t b) const { return a && b ? exp[log[a] + log[b]] : 0; }
    uint8_t inv(uint8_t a) const { return exp[(255 - log[a]) % 255]; }
    uint8_t pow(int e) const { return exp[((e % 255) + 255) % 255]; }
};
const Gf& gf() { static const Gf g; return g; }
}  // namespace

int Ao40Fec::rsDecode(uint8_t* cw, int n) {
    const Gf& g = gf();
    constexpr int kFcr = 112, kPrim = 11, kRoots = 32;
    uint8_t syn[kRoots];
    bool clean = true;
    for (int i = 0; i < kRoots; i++) {
        const uint8_t r = g.pow(kPrim * (kFcr + i));
        uint8_t s = 0;
        for (int k = 0; k < n; k++) s = (uint8_t)(g.mul(s, r) ^ cw[k]);
        syn[i] = s;
        clean = clean && s == 0;
    }
    if (clean) return 0;
    // Berlekamp-Massey: error locator
    uint8_t loc[kRoots + 2] = {1}, old[kRoots + 2] = {1};
    int len = 0, shift = 1;
    uint8_t oldD = 1;
    for (int i = 0; i < kRoots; i++) {
        uint8_t d = syn[i];
        for (int k = 1; k <= len; k++) d ^= g.mul(loc[k], syn[i - k]);
        if (!d) { shift++; continue; }
        uint8_t t[kRoots + 2];
        memcpy(t, loc, sizeof t);
        const uint8_t c = g.mul(d, g.inv(oldD));
        for (int k = 0; k + shift < kRoots + 2; k++) loc[k + shift] ^= g.mul(c, old[k]);
        if (2 * len <= i) { len = i + 1 - len; memcpy(old, t, sizeof t); oldD = d; shift = 1; }
        else shift++;
    }
    if (len > kRoots / 2) return -1;
    // error evaluator
    uint8_t ev[kRoots] = {0};
    for (int i = 0; i < kRoots; i++) for (int k = 0; k <= std::min(i, len); k++) ev[i] ^= g.mul(loc[k], syn[i - k]);
    int found = 0;
    std::array<std::pair<int, uint8_t>, kRoots / 2> fix;
    for (int p = 0; p < n; p++) {               // power of the byte: n - 1 - index
        const uint8_t xi = g.pow(-kPrim * p);   // inverse of the locator number
        uint8_t v = 0, dv = 0, e = 0, x = 1;
        for (int k = 0; k <= len; k++) {
            v ^= g.mul(loc[k], x);
            if (k & 1) dv ^= g.mul(loc[k], x);  // x times the derivative
            x = g.mul(x, xi);
        }
        if (v) continue;
        if (!dv || found == len) return -1;
        x = 1;
        for (int k = 0; k < kRoots; k++) { e ^= g.mul(ev[k], x); x = g.mul(x, xi); }
        // Forney with the first root at fcr: X^(1 - fcr) ev(1/X) / loc'(1/X)
        fix[(size_t)found++] = {n - 1 - p, g.mul(g.mul(e, g.inv(dv)), g.pow(-kPrim * p * kFcr))};
    }
    if (found != len) return -1;                // an error outside the shortened code: not decodable
    for (int i = 0; i < found; i++) cw[fix[(size_t)i].first] ^= fix[(size_t)i].second;
    return found;
}

void Ao40Fec::reset() {
    buf_.fill(0);
    pos_ = have_ = errors_ = 0;
    syncs_ = 0;
}

bool Ao40Fec::symbol(float s) {
    buf_[(size_t)pos_] = s;
    if (++pos_ == kSymbols) pos_ = 0;           // pos_ is now the oldest symbol
    if (have_ < kSymbols) { if (++have_ < kSymbols) return false; }
    float sum = 0, abs = 0;
    for (int i = 0, p = pos_; i < kSync; i++) {
        const float v = buf_[(size_t)p];
        sum += syncBit(i) ? v : -v;
        abs += std::fabs(v);
        if ((p += kRows) >= kSymbols) p -= kSymbols;
    }
    // noise passes this about once a second; the Reed-Solomon codes then turn it down
    if (!(sum > 0.5f * abs)) return false;
    syncs_++;
    if (!decode()) return false;
    have_ = 0;                                  // the next frame has its own symbols
    return true;
}

bool Ao40Fec::decode() {
    constexpr int kSteps = 320 * 8 + 6, kCoded = kSteps * 2;
    // written in rows, sent in columns: row 0 is the sync vector
    static thread_local std::array<float, kCoded> c;
    float mean = 0;
    for (int i = 0; i < kCoded; i++) {
        const int k = i + kSync, at = (k % kSync) * kRows + k / kSync;
        c[(size_t)i] = buf_[(size_t)((pos_ + at) % kSymbols)];
        mean += std::fabs(c[(size_t)i]);
    }
    mean = mean / kCoded + 1e-20f;
    // Viterbi, soft decision, from and to state 0
    struct Branch { float a, b; };
    static const std::array<Branch, 128> out = [] {
        std::array<Branch, 128> r{};
        for (int s = 0; s < 128; s++) r[(size_t)s] = {__builtin_popcount((unsigned)(s & kPolyA)) & 1 ? 1.f : -1.f, __builtin_popcount((unsigned)(s & kPolyB)) & 1 ? -1.f : 1.f};
        return r;
    }();
    static thread_local std::array<uint64_t, kSteps> from;
    float m[64], next[64];
    std::fill(m, m + 64, -1e9f);
    m[0] = 0;
    for (int t = 0; t < kSteps; t++) {
        const float a = std::clamp(c[(size_t)(2 * t)] / mean, -3.f, 3.f), b = std::clamp(c[(size_t)(2 * t + 1)] / mean, -3.f, 3.f);
        uint64_t f = 0;
        for (int s = 0; s < 64; s++) {          // the new bit is the lowest
            const int r0 = s, r1 = s | 64;      // register of seven bits; the bit dropped is the top one
            const float p0 = m[r0 >> 1] + a * out[(size_t)r0].a + b * out[(size_t)r0].b;
            const float p1 = m[r1 >> 1] + a * out[(size_t)r1].a + b * out[(size_t)r1].b;
            next[s] = std::max(p0, p1);
            if (p1 > p0) f |= 1ull << s;
        }
        from[(size_t)t] = f;
        memcpy(m, next, sizeof m);
    }
    uint8_t bytes[321] = {0};
    for (int t = kSteps - 1, s = 0; t >= 0; t--) {
        if (s & 1) bytes[t >> 3] |= (uint8_t)(0x80 >> (t & 7));
        s = s >> 1 | (int)(from[(size_t)t] >> s & 1) << 5;
    }
    uint8_t cw[2][160];
    for (int i = 0; i < 320; i++) cw[i & 1][i >> 1] = (uint8_t)(bytes[i] ^ scrambler(i));
    int fixed = 0;
    for (auto& w : cw) {
        const int e = rsDecode(w, 160);
        if (e < 0) return false;
        fixed += e;
    }
    // all zero is a code word too, but no telemetry
    for (int i = 0; i < kBytes; i++) frame_[(size_t)i] = cw[i & 1][i >> 1];
    if (std::all_of(frame_.begin(), frame_.end(), [](uint8_t b) { return b == 0; })) return false;
    errors_ = fixed;
    return true;
}

// ------------------------------------------------------------------ demodulator

static constexpr int kFft = 512;
static constexpr int kBlock = 16;       // symbols between two corrections of the mixer

static void fft(std::vector<std::complex<float>>& a, const std::vector<std::complex<float>>& tw) {
    const size_t n = a.size();
    for (size_t i = 1, j = 0; i < n; i++) {
        size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (size_t len = 2; len <= n; len <<= 1)
        for (size_t i = 0; i < n; i += len)
            for (size_t k = 0; k < len / 2; k++) {
                const auto u = a[i + k], v = a[i + k + len / 2] * tw[k * (n / len)];
                a[i + k] = u + v;
                a[i + k + len / 2] = u - v;
            }
}

void BpskDecoder::setBaud(int baud) {
    baud_ = baud;
    dec_ = baud <= 1200 ? 5 : baud <= 2400 ? 3 : 1;
    fs_ = (double)kRate / dec_;
    sps_ = fs_ / baud;
    lp_.clear();
    if (dec_ > 1) {
        const int taps = 24 * dec_ + 1;
        const double fc = 0.42 / dec_;
        double sum = 0;
        for (int i = 0; i < taps; i++) {
            const double m = i - (taps - 1) / 2.0;
            const double h = (m == 0 ? 2 * fc : std::sin(2 * kPi * fc * m) / (kPi * m)) * (0.54 - 0.46 * std::cos(2 * kPi * i / (taps - 1)));
            lp_.push_back((float)h);
            sum += h;
        }
        for (float& h : lp_) h = (float)(h / sum);
    }
    lpHist_.assign(lp_.size() * 2, {});
    lpPos_ = 0;
    decCount_ = 0;
    // root raised cosine, eight symbols long
    mf_.clear();
    const double al = 0.35;
    const int half = (int)std::ceil(4 * sps_);
    double e = 0;
    for (int i = -half; i <= half; i++) {
        const double t = i / sps_;
        double h;
        if (i == 0) h = 1 - al + 4 * al / kPi;
        else if (std::fabs(std::fabs(4 * al * t) - 1) < 1e-6) h = al / std::sqrt(2.0) * ((1 + 2 / kPi) * std::sin(kPi / (4 * al)) + (1 - 2 / kPi) * std::cos(kPi / (4 * al)));
        else h = (std::sin(kPi * t * (1 - al)) + 4 * al * t * std::cos(kPi * t * (1 + al))) / (kPi * t * (1 - 16 * al * al * t * t));
        mf_.push_back((float)h);
        e += h * h;
    }
    for (float& h : mf_) h = (float)(h / std::sqrt(e));
    mfHist_.assign(mf_.size() * 2, {});
    mfPos_ = 0;
    window_.resize(kFft);
    twiddle_.resize(kFft / 2);
    for (int i = 0; i < kFft; i++) window_[(size_t)i] = (float)(0.5 - 0.5 * std::cos(2 * kPi * i / kFft));
    for (int i = 0; i < kFft / 2; i++) twiddle_[(size_t)i] = std::polar(1.f, (float)(-2 * kPi * i / kFft));
    // the signal's spectrum (raised cosine) as weights
    const int w = (int)std::ceil(0.5 * (1 + al) * baud / (fs_ / kFft));
    shape_.clear();
    for (int i = -w; i <= w; i++) {
        const double f = std::fabs(i * (fs_ / kFft)) / baud;
        shape_.push_back((float)(f <= (1 - al) / 2 ? 1 : f >= (1 + al) / 2 ? 0 : 0.5 + 0.5 * std::cos(kPi / al * (f - (1 - al) / 2))));
    }
    seg_.assign(kFft, {});
    psd_.assign(kFft, 0);
    segPos_ = 0;
    spectra_ = away_ = 0;
    nco_ = 0;
    osc_ = {1, 0};
    y_.fill({});
    u_ = 0;
    next_ = 1;
    clock_ = sq_ = {0, 0};
    mag_ = 0;
    run_ = block_ = 0;
    last_ = {};
    fec_.reset();
    plain_.reset();
    g3ruh_.reset();
    scr_ = 0;
    offPub_ = qualPub_ = 0;
    syncPub_ = 0;
    std::lock_guard<std::mutex> l(mtx_);
    out_.clear();
}

void BpskDecoder::feed(const cf* x, size_t n) {
    if (!baud_) return;
    const size_t taps = lp_.size();
    for (size_t i = 0; i < n; i++) {
        cf v = x[i];
        if (!std::isfinite(v.real()) || !std::isfinite(v.imag())) v = {};
        if (dec_ == 1) { baseband(v); continue; }
        lpHist_[lpPos_] = lpHist_[lpPos_ + taps] = v;
        if (++lpPos_ == taps) lpPos_ = 0;
        if (++decCount_ < dec_) continue;
        decCount_ = 0;
        cf y{};
        for (size_t k = 0; k < taps; k++) y += lp_[k] * lpHist_[lpPos_ + k];
        baseband(y);
    }
}

// Coarse frequency: where a window of the signal's shape gathers the most power.
void BpskDecoder::spectrum() {
    std::vector<cf> a(kFft);
    for (size_t i = 0; i < kFft; i++) a[i] = seg_[(segPos_ + i) % kFft] * window_[i];
    fft(a, twiddle_);
    // bursts of packets are short: a shorter memory at the higher rates
    const float g = std::max(1.f / (float)(++spectra_), baud_ <= 1200 ? 0.08f : 0.25f);
    for (size_t i = 0; i < kFft; i++) psd_[i] += g * (std::norm(a[i]) - psd_[i]);
    const int w = (int)shape_.size() / 2;
    const int reach = std::max(1, std::min(kFft / 2 - w - 1, (int)((baud_ >= 9600 ? 0.45 * baud_ : baud_ >= 4800 ? 0.9 * baud_ : 3500) / (fs_ / kFft))));
    int best = 0;
    float top = -1;
    for (int c = -reach; c <= reach; c++) {
        float s = 0;
        for (int k = -w; k <= w; k++) s += shape_[(size_t)(k + w)] * psd_[(size_t)((c + k + kFft) % kFft)];
        if (s > top) { top = s; best = c; }
    }
    const double f = best * fs_ / kFft;
    // The fine search is unambiguous within a quarter of the symbol rate only: a signal further away
    // than that is taken over, once two spectra in a row say so (a good lock needs more of them).
    if (std::fabs(f - nco_) > 0.25 * baud_) {
        if (++away_ >= (qualPub_.load() > 0.4f ? 6 : 2)) { nco_ = f; away_ = 0; run_ = 0; sq_ = clock_ = {0, 0}; mag_ = 0; }
    } else away_ = 0;
}

void BpskDecoder::baseband(cf x) {
    seg_[segPos_] = x;
    if (++segPos_ == kFft) segPos_ = 0;
    if (segPos_ % (kFft / 2) == 0) spectrum();
    osc_ *= std::polar(1.0, -2 * kPi * nco_ / fs_);
    if (segPos_ == 0) osc_ /= std::abs(osc_);
    const size_t taps = mf_.size();
    mfHist_[mfPos_] = mfHist_[mfPos_ + taps] = x * cf(osc_);
    if (++mfPos_ == taps) mfPos_ = 0;
    cf y{};
    for (size_t k = 0; k < taps; k++) y += mf_[k] * mfHist_[mfPos_ + k];
    y_ = {y_[1], y_[2], y_[3], y};
    // clock: |y|^2 swings with the symbols, its phase says where their middles are
    u_ += 1 / sps_;
    const double a = 1 / (sps_ * std::min(run_ + 8, baud_ <= 1200 ? 250 : 80));
    clock_ += a * ((double)std::norm(y) * std::polar(1.0, -2 * kPi * u_) - clock_);
    // the interpolator (cubic) reads between y_[1] and y_[2], two samples ago and one
    while (next_ <= u_ - 1 / sps_) {
        const float t = (float)((next_ - (u_ - 2 / sps_)) * sps_);
        const cf c1 = 0.5f * (y_[2] - y_[0]), c2 = y_[0] - 2.5f * y_[1] + 2.f * y_[2] - 0.5f * y_[3], c3 = 0.5f * (y_[3] - y_[0]) + 1.5f * (y_[1] - y_[2]);
        symbol(((c3 * t + c2) * t + c1) * t + y_[1]);
        double err = -std::arg(clock_) / (2 * kPi) - next_;
        err -= std::round(err);
        // half a symbol off is as far as it gets: a fresh signal is taken over at once
        next_ += 1 + (run_ < 40 ? 0.3 : 0.05) * err;
    }
    if (u_ > 1e6) { u_ -= 1e6; next_ -= 1e6; }
}

void BpskDecoder::symbol(cf y) {
    const cf d = y * std::conj(last_);
    last_ = y;
    run_++;
    const double m = std::abs(d), a = 1.0 / std::min(run_ + 1, baud_ <= 1200 ? 300 : 64);
    if (m > 0) sq_ += a * (std::complex<double>(d) * std::complex<double>(d) / m - sq_);
    mag_ += a * (m - mag_);
    const double turn = 0.5 * std::arg(sq_);
    const float soft = (float)(std::complex<double>(d) * std::polar(1.0, -turn)).real();
    if (++block_ >= kBlock) {
        block_ = 0;
        // part of the turn goes into the mixer; the average turns along
        const double step = 0.2 * turn;
        nco_ += step * baud_ / (2 * kPi);
        sq_ *= std::polar(1.0, -2 * step);
        offPub_ = (float)nco_;
        qualPub_ = mag_ > 0 && run_ >= 128 ? (float)(std::abs(sq_) / mag_) : 0.f;
    }
    if (fec_.symbol(soft)) {
        std::lock_guard<std::mutex> l(mtx_);
        if (out_.size() < 256) out_.push_back({true, fec_.errors(), {fec_.frame().begin(), fec_.frame().end()}});
    }
    syncPub_ = fec_.syncs();
    // NRZI and the scrambler are both linear, so the scrambler can be undone after the NRZI: the
    // differential symbols serve directly (no change = 1)
    const int b = soft > 0;
    const int s = (b ^ (int)(scr_ >> 11) ^ (int)(scr_ >> 16)) & 1;  // 1 + x^12 + x^17
    scr_ = scr_ << 1 | (uint32_t)b;
    for (int k = 0; k < 2; k++) {
        HdlcDeframer& h = k ? g3ruh_ : plain_;
        if (h.bit(k ? s : b) != HdlcDeframer::Frame) continue;
        const auto& f = h.frame();
        if (f.size() < 17 || !HdlcDeframer::fcsOk(f.data(), f.size()) || !PacketDecoder::ax25Addresses(f.data(), f.size() - 2)) continue;
        std::lock_guard<std::mutex> l(mtx_);
        if (out_.size() < 256) out_.push_back({false, 0, {f.begin(), f.end() - 2}});
    }
}

std::vector<BpskDecoder::Frame> BpskDecoder::poll() {
    std::lock_guard<std::mutex> l(mtx_);
    std::vector<Frame> r;
    r.swap(out_);
    return r;
}
