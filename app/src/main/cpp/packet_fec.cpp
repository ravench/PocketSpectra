// SPDX-License-Identifier: GPL-2.0-or-later
// FX.25 and IL2P, see packet_fec.h.
#include "packet_fec.h"
#include "packet.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <utility>

// ------------------------------------------------------------------ Reed-Solomon

namespace {
struct Gf {
    uint8_t exp[510], log[256];
    Gf() {
        int x = 1;
        log[0] = 0;
        for (int i = 0; i < 255; i++) {
            exp[i] = exp[i + 255] = (uint8_t)x;
            log[x] = (uint8_t)i;
            x <<= 1;
            if (x & 0x100) x ^= 0x11D;
        }
    }
    int mul(int a, int b) const { return a && b ? exp[log[a] + log[b]] : 0; }
    int inv(int a) const { return exp[255 - log[a]]; }
};
const Gf gf;
}  // namespace

int rsCorrect(uint8_t* word, int n, int parity, int first) {
    uint8_t syn[64];
    bool clean = true;
    for (int i = 0; i < parity; i++) {
        int s = 0, root = gf.exp[first + i];
        for (int k = 0; k < n; k++) s = gf.mul(s, root) ^ word[k];
        syn[i] = (uint8_t)s;
        clean &= s == 0;
    }
    if (clean) return 0;
    // Berlekamp-Massey: error locator
    uint8_t loc[65] = {1}, old[65] = {1};
    int len = 0, shift = 1, lastD = 1;
    for (int i = 0; i < parity; i++) {
        int d = syn[i];
        for (int k = 1; k <= len; k++) d ^= gf.mul(loc[k], syn[i - k]);
        if (!d) {
            shift++;
            continue;
        }
        uint8_t keep[65];
        memcpy(keep, loc, sizeof keep);
        const int c = gf.mul(d, gf.inv(lastD));
        for (int k = 0; k + shift <= parity; k++) loc[k + shift] ^= (uint8_t)gf.mul(c, old[k]);
        if (2 * len <= i) {
            len = i + 1 - len;
            memcpy(old, keep, sizeof old);
            lastD = d;
            shift = 1;
        } else {
            shift++;
        }
    }
    if (2 * len > parity) return -1;
    uint8_t ev[64];  // error evaluator: syndromes times locator
    for (int i = 0; i < parity; i++) {
        int v = 0;
        for (int k = 0; k <= std::min(i, len); k++) v ^= gf.mul(loc[k], syn[i - k]);
        ev[i] = (uint8_t)v;
    }
    int found = 0, at[32], by[32];
    for (int p = 0; p < n && found < len; p++) {  // p: power of the position, 0 = the last byte
        const int xi = gf.exp[(255 - p) % 255], xi2 = gf.mul(xi, xi);
        int v = 0;
        for (int k = len; k >= 0; k--) v = gf.mul(v, xi) ^ loc[k];
        if (v) continue;
        int num = 0, den = 0;
        for (int k = parity - 1; k >= 0; k--) num = gf.mul(num, xi) ^ ev[k];
        for (int k = len % 2 ? len : len - 1; k >= 1; k -= 2) den = gf.mul(den, xi2) ^ loc[k];  // derivative
        if (!den) return -1;
        // Forney: X^(1 - first) * evaluator / derivative
        at[found] = n - 1 - p;
        by[found++] = gf.mul(gf.mul(num, gf.inv(den)), first ? 1 : gf.exp[p]);
    }
    if (found != len) return -1;  // also when an error lies in the zeros of a shortened word
    for (int i = 0; i < len; i++) word[at[i]] ^= (uint8_t)by[i];
    return len;
}

// ------------------------------------------------------------------ FX.25

namespace {
struct FxTag { uint64_t value; int data, parity; };
const FxTag kTags[11] = {
    {0xB74DB7DF8A532F3Eull, 239, 16}, {0x26FF60A600CC8FDEull, 128, 16}, {0xC7DC0508F3D9B09Eull, 64, 16},
    {0x8F056EB4369660EEull, 32, 16},  {0x6E260B1AC5835FAEull, 223, 32}, {0xFF94DC634F1CFF4Eull, 128, 32},
    {0x1EB7B9CDBC09C00Eull, 64, 32},  {0xDBF869BD2DBB1776ull, 32, 32},  {0x3ADB0C13DEAE2836ull, 191, 64},
    {0xAB69DB6A543188D6ull, 128, 64}, {0x4A4ABEC4A724B796ull, 64, 64},
};
constexpr int kTagErrors = 8;  // any two tags differ in 32 bits
}  // namespace

void PacketFec::reset() { *this = PacketFec(); }

void PacketFec::bit(int raw, int data, std::vector<PacketFrame>& out) {
    fx25(data, out);
    il2p(raw, out);
}

void PacketFec::fx25(int b, std::vector<PacketFrame>& out) {
    if (fxTag_ >= 0) {
        const FxTag& t = kTags[fxTag_];
        size_t byte = fxBits_ / 8;
        // the zeros left out on the air lie between data and check bytes
        if (byte >= (size_t)t.data) byte += 255 - t.parity - t.data;
        if (b) fxBlock_[byte] |= (uint8_t)(1 << (fxBits_ & 7));
        if (++fxBits_ == (size_t)(t.data + t.parity) * 8) {
            fxTag_ = -1;
            tag_ = 0;
            const int fixed = rsCorrect(fxBlock_, 255, t.parity, 1);
            if (fixed < 0) return;
            HdlcDeframer h(255);
            for (int i = 0; i < t.data * 8; i++) {
                if (h.bit(fxBlock_[i / 8] >> (i & 7) & 1) != HdlcDeframer::Frame) continue;
                const auto& f = h.frame();
                if (f.size() < 17 || !HdlcDeframer::fcsOk(f.data(), f.size()) || !PacketDecoder::ax25Addresses(f.data(), f.size() - 2)) continue;
                out.push_back({{f.begin(), f.end() - 2}, PacketFrame::Fx25, fixed});
            }
            return;
        }
    }
    // also looked for inside a block: a sender that broke off must not cost the next packet
    tag_ = tag_ >> 1 | (uint64_t)b << 63;
    for (int i = 0; i < 11; i++) {
        if (__builtin_popcountll(tag_ ^ kTags[i].value) > kTagErrors) continue;
        fxTag_ = i;
        fxBits_ = 0;
        memset(fxBlock_, 0, sizeof fxBlock_);
        return;
    }
}

// ------------------------------------------------------------------ IL2P

namespace {
constexpr uint32_t kSync = 0xF15E48;
constexpr int kHead = 13, kHeadParity = 2, kCrc = 4;
const uint8_t kHamming[16] = {0x00, 0x71, 0x62, 0x13, 0x54, 0x25, 0x36, 0x47, 0x38, 0x49, 0x5A, 0x2B, 0x6C, 0x1D, 0x0E, 0x7F};

// x^9 + x^4 + 1, started anew for every block
void descramble(uint8_t* p, int n) {
    int s = 0x1F0;
    for (int i = 0; i < n; i++) {
        int o = 0;
        for (int k = 7; k >= 0; k--) {
            const int in = p[i] >> k & 1;
            o |= ((in ^ s) & 1) << k;
            s = (s >> 1 | in << 8) ^ in << 3;
        }
        p[i] = (uint8_t)o;
    }
}

// a field spread over bit [bit] of [width] header bytes from [first] on, highest bit first
int field(const uint8_t* h, int bit, int first, int width) {
    int v = 0;
    for (int i = 0; i < width; i++) v = v << 1 | (h[first + i] >> bit & 1);
    return v;
}
bool typeOne(const uint8_t* h) { return field(h, 7, 1, 1); }
int payloadBytes(const uint8_t* h) { return field(h, 7, 2, 10); }

struct Blocks { int count, small, large, parity, coded; };  // [large] blocks of small + 1 bytes come first
Blocks blocks(const uint8_t* h) {
    const int n = payloadBytes(h);
    const bool full = field(h, 7, 0, 1);  // 16 check bytes; reserved, but always set, since draft 0.6
    if (!n) return {0, 0, 0, 0, 0};
    Blocks b;
    b.count = full ? (n + 238) / 239 : (n + 246) / 247;
    b.small = n / b.count;
    b.large = n - b.count * b.small;
    b.parity = full ? 16 : b.small <= 61 ? 2 : b.small <= 123 ? 4 : b.small <= 185 ? 6 : 8;
    b.coded = n + b.count * b.parity;
    return b;
}

// Six callsign characters: letters, digits, '-' and '/', then only spaces. Two check bytes let one in
// 17 random headers pass; this takes out what noise makes of them.
bool plausibleCall(const uint8_t* p) {
    bool end = false;
    for (int i = 0; i < 6; i++) {
        const int c = (p[i] & 0x3F) + 0x20;
        if (c == ' ') {
            if (i == 0) return false;
            end = true;
        } else if (end || !((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '/')) {
            return false;
        }
    }
    return true;
}

// AX.25 address, control and PID bytes from a type 1 header
std::vector<uint8_t> ax25Header(const uint8_t* h) {
    static const uint8_t pids[16] = {0xF0, 0xF0, 0x20, 0x01, 0x06, 0x07, 0x08, 0xF0, 0xF0, 0xF0, 0xF0, 0xCC, 0xCD, 0xCE, 0xCF, 0xF0};
    static const uint8_t unnumbered[8] = {0x2F, 0x43, 0x0F, 0x63, 0x87, 0x03, 0xAF, 0xE3};  // SABM DISC DM UA FRMR UI XID TEST
    const int pid = field(h, 6, 1, 4), c = field(h, 6, 5, 7), pf = (c >> 6) << 4;
    int control, command = c >> 2 & 1;
    bool hasPid = false;
    if (pid == 0) {
        control = 0x01 | (c & 3) << 2 | pf | (c >> 3 & 7) << 5;
    } else if (pid == 1 || field(h, 6, 0, 1)) {
        control = unnumbered[c >> 3 & 7] | pf;
        hasPid = (control & 0xEF) == 0x03;
    } else {
        control = (c & 7) << 1 | pf | (c >> 3 & 7) << 5;
        command = 1;
        hasPid = true;
    }
    std::vector<uint8_t> f;
    for (int a = 0; a < 2; a++) {
        for (int i = 0; i < 6; i++) f.push_back((uint8_t)(((h[a * 6 + i] & 0x3F) + 0x20) << 1));
        const int ssid = a ? h[12] & 15 : h[12] >> 4;
        f.push_back((uint8_t)(0x60 | (command != a ? 0x80 : 0) | ssid << 1 | a));
    }
    f.push_back((uint8_t)control);
    if (hasPid) f.push_back(pids[pid]);
    return f;
}
}  // namespace

bool PacketFec::il2pHeader() {
    headFixed_ = rsCorrect(buf_.data(), kHead + kHeadParity, kHeadParity, 0);
    if (headFixed_ < 0) return false;
    memcpy(head_, buf_.data(), kHead);
    descramble(head_, kHead);
    if (typeOne(head_)) return plausibleCall(head_) && plausibleCall(head_ + 6);
    // transparent: nothing but the length (and the FEC level)
    int other = head_[12];
    for (int i = 0; i < 12; i++) other |= head_[i] & 0x7F;
    return other == 0 && payloadBytes(head_) >= 15;
}

bool PacketFec::il2pEnd(std::vector<PacketFrame>& out) {
    const Blocks b = blocks(head_);
    PacketFrame f;
    f.fixed = headFixed_;
    if (typeOne(head_)) f.data = ax25Header(head_);
    bool sure = true;              // without a CRC too
    bool guess = headFixed_ > 0;   // few check bytes had something to correct: that can go wrong
    int at = 0;
    for (int i = 0; i < b.count; i++) {
        const int n = b.small + (i < b.large);
        const int e = rsCorrect(&buf_[at], n + b.parity, b.parity, 0);
        if (e < 0) return false;
        if (b.parity < 16 && 2 * e == b.parity) sure = false;
        if (b.parity < 16 && e) guess = true;
        f.fixed += e;
        descramble(&buf_[at], n);
        f.data.insert(f.data.end(), buf_.begin() + at, buf_.begin() + at + n);
        at += n + b.parity;
    }
    if (!PacketDecoder::ax25Addresses(f.data.data(), f.data.size())) return false;
    // the four bytes behind it: a CRC of this frame?
    int sent = 0, wrong = 0;
    for (int i = 0; i < kCrc; i++) {
        int best = 0, dist = 9;
        for (int v = 0; v < 16; v++) {
            const int d = __builtin_popcount(kHamming[v] ^ buf_[at + i]);
            if (d < dist) {
                dist = d;
                best = v;
            }
        }
        sent = sent << 4 | best;
        wrong += dist;
    }
    // The header has one command/response bit for the two of AX.25 (APRS senders often set both
    // alike): the CRC tells which they were.
    const uint8_t dst = f.data[6], src = f.data[13];
    for (int k = 0; k < (typeOne(head_) ? 4 : 1); k++) {
        f.data[6] = (uint8_t)(dst ^ (k & 2) << 6);
        f.data[13] = (uint8_t)(src ^ (k & 1) << 7);
        if (PacketDecoder::crc16(f.data.data(), f.data.size()) != sent) continue;
        f.kind = PacketFrame::Il2pCrc;
        out.push_back(std::move(f));
        return true;
    }
    f.data[6] = dst;
    f.data[13] = src;
    // A CRC, but of something else, after a doubtful correction: it went wrong. All zeros are the silence of a sender
    // without CRC; "AX.25 layer 3" stands for many PIDs, so its CRC cannot be checked.
    const bool layer3 = typeOne(head_) && field(head_, 6, 1, 4) == 2;
    if (guess && wrong <= 1 && sent != 0 && !layer3) return true;
    f.kind = PacketFrame::Il2p;
    if (sure) out.push_back(std::move(f));
    return false;
}

void PacketFec::il2p(int b, std::vector<PacketFrame>& out) {
    acc_ = acc_ << 1 | (uint32_t)b;
    if (state_ == Sync) {
        const int d = __builtin_popcount((acc_ ^ kSync) & 0xFFFFFF);
        if (d > 1 && d < 23) return;
        flip_ = d > 1 ? 0xFF : 0;
        state_ = Header;
        got_ = 0;
        need_ = (kHead + kHeadParity) * 8;
        buf_.clear();
        return;
    }
    // a sync word in a header: the first one was noise in front of the packet
    const uint32_t again = (acc_ ^ kSync) & 0xFFFFFF;
    if (state_ == Header && got_ >= 23 && (again == 0 || again == 0xFFFFFF)) {
        flip_ = again ? 0xFF : 0;
        got_ = 0;
        buf_.clear();
        return;
    }
    if (++got_ % 8 == 0) buf_.push_back((uint8_t)((acc_ & 0xFF) ^ flip_));
    if (got_ < need_) return;
    got_ = 0;
    if (state_ == Header) {
        if (!il2pHeader()) {
            state_ = Sync;
            return;
        }
        buf_.clear();
        need_ = blocks(head_).coded * 8;
        state_ = Payload;
        if (need_) return;
    }
    if (state_ == Payload) {
        need_ = kCrc * 8;
        state_ = Crc;
        return;
    }
    state_ = Sync;
    if (il2pEnd(out)) return;
    // no CRC: the next packet may have begun in these bits
    const uint32_t bits = acc_;
    acc_ = 0;
    for (int i = 31; i >= 0; i--) il2p(bits >> i & 1, out);
}

// ------------------------------------------------------------------ several demodulators

void PacketPick::add(PacketFrame f, long now) {
    if (!have_) {
        have_ = true;
        since_ = now;
        best_ = std::move(f);
        return;
    }
    const bool a = best_.kind == PacketFrame::Il2p, b = f.kind == PacketFrame::Il2p;  // without CRC
    if (a != b ? a : f.fixed < best_.fixed) best_ = std::move(f);
}

void PacketPick::step(long now, std::vector<PacketFrame>& out) {
    if (!have_ || now - since_ < window_) return;
    have_ = false;
    if (out.size() < 256) out.push_back(std::move(best_));
}

// ------------------------------------------------------------------ 1200 Bd AFSK

void AfskFecDecoder::reset() {
    for (int i = 0; i < kTable; i++) {  // whole periods of both tones
        const double w = 2 * 3.14159265358979323846 * i / kRate;
        table_[i][0] = (float)std::cos(1200 * w);
        table_[i][1] = (float)std::sin(1200 * w);
        table_[i][2] = (float)std::cos(2200 * w);
        table_[i][3] = (float)std::sin(2200 * w);
    }
    memset(hist_, 0, sizeof hist_);
    for (double& s : sum_) s = 0;
    at_ = phase_ = 0;
    now_ = 0;
    for (Decider& d : dec_) {
        d.prev = d.t = 0;
        d.fec.reset();
    }
    pick_.reset();
    std::lock_guard<std::mutex> l(mtx_);
    out_.clear();
}

void AfskFecDecoder::feed(const float* x, size_t n) {
    static const float weight[kDeciders] = {0.5f, 0.71f, 1.f, 1.41f, 2.f};
    std::vector<PacketFrame> got, done;
    for (size_t i = 0; i < n; i++) {
        const float v = std::isfinite(x[i]) ? std::clamp(x[i], -100.f, 100.f) : 0.f;
        for (int k = 0; k < 4; k++) {
            const float p = v * table_[phase_][k];
            sum_[k] += (double)p - hist_[at_][k];
            hist_[at_][k] = p;
        }
        if (++phase_ == kTable) phase_ = 0;
        if (++at_ == kBit) at_ = 0;
        const float mark = (float)std::sqrt(sum_[0] * sum_[0] + sum_[1] * sum_[1]);
        const float space = (float)std::sqrt(sum_[2] * sum_[2] + sum_[3] * sum_[3]);
        now_++;
        for (int k = 0; k < kDeciders; k++) {
            Decider& d = dec_[k];
            const float y = mark - weight[k] * space, last = d.t;
            d.t += 1;
            if ((y > 0) != (d.prev > 0)) {  // the edge of a bit: the clock moves towards it
                const float at = last + d.prev / (d.prev - y);
                d.t -= 0.12f * (at < kBit / 2 ? at : at - kBit);
            }
            if (last < kBit / 2 && d.t >= kBit / 2) {
                d.fec.bit(d.prev + (y - d.prev) * (kBit / 2 - last) / (d.t - last) > 0, got);
                for (auto& f : got) pick_.add(std::move(f), now_);
                got.clear();
            }
            if (d.t >= kBit) d.t -= kBit;
            d.prev = y;
        }
        pick_.step(now_, done);
    }
    if (done.empty()) return;
    std::lock_guard<std::mutex> l(mtx_);
    for (auto& f : done) if (out_.size() < 256) out_.push_back(std::move(f));
}

std::vector<PacketFrame> AfskFecDecoder::poll() {
    std::lock_guard<std::mutex> l(mtx_);
    return std::exchange(out_, {});
}

// ------------------------------------------------------------------ 300 Bd

void HfFecDecoder::reset() {
    std::lock_guard<std::mutex> l(mtx_);
    for (PacketFec& f : fec_) f.reset();
    now_ = 0;
    pick_.reset();
    out_.clear();
}

void HfFecDecoder::bits(int branch, const uint8_t* b, size_t n) {
    if (branch < 0 || branch >= kBranches) return;
    std::lock_guard<std::mutex> l(mtx_);
    if (branch == 0) {
        now_ += (long)n;
        pick_.step(now_, out_);
    }
    std::vector<PacketFrame> got;
    for (size_t i = 0; i < n; i++) fec_[branch].bit(b[i] ? 1 : 0, got);
    for (auto& f : got) pick_.add(std::move(f), now_);
}

std::vector<PacketFrame> HfFecDecoder::poll() {
    std::lock_guard<std::mutex> l(mtx_);
    return std::exchange(out_, {});
}
