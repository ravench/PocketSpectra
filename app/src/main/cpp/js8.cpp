// SPDX-License-Identifier: GPL-3.0-or-later
// JS8 decoder, see js8.h. The format is that of JS8Call 2.2.0 (GPL-3.0): the Costas arrays, the bit
// order, the CRC and the LDPC tables in js8_tables.h come from its sources; the receiver is our own.
#include "js8.h"
#include "js8_tables.h"
#include <algorithm>
#include <array>
#include <bitset>
#include <cmath>
#include <complex>
#include <cstdlib>
#include <cstring>

// KISS FFT of ft8_lib, under the names CMakeLists.txt gives it
#define kiss_fft ft8_kiss_fft
#define kiss_fft_alloc ft8_kiss_fft_alloc
extern "C" {
#include <fft/kiss_fft.h>
}

namespace js8 {
namespace {
typedef std::complex<float> cfl;

constexpr int kCostas[2][3][7] = {
    {{4, 2, 5, 6, 1, 3, 0}, {4, 2, 5, 6, 1, 3, 0}, {4, 2, 5, 6, 1, 3, 0}},  // Normal
    {{0, 6, 2, 3, 5, 4, 1}, {1, 5, 0, 2, 3, 6, 4}, {2, 5, 0, 6, 4, 1, 3}},  // the others
};
constexpr int kSyncAt[3] = {0, 36, 72};
constexpr float kLowHz = 200, kHighHz = 3000;
constexpr int kSub = 32;             // samples per symbol after the mixer
constexpr int kStepsPerSymbol = 4;   // time grid of the search; its frequency grid is half a tone
constexpr int kMaxCandidates = 200;
constexpr float kMinSync = 1.5f;     // Costas tones against the middle of the band, see search()
constexpr int kMaxErrors = 42;       // corrected bits of 174; more of them is chance

typedef std::bitset<kInfo> Info;

void fft(int n, bool inverse, const std::vector<cfl>& in, std::vector<cfl>& out) {
    out.resize((size_t)n);
    kiss_fft_cfg cfg = kiss_fft_alloc(n, inverse ? 1 : 0, nullptr, nullptr);
    kiss_fft(cfg, reinterpret_cast<const kiss_fft_cpx*>(in.data()), reinterpret_cast<kiss_fft_cpx*>(out.data()));
    free(cfg);
}

// Power over time (rows of a quarter symbol) and frequency (bins of half a tone).
struct Grid {
    int rows = 0, bins = 0, first = 0;   // [first]: bin of column 0
    std::vector<float> p;
    std::vector<float> noise;            // per bin, mean power without signals
    float at(int r, int k) const { return p[(size_t)r * (size_t)bins + (size_t)k]; }
};

Grid spectrogram(const float* x, int n, int sps) {
    Grid g;
    const int nfft = 2 * sps, step = sps / kStepsPerSymbol;
    g.first = (int)(kLowHz * nfft / kRate);
    g.bins = (int)(kHighHz * nfft / kRate) - g.first + 1;
    g.rows = std::max(0, (n - sps) / step + 1);
    g.p.resize((size_t)g.rows * (size_t)g.bins);
    kiss_fft_cfg cfg = kiss_fft_alloc(nfft, 0, nullptr, nullptr);
    std::vector<cfl> in((size_t)nfft), out((size_t)nfft);
    // the audio is real: two rows fit into one transform
    for (int r = 0; r < g.rows; r += 2) {
        const float *a = x + r * step, *b = r + 1 < g.rows ? a + step : nullptr;
        for (int i = 0; i < sps; i++) in[(size_t)i] = cfl(a[i], b ? b[i] : 0.f);
        kiss_fft(cfg, reinterpret_cast<const kiss_fft_cpx*>(in.data()), reinterpret_cast<kiss_fft_cpx*>(out.data()));
        for (int k = 0; k < g.bins; k++) {
            const cfl u = out[(size_t)(g.first + k)], v = std::conj(out[(size_t)(nfft - g.first - k)]);
            g.p[(size_t)r * (size_t)g.bins + (size_t)k] = std::norm(u + v) / 4;
            if (b) g.p[(size_t)(r + 1) * (size_t)g.bins + (size_t)k] = std::norm(u - v) / 4;
        }
    }
    free(cfg);
    // The noise around a bin: the lower quarter of the mean powers within 150 Hz (at least 10 tones). A receiver filter is
    // not flat, and stations fill part of the band.
    std::vector<float> mean((size_t)g.bins, 0.f);
    for (int r = 0; r < g.rows; r++)
        for (int k = 0; k < g.bins; k++) mean[(size_t)k] += g.at(r, k);
    for (float& m : mean) m /= (float)std::max(g.rows, 1);
    g.noise.resize((size_t)g.bins);
    const int around = std::max(20, (int)(150.f * (float)nfft / kRate));
    std::vector<float> part;
    for (int k = 0; k < g.bins; k += 4) {
        part.assign(mean.begin() + std::max(0, k - around), mean.begin() + std::min(g.bins, k + around + 1));
        auto q = part.begin() + (long)(part.size() / 4);
        std::nth_element(part.begin(), q, part.end());
        for (int j = k; j < std::min(k + 4, g.bins); j++) g.noise[(size_t)j] = std::max(*q, 1e-20f);
    }
    return g;
}

struct Candidate {
    float sync;
    int row, bin;
};

// Where the three Costas arrays stand out: mean power of their tones over the noise.
std::vector<Candidate> search(const Grid& g, const int (*costas)[7]) {
    std::vector<Candidate> best;
    const int lastRow = g.rows - (kSymbols - 1) * kStepsPerSymbol;
    for (int k = 0; k + 14 < g.bins; k++) {
        Candidate c{0, 0, k};
        for (int r = 0; r < lastRow; r++) {
            float s = 0;
            for (int a = 0; a < 3; a++)
                for (int i = 0; i < 7; i++) {
                    // one strong burst is no array: the more a tone stands out, the less more of it counts
                    const float v = g.at(r + (kSyncAt[a] + i) * kStepsPerSymbol, k + 2 * costas[a][i]) / g.noise[(size_t)k];
                    s += v / (1 + v / 30);
                }
            if (s > c.sync) c = {s, r, k};
        }
        c.sync /= 21;
        if (c.sync >= kMinSync) best.push_back(c);
    }
    // the bins beside a signal see it too: keep the peaks
    std::vector<Candidate> peaks;
    for (size_t i = 0; i < best.size(); i++) {
        bool peak = true;
        for (size_t j = i > 0 ? i - 1 : 0; j < std::min(best.size(), i + 2); j++)
            if (j != i && std::abs(best[j].bin - best[i].bin) == 1 && (best[j].sync > best[i].sync || (best[j].sync == best[i].sync && j < i))) peak = false;
        if (peak) peaks.push_back(best[i]);
    }
    std::sort(peaks.begin(), peaks.end(), [](const Candidate& a, const Candidate& b) { return a.sync > b.sync; });
    if (peaks.size() > (size_t)kMaxCandidates) peaks.resize((size_t)kMaxCandidates);
    return peaks;
}

// Sum-product decoder: true when all checks hold; the message comes out of [llr] (positive: 1).
bool ldpc(const float* llr, Info& info, int& errors) {
    static const auto kBitsOf = [] {
        std::array<std::vector<uint8_t>, kChecks> v;
        for (int b = 0; b < kBits; b++)
            for (int j = 0; j < 3; j++) v[kCheckOfBit[b][j]].push_back((uint8_t)b);
        return v;
    }();
    static thread_local float toBit[kBits][3];
    memset(toBit, 0, sizeof toBit);
    uint8_t hard[kBits];
    int lastBad = kChecks, stuck = 0;
    for (int iter = 0; iter <= 40; iter++) {
        float total[kBits];
        for (int b = 0; b < kBits; b++) {
            total[b] = llr[b] + toBit[b][0] + toBit[b][1] + toBit[b][2];
            hard[b] = total[b] > 0;
        }
        int bad = 0;
        for (const auto& bits : kBitsOf) {
            int p = 0;
            for (uint8_t b : bits) p ^= hard[b];
            bad += p;
        }
        if (bad == 0) {
            errors = 0;
            for (int b = 0; b < kBits; b++) errors += hard[b] != (llr[b] > 0);
            for (int i = 0; i < kInfo; i++) info[(size_t)i] = hard[kOrder[kChecks + i]];
            return true;
        }
        // noise never settles: give up early
        stuck = bad < lastBad ? 0 : stuck + 1;
        lastBad = bad;
        if (stuck >= 5 && iter >= 10 && bad > 15) return false;
        for (int m = 0; m < kChecks; m++) {
            const auto& bits = kBitsOf[(size_t)m];
            float t[8];
            int slot[8];
            const int n = (int)bits.size();
            for (int i = 0; i < n; i++) {
                const int b = bits[(size_t)i];
                slot[i] = kCheckOfBit[b][0] == m ? 0 : kCheckOfBit[b][1] == m ? 1 : 2;
                t[i] = std::tanh(-(total[b] - toBit[b][slot[i]]) / 2);
            }
            for (int i = 0; i < n; i++) {
                float prod = 1;
                for (int j = 0; j < n; j++) if (j != i) prod *= t[j];
                toBit[bits[(size_t)i]][slot[i]] = -2 * std::atanh(std::clamp(prod, -0.999999f, 0.999999f));
            }
        }
    }
    return false;
}

// CRC-12 over the 75 bits of the message, filled up to 88.
bool crcOk(const Info& info) {
    unsigned reg = 0;
    for (int i = 0; i < 88; i++) {
        reg = (reg << 1) | (i < 75 ? (unsigned)info[(size_t)i] : 0u);
        if (reg & 0x1000) reg ^= 0x1C06;
    }
    unsigned sent = 0;
    for (int i = 75; i < kInfo; i++) sent = (sent << 1) | (unsigned)info[(size_t)i];
    return (reg ^ 42) == sent;
}

// The slot as one spectrum, from which a candidate's few tones are cut out at a low sample rate.
struct Mixer {
    int n, sps, sub;             // samples of the slot, per symbol, of the slot at the low rate
    std::vector<cfl> spec;
    Mixer(const float* x, int n_, int sps_) : n(n_), sps(sps_), sub((int)((long)n_ * kSub / sps_)) {
        std::vector<cfl> in((size_t)n);
        for (int i = 0; i < n; i++) in[(size_t)i] = x[i];
        fft(n, false, in, spec);
    }
    // The tones from f0 Hz up, tone 0 at 0 Hz; kSub samples per symbol.
    void cut(double f0, std::vector<cfl>& out) const {
        const double binHz = (double)kRate / n, tone = (double)kRate / sps;
        const int at = (int)std::lround(f0 / binHz), lo = (int)(-1.5 * tone / binHz), hi = (int)(8.5 * tone / binHz), taper = (int)(tone / binHz);
        std::vector<cfl> part((size_t)sub);
        for (int k = lo; k <= hi; k++) {
            if (at + k < 0 || at + k > n / 2) continue;
            const int edge = std::min(k - lo, hi - k);
            const float w = edge < taper ? 0.5f - 0.5f * std::cos((float)M_PI * (float)edge / (float)taper) : 1.f;
            part[(size_t)((k + sub) % sub)] = spec[(size_t)(at + k)] * w;
        }
        fft(sub, true, part, out);
    }
};

// Spectrum of one symbol at the eight tones, shifted by [df] tones.
void symbol(const std::vector<cfl>& x, int at, double df, const std::array<cfl, kSub>& twiddle, cfl* s) {
    std::array<cfl, kSub> v{};
    const cfl w = std::polar(1.f, (float)(-2 * M_PI * df / kSub));
    cfl rot = 1;
    for (int i = 0; i < kSub; i++, rot *= w)
        if (at + i >= 0 && at + i < (int)x.size()) v[(size_t)i] = x[(size_t)(at + i)] * rot;
    for (int t = 0; t < 8; t++) {
        cfl a = 0;
        for (int i = 0; i < kSub; i++) a += v[(size_t)i] * twiddle[(size_t)((i * t) % kSub)];
        s[t] = a;
    }
}

float costasPower(const std::vector<cfl>& x, int at, double df, const int (*costas)[7]) {
    float sum = 0;
    for (int a = 0; a < 3; a++)
        for (int i = 0; i < 7; i++) {
            const cfl w = std::polar(1.f, (float)(-2 * M_PI * (costas[a][i] + df) / kSub));
            const int p = at + (kSyncAt[a] + i) * kSub;
            cfl acc = 0, rot = 1;
            for (int j = 0; j < kSub; j++, rot *= w)
                if (p + j >= 0 && p + j < (int)x.size()) acc += x[(size_t)(p + j)] * rot;
            sum += std::norm(acc);
        }
    return sum;
}

// Soft bits from [group] symbols taken together: the tones keep their phase from one symbol to the next.
void softBits(const cfl (*s)[8], int group, float* llr) {
    for (int half = 0; half < 2; half++) {
        const int base = half ? 43 : 7;
        for (int k = 0; k < 29; k += group) {
            const int n = std::min(group, 29 - k), combos = 1 << (3 * n);
            float one[9], zero[9];
            std::fill(one, one + 9, -1.f);
            std::fill(zero, zero + 9, -1.f);
            for (int c = 0; c < combos; c++) {
                cfl sum = 0;
                for (int j = 0; j < n; j++) sum += s[base + k + j][(c >> (3 * (n - 1 - j))) & 7];
                const float m = std::abs(sum);
                for (int b = 0; b < 3 * n; b++) {
                    float& best = (c >> (3 * n - 1 - b)) & 1 ? one[b] : zero[b];
                    if (m > best) best = m;
                }
            }
            for (int b = 0; b < 3 * n; b++) llr[(half * 29 + k) * 3 + b] = one[b] - zero[b];
        }
    }
    float sum = 0, sq = 0;
    for (int i = 0; i < kBits; i++) sum += llr[i], sq += llr[i] * llr[i];
    const float var = sq / kBits - (sum / kBits) * (sum / kBits), scale = 2.83f / std::sqrt(std::max(var, 1e-20f));
    for (int i = 0; i < kBits; i++) llr[i] *= scale;
}

// The tones a message is sent with.
void encode(const Info& info, const int (*costas)[7], int* tones) {
    // The parity bits follow from the checks: each of these has to come out even. Solved once for all messages.
    static const auto kParity = [] {
        // row: 87 parity bits | 87 message bits
        std::vector<std::bitset<kBits>> m((size_t)kChecks);
        int place[kBits];
        for (int i = 0; i < kBits; i++) place[kOrder[i]] = i;
        for (int b = 0; b < kBits; b++)
            for (int j = 0; j < 3; j++) m[kCheckOfBit[b][j]].flip((size_t)place[b]);
        for (int c = 0; c < kChecks; c++) {
            int r = c;
            while (r < kChecks - 1 && !m[(size_t)r][(size_t)c]) r++;
            std::swap(m[(size_t)r], m[(size_t)c]);
            for (int q = 0; q < kChecks; q++) if (q != c && m[(size_t)q][(size_t)c]) m[(size_t)q] ^= m[(size_t)c];
        }
        std::array<Info, kChecks> gen;
        for (int r = 0; r < kChecks; r++) for (int i = 0; i < kInfo; i++) gen[(size_t)r][(size_t)i] = m[(size_t)r][(size_t)(kChecks + i)];
        return gen;
    }();
    uint8_t code[kBits];
    for (int i = 0; i < kChecks; i++) code[kOrder[i]] = (kParity[(size_t)i] & info).count() & 1;
    for (int i = 0; i < kInfo; i++) code[kOrder[kChecks + i]] = info[(size_t)i];
    for (int a = 0; a < 3; a++) for (int i = 0; i < 7; i++) tones[kSyncAt[a] + i] = costas[a][i];
    for (int j = 0; j < 58; j++) tones[j < 29 ? 7 + j : 14 + j] = code[3 * j] * 4 + code[3 * j + 1] * 2 + code[3 * j + 2];
}
}  // namespace

std::vector<Decode> decode(const Speed& speed, const float* audio, size_t size) {
    std::vector<Decode> out;
    const int n = (int)size, sps = speed.symbol;
    if (n < sps * kSymbols) return out;
    const int(*costas)[7] = kCostas[speed.id == 0 ? 0 : 1];
    const Grid g = spectrogram(audio, n, sps);
    const std::vector<Candidate> cands = search(g, costas);
    if (cands.empty()) return out;
    const Mixer mix(audio, n, sps);
    const double tone = (double)kRate / sps;
    std::array<cfl, kSub> twiddle;
    for (int i = 0; i < kSub; i++) twiddle[(size_t)i] = std::polar(1.f, (float)(-2 * M_PI * i / kSub));
    std::vector<cfl> x;
    std::vector<Info> seen;
    for (const Candidate& c : cands) {
        const double f0 = (g.first + c.bin) * tone / 2;
        mix.cut(f0, x);
        // exact place: the grid is off by up to an eighth of a symbol and a quarter of a tone
        const int start = c.row * kSub / kStepsPerSymbol;
        int at = start;
        double df = 0;
        float best = -1;
        for (int d = -6; d <= 6; d += 2)
            for (int q = -3; q <= 3; q++) {
                const float p = costasPower(x, start + d, q * 0.1, costas);
                if (p > best) best = p, at = start + d, df = q * 0.1;
            }
        const int at0 = at;
        const double df0 = df;
        for (int d = -1; d <= 1; d++)
            for (int q = -2; q <= 2; q++) {
                const float p = costasPower(x, at0 + d, df0 + q * 0.03, costas);
                if (p > best) best = p, at = at0 + d, df = df0 + q * 0.03;
            }
        cfl s[kSymbols][8];
        for (int i = 0; i < kSymbols; i++) symbol(x, at + i * kSub, df, twiddle, s[i]);
        // no array here after all: chance hits show a handful of its tones
        int hits = 0;
        for (int a = 0; a < 3; a++)
            for (int i = 0; i < 7; i++) {
                const cfl* v = s[kSyncAt[a] + i];
                int top = 0;
                for (int t = 1; t < 8; t++) if (std::norm(v[t]) > std::norm(v[top])) top = t;
                hits += top == costas[a][i];
            }
        if (hits < 7) continue;
        Info info;
        bool ok = false;
        for (int group = 1; group <= 3 && !ok; group++) {
            float llr[kBits];
            int errors = 0;
            softBits(s, group, llr);
            ok = ldpc(llr, info, errors) && errors <= kMaxErrors && crcOk(info);
        }
        if (!ok || std::find(seen.begin(), seen.end(), info) != seen.end()) continue;
        seen.push_back(info);
        int tones[kSymbols];
        encode(info, costas, tones);
        Decode d;
        double sig = 0;
        for (int i = 0; i < kSymbols; i++) sig += std::norm(s[i][tones[i]]);
        // to the scale of the spectrogram: kSub samples stand for a symbol, and the inverse transform did not divide by n
        sig = sig / kSymbols * ((double)sps / kSub / n) * ((double)sps / kSub / n);
        const double noise = g.noise[(size_t)c.bin];
        d.snr = (float)std::clamp(10 * std::log10(std::max(sig / noise - 1, 1e-3) * tone / 2500), -35.0, 60.0);
        d.freq = (float)(f0 + df * tone);
        d.dt = (float)((double)at / kSub * sps / kRate - (kLeadMs + speed.startMs) / 1000.0);
        d.bits = info[72] * 4 + info[73] * 2 + info[74];
        for (int i = 0; i < 12; i++) {
            int v = 0;
            for (int b = 0; b < 6; b++) v = 2 * v + info[(size_t)(6 * i + b)];
            d.frame += "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-+"[v];
        }
        out.push_back(d);
    }
    return out;
}
}  // namespace js8
