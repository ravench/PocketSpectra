// Replays a recording through the 9600 Bd packet decoder and lists the AX.25 frames found.
// Input: WAV, 16 bit, of the FM discriminator ("9600 port", not the speaker audio); other sample
// rates than 48 kHz are resampled linearly. No recordings are included.
// Usage: packet_file [1200] recording.wav [more.wav ...]     1200: AFSK, only frames with FX.25 or IL2P
#include "packet.h"
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

static std::string call(const uint8_t* a) {
    std::string s;
    for (int i = 0; i < 6; i++) if ((a[i] >> 1) != ' ') s += (char)(a[i] >> 1);
    int ssid = (a[6] >> 1) & 15;
    if (ssid) s += "-" + std::to_string(ssid);
    return s;
}

int main(int argc, char** argv) {
    int total = 0;
    const bool afsk = argc > 1 && !strcmp(argv[1], "1200");
    for (int a = afsk ? 2 : 1; a < argc; a++) {
        FILE* f = fopen(argv[a], "rb");
        if (!f) { perror(argv[a]); return 2; }
        std::vector<uint8_t> d;
        uint8_t buf[65536];
        for (size_t n; (n = fread(buf, 1, sizeof buf, f)) > 0;) d.insert(d.end(), buf, buf + n);
        fclose(f);
        // RIFF chunks: "fmt " gives channels and rate, "data" the samples
        int ch = 1, rate = 48000, bits = 16;
        size_t at = 12, start = 0, len = 0;
        while (d.size() >= 12 && at + 8 <= d.size()) {
            uint32_t sz = d[at + 4] | d[at + 5] << 8 | d[at + 6] << 16 | (uint32_t)d[at + 7] << 24;
            if (!memcmp(&d[at], "fmt ", 4) && at + 24 <= d.size()) {
                ch = d[at + 10] | d[at + 11] << 8;
                rate = d[at + 12] | d[at + 13] << 8 | d[at + 14] << 16 | d[at + 15] << 24;
                bits = d[at + 22] | d[at + 23] << 8;
            }
            if (!memcmp(&d[at], "data", 4)) { start = at + 8; len = std::min<size_t>(sz, d.size() - start); break; }
            at += 8 + sz + (sz & 1);
        }
        if (!len || bits != 16 || ch < 1 || rate < 8000) { fprintf(stderr, "%s: not a 16-bit WAV\n", argv[a]); return 2; }
        std::vector<float> x;
        for (size_t i = start; i + 2 * ch <= start + len; i += 2 * ch) x.push_back((int16_t)(d[i] | d[i + 1] << 8) / 32768.f);
        if (rate != PacketDecoder::kRate) {
            std::vector<float> y;
            double step = (double)rate / PacketDecoder::kRate;
            for (double t = 0; t + 1 < x.size(); t += step) { size_t i = (size_t)t; y.push_back(x[i] + (float)(t - i) * (x[i + 1] - x[i])); }
            x.swap(y);
        }
        PacketDecoder dec;
        AfskFecDecoder slow;
        std::vector<PacketFrame> frames;
        for (size_t i = 0; i < x.size(); i += 48000) {
            const size_t k = std::min<size_t>(48000, x.size() - i);
            if (afsk) slow.feed(&x[i], k); else dec.feed(&x[i], k);
            for (auto& p : afsk ? slow.poll() : dec.poll()) frames.push_back(std::move(p));
        }
        printf("%s: %.1f s, %d Hz, %zu frames\n", argv[a], x.size() / (double)PacketDecoder::kRate, rate, frames.size());
        for (auto& p : frames) {
            const std::vector<uint8_t>& fr = p.data;
            size_t n = 14;
            std::string hdr = call(&fr[7]) + ">" + call(&fr[0]);
            while (!(fr[n - 1] & 1)) { hdr += "," + call(&fr[n]) + (fr[n + 6] & 0x80 ? "*" : ""); n += 7; }
            printf("  %s ctl %02X, %zu bytes: ", hdr.c_str(), fr[n], fr.size() - n - 1);
            for (size_t i = n + 1; i < fr.size() && i < n + 61; i++) putchar(fr[i] >= 32 && fr[i] < 127 ? fr[i] : '.');
            static const char* kind[] = {"", " [FX.25", " [IL2P", " [IL2P+CRC"};
            if (p.kind != PacketFrame::Plain) printf("%s, %d bytes corrected]", kind[p.kind], p.fixed);
            printf("\n");
        }
        total += (int)frames.size();
    }
    printf("%d frames\n", total);
    return 0;
}
