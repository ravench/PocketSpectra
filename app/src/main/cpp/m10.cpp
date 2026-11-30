// SPDX-License-Identifier: GPL-2.0-or-later
// Meteomodem M10 decoder, see m10.h.
#include "m10.h"
#include <cstdio>

M10Decoder::M10Decoder(int sampleRate) : rx_(sampleRate, kSymbolRate) { reset(); }

void M10Decoder::reset() {
    rx_.reset();
    queue_.clear();
}

void M10Decoder::feed(const float* x, size_t n) {
    rx_.feed(x, n, [this](const uint8_t* f, int have) { return byte(f, have); });
}

// Called per received byte: false ends the frame.
bool M10Decoder::byte(const uint8_t* f, int n) {
    if (n == 1) return f[0] >= kStdLen && f[0] <= kMaxLen;
    if (n == 2) {
        if (!(f[1] == 0x9F || f[1] == 0xAF || f[1] == 0x49)) return false;
        syncs_.fetch_add(1);
    }
    if (n < f[0] + 1) return true;
    decode(f);
    return false;
}

static int32_t be32(const uint8_t* p) { return (int32_t)((uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3]); }
static int16_t be16(const uint8_t* p) { return (int16_t)(p[0] << 8 | p[1]); }

void M10Decoder::decode(const uint8_t* f) {
    const int len = f[0];
    if (meteomodemCheck(f, len - 1) != (uint16_t)(f[len - 1] << 8 | f[len])) return;
    if (f[1] == 0x49) return;
    SondeFrame fr;
    if (f[1] == 0x9F) {
        fr.type = "M10";
        fr.vE = be16(f + 0x04) / 200.0;
        fr.vN = be16(f + 0x06) / 200.0;
        fr.vU = be16(f + 0x08) / 200.0;
        fr.lat = be32(f + 0x0E) * (90.0 / 1073741824.0);
        fr.lon = be32(f + 0x12) * (90.0 / 1073741824.0);
        fr.alt = be32(f + 0x16) / 1000.0;
        fr.sats = f[0x1E];
        // byte 2 is the id of the GPS message (0x20); the sonde sends another value without GPS data
        fr.hasPos = f[2] == 0x20 && (fr.lat != 0 || fr.lon != 0);
    } else {
        fr.type = "M10+";
        fr.lat = be32(f + 0x04) / 1e6;
        fr.lon = be32(f + 0x08) / 1e6;
        fr.alt = (((int32_t)((uint32_t)f[0x0C] << 24 | (uint32_t)f[0x0D] << 16 | (uint32_t)f[0x0E] << 8)) >> 8) / 100.0;
        fr.vE = be16(f + 0x0F) / 100.0;
        fr.vN = be16(f + 0x11) / 100.0;
        fr.vU = be16(f + 0x13) / 100.0;
        fr.hasPos = fr.lat != 0 || fr.lon != 0;
    }
    // battery: 10 bit ADC with 2.5 V reference behind a divider (little endian)
    fr.batteryV = (float)((f[0x46] << 8 | f[0x45]) * (2.709 * 2.5 / 1023.0));
    // serial as on the label: "YMM T NSSSS" (year digit, month, type, batch digit, number)
    const uint8_t* s = f + 0x5D;
    const unsigned w = (unsigned)(s[3] | s[4] << 8);
    char sn[16];
    snprintf(sn, sizeof sn, "%1X%02u %1X %1u%04u", (unsigned)(s[2] >> 4), (unsigned)(s[2] & 15), (unsigned)(s[0] & 15), (w >> 13) & 7, w & 0x1FFF);
    fr.serial = sn;
    fr.frame = f[0x62];
    queue_.push(fr);
}
