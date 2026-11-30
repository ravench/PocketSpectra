// SPDX-License-Identifier: GPL-2.0-or-later
// Meteomodem M20 decoder, see m20.h.
#include "m20.h"
#include <cstdio>

M20Decoder::M20Decoder(int sampleRate) : rx_(sampleRate, kSymbolRate) { reset(); }

void M20Decoder::reset() {
    rx_.reset();
    queue_.clear();
}

void M20Decoder::feed(const float* x, size_t n) {
    rx_.feed(x, n, [this](const uint8_t* f, int have) { return byte(f, have); });
}

// Called per received byte: false ends the frame.
bool M20Decoder::byte(const uint8_t* f, int n) {
    if (n == 1) return f[0] >= kMinLen && f[0] <= kMaxLen;
    if (n == 2) {
        if (!(f[1] == 0x20)) return false;
        syncs_.fetch_add(1);
    }
    if (n < f[0] + 1) return true;
    decode(f);
    return false;
}

static int32_t be32(const uint8_t* p) { return (int32_t)((uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3]); }
static int16_t be16(const uint8_t* p) { return (int16_t)(p[0] << 8 | p[1]); }

void M20Decoder::decode(const uint8_t* f) {
    const int len = f[0];
    if (meteomodemCheck(f, len - 1) != (uint16_t)(f[len - 1] << 8 | f[len])) return;
    SondeFrame fr;
    fr.type = "M20";
    fr.alt = (f[0x08] << 16 | f[0x09] << 8 | f[0x0A]) / 100.0;
    fr.vE = be16(f + 0x0B) / 100.0;
    fr.vN = be16(f + 0x0D) / 100.0;
    fr.vU = be16(f + 0x18) / 100.0;
    fr.lat = be32(f + 0x1C) / 1e6;
    fr.lon = be32(f + 0x20) / 1e6;
    fr.hasPos = fr.lat != 0 || fr.lon != 0;
    fr.batteryV = f[0x26] * (3.3f / 255);
    // serial as on the label: "YMM-T-NSSSS" (year digit, month, type, batch digit, number)
    const unsigned sn = (unsigned)(f[0x12] | f[0x13] << 8 | f[0x14] << 16);
    char s[20];
    snprintf(s, sizeof s, "%u%02u-%u-%u%04u", (sn & 0x7F) / 12, (sn & 0x7F) % 12 + 1, ((sn >> 7) & 7) + 1, (sn >> 23) & 1, (sn >> 10) & 0x1FFF);
    fr.serial = s;
    fr.frame = f[0x15];
    queue_.push(fr);
}
