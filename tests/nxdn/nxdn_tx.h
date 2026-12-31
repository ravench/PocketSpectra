// SPDX-License-Identifier: GPL-2.0-or-later
// NXDN test transmitter (host tests): frames of NXDN TS 1-A version 1.3 built from the decoder's
// shared pieces (FSW, LICH, scrambler, SACCH/FACCH1/CAC coding) and the frame layouts of TS 1-A 4.4
// and TS 1-B 4.1, then 4FSK with the transmit filter of TS 1-A 3.4 (root raised cosine 0.2 times
// sinc). NXDN48: 2400 symbols/s, +-350/+-1050 Hz; NXDN96: 4800 symbols/s, +-800/+-2400 Hz.
#pragma once
#include "dmr.h"
#include "nxdn.h"
#include <array>
#include <cmath>
#include <cstring>
#include <random>
#include <vector>

namespace nxdntx {
using Frame = std::array<std::array<char, 24>, 4>;

// symbol levels (+-1, +-3) of a dibit (table 3.3-1): 01 +3, 00 +1, 10 -1, 11 -3
inline int level(int b0, int b1) { return b0 ? (b1 ? -3 : -1) : (b1 ? 3 : 1); }
inline void bitsToLevels(const uint8_t* bits, int n, std::vector<int>& out) {
    for (int i = 0; i < n; i += 2) out.push_back(level(bits[i], bits[i + 1]));
}
// an octet string as bits, most significant first
inline std::vector<uint8_t> bits(const std::vector<uint8_t>& o, int n) {
    std::vector<uint8_t> b((size_t)n, 0);
    for (int i = 0; i < n && i / 8 < (int)o.size(); i++) b[(size_t)i] = (o[(size_t)(i / 8)] >> (7 - i % 8)) & 1;
    return b;
}
// a VCH: the 72 bits of an AMBE+2 frame in the order sent (mbelib's layout through the DMR tables)
inline void vch(const Frame& f, std::vector<int>& out) {
    for (int t = 0; t < 36; t++) out.push_back(level(f[DmrDecoder::rW[t]][DmrDecoder::rX[t]], f[DmrDecoder::rY[t]][DmrDecoder::rZ[t]]));
}

// one full rate voice frame in mbelib's 8x23 layout
using FullFrame = std::array<std::array<char, 23>, 8>;
// P25 Phase 1's interleaving as MMDVMHost's AMBEFEC.cpp IMBE_INTERLEAVE writes it out: bit i of the frame
// is sent at place kFullAt[i]
inline constexpr int kFullAt[144] = {
    0, 7, 12, 19, 24, 31, 36, 43, 48, 55, 60, 67, 72, 79, 84, 91, 96, 103, 108, 115, 120, 127, 132, 139,
    1, 6, 13, 18, 25, 30, 37, 42, 49, 54, 61, 66, 73, 78, 85, 90, 97, 102, 109, 114, 121, 126, 133, 138,
    2, 9, 14, 21, 26, 33, 38, 45, 50, 57, 62, 69, 74, 81, 86, 93, 98, 105, 110, 117, 122, 129, 134, 141,
    3, 8, 15, 20, 27, 32, 39, 44, 51, 56, 63, 68, 75, 80, 87, 92, 99, 104, 111, 116, 123, 128, 135, 140,
    4, 11, 16, 23, 28, 35, 40, 47, 52, 59, 64, 71, 76, 83, 88, 95, 100, 107, 112, 119, 124, 131, 136, 143,
    5, 10, 17, 22, 29, 34, 41, 46, 53, 58, 65, 70, 77, 82, 89, 94, 101, 106, 113, 118, 125, 130, 137, 142};
// a full rate VCH (144 bits): the rows 4 x 23, 3 x 15 and 7, each from its highest column, interleaved
inline void fullVch(const FullFrame& f, std::vector<int>& out) {
    uint8_t b[144];
    int i = 0;
    for (int r = 0; r < 8; r++) for (int c = (r < 4 ? 22 : r < 7 ? 14 : 6); c >= 0; c--) b[kFullAt[i++]] = (uint8_t)f[(size_t)r][(size_t)c];
    bitsToLevels(b, 144, out);
}

struct Call {
    int ran = 5;
    uint32_t src = 1234, dst = 56;
    int callType = 1;      // conference (group) call; 4 = individual
    int cipher = 0;        // 0 clear, 2 DES
    int mode = 0;          // voice call option transmission mode: 0 4800 EHR, 2 9600 EHR, 3 9600 EFR
    int superframes = 3;
    bool header = true;    // header frame with VCALL in FACCH1 (late entry: false)
    bool release = true;   // TX_REL at the end
    int releases = 1;      // frames with TX_REL (a radio may send it more than once)
    bool inbound = true;   // from a radio (direction 0) or a repeater (1)
    bool steal = false;    // not NXDN96 EHR: in each superframe the 3rd frame sends VCALL in FACCH1 in its second half, the 4th in its first
};

// VCALL (TS 1-A 6.4.1.1) or TX_REL (6.4.1.6) as 10 octets
inline std::vector<uint8_t> vcall(const Call& c, int type = 0x01) {
    std::vector<uint8_t> o(10, 0);
    o[0] = (uint8_t)type;
    o[2] = (uint8_t)(c.callType << 5 | (type == 0x01 ? c.mode : 0));
    o[3] = (uint8_t)(c.src >> 8); o[4] = (uint8_t)c.src;
    o[5] = (uint8_t)(c.dst >> 8); o[6] = (uint8_t)c.dst;
    if (type == 0x01) o[7] = (uint8_t)(c.cipher << 6 | (c.cipher ? 1 : 0));
    return o;
}

// one frame: FSW, LICH and the 174 symbols after it, the first `scrambled` of them (LICH included)
// scrambled (TS 1-A 4.6: all but FSW, guard, preamble and post field)
inline void frame(int lich7, const std::vector<int>& payload, std::vector<int>& out, int scrambled = 182) {
    for (int k = 0; k < 10; k++) out.push_back(NxdnDecoder::kFsw[k]);
    std::vector<int> s;
    for (int i = 0; i < 7; i++) s.push_back((lich7 >> (6 - i)) & 1 ? -3 : 3);
    s.push_back(NxdnDecoder::lichParity(lich7) ? -3 : 3);
    s.insert(s.end(), payload.begin(), payload.end());
    for (int k = 0; k < (int)s.size(); k++) out.push_back(k < scrambled && NxdnDecoder::pn(k) ? -s[(size_t)k] : s[(size_t)k]);
}

inline std::vector<int> sacch(int structure, int ran, const uint8_t* bits18) {
    uint8_t info[26];
    for (int i = 0; i < 2; i++) info[i] = (uint8_t)((structure >> (1 - i)) & 1);
    for (int i = 0; i < 6; i++) info[2 + i] = (uint8_t)((ran >> (5 - i)) & 1);
    memcpy(info + 8, bits18, 18);
    uint8_t air[60];
    NxdnDecoder::encode(NxdnDecoder::Sacch, info, air);
    std::vector<int> l;
    bitsToLevels(air, 60, l);
    return l;
}
inline std::vector<int> facch1(const std::vector<uint8_t>& msg) {
    auto b = bits(msg, 80);
    uint8_t air[144];
    NxdnDecoder::encode(NxdnDecoder::Facch1, b.data(), air);
    std::vector<int> l;
    bitsToLevels(air, 144, l);
    return l;
}
// outbound CAC (TS 1-A 4.5.1.1): SR, 18 octets, 3 null bits
inline std::vector<int> cac(int sr, const std::vector<uint8_t>& msg) {
    std::vector<uint8_t> o(1, (uint8_t)sr);
    o.insert(o.end(), msg.begin(), msg.end());
    o.resize(19, 0);
    auto b = bits(o, 155);
    uint8_t air[300];
    NxdnDecoder::encode(NxdnDecoder::Cac, b.data(), air);
    std::vector<int> l;
    bitsToLevels(air, 300, l);
    return l;
}

// LICH of a voice frame (table 5.2-1): RF channel RDCH (conventional), functional type, steal flag, direction
inline int lich(int fct, int steal, bool inbound, int rf = 2) { return rf << 5 | fct << 3 | steal << 1 | (inbound ? 0 : 1); }

// Symbols of one transmission (TS 1-B 4.1.3): a header frame (non-superframe SACCH with IDLE, two
// FACCH1 with VCALL), superframes whose SACCHs carry VCALL in four parts, a last frame with TX_REL.
// NXDN48: every superframe frame carries 4 VCHs of 72 bits; NXDN96 with EFR (c.mode 3, nxdn96 = false):
// 2 VCHs of 144 bits, appended to `full` or, given with `air`, sent as they are. NXDN96 with EHR
// (nxdn96 = true): VCH frames and FACCH1 frames take turns (TS 1-B figure 4.1-5); the FACCH1 frames
// carry VCALL. The voice frames sent are appended to `sent`.
inline std::vector<int> call(const Call& c, bool nxdn96, std::mt19937& rng, std::vector<Frame>& sent,
                             std::vector<FullFrame>* full = nullptr, const std::vector<std::vector<int>>* air = nullptr) {
    size_t airAt = 0;
    std::vector<int> sym;
    uint8_t idle[18] = {0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};  // IDLE (01 0000), spare
    const auto vc = vcall(c);
    auto vcBits = bits(vc, 72);
    if (c.header) {
        std::vector<int> p = sacch(0, c.ran, idle);
        auto f = facch1(vc);
        p.insert(p.end(), f.begin(), f.end());
        p.insert(p.end(), f.begin(), f.end());
        frame(lich(0, 0, c.inbound), p, sym);
    }
    for (int sf = 0; sf < c.superframes; sf++) {
        for (int i = 0; i < 4; i++) {
            std::vector<int> p = sacch(3 - i, c.ran, vcBits.data() + 18 * i);
            if (nxdn96 && i % 2 == 1) {
                auto f = facch1(vc);
                p.insert(p.end(), f.begin(), f.end());
                p.insert(p.end(), f.begin(), f.end());
                frame(lich(2, 0, c.inbound), p, sym);
                continue;
            }
            // steal flag (TS 1-A table 5.2-1): 11 VCH only, 10 second half FACCH1, 01 first half FACCH1
            const int steal = c.steal && i == 2 ? 2 : c.steal && i == 3 ? 1 : 3;
            for (int k = 0; k < 4; k++) {
                if ((steal == 2 && k == 2) || (steal == 1 && k == 0)) {
                    auto f = facch1(vc);
                    p.insert(p.end(), f.begin(), f.end());
                }
                if ((steal == 2 && k >= 2) || (steal == 1 && k <= 1)) continue;
                if (c.mode == 3) {  // two of the four places make one full rate VCH
                    if (k % 2) continue;
                    if (air) {
                        const auto& v = (*air)[airAt++ % air->size()];
                        p.insert(p.end(), v.begin(), v.end());
                        continue;
                    }
                    FullFrame ff{};
                    for (int r = 0; r < 8; r++) for (int j = 0; j < (r < 4 ? 23 : r < 7 ? 15 : 7); j++) ff[(size_t)r][(size_t)j] = (char)(rng() & 1);
                    if (full) full->push_back(ff);
                    fullVch(ff, p);
                    continue;
                }
                Frame fr{};  // the 72 places of mbelib's layout that a VCH fills
                for (int t = 0; t < 36; t++) {
                    fr[DmrDecoder::rW[t]][DmrDecoder::rX[t]] = (char)(rng() & 1);
                    fr[DmrDecoder::rY[t]][DmrDecoder::rZ[t]] = (char)(rng() & 1);
                }
                sent.push_back(fr);
                vch(fr, p);
            }
            frame(lich(2, steal, c.inbound), p, sym);
        }
    }
    for (int r = 0; c.release && r < c.releases; r++) {
        std::vector<int> p = sacch(0, c.ran, idle);
        auto f = facch1(vcall(c, 0x08));
        p.insert(p.end(), f.begin(), f.end());
        p.insert(p.end(), f.begin(), f.end());
        frame(lich(0, 0, c.inbound), p, sym);
    }
    return sym;
}

// A repeater's hang time after a call: `frames` frames that carry IDLE only, in turn the
// superframe/idle setting of the LICH (SACCH parts with IDLE) and a non-superframe SACCH with IDLE and
// two FACCH1 with IDLE (TS 1-A table 5.2-2, 6.4.1.33)
inline std::vector<int> hangTime(int ran, int frames) {
    std::vector<int> sym;
    uint8_t idle[18] = {0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    std::vector<uint8_t> idleMsg(10, 0);
    idleMsg[0] = 0x10;
    for (int i = 0; i < frames; i++) {
        const bool superframe = i % 2 == 0;
        std::vector<int> p = sacch(superframe ? 3 - (i / 2) % 4 : 0, ran, idle);
        auto f = facch1(idleMsg);
        p.insert(p.end(), f.begin(), f.end());
        p.insert(p.end(), f.begin(), f.end());
        frame(lich(superframe ? 3 : 0, 0, false), p, sym);
    }
    return sym;
}

// Control channel frames (RCCH outbound): CAC with SITE_INFO, the Location ID `loc` (24 bits)
inline std::vector<int> controlChannel(int ran, uint32_t loc, int frames) {
    std::vector<int> sym;
    std::vector<uint8_t> m(18, 0);
    m[0] = 0x18;  // SITE_INFO (01 1000)
    m[1] = (uint8_t)(loc >> 16); m[2] = (uint8_t)(loc >> 8); m[3] = (uint8_t)loc;
    for (int i = 0; i < frames; i++) {
        std::vector<int> p = cac(ran, m);  // structure 00: single message, not the head of a superframe
        // E (collision control field, not read here) and the post field (table 4.4-3), not scrambled
        for (int k = 0; k < 12; k++) p.push_back(k % 2 ? 3 : -3);
        for (int k : {3, 3, 3, -3, 3, -3, 3, 3, -3, -3, -3, 3}) p.push_back(k);
        frame(0 << 5 | 0 << 3 | 0 << 1 | 1, p, sym, 8 + 150);
    }
    return sym;
}

inline void randomSymbols(std::vector<int>& s, int n, std::mt19937& rng) {
    static const int lv[4] = {3, 1, -1, -3};
    for (int i = 0; i < n; i++) s.push_back(lv[rng() & 3]);
}

// frequency deviation in Hz at sample rate fs: impulses of the symbol levels through the transmit
// filter; `unit` = deviation of level 1 (350 Hz NXDN48, 800 Hz NXDN96)
inline std::vector<double> deviation(const std::vector<int>& sym, double fs, int baud, double unit) {
    const double sps = fs / baud;
    // the filter at a whole number of samples per symbol, then resampled linearly
    const int isps = std::max(4, (int)std::lround(sps));
    const std::vector<float> h = NxdnDecoder::shaping(isps, 4, true);
    const int half = (int)h.size() / 2;
    const size_t ns = (size_t)(sym.size() * sps);
    std::vector<double> dev(ns, 0.0);
    for (size_t s = 0; s < sym.size(); s++) {
        const double c = (s + 0.5) * sps;
        const long lo = (long)std::ceil(c - half * sps / isps), hi = (long)std::floor(c + half * sps / isps);
        for (long i = std::max(0L, lo); i <= hi && i < (long)ns; i++) {
            const double t = (i - c) * isps / sps + half;  // position in the filter
            const int k = (int)std::floor(t);
            if (k < 0 || k + 1 >= (int)h.size()) continue;
            const double f = t - k;
            dev[(size_t)i] += sym[s] * unit * isps * (h[(size_t)k] * (1 - f) + h[(size_t)k + 1] * f);
        }
    }
    return dev;
}
}  // namespace nxdntx
