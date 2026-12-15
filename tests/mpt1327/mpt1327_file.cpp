// SPDX-License-Identifier: GPL-2.0-or-later
// mpt1327_file: replays a raw recording through the app's MPT1327 receive path on the host
// (AnalogRx NFM 12.5 kHz, squelch open, complex channel samples -> Mpt1327Decoder) and prints
// only what the app shows: lock, channel type, system identity code, codeword and message counts.
// No recordings are included.
// Usage: mpt1327_file [--rate S/s] [--offset Hz] recording.cu8 [more.cu8 ...]
//   .cu8: unsigned 8-bit I/Q as the app records it; --rate 240000 (default) or 1920000,
//   --offset: channel minus centre frequency (default 0).
#include "analog_rx.h"
#include "audio_out.h"
#include "mpt1327.h"
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

static const char* kMsg[Mpt1327Decoder::MsgCount] = {"GTC", "ALOHA", "ACK", "AHOY", "MARK", "MAINT", "CLEAR", "MOVE", "BCAST", "MISC-RSVD", "SAM", "HEAD", "DATA", "SPARE"};

int main(int argc, char** argv) {
    int rate = AnalogRx::kNarrowRate;
    double offset = 0;
    int files = 0;
    for (int a = 1; a < argc; a++) {
        std::string o = argv[a];
        if (o == "--rate" && a + 1 < argc) { rate = atoi(argv[++a]); continue; }
        if (o == "--offset" && a + 1 < argc) { offset = atof(argv[++a]); continue; }
        FILE* f = fopen(argv[a], "rb");
        if (!f) { perror(argv[a]); return 2; }
        AudioOut ao;
        AnalogRx rx(ao);
        Mpt1327Decoder dec;
        rx.setInputRate(rate);
        rx.setOffset(offset);
        rx.setDemod(Demod::NFM, 12500);
        rx.setSquelch(-200.f);
        rx.setIqSink([&](const std::complex<float>* p, size_t n) { dec.feed(p, n); });
        std::vector<uint8_t> buf(16384);
        size_t total = 0;
        bool locked = false;
        for (size_t n; (n = fread(buf.data(), 1, buf.size(), f)) > 0;) {
            rx.onSamples(buf.data(), n & ~(size_t)1);
            total += n;
            locked |= dec.stats().locked;
        }
        fclose(f);
        auto st = dec.stats();
        printf("%s: %.1f s, %s, channel %s, SYS %d, %lld syncs, %lld good, %lld bad codewords, %lld system, %lld data\n", argv[a],
               total / 2.0 / rate, locked ? "control channel locked" : "no lock",
               st.channel == Mpt1327Decoder::ChannelControl ? "control" : st.channel == Mpt1327Decoder::ChannelTraffic ? "traffic/data" : "-",
               st.sys, st.syncs, st.good, st.bad, st.systemCodewords, st.dataCodewords);
        std::string m;
        for (int k = 0; k < Mpt1327Decoder::MsgCount; k++)
            if (st.msg[k]) m += std::string(" ") + kMsg[k] + "=" + std::to_string(st.msg[k]);
        if (!m.empty()) printf("   messages:%s\n", m.c_str());
        files++;
    }
    if (!files) { fprintf(stderr, "usage: mpt1327_file [--rate S/s] [--offset Hz] recording.cu8 ...\n"); return 2; }
    return 0;
}
