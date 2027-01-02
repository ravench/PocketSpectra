// SPDX-License-Identifier: GPL-2.0-or-later
#include "dvbt2_frame.h"
#include "dvb_fec.h"
#include "dvbt2_tables.h"
#include <algorithm>
#include <cmath>
#include <map>
#include <mutex>

namespace dvb::t2 {

int guardLength(int gi, int n) {
    static const int f[kGis] = {8, 16, 32, 64, 2, 38, 19};  // of 256
    return gi < 0 || gi >= kGis ? 0 : n / 256 * f[gi];
}
const char* guardName(int gi) {
    static const char* s[kGis] = {"1/32", "1/16", "1/8", "1/4", "1/128", "19/128", "19/256"};
    return gi < 0 || gi >= kGis ? "" : s[gi];
}
int p2Symbols(int log2n) { return log2n >= 14 ? 1 : 1 << (14 - log2n); }
int extCarriers(int log2n) { return log2n == 13 ? 48 : log2n == 14 ? 144 : log2n == 15 ? 288 : 0; }
int carriers(int log2n, bool ext) {
    static const int k[6] = {853, 1705, 3409, 6817, 13633, 27265};
    return k[log2n - 10] + (ext ? 2 * extCarriers(log2n) : 0);
}

const std::vector<int8_t>& prbs() {
    static const std::vector<int8_t> w = [] {
        std::vector<int8_t> v(27841);
        unsigned r = 0x7ff;  // X^11 + X^2 + 1, all ones; the oldest bit is the output
        for (auto& x : v) {
            x = r & 1 ? -1 : 1;
            r = (r >> 1) | (((r ^ (r >> 2)) & 1) << 10);
        }
        return v;
    }();
    return w;
}

float FrameMap::pn(int l) {
    constexpr int len = (int)sizeof(kFramePn) - 1;
    const char c = kFramePn[(l / 4) % len];
    const int v = c <= '9' ? c - '0' : c - 'A' + 10;
    return (v >> (3 - l % 4)) & 1 ? -1.f : 1.f;
}

bool closingSymbol(int log2n, int gi, int pp, bool miso) {
    if (pp == 8) return false;
    if (miso) return true;
    if (gi == G1_128) return false;
    // table 64: frequency interpolation alone would do otherwise
    static const int dx[9] = {0, 3, 6, 6, 12, 12, 24, 24, 6}, dy[9] = {0, 4, 2, 4, 2, 4, 2, 4, 16};
    const double inv = 256.0 / guardLength(gi, 256);
    if (log2n == 15 && gi == G1_32) return pp == 6;
    if (log2n == 14 && gi == G1_32) return pp == 6 || pp == 7;
    return dx[pp] * dy[pp] >= inv;
}

namespace {

// 8.5 and 6.4: shift register sequences with a toggling top bit; feedback taps by length
const std::vector<int>& taps(int deg) {
    static const std::map<int, std::vector<int>> t = {
        {9, {0, 4}}, {10, {0, 3}}, {11, {0, 2}}, {12, {0, 1, 4, 6}}, {13, {0, 1, 4, 5, 9, 11}}, {14, {0, 1, 2, 12}}};
    return t.at(deg);
}
// f(word of deg bits, i) for every i of the sequence
template <class F> void sequence(int deg, F f) {
    const auto& tp = taps(deg);
    unsigned r = 0;
    for (int i = 0; i < 2 << deg; i++) {
        if (i == 2) r = 1;
        else if (i > 2) {
            unsigned b = 0;
            for (int t : tp) b ^= r >> t;
            r = (r >> 1) | ((b & 1) << (deg - 1));
        }
        f(r, i);
    }
}
// H0 / H1 of table 53, from the highest bit of R' down
const std::vector<int>& wires(int log2n, int odd) {
    static const std::vector<int> t[6][2] = {
        {{4, 3, 2, 1, 0, 5, 6, 7, 8}, {3, 2, 5, 0, 1, 4, 7, 8, 6}},
        {{0, 7, 5, 1, 8, 2, 6, 9, 3, 4}, {3, 2, 7, 0, 1, 5, 8, 4, 9, 6}},
        {{7, 10, 5, 8, 1, 2, 4, 9, 0, 3, 6}, {6, 2, 7, 10, 8, 0, 3, 4, 1, 9, 5}},
        {{5, 11, 3, 0, 10, 8, 6, 9, 2, 4, 1, 7}, {8, 10, 7, 6, 0, 5, 2, 1, 3, 9, 4, 11}},
        {{8, 4, 3, 2, 0, 11, 1, 5, 12, 10, 6, 7, 9}, {7, 9, 5, 3, 11, 1, 4, 0, 2, 12, 10, 8, 6}},
        {{6, 5, 0, 10, 8, 1, 11, 12, 2, 9, 4, 3, 13, 7}, {6, 5, 0, 10, 8, 1, 11, 12, 2, 9, 4, 3, 13, 7}}};
    return t[log2n - 10][odd];
}
std::vector<uint16_t> permutation(int log2n, int odd, int cells) {
    const int deg = log2n - 1;
    const auto& w = wires(log2n, odd);
    std::vector<uint16_t> h;
    h.reserve((size_t)cells);
    sequence(deg, [&](unsigned r, int i) {
        unsigned v = (unsigned)(i & 1) << deg;
        for (int b = 0; b < deg; b++) v |= ((r >> (deg - 1 - b)) & 1) << w[(size_t)b];
        if ((int)v < cells) h.push_back((uint16_t)v);
    });
    return h;
}

}  // namespace

void FrameMap::finish(SymbolMap& m, const std::vector<uint8_t>& used, int l) const {
    std::vector<uint16_t> k;
    for (int i = 0; i < kTot; i++) if (!used[(size_t)i]) k.push_back((uint16_t)i);
    const int nc = (int)k.size();
    const auto h = permutation(mode.log2n, l & 1, nc);
    m.cell.resize((size_t)nc);
    if (mode.log2n == 15 && !(l & 1)) for (int p = 0; p < nc; p++) m.cell[(size_t)p] = k[h[(size_t)p]];
    else for (int p = 0; p < nc; p++) m.cell[h[(size_t)p]] = k[(size_t)p];
}

FrameMap::FrameMap(const Mode& m) : mode(m) {
    n = 1 << m.log2n;
    g = guardLength(m.gi, n);
    ts = n + g;
    kExt = m.ext ? extCarriers(m.log2n) : 0;
    kTot = carriers(m.log2n, m.ext);
    np2 = p2Symbols(m.log2n);
    static const int DX[9] = {3, 3, 6, 6, 12, 12, 24, 24, 6}, DY[9] = {4, 4, 2, 4, 2, 4, 2, 4, 16};
    dx = DX[m.pp]; dy = DY[m.pp];
    dxP2 = m.log2n == 15 && !m.miso ? 6 : 3;
    closing = closingSymbol(m.log2n, m.gi, m.pp, m.miso);
    const int kMax = kTot - 1, z = m.log2n - 10;
    const int8_t* w = prbs().data() + (m.ext ? 0 : extCarriers(m.log2n));
    const float aSp = m.pp <= 2 ? 4 / 3.f : m.pp <= 4 ? 7 / 4.f : 7 / 3.f;
    static const float ACP[6] = {4 / 3.f, 4 / 3.f, 1.88561808f, 8 / 3.f, 8 / 3.f, 8 / 3.f};
    const float aP2 = std::sqrt(dxP2 == 6 ? 37.f : 31.f) / 5;

    for (int odd = 0; odd < 2; odd++) {
        std::vector<uint8_t> u((size_t)kTot, 0);
        for (int k = 0; k < kTot; k++) if (k % dxP2 == 0 || k < kExt || k > kMax - kExt) u[(size_t)k] = 1;
        for (size_t i = 0; i < kTrP2[z].n; i++) u[(size_t)(kTrP2[z].p[i] + kExt)] = 2;
        if (m.miso) {
            for (int d = 1; d <= 2; d++) u[(size_t)(kExt + d)] = u[(size_t)(kMax - kExt - d)] = 1;
            for (size_t i = 0; i < kTrP2[z].n; i++) {
                const int k = kTrP2[z].p[i] + kExt, nb = (k - kExt) % 3 == 1 ? k + 1 : k - 1;
                if (u[(size_t)nb] == 0) u[(size_t)nb] = 1;
            }
        }
        for (int k = 0; k < kTot; k++) if (u[(size_t)k] == 1) p2_[odd].pilots.push_back({(uint16_t)k, aP2 * w[k]});
        finish(p2_[odd], u, odd);
    }
    cP2 = (int)p2_[0].cell.size();

    // continual pilots
    static const int MOD[6] = {1632, 1632, 3264, 6528, 13056, 1 << 20}, GROUPS[6] = {1, 2, 3, 4, 5, 6};
    std::vector<int> cp;
    for (int i = 0; i < GROUPS[z]; i++) {
        const Table16& t = kCp[m.pp - 1][i];
        for (size_t j = 0; j < t.n; j++) cp.push_back(t.p[j] % MOD[z]);
    }
    if (m.ext) { const Table16& t = kCpExt[m.pp - 1][z - 3]; for (size_t j = 0; j < t.n; j++) cp.push_back(t.p[j]); }

    data_.resize((size_t)dy);
    for (int ph = 0; ph < dy; ph++) {
        std::vector<uint8_t> u((size_t)kTot, 0);
        std::vector<float> a((size_t)kTot, 0.f);
        for (int k : cp) if (k < kTot) { u[(size_t)k] = 1; a[(size_t)k] = ACP[z]; }
        const int shift = phase(ph);
        for (int k = shift * dx; k < kTot; k += dx * dy) { u[(size_t)k] = 1; a[(size_t)k] = aSp; }
        for (int k : {0, kMax}) { u[(size_t)k] = 1; a[(size_t)k] = aSp; }
        if (m.tr) for (size_t i = 0; i < kTrData[z].n; i++) {
            const size_t k = (size_t)(kTrData[z].p[i] + dx * shift);
            u[k] = 2;
        }
        for (int k = 0; k < kTot; k++) if (u[(size_t)k] == 1) data_[(size_t)ph].pilots.push_back({(uint16_t)k, a[(size_t)k] * w[k]});
        finish(data_[(size_t)ph], u, ph);
    }
    cData = (int)data_[0].cell.size();

    nFc = cFc = 0;
    if (closing) {
        std::vector<uint8_t> u((size_t)kTot, 0);
        for (int k = 0; k < kTot; k += dx) u[(size_t)k] = 1;
        u[(size_t)kMax] = 1;
        if ((m.log2n == 10 && (m.pp == 4 || m.pp == 5)) || (m.log2n == 11 && m.pp == 7)) u[(size_t)(kMax - 1)] = 1;
        if (m.tr) for (size_t i = 0; i < kTrP2[z].n; i++) u[(size_t)(kTrP2[z].p[i] + kExt)] = 2;
        for (int k = 0; k < kTot; k++) if (u[(size_t)k] == 1) fc_.pilots.push_back({(uint16_t)k, aSp * w[k]});
        finish(fc_, u, m.lf - 1);
        nFc = (int)fc_.cell.size();
        // table 50, [size][normal, extended][pattern]
        static const int CFC[6][2][8] = {
            {{402, 654, 490, 707, 544, 0, 0, 0}, {}},
            {{804, 1309, 980, 1415, 1088, 0, 1396, 0}, {}},
            {{1609, 2619, 1961, 2831, 2177, 0, 2792, 0}, {}},
            {{3218, 5238, 3922, 5662, 4354, 0, 5585, 0}, {3264, 5312, 3978, 5742, 4416, 0, 5664, 0}},
            {{6437, 10476, 7845, 11324, 8709, 11801, 11170, 0}, {6573, 10697, 8011, 11563, 8893, 12051, 11406, 0}},
            {{0, 20952, 0, 22649, 0, 23603, 0, 0}, {0, 21395, 0, 23127, 0, 24102, 0, 0}}};
        cFc = CFC[z][m.ext][m.pp - 1] - (m.tr ? (int)kTrP2[z].n : 0);
        cFc = std::clamp(cFc, 0, nFc);
    }
}

// ---- cells and bits of a FEC block ---------------------------------------------------------------

int modBits(int mod) { static const int b[5] = {2, 4, 6, 8, 1}; return b[mod]; }
const char* modName(int mod) {
    static const char* s[5] = {"QPSK", "16-QAM", "64-QAM", "256-QAM", "BPSK"};
    return mod < 0 || mod > 4 ? "" : s[mod];
}

static int bitsFor(int cells) { int d = 1; while (1 << d < cells) d++; return d; }

const std::vector<uint16_t>& cellPermutation(int cells) {
    static std::mutex mx;
    static std::map<int, std::vector<uint16_t>> all;
    std::lock_guard<std::mutex> lk(mx);
    auto& v = all[cells];
    if (v.empty()) {
        // the same register lengths as the frequency interleaver's, but 11 bits means 10 + toggle
        const int deg = bitsFor(cells) - 1;
        sequence(deg, [&](unsigned r, int i) {
            const unsigned a = r | (unsigned)(i & 1) << deg;
            if ((int)a < cells) v.push_back((uint16_t)a);
        });
    }
    return v;
}

std::vector<uint16_t> cellShifts(int cells, int blocks) {
    const int nd = bitsFor(cells);
    std::vector<uint16_t> p;
    for (unsigned k = 0; (int)p.size() < blocks; k++) {
        unsigned v = 0;
        for (int b = 0; b < nd; b++) v |= ((k >> b) & 1) << (nd - 1 - b);
        if ((int)v < cells) p.push_back((uint16_t)v);
    }
    return p;
}

namespace {

// table 13 and I.3: output number of input bit 0, 1, ... of a group
const std::vector<int>& demux(bool shortFrame, int mod, int rate) {
    using V = std::vector<int>;
    static const V q2 = {0, 1};
    static const V a16 = {7, 1, 4, 2, 5, 3, 6, 0}, a64 = {11, 7, 3, 10, 6, 2, 9, 5, 1, 8, 4, 0},
        a256 = {15, 1, 13, 3, 8, 11, 9, 5, 10, 6, 4, 7, 12, 2, 14, 0}, s256 = {7, 3, 1, 5, 2, 6, 4, 0};
    static const V b16 = {0, 5, 1, 2, 4, 7, 3, 6}, b64 = {2, 7, 6, 9, 0, 3, 1, 8, 4, 11, 5, 10},
        b256 = {2, 11, 3, 4, 0, 9, 1, 8, 10, 13, 7, 14, 6, 15, 5, 12}, c256 = {7, 2, 9, 0, 4, 6, 13, 3, 14, 10, 15, 5, 8, 12, 11, 1};
    static const V d16 = {6, 0, 3, 4, 5, 2, 1, 7}, d64 = {4, 2, 0, 5, 6, 1, 3, 7, 8, 9, 10, 11}, d256 = {4, 0, 1, 2, 5, 3, 6, 7};
    static const V e16 = {7, 5, 4, 0, 3, 1, 2, 6}, e64 = {4, 0, 1, 6, 2, 3, 5, 8, 7, 10, 9, 11}, e256 = {4, 0, 5, 1, 2, 3, 6, 7};
    if (mod == kQpsk) return q2;
    if (rate == R1_3) return mod == kQam16 ? d16 : mod == kQam64 ? d64 : d256;
    if (rate == R2_5) return mod == kQam16 ? e16 : mod == kQam64 ? e64 : e256;
    if (!shortFrame && rate == R3_5) return mod == kQam16 ? b16 : mod == kQam64 ? b64 : b256;
    if (mod == kQam16) return a16;
    if (mod == kQam64) return a64;
    return shortFrame ? s256 : rate == R2_3 ? c256 : a256;
}
// table 10
const std::vector<int>& twist(bool shortFrame, int mod) {
    static const std::vector<int> t16 = {0, 0, 2, 4, 4, 5, 7, 7}, s8 = {0, 0, 0, 1, 7, 20, 20, 21},
        t64 = {0, 0, 2, 2, 3, 4, 4, 5, 5, 7, 8, 9}, s64 = {0, 0, 0, 2, 2, 2, 3, 3, 3, 6, 7, 7},
        t256 = {0, 2, 2, 2, 2, 3, 7, 15, 16, 20, 22, 22, 27, 27, 28, 32};
    if (mod == kQam64) return shortFrame ? s64 : t64;
    return shortFrame ? s8 : mod == kQam16 ? t16 : t256;
}

}  // namespace

const std::vector<uint16_t>& bitPermutation(bool shortFrame, int mod, int rate) {
    static std::mutex mx;
    static std::map<int, std::vector<uint16_t>> all;
    std::lock_guard<std::mutex> lk(mx);
    auto& v = all[(shortFrame ? 1000 : 0) + mod * 100 + rate];
    if (!v.empty()) return v;
    const LdpcCode* c = LdpcCode::get(shortFrame, rate, true);
    if (!c) return v;
    const int len = c->n, m = modBits(mod);
    const bool parity = mod != kQpsk || rate == R1_3 || rate == R2_5;
    const auto& dm = demux(shortFrame, mod, rate);
    const int sub = (int)dm.size();
    v.resize((size_t)len);
    for (int j = 0; j < len; j++) {
        int u = j;  // place before the column twist
        if (mod != kQpsk) {
            const auto& tw = twist(shortFrame, mod);
            const int nc = (int)tw.size(), nr = len / nc, col = j % nc;
            u = col * nr + (j / nc - tw[(size_t)col] + nr) % nr;
        }
        if (parity && u >= c->k) {
            const int p = u - c->k;
            u = c->k + c->q * (p % 360) + p / 360;
        }
        const int e = dm[(size_t)(j % sub)], group = j / sub;
        const int cell = sub == m ? group : 2 * group + (e >= m ? 1 : 0);
        v[(size_t)(cell * m + (e >= m ? e - m : e))] = (uint16_t)u;
    }
    return v;
}

// ---- L1 signalling -------------------------------------------------------------------------------

namespace {

uint32_t crc32(const uint8_t* bits, int len) {
    uint32_t r = ~0u;
    for (int i = 0; i < len; i++) r = (r << 1) ^ (((r >> 31) ^ bits[i]) & 1 ? 0x04c11db7u : 0u);
    return r;
}

struct Bits {
    const uint8_t* p; int at = 0;
    uint32_t get(int n) { uint32_t v = 0; while (n--) v = v << 1 | p[at++]; return v; }
};

// tables 40 to 43
const uint8_t kPadPre[9] = {7, 3, 6, 5, 2, 4, 1, 8, 0};
const uint8_t kPadPost[3][20] = {
    {18, 17, 16, 15, 14, 13, 12, 11, 4, 10, 9, 8, 3, 2, 7, 6, 5, 1, 19, 0},
    {18, 17, 16, 15, 14, 13, 12, 11, 4, 10, 9, 8, 7, 3, 2, 1, 6, 5, 19, 0},
    {18, 17, 16, 4, 15, 14, 13, 12, 3, 11, 10, 9, 2, 8, 7, 1, 6, 5, 19, 0}};
const uint8_t kPuncPre[36] = {27, 13, 29, 32, 5, 0, 11, 21, 33, 20, 25, 28, 18, 35, 8, 3, 9, 31,
                              22, 24, 7, 14, 17, 4, 2, 26, 16, 34, 19, 10, 12, 23, 1, 6, 30, 15};
const uint8_t kPuncPost[3][25] = {
    {6, 4, 18, 9, 13, 8, 15, 20, 5, 17, 2, 24, 10, 22, 12, 3, 16, 23, 1, 14, 0, 21, 19, 7, 11},
    {6, 4, 13, 9, 18, 8, 15, 20, 5, 17, 2, 22, 24, 7, 12, 1, 16, 23, 14, 0, 21, 10, 19, 11, 3},
    {6, 15, 13, 10, 3, 17, 21, 8, 5, 19, 2, 23, 16, 24, 7, 18, 1, 12, 20, 0, 4, 14, 9, 11, 22}};

// One shortened and punctured block of the short code (7.3.2) -> info[sig]
bool decodeBlock(const int8_t* llr, int rate, int sig, int punc, const uint8_t* pad, const uint8_t* pun, uint8_t* info) {
    const LdpcCode* c = LdpcCode::get(true, rate, true);
    const BchCode* b = BchCode::get(true, rate, true);
    if (!c || !b) return false;
    const int kb = b->k(), groups = c->k / 360;
    std::vector<uint8_t> zero((size_t)kb, 0);
    int left = kb - sig;
    for (int i = 0; i < groups && left > 0; i++) {
        const int lo = pad[i] * 360, hi = std::min(lo + 360, kb), take = std::min(left, hi - lo);
        std::fill(zero.begin() + (hi - take), zero.begin() + hi, (uint8_t)1);
        left -= take;
    }
    std::vector<int8_t> x((size_t)c->n, 0);
    for (int i = 0; i < kb; i++) x[(size_t)i] = zero[(size_t)i] ? 127 : *llr++;
    for (int i = kb; i < c->k; i++) x[(size_t)i] = *llr++;
    std::vector<uint8_t> gone((size_t)(c->n - c->k), 0);
    left = punc;
    for (int i = 0; i < c->q && left > 0; i++) for (int s = 0; s < 360 && left > 0; s++, left--) gone[(size_t)(pun[i] + s * c->q)] = 1;
    for (int i = c->k; i < c->n; i++) if (!gone[(size_t)(i - c->k)]) x[(size_t)i] = *llr++;
    LdpcDecoder dec;
    std::vector<uint8_t> bits((size_t)c->n);
    dec.decode(*c, x.data(), bits.data(), 50);
    if (b->decode(bits.data()) < 0) return false;
    for (int i = 0; i < kb; i++) if (!zero[(size_t)i]) *info++ = bits[(size_t)i];
    return true;
}

}  // namespace

bool decodeL1Pre(const int8_t* llr, L1Pre& o) {
    uint8_t b[200];
    if (!decodeBlock(llr, R1_4, 200, 11488, kPadPre, kPuncPre, b) || crc32(b, 200)) return false;
    Bits r{b};
    o.type = (int)r.get(8); o.bwtExt = r.get(1); o.s1 = (int)r.get(3); o.s2 = (int)r.get(4); o.repetition = r.get(1);
    o.gi = (int)r.get(3); o.papr = (int)r.get(4); o.l1Mod = (int)r.get(4); o.l1Cod = (int)r.get(2); o.l1Fec = (int)r.get(2);
    o.postSize = (int)r.get(18); o.postInfo = (int)r.get(18); o.pp = (int)r.get(4) + 1;
    o.txId = (int)r.get(8); o.cellId = (int)r.get(16); o.networkId = (int)r.get(16); o.systemId = (int)r.get(16);
    o.t2Frames = (int)r.get(8); o.dataSymbols = (int)r.get(12); o.regen = (int)r.get(3); o.extension = r.get(1);
    o.numRf = (int)r.get(3); o.rfIdx = (int)r.get(3); o.version = (int)r.get(4);
    o.scrambled = r.get(1); o.baseLite = r.get(1);
    if (o.version < 2) o.scrambled = o.baseLite = false;
    return true;
}

L1PostSize l1PostSize(int infoBits, int eta, int np2) {
    L1PostSize s{};
    const int all = infoBits + 32, kb = 7032;
    s.blocks = (all + kb - 1) / kb;
    s.sig = (all + s.blocks - 1) / s.blocks;
    const int mult = (np2 == 1 ? 2 : np2) * eta;
    const int pt = std::max(mult - 1, 6 * (kb - s.sig) / 5);
    const int nt = s.sig + 168 + 9000 - pt;
    s.post = (nt + mult - 1) / mult * mult;
    s.punc = pt - (s.post - nt);
    return s;
}

bool decodeL1Post(const L1Pre& pre, const int8_t* llr, int np2, L1Post& o) {
    static const int kEta[4] = {1, 2, 4, 6};
    if (pre.l1Mod > 3 || pre.l1Cod || pre.l1Fec) return false;
    const int eta = kEta[pre.l1Mod];
    const L1PostSize s = l1PostSize(pre.postInfo, eta, np2);
    if (s.blocks < 1 || s.blocks * s.post != pre.postSize * eta || s.punc < 0) return false;
    const int set = pre.l1Mod < 2 ? 0 : pre.l1Mod - 1;
    std::vector<uint8_t> b((size_t)(s.blocks * s.sig));
    std::vector<int8_t> x((size_t)s.post);
    for (int i = 0; i < s.blocks; i++) {
        const int8_t* y = llr + i * s.post;
        if (eta <= 2) std::copy(y, y + s.post, x.begin());
        else {
            // cells -> groups of two -> written by columns, read by rows
            const auto& dm = demux(true, pre.l1Mod == 2 ? kQam16 : kQam64, R1_2);
            const int nc = (int)dm.size(), nr = s.post / nc;
            for (int j = 0; j < s.post; j++) x[(size_t)(j % nc * nr + j / nc)] = y[j / nc * nc + dm[(size_t)(j % nc)]];
        }
        uint8_t* info = b.data() + i * s.sig;
        if (!decodeBlock(x.data(), R1_2, s.sig, s.punc, kPadPost[set], kPuncPost[set], info)) return false;
        if (pre.scrambled) bbScramble(info, s.sig);
    }
    if (crc32(b.data(), pre.postInfo + 32)) return false;

    Bits r{b.data()};
    auto room = [&](int64_t bits) { return r.at + bits <= pre.postInfo; };
    if (!room(35)) return false;
    o = L1Post();
    o.subSlices = (int)r.get(15);
    const int plps = (int)r.get(8), aux = (int)r.get(4);
    r.get(8);
    if (!room(35 * (int64_t)pre.numRf + 34 + 89 * (int64_t)plps + 32 + 32 * aux + 71 + 48 * (int64_t)plps + 8 + 48 * aux - (pre.s2 & 1 ? 0 : 34)))
        return false;
    for (int i = 0; i < pre.numRf; i++) { r.get(3); o.hz.push_back(r.get(32)); }
    if (pre.s2 & 1) { r.get(4); o.fefLength = r.get(22); o.fefInterval = (int)r.get(8); }
    for (int i = 0; i < plps; i++) {
        L1Plp p;
        p.id = (int)r.get(8); p.type = (int)r.get(3); p.payload = (int)r.get(5);
        r.get(4);
        p.firstFrame = (int)r.get(8); p.group = (int)r.get(8); p.cod = (int)r.get(3); p.mod = (int)r.get(3);
        p.rotation = r.get(1); p.fec = (int)r.get(2); p.blocksMax = (int)r.get(10); p.interval = (int)r.get(8);
        p.ilLength = (int)r.get(8); p.ilType = r.get(1); p.inbandA = r.get(1); p.inbandB = r.get(1);
        r.get(11);
        p.mode = (int)r.get(2); p.isStatic = r.get(1); r.get(1);
        o.plp.push_back(p);
    }
    const int64_t msb = r.get(2);
    if (pre.version >= 2 && (pre.s1 == 3 || pre.s1 == 4)) o.fefLength |= msb << 22;
    r.get(30);
    for (int i = 0; i < aux; i++) r.get(32);
    auto dynamic = [&](bool next) {
        const int frame = (int)r.get(8), interval = (int)r.get(22), t2 = (int)r.get(22), change = (int)r.get(8);
        if (next) { o.nextFrame = frame; o.nextInterval = interval; }
        else { o.frame = frame; o.subSliceInterval = interval; o.type2Start = t2; o.change = change; }
        r.get(11);
        for (auto& p : o.plp) {
            r.get(8);
            (next ? p.nextStart : p.start) = (int)r.get(22);
            (next ? p.nextBlocks : p.blocks) = (int)r.get(10);
            r.get(8);
        }
        r.get(8);
        for (int i = 0; i < aux; i++) r.get(48);
    };
    dynamic(false);
    if (pre.repetition && room(71 + 48 * (int64_t)plps + 8 + 48 * aux)) dynamic(true);
    return true;
}

}  // namespace dvb::t2
