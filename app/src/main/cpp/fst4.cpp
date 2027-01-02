// SPDX-License-Identifier: GPL-3.0-or-later
// FST4 / FST4W decoder after WSJT-X, see fst4.h.
#include "fst4.h"
#include "fst4_tables.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <memory>

// ft8_lib's KISS FFT, under the names its copy is built with (CMakeLists.txt)
#define kiss_fft ft8_kiss_fft
#define kiss_fft_alloc ft8_kiss_fft_alloc
extern "C" {
#include <fft/kiss_fft.h>
}

namespace fst4 {
namespace {

// nfft2 leaves out up to two seconds at the end of the slot, where nothing is sent any more, for a length that
// the transform likes.
constexpr Period kPeriods[] = {
    {15, 720, 18, 10000}, {30, 1680, 42, 8568}, {60, 3888, 108, 6480}, {120, 8200, 205, 6912},
    {300, 21504, 512, 7020}, {900, 66560, 1664, 6480}, {1800, 134400, 3360, 6426},
};
constexpr uint8_t kSync1[8] = {0, 1, 3, 2, 1, 0, 2, 3}, kSync2[8] = {2, 3, 1, 0, 3, 2, 0, 1};
constexpr int kSyncAt[5] = {0, 38, 76, 114, 152}, kGray[4] = {0, 1, 3, 2};
// the 77 bits of FST4 are sent with this pattern on top
constexpr uint8_t kScramble[77] = {0, 1, 0, 0, 1, 0, 1, 0, 0, 1, 0, 1, 1, 1, 1, 0, 1, 0, 0, 0, 1, 0, 0, 1, 1, 0, 1, 1, 0,
                                   1, 0, 0, 1, 0, 1, 1, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 0, 0, 1, 1, 1, 1, 0, 0, 1, 0, 1,
                                   0, 1, 0, 1, 0, 1, 1, 0, 1, 1, 1, 1, 1, 0, 0, 0, 1, 0, 1};
constexpr int kCqBit = 26;  // "CQ" as the first callsign: 29 bits, this one set
constexpr int kMaxCandidates = 200;

struct Fft {
    kiss_fft_cfg cfg;
    Fft(int n, bool inverse) : cfg(kiss_fft_alloc(n, inverse, nullptr, nullptr)) {}
    ~Fft() { free(cfg); }
    Fft(const Fft&) = delete;
    Fft& operator=(const Fft&) = delete;
    void run(const cf* in, cf* out) { kiss_fft(cfg, reinterpret_cast<const kiss_fft_cpx*>(in), reinterpret_cast<kiss_fft_cpx*>(out)); }
};

// ---- the two codes

struct Word {
    std::array<uint64_t, 4> v{};
    bool operator[](int i) const { return v[(size_t)i >> 6] >> (i & 63) & 1; }
    void flip(int i) { v[(size_t)i >> 6] ^= 1ull << (i & 63); }
    Word& operator^=(const Word& o) {
        for (size_t i = 0; i < 4; i++) v[i] ^= o.v[i];
        return *this;
    }
};

// CRC with the polynomial 0x100065b over the first [n] bits.
uint32_t crc24(const Word& w, int n) {
    uint32_t r = 0;
    for (int i = 0; i < n + 24; i++) {
        r = r << 1 | (uint32_t)(i < n && w[i]);
        if (r & 1u << 24) r ^= 0x100065bu;
    }
    return r;
}

struct Code {
    int info, payload, checks;  // bits of message plus CRC, of the message alone, parity checks
    const uint8_t (*of)[3];     // the checks of each bit
    std::vector<std::vector<int>> bits;  // the bits of each check
    std::vector<Word> rows;              // codeword of each single information bit

    Code(int k, int m, const char* const* parity, const uint8_t (*c)[3]) : info(k), payload(m), checks(kBits - k), of(c), bits((size_t)checks), rows((size_t)k) {
        for (int i = 0; i < kBits; i++) for (int j = 0; j < 3; j++) bits[c[i][j]].push_back(i);
        for (int i = 0; i < k; i++) {
            rows[(size_t)i].flip(i);
            for (int p = 0; p < checks; p++) {
                const char h = parity[p][i / 4];
                const int nibble = h <= '9' ? h - '0' : h - 'a' + 10;
                if (nibble >> (3 - i % 4) & 1) rows[(size_t)i].flip(k + p);
            }
        }
    }
    Word encode(const Word& message) const {  // message plus CRC -> codeword
        Word w;
        for (int i = 0; i < info; i++) if (message[i]) w ^= rows[(size_t)i];
        return w;
    }
    Word withCrc(const Word& message) const {
        Word m = message;
        const uint32_t c = crc24(m, payload);
        for (int i = 0; i < 24; i++) if (c >> (23 - i) & 1) m.flip(payload + i);
        return m;
    }
    bool crcOk(const Word& w) const {
        uint32_t c = 0;
        for (int i = 0; i < 24; i++) c = c << 1 | (uint32_t)w[payload + i];
        return c == crc24(w, payload);
    }
};

const Code& code(bool w) {
    static const Code fst4(101, 77, kParity101, kChecks101), fst4w(74, 50, kParity74, kChecks74);
    return w ? fst4w : fst4;
}

typedef std::array<float, kBits> Llr;  // positive: bit set

// Ordered statistics decoding: the [k] most reliable independent bits are taken as received, then with up to
// [order] of them flipped; the codeword nearest to [llr] wins. Of the CRC, [k] - payload bits are left to tell
// right from wrong, the others belong to the code. False: the CRC of the winner is wrong.
class Osd {
public:
    Osd(const Code& c, int k, int order, int bases) : code_(c), k_(k), order_(order), bases_(bases), gen_((size_t)k) {
        for (int i = 0; i < k; i++) {
            Word m;
            m.flip(i);
            if (i < c.payload) {
                m = c.withCrc(m);
                // CRC bits below k are free bits of their own
                for (int j = c.payload; j < k; j++) if (m[j]) m.flip(j);
            }
            gen_[(size_t)i] = c.encode(m);
        }
    }

    bool decode(const Llr& llr, const std::array<bool, kBits>* fixed, Word& out) const {
        for (int b = 0; b < bases_; b++) if (tryBasis(llr, fixed, b == 1, out) && (k_ == code_.payload || code_.crcOk(out))) return true;
        return false;
    }

private:
    const Code& code_;
    const int k_, order_, bases_;
    std::vector<Word> gen_;

    bool tryBasis(const Llr& llr, const std::array<bool, kBits>* fixed, bool second, Word& out) const {
        const int k = k_;
        std::array<int, kBits> at;
        for (int i = 0; i < kBits; i++) at[(size_t)i] = i;
        std::stable_sort(at.begin(), at.end(), [&](int a, int b) { return std::fabs(llr[(size_t)a]) > std::fabs(llr[(size_t)b]); });
        // the second basis exchanges the 20 weakest bits of the first one for the next 20
        if (second) std::swap_ranges(at.begin() + k - 20, at.begin() + k, at.begin() + k);
        std::vector<Word> g((size_t)k);
        for (int r = 0; r < k; r++) for (int i = 0; i < kBits; i++) if (gen_[(size_t)r][at[(size_t)i]]) g[(size_t)r].flip(i);
        // diagonal form; a column that depends on the ones before it goes behind the basis
        std::array<int, kBits> column;
        std::vector<int> skipped;
        int col = 0;
        for (int r = 0; r < k; r++, col++) {
            int p = r;
            for (;; col++) {
                if (col == kBits) return false;
                for (p = r; p < k && !g[(size_t)p][col];) p++;
                if (p < k) break;
                skipped.push_back(col);
            }
            std::swap(g[(size_t)p], g[(size_t)r]);
            for (int j = 0; j < k; j++) if (j != r && g[(size_t)j][col]) g[(size_t)j] ^= g[(size_t)r];
            column[(size_t)r] = col;
        }
        int n = k;
        for (int c : skipped) column[(size_t)n++] = c;
        for (; col < kBits; col++) column[(size_t)n++] = col;

        // parity part of each row in the new order, the most reliable 64 bits in a word of their own
        std::vector<Word> par((size_t)k);
        std::array<float, kBits> rel;
        Word hard, base;
        for (int i = 0; i < kBits; i++) {
            const int o = at[(size_t)column[(size_t)i]];
            rel[(size_t)i] = std::fabs(llr[(size_t)o]);
            if (llr[(size_t)o] >= 0) hard.flip(i);
        }
        for (int i = k; i < kBits; i++) {
            const int c = column[(size_t)i];
            for (int r = 0; r < k; r++) if (g[(size_t)r][c]) par[(size_t)r].flip(i - k);
            if (hard[i]) base.flip(i - k);
        }
        for (int r = 0; r < k; r++) if (hard[r]) base ^= par[(size_t)r];  // now: where the parity bits differ from what was received
        auto distance = [&](const Word& d) {
            float s = 0;
            for (size_t w = 0; w < 4; w++) for (uint64_t v = d.v[w]; v; v &= v - 1) s += rel[(size_t)k + w * 64 + (size_t)__builtin_ctzll(v)];
            return s;
        };
        float best = distance(base), sumK = 0, sumP = 0;
        for (int i = 0; i < k; i++) sumK += rel[(size_t)i];
        for (int i = k; i < kBits; i++) sumP += rel[(size_t)i];
        // more than this in the basis alone is not worth a look
        const float share = sumK / (sumK + 4 * sumP);
        std::array<int, 4> flips{}, bestFlips{};
        int bestN = 0;
        std::vector<uint8_t> locked((size_t)k, 0);
        if (fixed) for (int i = 0; i < k; i++) locked[(size_t)i] = (*fixed)[(size_t)at[(size_t)column[(size_t)i]]];
        auto look = [&](int depth, uint64_t v0, float cost) {
            if (__builtin_popcountll(v0) > 22) return;
            Word d = base;
            for (int i = 0; i < depth; i++) d ^= par[(size_t)flips[(size_t)i]];
            const float s = cost + distance(d);
            if (s < best) { best = s; bestFlips = flips; bestN = depth; }
        };
        std::function<void(int, int, int, uint64_t, float)> go = [&](int depth, int want, int from, uint64_t v0, float cost) {
            for (int i = from; i >= 0; i--) {
                const float c = cost + rel[(size_t)i];
                if (c > share * best) break;  // the ones before are no cheaper
                if (locked[(size_t)i]) continue;
                flips[(size_t)depth] = i;
                const uint64_t v = v0 ^ par[(size_t)i].v[0];
                if (depth + 1 == want) look(want, v, c); else go(depth + 1, want, i - 1, v, c);
            }
        };
        for (int o = 1; o <= order_; o++) go(0, o, k - 1, base.v[0], 0);
        for (int i = 0; i < bestN; i++) { base ^= par[(size_t)bestFlips[(size_t)i]]; hard.flip(bestFlips[(size_t)i]); }
        out = Word();
        for (int i = 0; i < k; i++) if (hard[i]) out.flip(at[(size_t)column[(size_t)i]]);
        for (int i = k; i < kBits; i++) if (hard[i] != base[i - k]) out.flip(at[(size_t)column[(size_t)i]]);
        return true;
    }
};

// Belief propagation; when it finds no codeword, ordered statistics on the sums of its first [sums] steps.
bool decodeWord(const Code& c, const Osd& osd, int maxIter, int sums, const Llr& llr, const std::array<bool, kBits>* fixed, Word& out) {
    float tov[kBits][3] = {};
    std::array<Llr, 2> saved{};
    Llr z{}, sum{};
    int worse = 0, last = 0;
    std::vector<std::array<float, 6>> t((size_t)c.checks);
    for (int iter = 0; iter <= maxIter; iter++) {
        for (size_t i = 0; i < kBits; i++) {
            z[i] = llr[i] + (fixed && (*fixed)[i] ? 0.f : tov[i][0] + tov[i][1] + tov[i][2]);
            sum[i] += z[i];
        }
        if (iter > 0 && iter <= sums) saved[(size_t)iter - 1] = sum;
        int bad = 0;
        for (const auto& b : c.bits) {
            int s = 0;
            for (int i : b) s ^= z[(size_t)i] > 0;
            bad += s;
        }
        if (bad == 0) {
            Word w;
            for (int i = 0; i < kBits; i++) if (z[(size_t)i] > 0) w.flip(i);
            if (c.crcOk(w)) { out = w; return w.v != std::array<uint64_t, 4>{}; }
        }
        if (iter > 0) {
            worse = bad < last ? 0 : worse + 1;
            if (worse >= 5 && iter >= 10 && bad > 15) break;
        }
        last = bad;
        for (size_t m = 0; m < c.bits.size(); m++) {
            const auto& b = c.bits[m];
            for (size_t i = 0; i < b.size(); i++) {
                const size_t bit = (size_t)b[i];
                float v = z[bit];
                for (size_t j = 0; j < 3; j++) if (c.of[bit][j] == m) v -= tov[bit][j];
                t[m][i] = std::tanh(-v / 2);
            }
            for (size_t i = 0; i < b.size(); i++) {
                float p = 1;
                for (size_t j = 0; j < b.size(); j++) if (j != i) p *= t[m][j];
                const float y = 2 * std::atanh(std::clamp(-p, -0.9999999f, 0.9999999f));
                for (size_t j = 0; j < 3; j++) if (c.of[b[i]][j] == m) tov[b[i]][j] = y;
            }
        }
    }
    for (int i = 0; i < sums; i++) if (osd.decode(saved[(size_t)i], fixed, out) && out.v != std::array<uint64_t, 4>{}) return true;
    return false;
}

// ---- finding the signals

struct Candidate {
    double freq;    // middle of the four tones, Hz from the centre of the front end
    float noise;    // power of the noise in one bin of the big transform
    int start = 0;  // first sample at the rate of one signal
    float sync = 0;
};

// The slot's big transform, frequencies from the centre, both sides.
struct Spectrum {
    std::vector<cf> x;
    double df;
    cf at(long k) const {
        const long n = (long)x.size();
        return x[(size_t)(((k % n) + n) % n)];
    }
};

std::vector<Candidate> candidates(const Spectrum& sp, double half, double baud, float minSync) {
    const double step = baud / 2;
    const int ib = (int)(half / step), n = 2 * ib + 1, ndh = (int)(step / sp.df) / 2;
    std::vector<float> s((size_t)n), s2((size_t)n, 0.f), base((size_t)n, 0.f);
    for (int i = 0; i < n; i++) {
        const long k0 = std::lround((i - ib) * step / sp.df);
        for (long k = k0 - ndh; k <= k0 + ndh; k++) s[(size_t)i] += std::norm(sp.at(k));
    }
    for (int i = 3; i < n - 3; i++) s2[(size_t)i] = s[(size_t)i - 3] + s[(size_t)i - 1] + s[(size_t)i + 1] + s[(size_t)i + 3];
    // Noise around each place, from the level a tenth of the neighbours stay below: signals may fill most of the
    // range. WSJT-X lays a parabola through all of it; here the edge of the receiver's filter lies inside.
    const int around = std::max(40, std::min(ib / 8, 200)), every = around / 8;
    std::vector<float> part;
    const float mean = 4 / (1 - 1.28f / std::sqrt((float)(2 * ndh + 1)));  // of four such sums, from the tenth of one
    float before = 0;
    for (int i = 3; i < n - 3 + every; i += every) {
        const int lo = std::max(3, i - around), hi = std::min(n - 3, i + around);
        if (hi - lo < 10) break;
        part.assign(s.begin() + lo, s.begin() + hi);
        std::nth_element(part.begin(), part.begin() + (long)(part.size() / 10), part.end());
        const float now = part[part.size() / 10] * mean;
        for (int j = i == 3 ? 3 : i - every; j <= i && j < n; j++) base[(size_t)j] = i == 3 ? now : before + (now - before) * (float)(j - i + every) / (float)every;
        before = now;
    }
    std::vector<Candidate> out;
    std::vector<float> r((size_t)n, 0.f);
    for (int i = 3; i < n - 3; i++) if (base[(size_t)i] > 0) r[(size_t)i] = s2[(size_t)i] / base[(size_t)i];
    static const float model[7] = {0.25f, 0.5f, 0.75f, 1, 0.75f, 0.5f, 0.25f};
    while (out.size() < kMaxCandidates) {
        const int p = (int)(std::max_element(r.begin(), r.end()) - r.begin());
        const float v = r[(size_t)p];
        if (v < minSync) break;
        for (int i = -3; i <= 3; i++) {
            const int k = p + 2 * i;
            if (k >= 0 && k < n) r[(size_t)k] = std::max(0.f, r[(size_t)k] - 0.9f * v * model[i + 3]);
        }
        out.push_back({(p - ib) * step, base[(size_t)p] / (float)(4 * (2 * ndh + 1))});
    }
    return out;
}

// One signal alone: the bins around [freq], back in time at 12000 / ndown samples/s.
void extract(const Spectrum& sp, Fft& ifft, int nfft2, double freq, double baud, std::vector<cf>& bins, std::vector<cf>& c2) {
    const long k0 = std::lround(freq / sp.df), w = std::lround((freq + 2.6 * baud) / sp.df) - k0 + 1;
    std::fill(bins.begin(), bins.end(), cf(0, 0));
    bins[0] = sp.at(k0);
    for (long i = 1; i <= w; i++) {
        bins[(size_t)i] = sp.at(k0 + i);
        bins[(size_t)(nfft2 - i)] = sp.at(k0 - i);
    }
    ifft.run(bins.data(), c2.data());
}

// Start and frequency of the best match of the five sync groups, each taken as one coherent piece. The signal
// fills half of the band of c2, so every fourth sample (ten per symbol) holds all of it.
class SyncSearch {
public:
    SyncSearch(int nss, double fs2) : nss_(nss), fs2_(fs2), n_(2 * nss), ref_(2, std::vector<cf>((size_t)n_)), tw_(ref_) {
        for (int g = 0; g < 2; g++) {
            double ph = 0;
            for (int i = 0; i < 8 * nss; i++) {
                if (i % 4 == 0) ref_[(size_t)g][(size_t)i / 4] = std::polar(1.f, (float)-ph);
                ph = std::fmod(ph + 2 * M_PI * ((g ? kSync2 : kSync1)[i / nss] - 1.5) / nss, 2 * M_PI);
            }
        }
    }
    void run(const std::vector<cf>& c2, Candidate& c) {
        const double baud = fs2_ / nss_;
        double f = 0;
        int start = 0;
        float best = -1;
        const int last = (int)(3 * fs2_);
        for (int i = -12; i <= 12; i++) scan(c2, 0.1 * baud * i, 0, last, 4, f, start, best);
        const double f0 = f;
        const int s0 = start;
        for (int i = -7; i <= 7; i++) scan(c2, f0 + 0.02 * baud * i, std::max(0, s0 - 4), s0 + 4, 1, f, start, best);
        c.freq += f;
        c.start = start;
        c.sync = best;
    }

private:
    const int nss_;
    const double fs2_;
    const int n_;
    std::vector<std::vector<cf>> ref_, tw_;

    void scan(const std::vector<cf>& c2, double freq, int from, int to, int step, double& bestF, int& bestS, float& best) {
        for (int i = 0; i < n_; i++) {
            const cf r = std::polar(1.f, (float)std::fmod(-2 * M_PI * freq * 4 * i / fs2_, 2 * M_PI));
            tw_[0][(size_t)i] = ref_[0][(size_t)i] * r;
            tw_[1][(size_t)i] = ref_[1][(size_t)i] * r;
        }
        for (int s = from; s <= to; s += step) {
            float sum = 0;
            for (int g = 0; g < 5; g++) {
                const size_t at = (size_t)(s + kSyncAt[g] * nss_);
                if (at + 8 * (size_t)nss_ > c2.size()) continue;
                const float* x = reinterpret_cast<const float*>(c2.data() + at);
                const float* t = reinterpret_cast<const float*>(tw_[g % 2].data());
                float re = 0, im = 0;
                for (int i = 0; i < n_; i++) {
                    re += x[8 * i] * t[2 * i] - x[8 * i + 1] * t[2 * i + 1];
                    im += x[8 * i] * t[2 * i + 1] + x[8 * i + 1] * t[2 * i];
                }
                sum += std::sqrt(re * re + im * im);
            }
            if (sum > best) { best = sum; bestF = freq; bestS = s; }
        }
    }
};

// ---- from the tones to soft bits

struct Metrics {
    std::array<Llr, 4> llr;         // from blocks of 1, 2, 4 and 8 symbols
    float power[kSymbols][4];       // of each tone
};

void normalize(float* m, int n) {
    double a = 0, b = 0;
    for (int i = 0; i < n; i++) { a += m[i]; b += (double)m[i] * m[i]; }
    a /= n; b /= n;
    const double v = b - a * a, s = 2.83 / std::sqrt(std::max(v > 0 ? v : b, 1e-30));
    for (int i = 0; i < n; i++) m[i] *= (float)s;
}

// False: too few of the sync symbols are what they should be.
bool metrics(const cf* x, int nss, const std::vector<cf>& tones, Metrics& out) {
    static thread_local cf cs[kSymbols][4];
    for (int k = 0; k < kSymbols; k++) for (int t = 0; t < 4; t++) {
        cf z(0, 0);
        const cf* r = tones.data() + t * nss;
        for (int i = 0; i < nss; i++) z += x[k * nss + i] * r[i];
        cs[k][t] = z;
        out.power[k][t] = std::norm(z);
    }
    auto syncTone = [](int k) {
        const int g = k / 38, i = k % 38;
        return i < 8 ? (g % 2 ? kSync2 : kSync1)[i] : -1;
    };
    int right = 0;
    for (int k = 0; k < kSymbols; k++) if (syncTone(k) >= 0) right += std::max_element(out.power[k], out.power[k] + 4) - out.power[k] == syncTone(k);
    if (right < 16) return false;
    static thread_local float bm[4][2 * kSymbols];
    static thread_local cf c1[kSymbols][4];  // in the order of the bits
    for (int k = 0; k < kSymbols; k++) {
        float a[4];
        for (int b = 0; b < 4; b++) { c1[k][b] = cs[k][kGray[b]]; a[b] = std::abs(c1[k][b]); }
        bm[0][2 * k] = std::max(a[2], a[3]) - std::max(a[0], a[1]);
        bm[0][2 * k + 1] = std::max(a[1], a[3]) - std::max(a[0], a[2]);
    }
    // the same by single bits
    right = 0;
    for (int k = 0; k < kSymbols; k++) {
        const int t = syncTone(k);
        if (t < 0) continue;
        const int b = kGray[t];
        right += (bm[0][2 * k] >= 0) == (b >> 1) && true;
        right += (bm[0][2 * k + 1] >= 0) == (b & 1) && true;
    }
    if (right < 46) return false;

    // Blocks of n symbols from two halves: the phase goes on, half a turn further after an odd number of
    // symbols. The best sum for each value of a half gives the bits of that half.
    auto bitsOf = [](const float* best, int bits, float* m) {
        for (int b = 0; b < bits; b++) {
            float one = 0, zero = 0;
            for (int v = 0; v < 1 << bits; v++) { float& o = v >> (bits - 1 - b) & 1 ? one : zero; o = std::max(o, best[v]); }
            m[b] = one - zero;
        }
    };
    static thread_local cf c2[80][16], c4[40][256];
    auto combine = [&](const cf* a, const cf* b, int bits, float sign, cf* sum, float* m) {
        const int n = 1 << bits;
        static thread_local float ra[256], rb[256];
        std::fill(ra, ra + n, 0.f);
        std::fill(rb, rb + n, 0.f);
        const float* pb = reinterpret_cast<const float*>(b);
        for (int i = 0; i < n; i++) {
            const float re = a[i].real(), im = a[i].imag();
            float top = 0;
            for (int j = 0; j < n; j++) {
                const float x0 = re + sign * pb[2 * j], y0 = im + sign * pb[2 * j + 1], p = x0 * x0 + y0 * y0;
                rb[j] = std::max(rb[j], p);
                top = std::max(top, p);
            }
            if (sum) for (int j = 0; j < n; j++) sum[i * n + j] = a[i] + sign * b[j];
            ra[i] = top;
        }
        for (int i = 0; i < n; i++) { ra[i] = std::sqrt(ra[i]); rb[i] = std::sqrt(rb[i]); }
        bitsOf(ra, bits, m);
        bitsOf(rb, bits, m + bits);
    };
    for (int k = 0; k < 80; k++) combine(c1[2 * k], c1[2 * k + 1], 2, -1, c2[k], bm[1] + 4 * k);
    for (int k = 0; k < 40; k++) combine(c2[2 * k], c2[2 * k + 1], 4, 1, c4[k], bm[2] + 8 * k);
    for (int k = 0; k < 20; k++) combine(c4[2 * k], c4[2 * k + 1], 8, 1, nullptr, bm[3] + 16 * k);
    for (int m = 0; m < 4; m++) {
        normalize(bm[m], 2 * kSymbols);
        for (int g = 0; g < 4; g++) std::copy(bm[m] + 16 + 76 * g, bm[m] + 76 + 76 * g, out.llr[(size_t)m].begin() + 60 * g);
    }
    return true;
}

void tonesOf(const Word& w, uint8_t* tones) {
    int d = 0;
    for (int k = 0; k < kSymbols; k++) {
        const int g = k / 38, i = k % 38;
        if (i < 8) tones[k] = (g % 2 ? kSync2 : kSync1)[i];
        else { tones[k] = (uint8_t)kGray[w[2 * d] * 2 + w[2 * d + 1]]; d++; }
    }
}

const char kAlnum[] = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
uint32_t take(const uint8_t* bits, int from, int n) {
    uint32_t v = 0;
    for (int i = from; i < from + n; i++) v = v << 1 | (uint32_t)(bits[i / 8] >> (7 - i % 8) & 1);
    return v;
}
}  // namespace

const Period* period(int seconds, bool w) {
    for (const Period& p : kPeriods) if (p.seconds == seconds && (!w || seconds >= 120)) return &p;
    return nullptr;
}

void Front::init(int seconds, bool w) {
    // FST4W: 1380 to 1620 Hz (the stations keep to 1400 to 1600 like those of WSPR); FST4: 200 to 3000 Hz, from
    // 300 s on, where a slot is long and the signals a hair wide, 730 to 1970 Hz
    decim_ = w ? 32 : seconds >= 300 ? 8 : 4;
    centre_ = w ? 1500 : seconds >= 300 ? 1350 : 1600;
    half_ = w ? 120 : seconds >= 300 ? 620 : 1400;
    const int taps = decim_ == 4 ? 255 : 32 * decim_ - 1;
    dec_.init(decim_, taps, 6000.f / (float)decim_, 12000.f);
    delay_ = taps / 2 / 12000.0;
    osc_.resize(240);  // 50 Hz grid
    for (size_t i = 0; i < osc_.size(); i++) osc_[i] = std::polar(1.f, (float)std::fmod(-2 * M_PI * centre_ * (double)i / 12000, 2 * M_PI));
    at_ = 0;
}

size_t Front::process(const float* in, size_t n, cf* out) {
    if (tmp_.size() < n) tmp_.resize(n);
    for (size_t i = 0; i < n; i++) {
        tmp_[i] = in[i] * osc_[at_];
        if (++at_ == osc_.size()) at_ = 0;
    }
    return dec_.process(tmp_.data(), n, out);
}

std::vector<Decode> decode(std::vector<float>& slot, const Front& front, int seconds, bool w, const Unpack& unpack, std::vector<std::string>& heard) {
    std::vector<Decode> out;
    const Period* p = period(seconds, w);
    if (!p) return out;
    const int nfft = (int)((long)p->nfft2 * p->ndown / front.decim()), nss = p->nsps / p->ndown;
    const double fs2 = 12000.0 / p->ndown, baud = 12000.0 / p->nsps, nominal = seconds == 15 ? 0.5 : 1.0;
    slot.resize(2 * (size_t)nfft);
    Spectrum sp;
    sp.df = 12000.0 / ((double)p->nfft2 * p->ndown);
    sp.x.resize((size_t)nfft);
    Fft(nfft, false).run(reinterpret_cast<const cf*>(slot.data()), sp.x.data());
    std::vector<float>().swap(slot);

    std::vector<Candidate> cands = candidates(sp, front.halfWidth(), baud, seconds == 15 ? 1.15f : 1.2f);
    std::vector<cf> bins((size_t)p->nfft2), c2(bins.size());
    Fft ifft(p->nfft2, true);
    SyncSearch search(nss, fs2);
    for (Candidate& c : cands) {
        extract(sp, ifft, p->nfft2, c.freq, baud, bins, c2);
        search.run(c2, c);
    }
    std::vector<cf> tones((size_t)(4 * nss));
    for (int t = 0; t < 4; t++) for (int i = 0; i < nss; i++) tones[(size_t)(t * nss + i)] = std::polar(1.f, (float)(-2 * M_PI * (t - 1.5) * i / nss));

    const Code& cd = code(w);
    // Of the 24 bits of the CRC 14 (FST4W: 16) stay a check in the second stage, as in WSJT-X
    static const Osd osd101(code(false), 91, 3, 1), osd74(code(true), 66, 3, 2), osd50(code(true), 50, 4, 1);
    std::vector<const Candidate*> done;
    static thread_local Metrics m;
    for (const Candidate& c : cands) {
        // the same signal found twice
        if (std::any_of(done.begin(), done.end(), [&](const Candidate* o) { return std::fabs(o->freq - c.freq) < 0.1 * baud && std::abs(o->start - c.start) <= 2; })) continue;
        done.push_back(&c);
        extract(sp, ifft, p->nfft2, c.freq, baud, bins, c2);
        bool found = false;
        for (int jitter : {0, 1, -1}) {
            const int start = c.start + jitter;
            if (start < 0 || start + kSymbols * nss > p->nfft2) continue;
            if (!metrics(c2.data() + start, nss, tones, m)) continue;
            // blocks of 1, 2, 4, 8 symbols; FST4 then once more for a CQ
            for (int pass = 0; pass < (w ? 4 : 5) && !found; pass++) {
                Llr llr = m.llr[(size_t)std::min(pass, 3)];
                std::array<bool, kBits> fixed{};
                if (pass == 4) {
                    float top = 0;
                    for (float v : llr) top = std::max(top, std::fabs(v));
                    for (int i = 0; i < 29; i++) {
                        llr[(size_t)i] = ((i == kCqBit) != (bool)kScramble[i]) ? 1.1f * top : -1.1f * top;
                        fixed[(size_t)i] = true;
                    }
                }
                Word word;
                std::string text;
                auto message = [&] {
                    uint8_t bits[10] = {};
                    for (int i = 0; i < cd.payload; i++) if (word[i] != (!w && kScramble[i])) bits[i / 8] |= (uint8_t)(0x80 >> (i % 8));
                    return unpack(bits, text);
                };
                found = decodeWord(cd, w ? osd74 : osd101, 30, 2, llr, pass == 4 ? &fixed : nullptr, word) && message();
                const std::string station = w && found ? text.substr(0, text.rfind(' ')) : "";
                if (w && found) {
                    // remembered: callsign and locator in full
                    if (text.find_first_of("/<") == std::string::npos && std::find(heard.begin(), heard.end(), station) == heard.end()) {
                        if (heard.size() >= 100) heard.erase(heard.begin());
                        heard.push_back(station);
                    }
                } else if (w && !heard.empty()) {
                    // the whole CRC as part of the code: only a station heard before counts
                    found = decodeWord(cd, osd50, 1, 1, llr, nullptr, word) && message() &&
                            std::find(heard.begin(), heard.end(), text.substr(0, text.rfind(' '))) != heard.end();
                }
                if (!found) continue;
                if (std::any_of(out.begin(), out.end(), [&](const Decode& d) { return d.text == text; })) continue;
                uint8_t sent[kSymbols];
                tonesOf(word, sent);
                double sig = 0;
                for (int k = 0; k < kSymbols; k++) sig += m.power[k][sent[k]];
                // power of a tone against that of the noise in the same sum; the noise per Hz follows from the bins
                const double noise = (double)c.noise * nss * p->nfft2, ratio = std::max(sig / kSymbols / noise - 1, 1e-3);
                const double snr = 10 * std::log10(ratio * baud / 2500);
                out.push_back({(float)snr, (float)(start / fs2 - nominal), (float)(front.centre() + c.freq - 1.5 * baud), text});
            }
            if (found) break;
        }
    }
    return out;
}

uint32_t hash22(const std::string& call) {
    static const char set[] = " 0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ/";
    uint64_t n = 0;
    for (size_t i = 0; i < 11; i++) {
        const char* c = i < call.size() ? std::strchr(set, call[i]) : set;
        n = n * 38 + (uint64_t)(c ? c - set : 0);
    }
    return (uint32_t)(n * 47055833459ull >> 42);
}

bool unpackW(const uint8_t* bits, std::string& text, std::map<uint32_t, std::string>& calls) {
    auto lookup = [&](uint32_t h) {
        const auto it = calls.find(h);
        return "<" + (it == calls.end() ? std::string("...") : it->second) + ">";
    };
    auto locator = [](uint32_t n) {  // four characters
        return std::string{(char)('A' + n / 1800), (char)('A' + n / 100 % 18), (char)('0' + n / 10 % 10), (char)('0' + n % 10)};
    };
    const bool b48 = take(bits, 47, 1), b49 = take(bits, 48, 1), b50 = take(bits, 49, 1);
    if (!b50 && b49) {
        if (b48) return false;
        // locator of six characters, the callsign as its hash
        const uint32_t g = take(bits, 22, 25), four = g / 625, a = g / 25 % 25, b = g % 25;
        if (four >= 32400 || (a == 24) != (b == 24)) return false;
        text = lookup(take(bits, 0, 22)) + " " + locator(four);
        if (a < 24) text += {(char)('A' + a), (char)('A' + b)};
        return true;
    }
    constexpr uint32_t kTokens = 2063592, kHashes = 4194304;
    uint32_t n = take(bits, 0, 28);
    std::string call;
    if (n < kTokens) return false;  // CQ and the like
    n -= kTokens;
    if (n < kHashes) call = lookup(n);
    else {
        n -= kHashes;
        char c[7] = {};
        for (int i = 5; i >= 3; i--) { c[i] = n % 27 ? (char)('A' + n % 27 - 1) : ' '; n /= 27; }
        c[2] = (char)('0' + n % 10); n /= 10;
        c[1] = kAlnum[n % 36]; n /= 36;
        if (n > 36) return false;
        c[0] = n ? kAlnum[n - 1] : ' ';
        call = c;
        if (c[0] == ' ') call.erase(0, 1);
        call.erase(call.find_last_not_of(' ') + 1);
        if (call.size() < 3 || call.find(' ') != std::string::npos) return false;
        // Eswatini and Guinea have a detour of their own, as in FT8
        if (call.compare(0, 3, "3D0") == 0) call = "3DA0" + call.substr(3);
        else if (call[0] == 'Q' && call[1] >= 'A' && call[1] <= 'Z') call = "3X" + call.substr(1);
    }
    const int dbm = (int)std::lround(take(bits, b50 ? 44 : 43, 5) * 10 / 3.0);
    if (dbm > 60) return false;
    if (b50) {
        uint32_t f = take(bits, 28, 16);
        std::string add;
        if (f < 46656) {
            // one to three characters before the stroke, leading zeros not sent
            do { add.insert(add.begin(), kAlnum[f % 36]); f /= 36; } while (f);
            call = add + "/" + call;
        } else {
            f -= 46656;
            if (f <= 35) add = {kAlnum[f]};
            else if (f <= 1295) add = {kAlnum[f / 36], kAlnum[f % 36]};
            else if (f <= 12959) add = {kAlnum[f / 360], kAlnum[f / 10 % 36], kAlnum[f % 10]};
            else return false;
            call += "/" + add;
        }
        text = call + " " + std::to_string(dbm);
    } else {
        const uint32_t g = take(bits, 28, 15);
        if (g >= 32400) return false;
        text = call + " " + locator(g) + " " + std::to_string(dbm);
    }
    if (call[0] != '<') {
        if (calls.size() >= 2000) calls.clear();
        calls[hash22(call)] = call;
    }
    return true;
}

void encode(const uint8_t* bits, bool w, uint8_t tones[kSymbols]) {
    const Code& c = code(w);
    Word m;
    for (int i = 0; i < c.payload; i++) if ((bits[i] != 0) != (!w && kScramble[i])) m.flip(i);
    tonesOf(c.encode(c.withCrc(m)), tones);
}

}  // namespace fst4
