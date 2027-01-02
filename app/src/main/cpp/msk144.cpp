// SPDX-License-Identifier: GPL-3.0-or-later
// MSK144, see msk144.h. Thresholds, the order of the attempts and the tables of the two LDPC codes are those of WSJT-X.
#include "msk144.h"
#include "msk144_tables.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>

// KISS FFT of ft8_lib, under the names CMakeLists.txt gives it
#define kiss_fft ft8_kiss_fft
#define kiss_fft_alloc ft8_kiss_fft_alloc
extern "C" {
#include <fft/kiss_fft.h>
}

namespace msk144 {
namespace {
typedef std::complex<float> cfl;

constexpr int kFrame = 864, kShort = 240;  // samples of a frame of 144 and of 40 bits
constexpr int kSync2 = 336;  // the second sync word of a frame, in samples after the first
constexpr int kSyncLen = 42;

// atanh in straight pieces, as WSJT-X takes it
float platanh(float x) {
    const float z = std::fabs(x);
    float y;
    if (z <= 0.664f) return x / 0.83f;
    if (z <= 0.9217f) y = (z - 0.4064f) / 0.322f;
    else if (z <= 0.9951f) y = (z - 0.8378f) / 0.0524f;
    else if (z <= 0.9998f) y = (z - 0.9914f) / 0.0012f;
    else y = 7.f;
    return x < 0 ? -y : y;
}

// Belief propagation, every bit in three checks. True when [cw] satisfies all checks and [accept] takes it.
template <int N, int M, int W, class Accept>
bool propagate(const uint8_t (&parity)[M][W], const float* llr, int iterations, bool giveUp, uint8_t* cw, Accept accept) {
    float in[M][W] = {}, th[M][W];
    int count = 0, last = 0;
    for (int iter = 0; iter <= iterations; iter++) {
        float z[N];
        std::copy(llr, llr + N, z);
        for (int m = 0; m < M; m++)
            for (int w = 0; w < W && parity[m][w]; w++) z[parity[m][w] - 1] += in[m][w];
        for (int i = 0; i < N; i++) cw[i] = z[i] > 0;
        int bad = 0;
        for (int m = 0; m < M; m++) {
            int s = 0;
            for (int w = 0; w < W && parity[m][w]; w++) s ^= cw[parity[m][w] - 1];
            bad += s;
        }
        if (bad == 0 && accept()) return true;
        if (giveUp && iter > 0) {
            count = bad < last ? 0 : count + 1;
            if (count >= 3 && iter >= 5 && bad > 10) return false;
        }
        last = bad;
        for (int m = 0; m < M; m++) {
            for (int w = 0; w < W && parity[m][w]; w++) th[m][w] = std::tanh((z[parity[m][w] - 1] - in[m][w]) / 2);
            for (int w = 0; w < W && parity[m][w]; w++) {
                float p = -1;  // a bit is 1 for a positive value: every factor turns its sign, and so does the result
                for (int v = 0; v < W && parity[m][v]; v++) if (v != w) p *= -th[m][v];
                in[m][w] = 2 * platanh(p);
            }
        }
    }
    return false;
}

// Remainder of [n] bits with 13 zeros behind them, polynomial x^13 + 0x15D7.
int crc13(const uint8_t* bits, int n) {
    int r = 0;
    for (int i = 0; i < n + 13; i++) {
        r = r << 1 | (i < n ? bits[i] : 0);
        if (r & 0x2000) r ^= 0x2000 | 0x15D7;
    }
    return r;
}

// Half a sine over one bit of I or Q
const std::array<float, 12>& pulse() {
    static const std::array<float, 12> p = [] {
        std::array<float, 12> a{};
        for (int i = 0; i < 12; i++) a[(size_t)i] = (float)std::sin(i * M_PI / 12);
        return a;
    }();
    return p;
}

// The sync word as it is sent: its bits in turn on Q (half a bit early) and I
std::array<cfl, kSyncLen> syncWave(const uint8_t (&word)[8]) {
    const auto& p = pulse();
    std::array<cfl, kSyncLen> w{};
    auto s = [&](int i) { return word[i] ? 1.f : -1.f; };
    for (int i = 0; i < kSyncLen; i++) {
        const int q = i + 6;
        w[(size_t)i] = {p[(size_t)(i % 12)] * s(2 * (i / 12) + 1), p[(size_t)(q % 12)] * s(2 * (q / 12))};
    }
    return w;
}

// Soft bits of a frame of [n] bits that starts at c[0], turned by its phase
void softBits(const cfl* c, int n, cfl phase, float* soft) {
    const auto& p = pulse();
    const int len = 6 * n;
    const cfl turn = std::conj(phase) / std::max(std::abs(phase), 1e-20f);
    for (int b = 0; b < n; b++) {
        float s = 0;
        for (int i = 0; i < 12; i++) {
            const cfl v = c[(6 * b - 6 + i + len) % len] * turn;
            s += (b & 1 ? v.real() : v.imag()) * p[(size_t)i];
        }
        soft[b] = s;
    }
    // to a spread of one
    float av = 0, sq = 0;
    for (int b = 0; b < n; b++) { av += soft[b]; sq += soft[b] * soft[b]; }
    av /= (float)n;
    const float spread = std::sqrt(std::max(sq / (float)n - av * av, 1e-30f));
    for (int b = 0; b < n; b++) soft[b] /= spread;
}

int syncErrors(const float* soft, const uint8_t (&word)[8]) {
    int bad = 0;
    for (int i = 0; i < 8; i++) bad += (soft[i] >= 0) != (word[i] == 1);
    return bad;
}

uint32_t rot(uint32_t x, int k) { return x << k | x >> (32 - k); }

// A word that can be the callsign of a station: letters, digits and strokes, both a letter and a digit, no locator.
bool isCall(const std::string& w) {
    if (w.size() < 3 || w.size() > 11) return false;
    bool digit = false, letter = false;
    for (char c : w) {
        if (c >= '0' && c <= '9') digit = true;
        else if (c >= 'A' && c <= 'Z') letter = true;
        else if (c != '/') return false;
    }
    if (!digit || !letter || w == "RR73") return false;
    auto l = [&](size_t i) { return w[i] >= 'A' && w[i] <= 'Z'; };
    return !((w.size() == 4 || w.size() == 6) && l(0) && l(1) && !l(2) && !l(3) && (w.size() == 4 || (l(4) && l(5))));
}
}  // namespace

int pairHash(const std::string& calls) {
    // Bob Jenkins' hash "lookup3" (public domain) over the text filled up to 37 characters, start value 146
    char t[40] = {};
    memset(t, ' ', 37);
    memcpy(t, calls.data(), std::min<size_t>(calls.size(), 37));
    uint32_t a = 0xdeadbeefu + 37 + 146, b = a, c = a;
    auto word = [&](int i) { return (uint32_t)(uint8_t)t[i] | (uint32_t)(uint8_t)t[i + 1] << 8 | (uint32_t)(uint8_t)t[i + 2] << 16 | (uint32_t)(uint8_t)t[i + 3] << 24; };
    for (int i = 0; i < 36; i += 12) {
        a += word(i); b += word(i + 4); c += word(i + 8);
        a -= c; a ^= rot(c, 4); c += b;
        b -= a; b ^= rot(a, 6); a += c;
        c -= b; c ^= rot(b, 8); b += a;
        a -= c; a ^= rot(c, 16); c += b;
        b -= a; b ^= rot(a, 19); a += c;
        c -= b; c ^= rot(b, 4); b += a;
    }
    a += word(36);
    c ^= b; c -= rot(b, 14);
    a ^= c; a -= rot(c, 11);
    b ^= a; b -= rot(a, 25);
    c ^= b; c -= rot(b, 16);
    a ^= c; a -= rot(c, 4);
    b ^= a; b -= rot(a, 14);
    c ^= b; c -= rot(b, 24);
    return (int)(c & 0xFFF);
}

struct Receiver::Fft {
    std::map<int, kiss_fft_cfg> cfgs;
    ~Fft() { for (auto& c : cfgs) free(c.second); }
    // not scaled; [n] negative: the inverse one
    void run(int n, const cfl* in, cfl* out) {
        kiss_fft_cfg& c = cfgs[n];
        if (!c) c = kiss_fft_alloc(std::abs(n), n < 0 ? 1 : 0, nullptr, nullptr);
        kiss_fft(c, reinterpret_cast<const kiss_fft_cpx*>(in), reinterpret_cast<kiss_fft_cpx*>(out));
    }
};

struct Receiver::Impl {
    // What differs between the two kinds of frames
    struct Kind {
        int len;       // samples of a frame
        int step;      // of the search for pings
        float least;   // of the squared signal against its noise
        float tol;     // Hz around the frequency a ping was found with
        std::array<cfl, kSyncLen> sync;
        float scale;
        std::vector<cfl> match = {};  // spectrum of the correlation with the sync words
    };
    struct Ping { int start; float freq, snr; };

    Unpack unpack;
    Fft fft;
    Kind full{kFrame, 216, 3.0f, 8, syncWave(kSyncWord), 1 / 48.f}, brief{kShort, 60, 3.5f, 29, syncWave(kSyncShort), 1 / 24.f};
    float noise = -1, rms = 0;
    std::deque<std::string> calls;    // heard last, the newest first: for the short messages
    std::vector<std::string> shorts;  // texts of short messages seen before
    std::vector<cfl> sig, wide, spec, one, corr;
    std::vector<float> band;

    explicit Impl(Unpack u) : unpack(std::move(u)) {
        for (Kind* k : {&full, &brief}) {
            std::vector<cfl> t((size_t)k->len);
            std::copy(k->sync.begin(), k->sync.end(), t.begin());
            if (k == &full) std::copy(k->sync.begin(), k->sync.end(), t.begin() + kSync2);
            k->match.resize(t.size());
            fft.run(k->len, t.data(), k->match.data());
            for (cfl& v : k->match) v = std::conj(v);
        }
        // band filter: 2000 Hz around 1500 Hz, edges of 200 Hz
        for (int i = 0; i <= 4096; i++) {
            const float f = std::fabs((float)i * kRate / 8192 - kCentre);
            band.push_back(f <= 900 ? 1.f : f <= 1100 ? 0.5f * (1 + (float)std::cos(M_PI * (f - 900) / 200)) : 0.f);
        }
    }

    // The analytic signal of the block at a level of one
    bool analytic(const float* x) {
        double p = 0;
        for (int i = 0; i < kBlock; i++) p += x[i] * x[i];
        rms = (float)std::sqrt(p / kBlock);
        if (!(rms > 1e-9f)) return false;
        std::vector<cfl> a(8192), s(8192);
        for (int i = 0; i < kBlock; i++) a[(size_t)i] = 2 * x[i] / rms / 8192;
        fft.run(8192, a.data(), s.data());
        for (int i = 0; i <= 4096; i++) s[(size_t)i] *= band[(size_t)i];
        std::fill(s.begin() + 4097, s.end(), cfl());
        sig.resize(8192);
        fft.run(-8192, s.data(), sig.data());
        return true;
    }

    // MSK squared has tones at twice its two frequencies: where they stand out there is a ping
    std::vector<Ping> pings(const Kind& k, int n) {
        const int len = k.len, steps = (n - len) / k.step;
        const float df = (float)kRate / (float)len;
        std::vector<float> level((size_t)steps), ratio((size_t)steps), off((size_t)steps);
        std::vector<cfl> sq((size_t)len), t((size_t)len);
        for (int s = 0; s < steps; s++) {
            for (int i = 0; i < len; i++) {
                const cfl v = sig[(size_t)(s * k.step + i)];
                const int edge = std::min(i, len - 1 - i);
                sq[(size_t)i] = v * v * (edge < 12 ? (float)(1 - std::cos(edge * M_PI / 12)) / 2 : 1.f);
            }
            fft.run(len, sq.data(), t.data());
            float best = -1;
            for (float tone : {-500.f, 500.f}) {
                const float mid = 2 * (kCentre + tone) / df;
                const int lo = (int)std::lround(mid - 2 * kTolerance / df), hi = (int)std::lround(mid + 2 * kTolerance / df);
                int top = lo;
                float sum = 0;
                for (int b = lo; b <= hi; b++) {
                    sum += std::norm(t[(size_t)b]);
                    if (std::norm(t[(size_t)b]) > std::norm(t[(size_t)top])) top = b;
                }
                const float a = std::norm(t[(size_t)top]);
                ratio[(size_t)s] = std::max(ratio[(size_t)s], a / ((sum - a) / (float)(hi - lo + 1) + 0.01f));
                if (a < best) continue;
                best = a;
                const cfl l = t[(size_t)(top - 1)], h = t[(size_t)(top + 1)], d = 2.f * t[(size_t)top] - l - h;
                const float part = std::norm(d) > 0 ? -((l - h) / d).real() : 0.f;
                off[(size_t)s] = ((float)top + part - mid) * df / 2;
            }
            level[(size_t)s] = best;
        }
        std::vector<float> sorted = level;
        std::nth_element(sorted.begin(), sorted.begin() + steps / 4 - 1, sorted.end());
        const float floor = std::max(sorted[(size_t)(steps / 4 - 1)], 1e-30f);
        for (float& v : level) v /= floor;
        std::vector<Ping> out;
        auto take = [&](std::vector<float>& v, float least, size_t tries) {
            for (size_t i = 0; i < tries; i++) {
                const auto m = std::max_element(v.begin(), v.end());
                if (*m < least) break;
                const int s = (int)(m - v.begin());
                if (std::fabs(off[(size_t)s]) <= kTolerance) out.push_back({s * k.step, kCentre + off[(size_t)s], 6 * std::log10(*m) - 9});
                *m = 0;
            }
        };
        take(level, k.least, 5);
        if (out.size() < 3) take(ratio, 12.f, 5 - out.size());
        return out;
    }

    // Adds up the frames of [mask] from sample [from] on (one bit per frame) at the frequency within [mid] +- [tol] where
    // the sync words fit best, and hands the frames that start at the two best places (and one sample beside) to [decode].
    template <class Decoder>
    bool average(const Kind& k, int from, int frames, unsigned mask, float mid, float tol, float& freq, Decoder decode) {
        const int len = k.len, count = __builtin_popcount(mask), pad = count > 5 ? 16 : 8, n = pad * len;
        wide.assign((size_t)n, cfl());
        for (int f = 0; f < frames; f++)
            if (mask >> f & 1) std::copy(sig.begin() + from + f * len, sig.begin() + from + (f + 1) * len, wide.begin() + f * len);
        spec.resize((size_t)n);
        fft.run(n, wide.data(), spec.data());
        // the frames added up at the frequency of bin j have the spectrum j, j + pad, j + 2 pad, ... of this one
        one.resize((size_t)len);
        corr.resize((size_t)len);
        const float df = (float)kRate / (float)n;
        const int j0 = (int)std::lround(mid / df), reach = (int)std::lround(tol / df);
        const float scale = k.scale / std::sqrt((float)count) / (float)len;
        const int side = (int)(1400 * (float)len / kRate);  // the band filter leaves nothing beyond
        float best = 0;
        int at = j0;
        std::vector<float> fit((size_t)len), bestFit((size_t)len);
        for (int j = j0 - reach; j <= j0 + reach; j++) {
            std::fill(one.begin(), one.end(), cfl());
            for (int b = -side; b <= side; b++) {
                const size_t i = (size_t)((b + len) % len);
                one[i] = spec[(size_t)((j + b * pad + n) % n)] * k.match[i];
            }
            fft.run(-len, one.data(), corr.data());
            float top = 0;
            for (int i = 0; i < len; i++) top = std::max(top, fit[(size_t)i] = std::norm(corr[(size_t)i]));
            if (top > best) {
                best = top;
                at = j;
                fit.swap(bestFit);
            }
        }
        if (std::sqrt(best) * scale < 1.3f) return false;
        freq = (float)at * df;
        for (int i = 0; i < len; i++) one[(size_t)i] = spec[(size_t)((at + (i < len / 2 ? i : i - len) * pad + n) % n)];
        std::vector<cfl> frame((size_t)len), turned((size_t)len);
        fft.run(-len, one.data(), frame.data());
        for (int peak = 0; peak < 2; peak++) {
            const int p = (int)(std::max_element(bestFit.begin(), bestFit.end()) - bestFit.begin());
            for (int i = std::max(0, p - 7); i <= std::min(len - 1, p + 7); i++) bestFit[(size_t)i] = 0;
            for (int shift : {0, -1, 1}) {
                std::rotate_copy(frame.begin(), frame.begin() + (p + shift + len) % len, frame.end(), turned.begin());
                if (decode(turned.data())) return true;
            }
        }
        return false;
    }

    static cfl phase(const Kind& k, const cfl* c) {
        cfl s;
        for (int i = 0; i < kSyncLen; i++) s += c[i] * std::conj(k.sync[(size_t)i]);
        return s;
    }

    bool frame(const cfl* c, std::string& text) const {
        float soft[144], llr[kBits];
        softBits(c, 144, phase(full, c) + phase(full, c + kSync2), soft);
        if (syncErrors(soft, kSyncWord) + syncErrors(soft + 56, kSyncWord) > 4) return false;
        for (int i = 0; i < kBits; i++) llr[i] = soft[i < 48 ? 8 + i : 16 + i] * 2 / (0.6f * 0.6f);
        uint8_t cw[kBits];
        // the CRC covers the message and six zeros
        const auto good = [&] {
            uint8_t b[83] = {};
            std::copy(cw, cw + 77, b);
            const int crc = crc13(b, 83);
            for (int i = 0; i < 13; i++) if (cw[77 + i] != (crc >> (12 - i) & 1)) return false;
            return true;
        };
        if (!propagate<kBits, kChecks, 11>(kParity, llr, 10, true, cw, good)) return false;
        int wrong = 0;
        for (int i = 0; i < kBits; i++) wrong += llr[i] != 0 && (llr[i] > 0) != (cw[i] == 1);
        if (wrong >= 18) return false;
        uint8_t payload[10] = {};
        for (int i = 0; i < 77; i++) payload[i / 8] = (uint8_t)(payload[i / 8] | cw[i] << (7 - i % 8));
        // kinds of messages that are not sent in this mode or do not exist
        const int n3 = cw[71] << 2 | cw[72] << 1 | cw[73], i3 = cw[74] << 2 | cw[75] << 1 | cw[76];
        if ((i3 == 0 && (n3 == 1 || n3 == 3 || n3 == 4 || n3 > 5)) || i3 == 3 || i3 > 5) return false;
        return unpack(payload, text);
    }

    // A short message counts when its check number is the one of two callsigns heard before.
    bool shortFrame(const cfl* c, float snr, std::string& text) const {
        float soft[40], llr[32];
        softBits(c, 40, phase(brief, c), soft);
        if (syncErrors(soft, kSyncShort) > 3) return false;
        const float sigma = snr < 0 ? 0.75f - 0.11f * snr : 0.75f;
        for (int i = 0; i < 32; i++) llr[i] = soft[8 + i] * 2 / (sigma * sigma);
        uint8_t cw[32];
        if (!propagate<32, 16, 7>(kParityShort, llr, 5, false, cw, [] { return true; })) return false;
        int wrong = 0, bits = 0;
        float cost = 0;
        for (int i = 0; i < 32; i++)
            if ((soft[8 + i] >= 0) != (cw[i] == 1)) { wrong++; cost += std::fabs(soft[8 + i]); }
        for (int i = 0; i < 16; i++) bits |= cw[kShortBits[i]] << i;
        const int report = bits & 15, hash = bits >> 4;
        if (wrong > 4 || cost >= 0.65f || report < 7) return false;
        for (const std::string& a : calls)
            for (const std::string& b : calls)
                if (&a != &b && pairHash(a + " " + b) == hash) {
                    text = "<" + a + " " + b + "> " + kReports[report];
                    return true;
                }
        return false;
    }

    void heard(const std::string& text) {
        for (size_t p = 0; p < text.size();) {
            const size_t e = std::min(text.find(' ', p), text.size());
            const std::string w = text.substr(p, e - p);
            p = e + 1;
            if (!isCall(w)) continue;
            calls.erase(std::remove(calls.begin(), calls.end(), w), calls.end());
            calls.push_front(w);
            if (calls.size() > 10) calls.pop_back();
        }
    }
};

Receiver::Receiver(Unpack unpack) : p_(new Impl(std::move(unpack))) {}
Receiver::~Receiver() = default;

void Receiver::reset() {
    p_->noise = -1;
    p_->calls.clear();
    p_->shorts.clear();
}

std::vector<Decode> Receiver::block(const float* audio) {
    Impl& d = *p_;
    std::vector<Decode> out;
    if (!d.analytic(audio)) return out;
    constexpr int kFrames = 8, n = kFrames * kFrame;
    float strongest = 0, mean = 0;
    for (int f = 0; f < kFrames; f++) {
        float p = 0;
        for (int i = f * kFrame; i < (f + 1) * kFrame; i++) p += std::norm(d.sig[(size_t)i]);
        p *= d.rms * d.rms;
        strongest = std::max(strongest, p);
        mean += p / kFrames;
    }
    const float snr = d.noise > 0 ? 10 * std::log10(std::max(strongest / d.noise - 1, 0.01f)) : 0.f;
    const int shown = (int)std::lround(std::clamp(snr, -8.f, 24.f));
    auto add = [&](float at, float freq, const std::string& text) {
        for (const Decode& o : out) if (o.text == text) return;
        out.push_back({shown, at, freq, text});
    };

    std::string text;
    float freq = 0;
    // three frames around a ping: each one alone, two and three together
    constexpr unsigned kThree[6] = {2, 1, 4, 3, 6, 7};
    for (const Impl::Ping& p : d.pings(d.full, n)) {
        const int from = std::clamp(p.start - kFrame, 0, n - 3 * kFrame);
        for (unsigned mask : kThree)
            if (d.average(d.full, from, 3, mask, p.freq, d.full.tol, freq, [&](const cfl* c) { return d.frame(c, text); })) {
                add((float)(p.start + kFrame / 2) / kRate, freq, text);
                break;
            }
    }
    if (out.empty() && d.calls.size() >= 2) {
        for (const Impl::Ping& p : d.pings(d.brief, n)) {
            const int from = std::clamp(p.start - kShort, 0, n - 3 * kShort);
            bool found = false;
            for (unsigned mask : kThree)
                if ((found = d.average(d.brief, from, 3, mask, p.freq, d.brief.tol, freq, [&](const cfl* c) { return d.shortFrame(c, p.snr, text); }))) break;
            if (!found) continue;
            // weakly protected: only what came before, and not at the noise
            if (std::find(d.shorts.begin(), d.shorts.end(), text) == d.shorts.end()) {
                d.shorts.push_back(text);
                if (d.shorts.size() > 50) d.shorts.erase(d.shorts.begin());
            } else if (shown > -6) add((float)(p.start + kShort / 2) / kRate, freq, text);
            break;
        }
    }
    if (out.empty()) {
        // a weak signal that lasts: four, five and seven frames
        struct Long { unsigned mask; float mid; };
        constexpr Long kLong[4] = {{0x0F, 2.f}, {0x3C, 4.f}, {0x1F, 2.5f}, {0x7F, 3.5f}};
        for (const Long& l : kLong)
            if (d.average(d.full, 0, kFrames, l.mask, kCentre, kTolerance, freq, [&](const cfl* c) { return d.frame(c, text); })) {
                add(l.mid * kFrame / kRate, freq, text);
                break;
            }
    }
    // the noise level rises slowly and falls at once
    if (out.empty()) d.noise = d.noise < 0 || mean < d.noise ? mean : 0.9f * d.noise + 0.1f * mean;
    for (const Decode& o : out) if (o.text[0] != '<') d.heard(o.text);
    return out;
}
}  // namespace msk144
