// TETRA downlink network display, see tetra.h. Clause numbers refer to ETSI EN 300 392-2 V3.8.1.
#include "tetra.h"
#include <algorithm>
#include <cmath>
#include <cstring>

namespace {
constexpr float kPi = 3.14159265358979f;
// clause 9.4.4.2.1: the 18 kSym/s symbols at 144 kHz (8 samples per symbol) for the RRC design
constexpr int kUp = 3, kDown = 2, kSps144 = 8, kSpan = 8;
constexpr int kTaps = 2 * kSpan * kSps144 + 1;

// Root raised cosine, roll-off 0.35 (clause 5.4.3), t in symbols.
float rrc(float t) {
    const float a = 0.35f;
    if (std::fabs(t) < 1e-6f) return 1.f - a + 4.f * a / kPi;
    if (std::fabs(std::fabs(t) - 1.f / (4.f * a)) < 1e-4f)
        return a / std::sqrt(2.f) * ((1 + 2 / kPi) * std::sin(kPi / (4 * a)) + (1 - 2 / kPi) * std::cos(kPi / (4 * a)));
    float n = std::sin(kPi * t * (1 - a)) + 4 * a * t * std::cos(kPi * t * (1 + a));
    float d = kPi * t * (1 - (4 * a * t) * (4 * a * t));
    return n / d;
}

// Table 5.1: bit pair -> phase transition in units of pi/4
int dphiOf(int b1, int b2) {
    if (b1 == 0 && b2 == 0) return 1;
    if (b1 == 0 && b2 == 1) return 3;
    if (b1 == 1 && b2 == 1) return -3;
    return -1;
}

int bitsAt(const std::vector<uint8_t>& b, int from, int n) {  // 0-based from, MSB first
    int v = 0;
    for (int i = 0; i < n; i++) v = (v << 1) | b[(size_t)(from + i)];
    return v;
}

// clause 8.2.3.1.1: generator taps g(i,j) as bit j
constexpr uint8_t kGen[4] = {0x13, 0x1D, 0x17, 0x1B};
constexpr int kPunct[3] = {1, 2, 5};  // clause 8.2.3.1.3, rate 2/3
inline int parity(unsigned v) { return __builtin_popcount(v) & 1; }
}  // namespace

// clause 9.4.4.3.2 / 9.4.4.3.4
const uint8_t TetraDecoder::kNormal1[22] = {1,1,0,1,0,0,0,0,1,1,1,0,1,0,0,1,1,1,0,1,0,0};
const uint8_t TetraDecoder::kNormal2[22] = {0,1,1,1,1,0,1,0,0,1,0,0,0,0,1,1,0,1,1,1,1,0};
const uint8_t TetraDecoder::kNormal3[22] = {1,0,1,1,0,1,1,1,0,0,0,0,0,1,1,0,1,0,1,1,0,1};
const uint8_t TetraDecoder::kSyncSeq[38] = {1,1,0,0,0,0,0,1,1,0,0,1,1,1,0,0,1,1,1,0,1,0,0,1,1,1,0,0,0,0,0,1,1,0,0,1,1,1};

uint16_t TetraDecoder::crc16(const uint8_t* bits, int n) {
    // clause 8.2.3.3: G(X) = X^16 + X^12 + X^5 + 1, register preset to ones (the X^K1 sum term)
    uint16_t r = 0xFFFF;
    for (int i = 0; i < n; i++) {
        int top = ((r >> 15) & 1) ^ (bits[i] & 1);
        r = (uint16_t)(r << 1);
        if (top) r ^= 0x1021;
    }
    return r;
}

void TetraDecoder::scrambleSeq(uint32_t ecc30, uint8_t* p, int n) {
    // clause 8.2.5.2: p(k) = sum c(i) p(k-i); p(k) = e(1-k) for k = -29..0, p(-30) = p(-31) = 1
    static const int taps[] = {1, 2, 4, 5, 7, 8, 10, 11, 12, 16, 22, 23, 26, 32};
    uint8_t h[32];  // h[i-1] = p(k-i)
    for (int i = 1; i <= 30; i++) h[i - 1] = (uint8_t)((ecc30 >> (30 - i)) & 1);  // e(i), e(1) = MSB
    h[30] = h[31] = 1;
    for (int k = 0; k < n; k++) {
        int v = 0;
        for (int t : taps) v ^= h[t - 1];
        std::memmove(h + 1, h, 31);
        h[0] = (uint8_t)v;
        p[k] = (uint8_t)v;
    }
}

void TetraDecoder::convEncode(const uint8_t* in, int k2, uint8_t* out3) {
    std::vector<uint8_t> v((size_t)4 * k2);
    unsigned reg = 0;
    for (int k = 0; k < k2; k++) {
        reg = ((reg << 1) | (in[k] & 1)) & 0x1F;  // bit j = b2(k - j)
        for (int i = 0; i < 4; i++) v[(size_t)(4 * k + i)] = (uint8_t)parity(reg & kGen[i]);
    }
    const int k3 = k2 * 3 / 2;
    for (int j = 1; j <= k3; j++) {
        int idx = 8 * ((j - 1) / 3) + kPunct[(j - 1) % 3];  // 1-based V index
        out3[j - 1] = v[(size_t)(idx - 1)];
    }
}

static int interleaveA(int k) { return k == 120 ? 11 : 101; }  // BSCH (120,11), SCH/HD (216,101)

std::vector<uint8_t> TetraDecoder::encodeBlock(const std::vector<uint8_t>& t1, uint32_t ecc30) {
    const int k1 = (int)t1.size(), k2 = k1 + 16 + 4, k3 = k2 * 3 / 2;
    std::vector<uint8_t> b2(t1);
    uint16_t f = (uint16_t)~crc16(t1.data(), k1);
    for (int i = 15; i >= 0; i--) b2.push_back((uint8_t)((f >> i) & 1));
    for (int i = 0; i < 4; i++) b2.push_back(0);
    std::vector<uint8_t> b3((size_t)k3), b4((size_t)k3), p((size_t)k3);
    convEncode(b2.data(), k2, b3.data());
    const int a = interleaveA(k3);
    for (int i = 1; i <= k3; i++) b4[(size_t)(interleaveIndex(i, k3, a) - 1)] = b3[(size_t)(i - 1)];
    scrambleSeq(ecc30, p.data(), k3);
    for (int i = 0; i < k3; i++) b4[(size_t)i] ^= p[(size_t)i];
    return b4;
}

bool TetraDecoder::decodeBlock(const float* soft5, int k5, uint32_t ecc30, std::vector<uint8_t>& t1) {
    const int k3 = k5, k2 = k3 * 2 / 3, k1 = k2 - 20;
    std::vector<uint8_t> p((size_t)k5);
    scrambleSeq(ecc30, p.data(), k5);
    const int a = interleaveA(k3);
    std::vector<float> m((size_t)4 * k2, 0.f);  // depunctured mother code, 0 = erased
    for (int j = 1; j <= k3; j++) {
        int k4 = interleaveIndex(j, k3, a);
        float s = soft5[k4 - 1];
        if (p[(size_t)(k4 - 1)]) s = -s;
        int idx = 8 * ((j - 1) / 3) + kPunct[(j - 1) % 3];
        m[(size_t)(idx - 1)] = s;
    }
    // Viterbi, 16 states (state = last four input bits), metric = correlation with +-1
    std::vector<float> pm(16, -1e30f), nm(16);
    pm[0] = 0;
    std::vector<uint16_t> surv((size_t)k2);  // bit s = chosen predecessor high bit for state s
    for (int k = 0; k < k2; k++) {
        std::fill(nm.begin(), nm.end(), -1e30f);
        uint16_t sv = 0;
        for (int s = 0; s < 16; s++) {
            if (pm[(size_t)s] < -1e29f) continue;
            for (int u = 0; u < 2; u++) {
                unsigned reg = ((unsigned)s << 1) | (unsigned)u;
                float bm = 0;
                for (int i = 0; i < 4; i++) bm += parity(reg & kGen[i]) ? m[(size_t)(4 * k + i)] : -m[(size_t)(4 * k + i)];
                int ns = (int)(reg & 0xF);
                float v = pm[(size_t)s] + bm;
                if (v > nm[(size_t)ns]) {
                    nm[(size_t)ns] = v;
                    if (s & 8) sv = (uint16_t)(sv | (1u << ns)); else sv = (uint16_t)(sv & ~(1u << ns));
                }
            }
        }
        surv[(size_t)k] = sv;
        pm.swap(nm);
    }
    std::vector<uint8_t> b2((size_t)k2);
    int s = 0;  // tail bits end in state 0
    for (int k = k2 - 1; k >= 0; k--) {
        b2[(size_t)k] = (uint8_t)(s & 1);
        int hi = (surv[(size_t)k] >> s) & 1;
        s = (s >> 1) | (hi << 3);
    }
    uint16_t f = (uint16_t)~crc16(b2.data(), k1);
    for (int i = 0; i < 16; i++)
        if (b2[(size_t)(k1 + i)] != ((f >> (15 - i)) & 1)) return false;
    t1.assign(b2.begin(), b2.begin() + k1);
    return true;
}

TetraDecoder::TetraDecoder() : h_(kTaps), in_(4096), y_(kRing) {
    float sum = 0;
    for (int i = 0; i < kTaps; i++) sum += (h_[(size_t)i] = rrc((float)(i - kTaps / 2) / kSps144));
    for (auto& v : h_) v *= (float)kUp / sum;
    reset();
}

void TetraDecoder::reset() {
    std::fill(in_.begin(), in_.end(), cf(0, 0));
    std::fill(y_.begin(), y_.end(), cf(0, 0));
    inN_ = outN_ = scan_ = 0;
    burst_ = -1;
    misses_ = slotTn_ = 0;
    run_ = 0;
    now_ = -1;
    cand_ = last_ = SyncSeen();
    qAvg_ = 0;
    evmPow_ = -1;
    std::lock_guard<std::mutex> l(mtx_);
    cell_ = Cell();
    st_ = Stats();
}

void TetraDecoder::feed(const cf* x, size_t n) {
    for (size_t i = 0; i < n; i++) {
        in_[(size_t)(inN_ & 4095)] = x[i];
        inN_++;
        // 72 kHz outputs whose newest input (144 kHz index 2m -> 48 kHz index 2m/3) is available
        while (kDown * outN_ <= kUp * (inN_ - 1)) {
            const long long t = kDown * outN_;
            cf acc(0, 0);
            for (int j = (int)(t % kUp); j < kTaps; j += kUp) {
                long long xi = (t - j) / kUp;
                if (xi < 0) break;
                acc += in_[(size_t)(xi & 4095)] * h_[(size_t)j];
            }
            y_[(size_t)(outN_ & kMask)] = acc;
            outN_++;
        }
    }
    process();
    // no SYNC of the shown cell for a while: the carrier is gone, or it was never this cell
    if (last_.valid && outN_ - last_.pos > kCellAge) {
        last_ = cand_ = SyncSeen();
        now_ = -1;
        std::lock_guard<std::mutex> l(mtx_);
        cell_ = Cell();
    }
}

float TetraDecoder::trainCorr(long long start, const uint8_t* seq, int bitFrom, int nbits, cf* rot) const {
    cf sum(0, 0);
    float norm = 0;
    for (int b = 0; b < nbits; b += 2) {
        int j = (bitFrom + b + 1) / 2;  // 1-based symbol carrying bits 2j-1, 2j
        float ph = dphiOf(seq[b], seq[b + 1]) * kPi / 4;
        cf d = diff(start + (long long)kSps * (j - 1));
        sum += d * cf(std::cos(ph), -std::sin(ph));
        norm += std::abs(d);
    }
    if (rot) *rot = std::abs(sum) > 0 ? sum / std::abs(sum) : cf(1, 0);
    return norm > 0 ? std::abs(sum) / norm : 0.f;
}

TetraDecoder::cf TetraDecoder::atFrac(double t) const {
    // Catmull-Rom between the samples around t (4 samples per symbol: the error stays far below 1 %)
    const long long i = (long long)std::floor(t);
    const float mu = (float)(t - (double)i);
    const cf p0 = at(i - 1), p1 = at(i), p2 = at(i + 1), p3 = at(i + 2);
    return p1 + 0.5f * mu * ((p2 - p0) + mu * ((2.f * p0 - 5.f * p1 + 4.f * p2 - p3) + mu * (3.f * (p1 - p2) + p3 - p0)));
}

// Squared RMS error vector magnitude of the burst at b0 sampled tau samples later. The carrier's
// turn per symbol is taken from the symbols themselves (each step is an odd multiple of pi/4, its
// 4th power leaves -1 turned by 4 times the carrier's step), the absolute phase per block of kEvmBlock symbols
// (from the 8th power of the symbols, which maps all eight pi/4-DQPSK points to one), and so is
// which of the two alternating QPSK grids the even symbols are on; each symbol is measured against
// the nearest point of its grid, the vectors scaled to the burst's RMS amplitude.
float TetraDecoder::evmAt(long long b0, float tau) const {
    constexpr int kEvmBlock = 15;  // 17 blocks per burst
    cf s[kSlotSyms];
    float pow = 0;
    cf d4(0, 0);
    for (int j = 0; j < kSlotSyms; j++) {
        s[j] = atFrac((double)b0 + (double)kSps * j + tau);
        pow += std::norm(s[j]);
        if (j) {
            cf d = s[j] * std::conj(s[j - 1]);
            const float a = std::abs(d);
            if (a > 0) { d /= a; d *= d; d4 -= d * d; }
        }
    }
    const float w = std::arg(d4) / 4;
    for (int j = 0; j < kSlotSyms; j++) s[j] *= std::polar(1.f, -w * (float)j);
    const float r = std::sqrt(pow / kSlotSyms);
    if (!(r > 0)) return 1.f;
    float err = 0;
    for (int b = 0; b < kSlotSyms; b += kEvmBlock) {
        const int e = std::min(kSlotSyms, b + kEvmBlock);
        cf s8(0, 0);
        for (int j = b; j < e; j++) {
            const float a = std::abs(s[j]);
            if (!(a > 0)) continue;
            cf u = s[j] / a;
            u *= u; u *= u; u *= u;
            s8 += u;
        }
        const float th = std::arg(s8) / 8;
        const cf r0 = std::polar(1.f / r, -th), r1 = std::polar(1.f / r, -th - kPi / 4);
        float bestH = 1e30f;
        for (int h = 0; h < 2; h++) {
            float sum = 0;
            for (int j = b; j < e; j++) {
                const cf v = s[j] * (((j + h) & 1) ? r1 : r0);
                const cf ideal = std::fabs(v.real()) >= std::fabs(v.imag()) ? cf(v.real() >= 0 ? 1.f : -1.f, 0) : cf(0, v.imag() >= 0 ? 1.f : -1.f);
                sum += std::norm(v - ideal);
            }
            bestH = std::min(bestH, sum);
        }
        err += bestH;
    }
    return err / kSlotSyms;
}

// Modulation quality of a burst as a measuring receiver takes it: sampling instant, carrier
// frequency and phase fitted, then the error vectors. Noise, interference and the stick's own
// errors all add to it. The instant is searched to 1/16 sample (1/64 symbol: an error of that
// size alone gives about 1 %) around the burst's timing from its training sequence.
float TetraDecoder::evm2(long long b0) const {
    float tau = 0, best = evmAt(b0, 0.f);
    for (float step : {0.25f, 0.125f, 0.0625f}) {
        const float t0 = tau;
        for (float t : {t0 - 2 * step, t0 - step, t0 + step, t0 + 2 * step}) {
            if (t < -0.75f || t > 0.75f) continue;
            const float e = evmAt(b0, t);
            if (e < best) { best = e; tau = t; }
        }
    }
    return best;
}

bool TetraDecoder::search() {
    // synchronization training sequence: symbols 108..126 of the synchronization burst
    const long long need = (long long)kSps * 19 + 8;
    if (scan_ < outN_ - (long long)kRing + 2048) scan_ = outN_ - (long long)kRing + 2048;
    if (scan_ < 2048) scan_ = 2048;
    while (scan_ + need < outN_) {
        long long start = scan_ - (long long)kSps * 107;
        float c = trainCorr(start, kSyncSeq, 215, 38, nullptr);
        if (c > 0.75f) {
            long long best = start;
            float bc = c;
            for (int o = 1; o <= kSps * 2; o++) {
                float c2 = trainCorr(start + o, kSyncSeq, 215, 38, nullptr);
                if (c2 > bc) { bc = c2; best = start + o; }
            }
            burst_ = best;
            misses_ = 0;
            return true;
        }
        scan_++;
    }
    return false;
}

void TetraDecoder::process() {
    for (;;) {
        if (burst_ < 0 && !search()) return;
        if (burst_ + (long long)kSps * kSlotSyms + 8 >= outN_) return;
        if (burst_ < outN_ - (long long)kRing + 64) { burst_ = -1; now_ = -1; continue; }  // fell behind
        burst();
    }
}

void TetraDecoder::softBits(long long b0, cf rot, float soft[511]) const {
    float mag = 0;
    cf z[256];
    const cf cr = std::conj(rot);
    for (int j = 1; j <= kSlotSyms; j++) {
        z[j] = diff(b0 + (long long)kSps * (j - 1)) * cr;
        mag += std::abs(z[j]);
    }
    mag = std::max(mag / kSlotSyms, 1e-9f);
    for (int j = 1; j <= kSlotSyms; j++) {
        soft[2 * j - 1] = -z[j].imag() / mag;
        soft[2 * j] = -z[j].real() / mag;
    }
}

int TetraDecoder::directBurst(long long start, float soft[511]) const {
    // block 2 ends with bit 468 (EN 300 396-2, tables 15 and 16)
    if (start + (long long)kSps * 234 + 4 >= outN_) return -1;
    if (start < outN_ - (long long)kRing + 64 || start < 64) return 0;
    float best = 0;
    int type = 0;
    long long b0 = start;
    cf rot(1, 0);
    for (int o = -3; o <= 3; o++) {
        cf r;
        float c = trainCorr(start + o, kSyncSeq, 215, 38, &r);
        if (c > best && c > 0.7f) { best = c; type = 1; b0 = start + o; rot = r; }
        c = trainCorr(start + o, kNormal1, 231, 22, &r);
        if (c > best && c > 0.75f) { best = c; type = 2; b0 = start + o; rot = r; }
        c = trainCorr(start + o, kNormal2, 231, 22, &r);
        if (c > best && c > 0.75f) { best = c; type = 3; b0 = start + o; rot = r; }
    }
    if (type) softBits(b0, rot, soft);
    return type;
}

void TetraDecoder::burst() {
    // which training sequence fits, at which fine timing
    float best = 0;
    int type = 0, off = 0;  // 1 sync burst, 2 normal training 1, 3 normal training 2
    cf rot(1, 0);
    for (int o = -2; o <= 2; o++) {
        cf r;
        float c = trainCorr(burst_ + o, kSyncSeq, 215, 38, &r);
        if (c > best && c > 0.7f) { best = c; type = 1; off = o; rot = r; }
        c = trainCorr(burst_ + o, kNormal1, 245, 22, &r);
        if (c > best && c > 0.8f) { best = c; type = 2; off = o; rot = r; }
        c = trainCorr(burst_ + o, kNormal2, 245, 22, &r);
        if (c > best && c > 0.8f) { best = c; type = 3; off = o; rot = r; }
    }
    const long long b0 = burst_ + off;
    burst_ = b0 + (long long)kSps * kSlotSyms;
    if (slotTn_) slotTn_ = slotTn_ % 4 + 1;
    if (now_ >= 0) now_ = (now_ + 1) % kHyper;
    const bool due = cell().valid && bschSlot();  // a SYNC of the shown cell belongs here
    if (!type) {
        run_ = 0;
        {
            std::lock_guard<std::mutex> l(mtx_);
            if (st_.locked) st_.burstSlots++;
            if (due) st_.syncDue++;
        }
        if (++misses_ > 12) {
            burst_ = -1;
            scan_ = b0;
            slotTn_ = 0;
            now_ = -1;
            std::lock_guard<std::mutex> l(mtx_);
            st_.locked = false;
            std::strcpy(st_.slots, "----");
        }
        return;
    }
    misses_ = 0;
    run_++;
    qAvg_ += 0.1f * (best - qAvg_);
    // soft bits of the whole burst, carrier error removed with the training sequence's phase
    float soft[511];
    softBits(b0, rot, soft);
    const float ferr = std::arg(rot) / (2 * kPi) * kSymRate;
    const float e2 = evm2(b0);
    evmPow_ = evmPow_ < 0 ? e2 : evmPow_ + 0.1f * (e2 - evmPow_);
    bool sync = false, sysinfo = false, hit = false;
    int bschBad = 0, bnchBad = 0, bnch = 0, dropped = 0;
    std::vector<uint8_t> t1;
    Cell c = cell();
    if (type == 1 && !recogniseOnly_) {  // block 1 of a synchronization burst is always the BSCH (table 9.27)
        if (decodeBlock(soft + 95, 120, 0, t1)) { hit = parseSync(t1, b0) && due; sync = true; c = cell(); }
        else bschBad++;
    }
    // Block 2 (bits 283-498 of both burst types) is decoded only at the position the standard
    // reserves for the BNCH: frame 18, (MN + TN) mod 4 = 1 (equation 9.16), with the position counted
    // on from the last SYNC of the shown cell. The decision is taken before descrambling and channel
    // decoding. Block 2 of a synchronization burst elsewhere is SCH/HD on a control channel (table
    // 9.29), and the half slots of normal bursts carry any downlink signalling (addresses, call set-
    // up): none of them is ever turned into plain bits. A full slot (training sequence 1) is never a BNCH.
    if (c.valid && !recogniseOnly_ && (type == 1 || type == 3)) {
        if (bnchSlot()) {
            bnch = 1;
            const uint32_t ecc = extendedColour(c.mcc, c.mnc, c.colour);
            if (decodeBlock(soft + 283, 216, ecc, t1)) { if (bitsAt(t1, 0, 4) == 0x8) { parseSysinfo(t1); sysinfo = true; } }
            else bnchBad++;
        } else {
            dropped = 1;
        }
    }
    // the traffic slots: frame 18 carries only signalling
    if (traffic_ && type != 1 && c.valid && now_ >= 0 && now_ / 4 % 18 != 17)
        traffic_(soft, type == 2, (int)(now_ % 4) + 1, extendedColour(c.mcc, c.mnc, c.colour), b0);
    std::lock_guard<std::mutex> l(mtx_);
    // noise matches a training sequence now and then, never several slots in a row
    if (run_ >= kLockRun) st_.locked = true;
    if (st_.locked) { st_.bursts++; st_.burstSlots++; }
    if (due) st_.syncDue++;
    if (hit) st_.syncHit++;
    st_.quality = qAvg_;
    st_.evm = std::sqrt(evmPow_);
    st_.freqErrHz += 0.2f * (ferr - st_.freqErrHz);
    if (sync) st_.syncs++;
    if (sysinfo) st_.sysinfos++;
    st_.crcErrors += bschBad + bnchBad;
    st_.bschBlocks += type == 1 && !recogniseOnly_;  // channel-decoded ones only
    st_.bschBad += bschBad;
    st_.bnchBad += bnchBad;
    st_.bnchBlocks += bnch;
    st_.dropped += dropped;
    if (slotTn_ >= 1 && slotTn_ <= 4) st_.slots[slotTn_ - 1] = type == 1 ? 'S' : type == 3 ? 'B' : 'T';
}

// b came `slots` slots after a (by the sample positions) and its counters say the same
bool TetraDecoder::follows(const SyncSeen& a, const SyncSeen& b) const {
    if (!a.valid || a.mcc != b.mcc || a.mnc != b.mnc || a.colour != b.colour) return false;
    const double slotLen = (double)kSps * kSlotSyms;
    const double d = (double)(b.pos - a.pos) / slotLen;
    const long long slots = std::llround(d);
    if (slots <= 0 || std::fabs(d - (double)slots) > 0.25) return false;
    return ((b.slot - a.slot - slots) % kHyper + kHyper) % kHyper == 0;
}

bool TetraDecoder::bnchSlot() const {
    if (now_ < 0) return false;
    const long long tn = now_ % 4 + 1, fn = now_ / 4 % 18 + 1, mn = now_ / (4 * 18) + 1;
    return fn == 18 && (mn + tn) % 4 == 1;
}

bool TetraDecoder::bschSlot() const {
    if (now_ < 0) return false;
    const long long tn = now_ % 4 + 1, fn = now_ / 4 % 18 + 1, mn = now_ / (4 * 18) + 1;
    return fn == 18 && (mn + tn) % 4 == 3;
}

bool TetraDecoder::parseSync(const std::vector<uint8_t>& b, long long pos) {
    // table 21.76 (SYNC, 31 bits) followed by table 18.17 (D-MLE-SYNC, 29 bits)
    int mcc = bitsAt(b, 31, 10), mnc = bitsAt(b, 41, 14), cc = bitsAt(b, 4, 6);
    SyncSeen s;
    s.valid = true;
    s.mcc = mcc; s.mnc = mnc; s.colour = cc;
    const int tn = bitsAt(b, 10, 2), fn = bitsAt(b, 12, 5), mn = bitsAt(b, 17, 6);
    if (fn < 1 || fn > 18 || mn < 1 || mn > 60) return false;  // not a counter of a real cell
    s.slot = ((long long)(mn - 1) * 18 + (fn - 1)) * 4 + tn;
    s.pos = pos;
    if (follows(last_, s)) {
        last_ = s;  // the shown cell again
    } else if (follows(cand_, s)) {
        last_ = s;  // confirmed: from now on this is the cell
        cand_ = SyncSeen();
    } else {
        cand_ = s;  // first sight, or something that does not fit: wait for the next one
        return false;
    }
    now_ = s.slot;  // the position of the following bursts is counted on from here
    std::lock_guard<std::mutex> l(mtx_);
    Cell& c = cell_;
    if (c.valid && (c.mcc != mcc || c.mnc != mnc || c.colour != cc)) c = Cell();  // another cell
    c.valid = true;
    c.systemCode = bitsAt(b, 0, 4);
    c.colour = cc;
    c.tn = bitsAt(b, 10, 2) + 1;
    c.fn = bitsAt(b, 12, 5);
    c.mn = bitsAt(b, 17, 6);
    c.sharing = bitsAt(b, 23, 2);
    c.mcc = mcc;
    c.mnc = mnc;
    c.neighbourBcast = bitsAt(b, 55, 2);
    c.cellLoad = bitsAt(b, 57, 2);
    c.lateEntry = b[59] != 0;
    slotTn_ = c.tn;
    return true;
}

void TetraDecoder::parseSysinfo(const std::vector<uint8_t>& b) {
    // table 21.65 (SYSINFO, MAC broadcast type 00) with table 18.19 (D-MLE-SYSINFO) in the last 42 bits
    std::lock_guard<std::mutex> l(mtx_);
    Cell& c = cell_;
    c.sysinfo = true;
    c.carrier = bitsAt(b, 4, 12);
    c.band = bitsAt(b, 16, 4);
    c.offset = bitsAt(b, 20, 2);
    c.duplex = bitsAt(b, 22, 3);
    c.reverse = b[25] != 0;
    c.secondaryCch = bitsAt(b, 26, 2);
    c.txMax = bitsAt(b, 28, 3);
    c.rxlevMin = bitsAt(b, 31, 4);
    c.accessParam = bitsAt(b, 35, 4);
    c.dlTimeout = bitsAt(b, 39, 4);
    c.ccFlag = b[43] != 0;
    // the 16 bits after the flag are either the hyperframe number or the cipher key identifier
    c.hyperframe = c.ccFlag ? 0 : bitsAt(b, 44, 16);
    c.cckId = c.ccFlag ? bitsAt(b, 44, 16) : 0;
    c.sysinfoKind = bitsAt(b, 60, 2);
    if (c.sysinfoKind == 3) {
        // extended services broadcast (table 21.67): its security information starts with
        // authentication required, class 1 supported, class 2 (0) or 3 (1); the 5 bits after them
        // (key numbers, DCK and GCK details) and the other services are not read. A cell that sends
        // other optional fields in between keeps the last one.
        c.extServices = true;
        c.authRequired = b[62] != 0;
        c.class1 = b[63] != 0;
        c.class3 = b[64] != 0;
    }
    c.la = bitsAt(b, 82, 14);
    c.bsService = bitsAt(b, 112, 12);
    static const int offHz[4] = {0, 6250, -6250, 12500};
    // base frequency of the band: band x 100 MHz (carrier numbering of ETSI TS 100 392-15)
    c.dlHz = (c.band == 0 && c.carrier == 0) ? 0 : (long long)c.band * 100000000LL + (long long)c.carrier * 25000LL + offHz[c.offset];
}
