// SPDX-License-Identifier: GPL-2.0-or-later
// Graw DFM decoder, see dfm.h.
#include "dfm.h"
#include <cmath>
#include <cstdio>

// 0x45CF, each bit as two symbols: 1 -> 01, 0 -> 10 (DFM-09; DFM-06 and DFM-17 send the opposite)
const char DfmDecoder::kHeader[33] = "10011010100110010101101001010101";

// The four data bits (d0 = first = MSB of the nibble), then four parity bits, each over three
// of the data bits.
uint8_t DfmDecoder::codeword(uint8_t n) {
    const int d0 = (n >> 3) & 1, d1 = (n >> 2) & 1, d2 = (n >> 1) & 1, d3 = n & 1;
    const int p = ((d1 ^ d2 ^ d3) << 3) | ((d0 ^ d2 ^ d3) << 2) | ((d0 ^ d1 ^ d3) << 1) | (d0 ^ d1 ^ d2);
    return (uint8_t)((n & 15) << 4 | p);
}

DfmDecoder::DfmDecoder(int sampleRate) : rx_(sampleRate, kSymbolRate, kHeader, 0.65f) { reset(); }

void DfmDecoder::clearId() {
    typeCh_ = 0;
    serial_.clear();
    haveRaw_ = 0;
    battery_ = 0;
}

void DfmDecoder::reset() {
    rx_.reset();
    nBits_ = 0;
    endCh_ = maxCh_ = snCh_ = haveHalf_ = 0;
    lastSn_ = sn_ = sn6_ = 0;
    clearId();
    seen_ = 0;
    lastId_ = 9;
    mode_ = -1;
    cur_ = SondeFrame();
    queue_.clear();
}

void DfmDecoder::feed(const float* x, size_t n) {
    float soft;
    for (size_t i = 0; i < n; i++) {
        rx_.push(x[i]);
        for (;;) {
            ManchesterRx::Event e = rx_.next(soft);
            if (e == ManchesterRx::kNone) break;
            if (e == ManchesterRx::kHeader) {
                nBits_ = 0;
                continue;
            }
            soft_[nBits_++] = soft;
            if (nBits_ == kDataBits) {
                frame();
                nBits_ = 0;
                rx_.endFrame();  // the next header follows at once
            }
        }
    }
}

// De-interleaves a block and decodes its code words to nibbles: the code word that fits the
// soft bits best. fixed = bits that had the wrong sign. False when a code word is not clear: the
// second best one is nearly as good (there is no checksum, a wrong code word would go unnoticed).
bool DfmDecoder::block(int offset, int words, uint8_t* nibbles, int& fixed) const {
    fixed = 0;
    for (int i = 0; i < words; i++) {
        float s[8], total = 0;
        for (int j = 0; j < 8; j++) {
            s[j] = soft_[offset + words * j + i];
            total += std::fabs(s[j]);
        }
        float best = -1e30f, second = -1e30f;
        int bestN = 0;
        for (int n = 0; n < 16; n++) {
            const uint8_t c = codeword((uint8_t)n);
            float m = 0;
            for (int j = 0; j < 8; j++) m += (c >> (7 - j)) & 1 ? s[j] : -s[j];
            if (m > best) {
                second = best;
                best = m;
                bestN = n;
            } else if (m > second) {
                second = m;
            }
        }
        if (best - second < kMinMargin * total) return false;
        const uint8_t c = codeword((uint8_t)bestN);
        for (int j = 0; j < 8; j++) fixed += ((c >> (7 - j)) & 1) != (s[j] > 0);
        nibbles[i] = (uint8_t)bestN;
    }
    return true;
}

void DfmDecoder::frame() {
    uint8_t conf[7], dat[13];
    int fixed;
    const bool confOk = block(0, 7, conf, fixed);
    if (confOk) syncs_.fetch_add(1);
    // other polarity: another sonde type (or a false header); what was collected is not its data
    if (rx_.inverted() != inverted_) {
        if (!confOk || fixed != 0) return;
        inverted_ = rx_.inverted();
        endCh_ = maxCh_ = snCh_ = haveHalf_ = 0;
        lastSn_ = sn_ = sn6_ = 0;
        clearId();
        seen_ = 0;
    }
    if (confOk) config(conf, fixed);
    if (block(56, 13, dat, fixed)) data(dat);
    if (block(160, 13, dat, fixed)) data(dat);
}

// 0xC is used by DFM-09P (pressure sensor) and by DFM-17: with a pressure sensor channel 6 is a
// measurement below the 220 kOhm reference value instead of a reference itself.
bool DfmDecoder::pressureType() const {
    if (typeCh_ == 0xD) return true;
    if (typeCh_ != 0xC || !(haveRaw_ & (1 << 6))) return false;
    const uint32_t v = raw_[6];  // 4 bit exponent, 20 bit mantissa
    return (double)(v & 0xFFFFF) / (double)(1u << (v >> 20)) < 220e3;
}

const char* DfmDecoder::typeName() const {
    switch (typeCh_) {
        case 0x6: return "DFM06";
        case 0x7:
        case 0x8: return sn6_ ? "DFM06P" : "PS15";
        // early DFM-17 use the channel of the DFM-09; they have 8-digit serials from 23... on and
        // the polarity of the DFM-06
        case 0xA: return sn_ >= 23000000 && inverted_ ? "DFM17" : "DFM09";
        case 0xB: return "DFM17";
        case 0xC: return pressureType() ? "DFM09P" : "DFM17";
        case 0xD: return "DFM17P";
        default: return "DFM";
    }
}

// One configuration channel: nibble 0 = channel number, nibbles 1..6 = value.
void DfmDecoder::config(const uint8_t* nib, int fixed) {
    const int id = nib[0];
    uint32_t v = 0;
    for (int i = 1; i < 7; i++) v = v << 4 | nib[i];
    const uint32_t low20 = v & 0xFFFFF;
    if (id > 4 && low20 == 0) endCh_ = id << 4 | nib[1];
    if (id > 5 && id > maxCh_ && fixed == 0 && nib[1] == 0xC) maxCh_ = id;

    if (id > 5 && (id == (endCh_ >> 4) + 1 || id == maxCh_)) {
        if ((endCh_ & 0x58) == 0x58) {
            // DFM-06: the six digits of the serial in one channel; taken when they arrive twice
            if (v == sn6_ && v != 0) {
                typeCh_ = id;
                char s[12];
                snprintf(s, sizeof s, "%06X", (unsigned)v);
                serial_ = s;
            } else {
                clearId();
            }
            sn6_ = v;
        } else if ((nib[1] == 0xC || nib[1] == 0x0) && nib[6] < 2) {
            // DFM-09/17 (xC....h) and PS-15 (x0....h): 16 bits per round, h = 0 upper, 1 lower half
            if (snCh_ != id) {
                haveHalf_ = 0;
                clearId();
            }
            snCh_ = id;
            half_[nib[6]] = (low20 >> 4) & 0xFFFF;
            haveHalf_ |= 1 << nib[6];
            if (haveHalf_ == 3) {
                const uint32_t sn = half_[0] << 16 | half_[1];
                if (sn == lastSn_ || lastSn_ == 0) {
                    typeCh_ = id;
                    sn_ = sn;
                    serial_ = std::to_string(sn);
                } else {
                    clearId();  // halves of two different numbers: wait for the next pair
                }
                lastSn_ = sn;
                haveHalf_ = 0;
            }
        }
    }
    if (id <= 8 && fixed == 0) {
        raw_[id] = v;
        haveRaw_ |= 1 << id;
    }
    // battery voltage in mV: channel 5, with a pressure sensor channel 7 (DFM-09 and later)
    if (typeCh_ >= 0xA && fixed == 0 && id == (pressureType() ? 7 : 5)) battery_ = ((v >> 4) & 0xFFFF) / 1000.f;
}

// One data packet: 12 nibbles (48 bits) and the packet number.
void DfmDecoder::data(const uint8_t* nib) {
    const int id = nib[12];
    if (id > 8) return;
    uint64_t d = 0;
    for (int i = 0; i < 12; i++) d = d << 4 | nib[i];
    const int32_t a = (int32_t)(uint32_t)(d >> 16);  // bits 0..31
    const uint16_t b = (uint16_t)d;                 // bits 32..47
    // the numbers go up within a second: a lower one starts the next second
    if (id <= lastId_) seen_ = 0;
    lastId_ = id;
    seen_ |= 1 << id;
    const bool packed = mode_ == 3 || mode_ == 4;
    switch (id) {
        case 0: {
            const int m = (int)((d >> 24) & 0xFF);
            mode_ = m >= 2 && m <= 4 ? m : -1;
            cur_.frame = (int)((d >> 16) & 0xFF);
            if (mode_ >= 3) speed_ = (int16_t)b / 100.0;
            break;
        }
        case 1:
            if (packed) { cur_.lat = a / 1e7; course_ = b / 100.0; }
            break;
        case 2:
            if (packed) { cur_.lon = a / 1e7; cur_.vU = (int16_t)b / 100.0; }
            else { cur_.lat = a / 1e7; speed_ = (int16_t)b / 100.0; }
            break;
        case 3:
            if (packed) cur_.alt = a / 100.0;  // above mean sea level
            else { cur_.lon = a / 1e7; course_ = b / 100.0; }
            break;
        case 4:
            if (!packed) { cur_.alt = a / 100.0; cur_.vU = (int16_t)b / 100.0; }  // above the ellipsoid
            break;
        case 8:
            cur_.sats = (int)(b >> 8);
            if ((seen_ & 0x1F) == 0x1F) {
                cur_.type = typeName();
                cur_.serial = serial_;
                cur_.batteryV = battery_;
                cur_.vE = speed_ * std::sin(course_ * M_PI / 180);
                cur_.vN = speed_ * std::cos(course_ * M_PI / 180);
                cur_.hasPos = (cur_.lat != 0 || cur_.lon != 0) && std::fabs(cur_.lat) <= 90 && std::fabs(cur_.lon) <= 180;
                queue_.push(cur_);
            }
            break;
    }
}
