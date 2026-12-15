// SPDX-License-Identifier: GPL-2.0-or-later
// RDS decoder, see rds.h.
#include "rds.h"
#include <cstring>
#include <map>

using dsp::kPi;

namespace {
// offset words (IEC 62106): A, B, C, D and C' (version B groups)
constexpr uint16_t kOffset[5] = {0x0FC, 0x198, 0x168, 0x1B4, 0x350};
constexpr uint32_t kPoly = 0x5B9;  // x^10+x^8+x^7+x^5+x^4+x^3+1

// error patterns (bursts up to 2 bits) by syndrome
const std::map<uint16_t, uint32_t>& burstTable() {
    static std::map<uint16_t, uint32_t> t = [] {
        std::map<uint16_t, uint32_t> m;
        auto syn = [](uint32_t w) {
            for (int i = 25; i >= 10; i--)
                if (w >> i & 1) w ^= kPoly << (i - 10);
            return (uint16_t)(w & 0x3FF);
        };
        for (int pos = 0; pos < 26; pos++) {
            m[syn(1u << pos)] = 1u << pos;
            if (pos < 25) m.emplace(syn(3u << pos), 3u << pos);
        }
        return m;
    }();
    return t;
}

// RDS character set (EBU Latin, IEC 62106 Annex E) -> UTF-8, enough for German and
// the common Western European letters.
void appendChar(std::string& s, uint8_t c) {
    static const char* hi[128] = {
        // 0x80
        "á", "à", "é", "è", "í", "ì", "ó", "ò", "ú", "ù", "Ñ", "Ç", "Ş", "ß", "¡", "Ĳ",
        // 0x90
        "â", "ä", "ê", "ë", "î", "ï", "ô", "ö", "û", "ü", "ñ", "ç", "ş", "ğ", "ı", "ĳ",
        // 0xA0
        "ª", "α", "©", "‰", "Ğ", "ě", "ň", "ő", "π", "€", "£", "$", "←", "↑", "→", "↓",
        // 0xB0
        "º", "¹", "²", "³", "±", "İ", "ń", "ű", "µ", "¿", "÷", "°", "¼", "½", "¾", "§",
        // 0xC0
        "Á", "À", "É", "È", "Í", "Ì", "Ó", "Ò", "Ú", "Ù", "Ř", "Č", "Š", "Ž", "Đ", "Ŀ",
        // 0xD0
        "Â", "Ä", "Ê", "Ë", "Î", "Ï", "Ô", "Ö", "Û", "Ü", "ř", "č", "š", "ž", "đ", "ŀ",
        // 0xE0
        "Ã", "Å", "Æ", "Œ", "ŷ", "Ý", "Õ", "Ø", "Þ", "Ŋ", "Ŕ", "Ć", "Ś", "Ź", "Ŧ", "ð",
        // 0xF0
        "ã", "å", "æ", "œ", "ŵ", "ý", "õ", "ø", "þ", "ŋ", "ŕ", "ć", "ś", "ź", "ŧ", " ",
    };
    if (c >= 0x80) s += hi[c - 0x80];
    else if (c >= 0x20 && c < 0x7F) s += (char)c;
    else s += ' ';
}

// Converts n RDS characters to trimmed UTF-8.
std::string toUtf8(const char* p, int n) {
    std::string s;
    for (int i = 0; i < n; i++) appendChar(s, (uint8_t)p[i]);
    while (!s.empty() && s.back() == ' ') s.pop_back();
    size_t a = s.find_first_not_of(' ');
    return a == std::string::npos ? std::string() : s.substr(a);
}
}  // namespace

// 192 kHz MPX -> mix 57 kHz to 0 Hz -> 24 kHz -> 12 kHz complex baseband (~10 samples per bit).
RdsDecoder::RdsDecoder() {
    dec1_.init(8, 96, 3000.f, 192000.f);
    dec2_.init(2, 127, 2400.f, 24000.f);
    mix_.setFreq(-57000.0, 192000.0);
    hist_.assign(32, 0.f);
    burstTable();
    reset();
}

void RdsDecoder::reset() {
    std::lock_guard<std::mutex> lk(mtx_);
    info_ = Info();
    memset(ps_, ' ', sizeof ps_);
    memset(rt_, ' ', sizeof rt_);
    psSeen_ = 0;
    psNextAddr_ = -1;
    psLast_.clear();
    psConfirmed_ = false;
    rtSeen_ = 0;
    rtAB_ = -1;
    groups_ = 0;
    sync_ = false;
    bitsSince_ = 0;
    searchBits_ = 0;
    quality_ = 0;
    piCand_ = -1;
    piCount_ = 0;
    blocksInWin_ = badInWin_ = 0;
    hitN_ = 0;
}

// Remainder of the 26-bit block (16 data + 10 check bits) divided by the generator polynomial.
// For an error-free block it equals the offset word of its position (A/B/C/C'/D).
uint16_t RdsDecoder::syndrome(uint32_t w) {
    for (int i = 25; i >= 10; i--)
        if (w >> i & 1) w ^= kPoly << (i - 10);
    return (uint16_t)(w & 0x3FF);
}

void RdsDecoder::process(const float* mpx, size_t n) {
    if (tmp_.size() < n) {
        tmp_.resize(n);
        a_.resize(n / 8 + 16);
        b_.resize(n / 16 + 16);
    }
    for (size_t i = 0; i < n; i++) tmp_[i] = cf(mpx[i], 0.f);
    mix_.mix(tmp_.data(), n);
    size_t m = dec1_.process(tmp_.data(), n, a_.data());
    size_t k = dec2_.process(a_.data(), m, b_.data());
    for (size_t i = 0; i < k; i++) demodSample(b_[i]);
}

void RdsDecoder::demodSample(cf z) {
    // Costas loop (BPSK), error normalised by the average power
    cf r = z * cf(std::cos(phase_), -std::sin(phase_));
    pwr_ += 0.002f * (std::norm(r) - pwr_);
    float err = r.real() * r.imag() / (pwr_ + 1e-12f);
    err = std::clamp(err, -1.f, 1.f);
    freq_ = std::clamp(freq_ + 2e-6f * err, -0.01f, 0.01f);
    phase_ += freq_ + 0.003f * err;
    if (phase_ > kPi) phase_ -= 2 * kPi;
    if (phase_ < -kPi) phase_ += 2 * kPi;

    // biphase matched filter over one bit (first half +, second half -)
    hist_[hpos_] = r.real();
    hpos_ = (hpos_ + 1) % (int)hist_.size();
    const int L = 10, H = 5;
    float y = 0;
    for (int j = 0; j < L; j++) {
        float v = hist_[(hpos_ - 1 - j + 64) % (int)hist_.size()];
        y += j < H ? -v : v;  // newest samples are the second half
    }

    // Gardner clock recovery at the bit rate with linear interpolation
    float prev = prevY_;
    prevY_ = y;
    clk_ += 1.f;
    if (!haveMid_ && clk_ >= kSps / 2) {
        float f = clk_ - kSps / 2;
        midY_ = y - f * (y - prev);
        haveMid_ = true;
    }
    if (clk_ >= kSps) {
        float f = clk_ - kSps;
        float cur = y - f * (y - prev);
        amp_ += 0.01f * (cur * cur - amp_);
        float e = midY_ * (lastBit_ - cur) / (amp_ + 1e-12f);
        e = std::clamp(e, -1.f, 1.f);
        clk_ -= kSps;
        clk_ -= 0.06f * e;  // 0.02 needed >1 s to get back after a sample gap, 0.06 ~0.4 s at the same noise margin
        haveMid_ = false;
        lastBit_ = cur;
        int raw = cur > 0;
        bit(raw ^ lastRaw_);  // differential decoding
        lastRaw_ = raw;
    }
}

// Shifts in one data bit. The search for offset words runs on every bit: without sync it
// acquires once two blocks of the right types appear 1-4 blocks apart; in sync every 26th bit
// completes a block, and a confirmed pair at another bit position while the current blocks
// fail means a bit slip (sample gap, retune) - the decoder jumps there at once instead of
// waiting for the error counters.
void RdsDecoder::bit(int b) {
    reg_ = ((reg_ << 1) | (uint32_t)b) & 0x3FFFFFF;
    searchBits_++;
    bool aligned = sync_ && bitsSince_ + 1 >= 26;
    int t = -1;
    bool confirmed = false;
    uint16_t s = syndrome(reg_);
    for (int i = 0; i < 5; i++)
        if (s == kOffset[i]) t = i == 4 ? 2 : i;
    if (t >= 0) {
        // a block of the right type 1-4 blocks earlier confirms the match; random matches
        // (5 of 1024 words) are kept as well, so one of them cannot push out the real one.
        // Good blocks in sync are recorded too: after a loss the search starts from them.
        for (int h = 0; h < std::min(hitN_, kHits) && !confirmed; h++) {
            long d = searchBits_ - hitPos_[h];
            confirmed = d % 26 == 0 && d <= 26 * 4 && (hitType_[h] + d / 26) % 4 == t;
        }
        hitPos_[hitN_ % kHits] = searchBits_;
        hitType_[hitN_ % kHits] = t;
        hitN_++;
    }
    if (!sync_) {
        if (confirmed) acquire(t);
        return;
    }
    if (aligned) {
        bitsSince_ = 0;
        block(reg_, expect_);
        expect_ = (expect_ + 1) % 4;
        return;
    }
    bitsSince_++;
    if (confirmed && __builtin_popcount(recentBad_ & 0xF) >= 2) acquire(t);  // bit slip
}

// Block boundary found: the block just completed is of [type].
void RdsDecoder::acquire(int type) {
    sync_ = true;
    expect_ = (type + 1) % 4;
    bitsSince_ = 0;
    blocksInWin_ = badInWin_ = 0;
    sinceSync_ = badSinceSync_ = badRun_ = 0;
    recentBad_ = 0;
    memset(valid_, 0, sizeof valid_);
    grp_[type] = (uint16_t)(reg_ >> 10);
    valid_[type] = true;
    hitN_ = 0;
}

// Checks (and if possible corrects) one block. Sync is dropped
//   - right after acquisition when 3 of the first 8 blocks are bad: a false lock (two random offset
//     word matches, typical while the loops still settle after tuning) is left after ~0.2 s
//     instead of the 1.1 s the 50-block window needs,
//   - after 6 bad blocks in a row: a bit slip (sample gap, retune of the stick) makes every
//     following block bad; with a clean signal that never happens in sync,
//   - when more than 30 of 50 blocks are bad (signal too weak).
void RdsDecoder::block(uint32_t w, int idx) {
    uint16_t s = syndrome(w);
    bool ok = s == kOffset[idx] || (idx == 2 && s == kOffset[4]);
    if (!ok) {
        // single burst correction
        uint16_t want = kOffset[idx];
        auto& t = burstTable();
        auto it = t.find(s ^ want);
        if (it == t.end() && idx == 2) it = t.find(s ^ kOffset[4]);
        if (it != t.end()) {
            w ^= it->second;
            ok = true;
        }
    }
    if (idx == 0) memset(valid_, 0, sizeof valid_);
    grp_[idx] = (uint16_t)(w >> 10);
    valid_[idx] = ok;
    blocksInWin_++;
    if (!ok) badInWin_++;
    quality_ += 0.02f * ((ok ? 1.f : 0.f) - quality_);
    badRun_ = ok ? 0 : badRun_ + 1;
    recentBad_ = (recentBad_ << 1 | (ok ? 0u : 1u)) & 0xFFu;
    bool lost = badRun_ >= 6;
    if (sinceSync_ < 8) {
        sinceSync_++;
        if (!ok && ++badSinceSync_ >= 3) lost = true;
    }
    if (blocksInWin_ >= 50) {
        if (badInWin_ > 30) lost = true;
        blocksInWin_ = badInWin_ = 0;
    }
    if (lost) sync_ = false;  // search again (the search keeps its recent matches)
    if (idx == 3 && valid_[1]) group(grp_, valid_[2], valid_[3]);
    std::lock_guard<std::mutex> lk(mtx_);
    info_.synced = sync_;
    info_.quality = quality_;
    info_.blocks++;
    if (ok) info_.goodBlocks++;
}

// Interprets a complete group (blocks A-D). Group type is in block B:
//   0A/0B: programme service name (8 chars, 4 segments), TA, alternative frequencies (0A)
//   2A/2B: RadioText (64/32 chars), A/B flag clears the text when the station changes it
//   4A:    clock time and date (Modified Julian Day + local offset)
void RdsDecoder::group(const uint16_t* g, bool cValid, bool dValid) {
    std::lock_guard<std::mutex> lk(mtx_);
    // PI from block A (or C' in version B groups), accepted after it was seen twice
    if (valid_[0]) {
        if (g[0] == piCand_) {
            if (++piCount_ >= 2) info_.pi = g[0];
        } else {
            piCand_ = g[0];
            piCount_ = 1;
        }
    }
    uint16_t b = g[1];
    int type = b >> 12, ver = (b >> 11) & 1;
    info_.tp = (b >> 10) & 1;
    info_.pty = (b >> 5) & 31;
    info_.groups = ++groups_;
    if (type == 0) {
        info_.ta = (b >> 4) & 1;
        int addr = b & 3;
        if (addr == 3) info_.stereoFlag = (b >> 2) & 1;  // DI segment 0 = stereo
        if (dValid) {
            ps_[addr * 2] = (char)(g[3] >> 8);
            ps_[addr * 2 + 1] = (char)(g[3] & 0xFF);
            psSeen_ |= 1 << addr;
            // until a name was confirmed, the segments as they come (weak signal: all four seen in
            // any order, a misread segment is overwritten by the next good one). Once a name came
            // complete in order 0-3 twice in a row, only such a name replaces it, so a name the
            // station changes while sending it (dynamic PS, also switched in the middle of a
            // cycle) never shows as a mix ("RadiY Wü")
            if (!psConfirmed_ && psSeen_ == 0xF) {
                info_.ps = toUtf8(ps_, 8);
                psSeen_ = 0;  // the next update needs four fresh segments
            }
            if (addr == 0) psNextAddr_ = 0;
            if (addr == psNextAddr_) {
                psNext_[addr * 2] = ps_[addr * 2];
                psNext_[addr * 2 + 1] = ps_[addr * 2 + 1];
                psNextAddr_ = addr == 3 ? -1 : addr + 1;
                if (addr == 3) {
                    std::string name = toUtf8(psNext_, 8);
                    if (name == psLast_) {
                        info_.ps = name;
                        psConfirmed_ = true;
                    }
                    psLast_ = name;
                }
            } else {
                psNextAddr_ = -1;  // a segment lost or out of order: this cycle does not count
            }
        }
        if (ver == 0 && cValid) {
            for (int c : {g[2] >> 8, g[2] & 0xFF}) {
                if (c < 1 || c > 204) continue;
                bool have = false;
                for (int i = 0; i < info_.afCount; i++) have |= info_.af[i] == c;
                if (!have && info_.afCount < 25) info_.af[info_.afCount++] = c;
            }
        }
    } else if (type == 2) {
        int ab = (b >> 4) & 1, addr = b & 15;
        if (ab != rtAB_) {
            if (rtAB_ >= 0) memset(rt_, ' ', sizeof rt_);
            rtAB_ = ab;
            rtSeen_ = 0;
        }
        int len = ver == 0 ? 64 : 32;
        // two-character units: version A carries units 2*addr (block C) and 2*addr+1 (block D)
        if (ver == 0) {
            if (cValid) {
                rt_[addr * 4] = (char)(g[2] >> 8); rt_[addr * 4 + 1] = (char)(g[2] & 0xFF);
                rtSeen_ |= 1u << (addr * 2);
            }
            if (dValid) {
                rt_[addr * 4 + 2] = (char)(g[3] >> 8); rt_[addr * 4 + 3] = (char)(g[3] & 0xFF);
                rtSeen_ |= 1u << (addr * 2 + 1);
            }
        } else if (dValid) {
            rt_[addr * 2] = (char)(g[3] >> 8); rt_[addr * 2 + 1] = (char)(g[3] & 0xFF);
            rtSeen_ |= 1u << addr;
        }
        // text ends at CR or at the full length; publish once all units up to there are in
        int end = len;
        for (int i = 0; i < len; i++)
            if (rt_[i] == 0x0D && (rtSeen_ >> (i / 2) & 1)) { end = i; break; }
        int units = (end + 1) / 2;
        uint32_t need = units >= 32 ? 0xFFFFFFFFu : ((1u << units) - 1);
        if ((rtSeen_ & need) == need && end > 0) {
            info_.rt = toUtf8(rt_, end);
            info_.rtPartial.clear();
        } else {
            // not complete yet: show what is there, missing characters as dots
            std::string part;
            for (int u = 0; u < units; u++) {
                if (rtSeen_ >> u & 1) {
                    part.append(rt_ + 2 * u, rt_ + std::min(2 * u + 2, end));
                } else {
                    part += "\x01\x01";
                }
            }
            std::string utf;
            for (char c : part) {
                if (c == '\x01') utf += "·";
                else appendChar(utf, (uint8_t)c);
            }
            info_.rtPartial = utf;
        }
    } else if (type == 4 && ver == 0 && cValid && dValid) {
        // MJD -> calendar date: formula from IEC 62106 Annex G
        long mjd = ((long)(b & 3) << 15) | (g[2] >> 1);
        int hour = ((g[2] & 1) << 4) | (g[3] >> 12), minute = (g[3] >> 6) & 63;
        int off = (g[3] & 31) * ((g[3] >> 5) & 1 ? -30 : 30);
        if (hour > 23 || minute > 59 || mjd < 50000) return;
        long tot = mjd * 1440 + hour * 60 + minute + off;
        long day = tot / 1440;
        int hm = (int)(tot % 1440);
        int yp = (int)((day - 15078.2) / 365.25);
        int mp = (int)((day - 14956.1 - (int)(yp * 365.25)) / 30.6001);
        int d = (int)(day - 14956 - (int)(yp * 365.25) - (int)(mp * 30.6001));
        int k = (mp == 14 || mp == 15) ? 1 : 0;
        int y = yp + k + 1900, mo = mp - 1 - k * 12;
        char buf[48];
        snprintf(buf, sizeof buf, "%04d-%02d-%02d %02d:%02d %c%02d:%02d", y, mo, d, hm / 60, hm % 60,
                 off < 0 ? '-' : '+', std::abs(off) / 60, std::abs(off) % 60);
        info_.ct = buf;
    }
}

RdsDecoder::Info RdsDecoder::info() {
    std::lock_guard<std::mutex> lk(mtx_);
    return info_;
}
