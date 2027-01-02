// SPDX-License-Identifier: GPL-2.0-or-later
// WSPR decoder, see wspr.h.
#include "wspr.h"
#include <algorithm>
#include <cmath>
#include <complex>

// ft8_lib's KISS FFT, under the names its copy is built with (CMakeLists.txt)
#define kiss_fft ft8_kiss_fft
#define kiss_fft_alloc ft8_kiss_fft_alloc
extern "C" {
#include <fft/kiss_fft.h>
}

namespace wspr {
namespace {
typedef std::complex<float> cf;

const uint8_t kSync[kSymbols] = {
    1, 1, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 1, 1, 0, 0, 0, 1, 0, 0, 1, 0, 1, 1, 1, 1, 0, 0, 0, 0, 0,
    0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 0, 0, 0, 1, 1, 0, 1, 0,
    0, 0, 0, 1, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 0, 1, 0, 0, 1, 0, 1, 1, 0, 0, 0, 1, 1, 0, 1, 0, 1, 0,
    0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0, 1, 0, 0, 1, 1, 1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 0, 0, 0, 1, 1, 1,
    0, 0, 0, 0, 0, 1, 0, 1, 0, 0, 1, 1, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0, 1, 0, 1, 1, 0, 0, 0, 1, 1, 0,
    0, 0};
constexpr uint32_t kPoly1 = 0xF2D05351u, kPoly2 = 0xE4613C47u;
constexpr int kBits = 81;  // 50 and 31 zeros that empty the coder

constexpr int kDec = 32;                 // 12 kHz -> 375 Hz
constexpr double kRate = 375;
constexpr int kSps = 256;                // samples per symbol
constexpr double kTone = kRate / kSps;   // 1.4648 Hz, spacing of the tones and symbols per second
constexpr int kStep = 64, kFft = 512;    // coarse search: a quarter symbol, half a tone
constexpr double kBin = kRate / kFft;
constexpr double kBand = 110;            // Hz either side of 1500 that are searched
constexpr double kNominal = 1.0;         // s, start of a transmission in the slot
constexpr double kEarliest = -1.0, kLatest = 4.0;  // s against that
constexpr int kMaxCandidates = 100;
constexpr int kPasses = 2;               // the second one after taking out what the first one read
// WSPR has no checksum. A message is believed from this fit on: with a signal too weak to read,
// 240 slots gave wrong ones up to 0.746, nearly all right ones were above 0.75.
constexpr float kMinFit = 0.747f, kMinFitRare = 0.82f;  // rare: messages with a prefix or a hash
// Within 8 Hz of a station 10 dB stronger: what taking that one out leaves fits by chance up to 0.81.
constexpr float kMinFitBeside = 0.85f;

inline int parity(uint32_t v) { return __builtin_parity(v); }

// place of the coded bit i in the transmission: its number in 8 bits read backwards, those over 161 left out
const uint8_t* interleave() {
    static uint8_t at[kSymbols];
    static const bool done = [] {
        for (int i = 0, p = 0; i < 256; i++) {
            int r = 0;
            for (int b = 0; b < 8; b++) if (i >> b & 1) r |= 128 >> b;
            if (r < kSymbols) at[p++] = (uint8_t)r;
        }
        return true;
    }();
    (void)done;
    return at;
}

// 12 kHz audio -> 375 Hz around 1500 Hz
std::vector<cf> baseband(const float* x, size_t n) {
    const int taps = 24 * kDec + 1;
    std::vector<float> h((size_t)taps);
    const double fc = 160.0 / (kRate * kDec);  // flat to 120 Hz, down from 200
    double sum = 0;
    for (int i = 0; i < taps; i++) {
        const int k = i - taps / 2;
        const double w = 0.42 - 0.5 * std::cos(2 * M_PI * i / (taps - 1)) + 0.08 * std::cos(4 * M_PI * i / (taps - 1));
        h[(size_t)i] = (float)((k == 0 ? 2 * fc : std::sin(2 * M_PI * fc * k) / (M_PI * k)) * w);
        sum += h[(size_t)i];
    }
    for (float& v : h) v /= (float)sum;
    // 1500 Hz at 12 kHz: the mixer repeats after 8 samples
    cf mix[8];
    for (int i = 0; i < 8; i++) mix[i] = std::polar(1.f, (float)(-M_PI / 4 * i));
    std::vector<cf> m(n), out(n / kDec);
    for (size_t i = 0; i < n; i++) m[i] = x[i] * mix[i & 7];
    for (size_t o = 0; o < out.size(); o++) {
        const long first = (long)(o * kDec) - taps / 2;
        float re = 0, im = 0;
        for (long i = std::max(0L, -first), e = std::min((long)taps, (long)n - first); i < e; i++) {
            re += h[(size_t)i] * m[(size_t)(first + i)].real();
            im += h[(size_t)i] * m[(size_t)(first + i)].imag();
        }
        out[o] = {re, im};
    }
    return out;
}

struct Place { double t, f, drift; float sync; };  // t: first sample, f: Hz at the middle of the transmission

// The four tones of every symbol by correlation. A symbol outside the slot stays 0.
struct Tones { cf v[kSymbols][4]; };
void correlate(const std::vector<cf>& x, const Place& p, Tones& out) {
    const long t0 = std::lround(p.t);
    double phase = 0;  // of the middle frequency at the start of the symbol
    for (int k = 0; k < kSymbols; k++) {
        const double f = p.f + p.drift * (k + 0.5 - kSymbols / 2.0) / kSymbols;
        const long first = t0 + (long)k * kSps;
        for (int j = 0; j < 4; j++) {
            cf s = 0;
            if (first >= 0 && first + kSps <= (long)x.size()) {
                cf w = std::polar(1.f, (float)-phase);
                const cf step = std::polar(1.f, (float)(-2 * M_PI * (f + (j - 1.5) * kTone) / kRate));
                const cf* in = x.data() + first;
                float re = 0, im = 0, wr = w.real(), wi = w.imag();
                for (int i = 0; i < kSps; i++) {
                    re += in[i].real() * wr - in[i].imag() * wi;
                    im += in[i].real() * wi + in[i].imag() * wr;
                    const float r = wr * step.real() - wi * step.imag();
                    wi = wr * step.imag() + wi * step.real();
                    wr = r;
                }
                s = {re, im};
            }
            // every tone turns by an odd half turn against the middle in one symbol
            out.v[k][j] = k & 1 ? -s : s;
        }
        phase = std::fmod(phase + 2 * M_PI * f * kSps / kRate, 2 * M_PI);
    }
}

float syncOf(const Tones& t) {
    float ss = 0, all = 0;
    for (int k = 0; k < kSymbols; k++) {
        float a[4];
        for (int j = 0; j < 4; j++) a[j] = std::abs(t.v[k][j]);
        const float d = a[1] + a[3] - a[0] - a[2];
        ss += kSync[k] ? d : -d;
        all += a[0] + a[1] + a[2] + a[3];
    }
    return all > 0 ? ss / all : 0;
}

// Soft value of every coded bit (positive: one), from [block] symbols at once: over so many the
// phase of the transmission is taken as steady.
void softBits(const Tones& t, int block, float soft[kSymbols]) {
    for (int k0 = 0; k0 < kSymbols; k0 += block) {
        const int b = std::min(block, kSymbols - k0);
        float best[2][8];
        std::fill(&best[0][0], &best[0][0] + 16, 0.f);
        for (int c = 0; c < 1 << b; c++) {
            cf s = 0;
            for (int i = 0; i < b; i++) s += t.v[k0 + i][kSync[k0 + i] + 2 * (c >> i & 1)];
            const float m = std::abs(s);
            for (int i = 0; i < b; i++) best[c >> i & 1][i] = std::max(best[c >> i & 1][i], m);
        }
        for (int i = 0; i < b; i++) soft[k0 + i] = best[1][i] - best[0][i];
    }
    double p = 0;
    for (int i = 0; i < kSymbols; i++) p += soft[i] * soft[i];
    const float g = p > 0 ? (float)std::sqrt(kSymbols / p) : 0.f;
    for (int i = 0; i < kSymbols; i++) soft[i] = std::clamp(soft[i] * g, -2.5f, 2.5f);
}

// The code has too many states (2^31) for the Viterbi algorithm: the [kPaths] best paths are
// followed side by side. Returns how well the best one fits: 1 = every soft value agrees.
constexpr size_t kPaths = 3000;
float decodeBits(const float soft[kSymbols], uint64_t& bits50) {
    struct Path { float m; uint32_t reg; uint64_t bits; };
    static thread_local std::vector<Path> now, next;
    const uint8_t* at = interleave();
    now.assign(1, {0.f, 0u, 0ull});
    float all = 0;
    for (int i = 0; i < kBits; i++) {
        const float a = soft[at[2 * i]], b = soft[at[2 * i + 1]];
        all += std::fabs(a) + std::fabs(b);
        next.clear();
        for (const Path& p : now)
            for (uint32_t bit = 0; bit < (i < 50 ? 2u : 1u); bit++) {
                const uint32_t r = p.reg << 1 | bit;
                next.push_back({p.m + (parity(r & kPoly1) ? a : -a) + (parity(r & kPoly2) ? b : -b), r, i < 50 ? p.bits << 1 | bit : p.bits});
            }
        if (next.size() > kPaths) {
            std::nth_element(next.begin(), next.begin() + kPaths, next.end(), [](const Path& x, const Path& y) { return x.m > y.m; });
            next.resize(kPaths);
        }
        now.swap(next);
    }
    const Path& w = *std::max_element(now.begin(), now.end(), [](const Path& x, const Path& y) { return x.m < y.m; });
    bits50 = w.bits;
    return all > 0 ? w.m / all : 0;
}

std::vector<Place> search(const std::vector<cf>& x, float& noise) {
    // amplitudes on a grid of a quarter symbol and half a tone
    const int half = (int)std::ceil(kBand / kBin) + 12, width = 2 * half + 1;
    const int rows = std::max(0, ((int)x.size() - kSps) / kStep + 1);
    std::vector<float> amp((size_t)rows * width);
    std::vector<double> avg((size_t)width, 0.0);
    kiss_fft_cfg cfg = kiss_fft_alloc(kFft, 0, nullptr, nullptr);
    std::vector<kiss_fft_cpx> in(kFft), out(kFft);
    for (int r = 0; r < rows; r++) {
        for (int i = 0; i < kFft; i++) in[(size_t)i] = i < kSps ? kiss_fft_cpx{x[(size_t)(r * kStep + i)].real(), x[(size_t)(r * kStep + i)].imag()} : kiss_fft_cpx{0, 0};
        kiss_fft(cfg, in.data(), out.data());
        for (int k = -half; k <= half; k++) {
            const kiss_fft_cpx& c = out[(size_t)(k & (kFft - 1))];
            const float p = c.r * c.r + c.i * c.i;
            amp[(size_t)r * width + k + half] = std::sqrt(p);
            avg[(size_t)(k + half)] += p;
        }
    }
    free(cfg);
    // noise power of one correlation: the level that three tenths of the band stay under
    std::vector<double> s(avg);
    std::nth_element(s.begin(), s.begin() + width * 3 / 10, s.end());
    noise = rows ? (float)(s[(size_t)width * 3 / 10] / rows) : 0.f;

    const int n = (int)(kBand / kBin);
    std::vector<Place> line((size_t)(2 * n + 1), Place{0, 0, 0, 0.f}), found;
    const int first = (int)std::floor((kNominal + kEarliest) * kRate / kStep), last = (int)std::ceil((kNominal + kLatest) * kRate / kStep);
    for (int d = -4; d <= 4; d++) {
        int shift[kSymbols];  // bins the drift moves each symbol
        for (int k = 0; k < kSymbols; k++) shift[k] = (int)std::lround(d * (k + 0.5 - kSymbols / 2.0) / kSymbols / kBin);
        for (int c = -n; c <= n; c++)
            for (int r0 = first; r0 <= last; r0++) {
                float ss = 0, all = 0;
                for (int k = 0; k < kSymbols; k++) {
                    const int r = r0 + k * (kSps / kStep);
                    if (r < 0 || r >= rows) continue;
                    // tones at -1.5, -0.5, 0.5 and 1.5 spacings: bins -3, -1, 1, 3
                    const float* a = &amp[(size_t)r * width + c + shift[k] + half];
                    const float v = a[-1] + a[3] - a[-3] - a[1];
                    ss += kSync[k] ? v : -v;
                    all += a[-3] + a[-1] + a[1] + a[3];
                }
                const float q = all > 0 ? ss / all : 0;
                Place& p = line[(size_t)(c + n)];
                if (q > p.sync) p = {(double)r0 * kStep, c * kBin, (double)d, q};
            }
    }
    for (size_t i = 0; i < line.size(); i++) {
        if ((i > 0 && line[i - 1].sync > line[i].sync) || (i + 1 < line.size() && line[i + 1].sync >= line[i].sync)) continue;
        if (line[i].sync > 0.1f) found.push_back(line[i]);
    }
    std::sort(found.begin(), found.end(), [](const Place& a, const Place& b) { return a.sync > b.sync; });
    if (found.size() > kMaxCandidates) found.resize(kMaxCandidates);
    return found;
}

// Best place near a coarse one: time to 8 samples (21 ms), frequency to 0.05 Hz, drift to 0.25 Hz.
void refine(const std::vector<cf>& x, Place& p, Tones& t) {
    p.sync = -1;
    auto look = [&](double Place::*what, double step, int range) {
        const Place mid = p;
        for (int i = -range; i <= range; i++) {
            Place q = mid;
            q.*what += i * step;
            correlate(x, q, t);
            q.sync = syncOf(t);
            if (q.sync > p.sync) p = q;
        }
    };
    look(&Place::t, 16, 3);
    look(&Place::f, 0.15, 3);
    look(&Place::drift, 0.5, 2);
    look(&Place::t, 8, 2);
    look(&Place::f, 0.05, 2);
    look(&Place::drift, 0.25, 1);
    correlate(x, p, t);
}

// Takes a read transmission out of the band; its amplitude and phase may change slowly.
void subtract(std::vector<cf>& x, const Place& p, const uint8_t sym[kSymbols]) {
    const long t0 = std::lround(p.t);
    const int n = kSymbols * kSps, around = kSps;  // averaged over two symbols
    std::vector<cf> ref((size_t)n), c((size_t)n, 0);
    double phase = 0;
    for (int i = 0; i < n; i++) {
        const int k = i / kSps;
        const double f = p.f + p.drift * (k + 0.5 - kSymbols / 2.0) / kSymbols + (sym[k] - 1.5) * kTone;
        ref[(size_t)i] = std::polar(1.f, (float)phase);
        phase = std::fmod(phase + 2 * M_PI * f / kRate, 2 * M_PI);
        const long at = t0 + i;
        if (at >= 0 && at < (long)x.size()) c[(size_t)i] = x[(size_t)at] * std::conj(ref[(size_t)i]);
    }
    std::complex<double> sum = 0;
    int cnt = 0;
    for (int i = 0; i < std::min(around, n); i++) { sum += c[(size_t)i]; cnt++; }
    for (int i = 0; i < n; i++) {
        if (i + around < n) { sum += c[(size_t)(i + around)]; cnt++; }
        if (i - around - 1 >= 0) { sum -= c[(size_t)(i - around - 1)]; cnt--; }
        const long at = t0 + i;
        if (at >= 0 && at < (long)x.size()) x[(size_t)at] -= cf(sum / (double)cnt) * ref[(size_t)i];
    }
}

const char kChars[] = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ ";

std::string trim(std::string s) {
    while (!s.empty() && s.back() == ' ') s.pop_back();
    size_t i = 0;
    while (i < s.size() && s[i] == ' ') i++;
    return s.substr(i);
}

// Six characters: [any][letter/digit][digit][letter/space]x3
bool unpackCall(uint32_t n, char c[7]) {
    if (n >= 262177560u) return false;  // 37*36*10*27*27*27
    c[6] = 0;
    for (int i = 5; i >= 3; i--) { c[i] = kChars[n % 27 + 10]; n /= 27; }
    c[2] = kChars[n % 10]; n /= 10;
    c[1] = kChars[n % 36]; n /= 36;
    c[0] = kChars[n];
    return true;
}

bool plausibleCall(const std::string& c) {
    if (c.size() < 3 || c.find(' ') != std::string::npos) return false;
    return c[0] >= 'A' || c[1] >= 'A';  // no prefix of a country is two digits
}

bool isPower(int dbm) { return dbm >= 0 && dbm <= 60 && (dbm % 10 == 0 || dbm % 10 == 3 || dbm % 10 == 7); }

// Callsign, 4 character locator and power: what nearly all stations send.
bool isStandard(uint64_t bits50) { return isPower((int)(bits50 & 127) - 64); }

uint32_t rot(uint32_t x, int k) { return x << k | x >> (32 - k); }
}  // namespace

// Bob Jenkins' hash "lookup3" (public domain) for up to 12 characters, start value 146.
uint32_t hash15(const std::string& call) {
    const size_t len = std::min<size_t>(call.size(), 12);
    uint32_t k[3] = {0, 0, 0};
    for (size_t i = 0; i < len; i++) k[i / 4] |= (uint32_t)(uint8_t)call[i] << (8 * (i % 4));
    uint32_t a = 0xdeadbeefu + (uint32_t)len + 146, b = a, c = a;
    a += k[0]; b += k[1]; c += k[2];
    c ^= b; c -= rot(b, 14);
    a ^= c; a -= rot(c, 11);
    b ^= a; b -= rot(a, 25);
    c ^= b; c -= rot(b, 16);
    a ^= c; a -= rot(c, 4);
    b ^= a; b -= rot(a, 14);
    c ^= b; c -= rot(b, 24);
    return c & 0x7FFF;
}

void encode(uint64_t bits50, uint8_t symbols[kSymbols]) {
    const uint8_t* at = interleave();
    uint32_t reg = 0;
    for (int i = 0; i < kBits; i++) {
        reg = reg << 1 | (i < 50 ? (uint32_t)(bits50 >> (49 - i) & 1) : 0u);
        symbols[at[2 * i]] = (uint8_t)(kSync[at[2 * i]] + 2 * parity(reg & kPoly1));
        symbols[at[2 * i + 1]] = (uint8_t)(kSync[at[2 * i + 1]] + 2 * parity(reg & kPoly2));
    }
}

bool unpack(uint64_t bits50, std::string& text, Hashes& hashes) {
    const uint32_t n1 = (uint32_t)(bits50 >> 22), n2 = (uint32_t)(bits50 & 0x3FFFFF);
    char c[7];
    if (!unpackCall(n1, c)) return false;
    const int type = (int)(n2 & 127) - 64;
    if (type >= 0 && isPower(type)) {  // callsign, 4 character locator, power
        const std::string call = trim(c);
        const uint32_t g = n2 >> 7;
        if (!plausibleCall(call) || g >= 32400) return false;
        const int lon = 179 - (int)(g / 180), lat = (int)(g % 180);
        const std::string grid = {(char)('A' + lon / 10), (char)('A' + lat / 10), (char)('0' + lon % 10), (char)('0' + lat % 10)};
        hashes[hash15(call)] = call;
        text = call + " " + grid + " " + std::to_string(type);
        return true;
    }
    if (type >= 0) {  // callsign with prefix or suffix, power
        const int u = type % 10, add = u > 7 ? u - 7 : u > 3 ? u - 3 : u;
        if (add > 2 || !isPower(type - add)) return false;
        uint32_t n3 = (n2 >> 7) + 32768u * (uint32_t)(add - 1);
        std::string call = trim(c);
        if (!plausibleCall(call)) return false;
        if (n3 < 60000) {
            char p[4] = {0, 0, 0, 0};
            if (n3 >= 37 * 37 * 37) return false;
            for (int i = 2; i >= 0; i--) { p[i] = kChars[n3 % 37]; n3 /= 37; }
            const std::string prefix = trim(p);
            if (prefix.empty() || prefix.find(' ') != std::string::npos) return false;
            call = prefix + "/" + call;
        } else {
            n3 -= 60000;
            if (n3 > 125) return false;
            call += n3 < 36 ? std::string("/") + kChars[n3] : "/" + std::to_string(n3 - 26);
        }
        hashes[hash15(call)] = call;
        text = call + " " + std::to_string(type - add);
        return true;
    }
    // 6 character locator in the place of the callsign (its first letter last), hash of the callsign, power
    const int dbm = -(type + 1);
    const std::string grid = {c[5], c[0], c[1], c[2], c[3], c[4]};
    auto in = [&](int i, char lo, char hi) { return grid[(size_t)i] >= lo && grid[(size_t)i] <= hi; };
    if (!isPower(dbm) || !in(0, 'A', 'R') || !in(1, 'A', 'R') || !in(2, '0', '9') || !in(3, '0', '9') || !in(4, 'A', 'X') || !in(5, 'A', 'X')) return false;
    const auto h = hashes.find(n2 >> 7);
    text = "<" + (h == hashes.end() ? std::string("...") : h->second) + "> " + grid + " " + std::to_string(dbm);
    return true;
}

std::vector<Decode> decode(const float* audio, size_t n, Hashes& hashes) {
    std::vector<cf> x = baseband(audio, n);
    std::vector<Decode> out;
    float noise = 0;
    for (int pass = 0; pass < kPasses; pass++) {
        float level = 0;
        const std::vector<Place> places = search(x, level);
        if (pass == 0) noise = level;
        bool any = false;
        for (Place p : places) {
            Tones t;
            refine(x, p, t);
            if (p.sync < 0.12f) continue;
            float fit = 0;
            uint64_t bits = 0;
            for (int block = 1; block <= 3; block++) {
                float soft[kSymbols];
                softBits(t, block, soft);
                uint64_t b;
                const float f = decodeBits(soft, b);
                if (f > fit) { fit = f; bits = b; }
            }
            std::string text;
            // with symbols missing (reception began or ended inside the transmission) chance fits better
            int there = 0;
            for (int k = 0; k < kSymbols; k++) there += std::norm(t.v[k][0]) > 0;
            double s = 0;
            uint8_t sym[kSymbols];
            encode(bits, sym);
            for (int k = 0; k < kSymbols; k++) s += std::norm(t.v[k][sym[k]]);
            // a correlation gathers the signal over 256 samples in phase, the noise in power
            const double ratio = std::max(s / std::max(there, 1) / std::max(noise, 1e-20f) - 1, 1e-3);
            const float snr = (float)(10 * std::log10(ratio * kTone / 2500));
            const bool beside = std::any_of(out.begin(), out.end(), [&](const Decode& d) { return std::fabs(d.freq - 1500 - p.f) < 8 && d.snr > snr + 10; });
            const float need = (beside ? kMinFitBeside : isStandard(bits) ? kMinFit : kMinFitRare) * std::sqrt((float)kSymbols / (float)std::max(there, 1));
            if (there < 100 || fit < need || !unpack(bits, text, hashes)) continue;
            subtract(x, p, sym);
            any = true;
            if (std::any_of(out.begin(), out.end(), [&](const Decode& d) { return d.text == text; })) continue;
            out.push_back({snr, (float)(p.t / kRate - kNominal), (float)(1500 + p.f), (float)p.drift, text});
        }
        if (!any) break;
    }
    return out;
}

}  // namespace wspr
