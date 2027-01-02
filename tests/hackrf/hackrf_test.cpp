// SPDX-License-Identifier: GPL-2.0-or-later
// Host test of the HackRF One / rad1o support (hackrf_util.h, hackrf_sdr.*), without a device:
// USB IDs against libhackrf's source and the app's device filter, the rate and its factor for
// every function, the decimation filter's response, synthetic signals through HackRfSdr and the
// fake libhackrf (fake_hackrf.cpp), gain table, frequency correction, the ADC level tap, a lost
// device, and that no transmit function of libhackrf is called anywhere in the app's code.
// Usage: hackrf_test <repository root>
#include "fake_hackrf.h"
#include "hackrf_sdr.h"
#include <complex>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <regex>
#include <set>
#include <sstream>
#include <thread>
#include <dirent.h>
#include <fcntl.h>
#include <unistd.h>

static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

static std::string readFile(const std::string& p) {
    std::ifstream f(p);
    std::stringstream s;
    s << f.rdbuf();
    return s.str();
}

// C/C++ source without comments and string or character literals
static std::string code(const std::string& src) {
    std::string o;
    for (size_t i = 0; i < src.size(); i++) {
        if (src.compare(i, 2, "//") == 0) { while (i < src.size() && src[i] != '\n') i++; o += '\n'; }
        else if (src.compare(i, 2, "/*") == 0) { size_t e = src.find("*/", i + 2); i = e == std::string::npos ? src.size() : e + 1; o += ' '; }
        else if (src[i] == '"' || src[i] == '\'') {
            const char q = src[i];
            for (i++; i < src.size() && src[i] != q; i++) if (src[i] == '\\') i++;
            o += "\"\"";
        } else o += src[i];
    }
    return o;
}

// |H(f)| in dB of the filter taps, f in cycles per sample of the input
static double responseDb(const std::vector<float>& h, double f) {
    std::complex<double> s = 0;
    for (size_t i = 0; i < h.size(); i++) s += (double)h[i] * std::polar(1.0, -2 * M_PI * f * (double)i);
    return 20 * std::log10(std::abs(s) + 1e-300);
}

// Collects what HackRfSdr hands on, from its own reader thread
struct Capture {
    std::mutex m;
    std::vector<uint8_t> buf;
    size_t want = 0, total = 0;  // total: all bytes handed on, also after the capture was full
    bool cancelled = false;
    HackRfSdr* dev = nullptr;
    static void cb(unsigned char* b, uint32_t n, void* ctx) {
        auto* c = static_cast<Capture*>(ctx);
        std::lock_guard<std::mutex> l(c->m);
        c->total += n;
        if (c->buf.size() < c->want) c->buf.insert(c->buf.end(), b, b + n);
        // once, as the engine's stopStream() does
        if (c->buf.size() >= c->want && !c->cancelled) { c->cancelled = true; c->dev->cancel(); }
    }
    // reads until [bytes] have come (or the device stops) and returns readAsync's result
    int run(HackRfSdr* d, size_t bytes) {
        dev = d; buf.clear(); want = bytes; total = 0; cancelled = false;
        d->resetBuffer();  // as Engine::startStream() does
        return d->readAsync(&Capture::cb, this, 0);
    }
};

// power (dB, relative to an amplitude of 1 ADC step) of the complex tone at hz in u8 I/Q at rate
static double toneDb(const std::vector<uint8_t>& iq, double rate, double hz, size_t skip) {
    std::complex<double> s = 0;
    const size_t n = (iq.size() - skip) / 2;
    for (size_t i = 0; i < n; i++) {
        const std::complex<double> x((double)iq[skip + 2 * i] - 127.5, (double)iq[skip + 2 * i + 1] - 127.5);
        s += x * std::polar(1.0, -2 * M_PI * hz * (double)i / rate);
    }
    return 20 * std::log10(std::abs(s) / (double)n + 1e-12);
}

int main(int argc, char** argv) {
    setvbuf(stdout, nullptr, _IOLBF, 0);
    const std::string root = argc > 1 ? argv[1] : ".";
    const std::string app = root + "/app/src/main/cpp/";

    printf("USB IDs\n");
    {
        const std::string c = readFile(root + "/third_party/hackrf/libhackrf/src/hackrf.c");
        auto id = [&](const char* name) {
            std::smatch m;
            std::regex re(std::string(name) + R"(\s*=\s*0x([0-9a-fA-F]+))");
            return std::regex_search(c, m, re) ? (int)std::stoul(m[1].str(), nullptr, 16) : -1;
        };
        CHECK(id("hackrf_usb_vid") == hackrf::kVendor && id("hackrf_one_usb_pid") == hackrf::kHackRfOne &&
              id("rad1o_usb_pid") == hackrf::kRad1o && id("hackrf_jawbreaker_usb_pid") == hackrf::kJawbreaker,
              "vendor 0x%04x, HackRF One 0x%04x, rad1o 0x%04x, Jawbreaker 0x%04x as in libhackrf's hackrf.c",
              hackrf::kVendor, hackrf::kHackRfOne, hackrf::kRad1o, hackrf::kJawbreaker);
        const std::string xml = readFile(root + "/app/src/main/res/xml/device_filter.xml");
        int found = 0;
        for (int p : {hackrf::kHackRfOne, hackrf::kRad1o, hackrf::kJawbreaker}) {
            char want[96];
            snprintf(want, sizeof want, "vendor-id=\"%d\" product-id=\"%d\"", hackrf::kVendor, p);
            if (xml.find(want) != std::string::npos) found++;
        }
        CHECK(found == 3, "device_filter.xml offers all three boards (%d of 3)", found);
        CHECK(std::string(hackrf::name(hackrf::kRad1o)) == "rad1o" && hackrf::name(0x6088) == nullptr, "names by product ID");
    }

    printf("receive only\n");
    {
        // every hackrf_* function anywhere in the app's native code must be one of these
        const std::set<std::string> rx = {
            "hackrf_open_by_fd", "hackrf_close", "hackrf_error_name", "hackrf_board_id_read", "hackrf_board_id_name",
            "hackrf_version_string_read", "hackrf_set_amp_enable", "hackrf_set_antenna_enable", "hackrf_set_lna_gain",
            "hackrf_set_vga_gain", "hackrf_set_freq", "hackrf_set_sample_rate", "hackrf_set_baseband_filter_bandwidth" /* the receive filter */, "hackrf_get_transfer_buffer_size",
            "hackrf_start_rx", "hackrf_stop_rx", "hackrf_is_streaming",
            // types, not functions
            "hackrf_device", "hackrf_transfer", "hackrf_error", "hackrf_board_id", "hackrf_sdr", "hackrf_util"};
        std::set<std::string> used, bad;
        int files = 0;
        DIR* d = opendir(app.c_str());
        for (dirent* e; d && (e = readdir(d));) {
            const std::string n = e->d_name;
            auto ends = [&](const char* x) { const size_t l = strlen(x); return n.size() > l && n.compare(n.size() - l, l, x) == 0; };
            if (!ends(".h") && !ends(".cpp")) continue;
            files++;
            const std::string s = code(readFile(app + n));
            std::regex re(R"(\bhackrf_\w+)");
            for (auto it = std::sregex_iterator(s.begin(), s.end(), re); it != std::sregex_iterator(); ++it) {
                used.insert(it->str());
                if (!rx.count(it->str())) bad.insert(it->str());
            }
            // and no libhackrf name or constant of sending: tx, transmit, transceiver, sweep
            std::regex all(R"(\b(hackrf|HACKRF)_\w+)");
            for (auto it = std::sregex_iterator(s.begin(), s.end(), all); it != std::sregex_iterator(); ++it) {
                std::string w = it->str();
                for (auto& ch : w) ch = (char)std::tolower((unsigned char)ch);
                if (w.find("tx") != std::string::npos || w.find("transmit") != std::string::npos ||
                    w.find("transceiver") != std::string::npos || w.find("sweep") != std::string::npos) bad.insert(it->str());
            }
        }
        if (d) closedir(d);
        std::string list;
        for (auto& b : bad) list += " " + b;
        CHECK(files > 50 && used.count("hackrf_start_rx") && bad.empty(), "%d files of app/src/main/cpp: only libhackrf's receive functions (%zu names)%s%s",
              files, used.size(), bad.empty() ? "" : ", not allowed:", list.c_str());
        // the check itself finds a transmit call
        const std::string probe = code("int x = hackrf_start_tx(d, cb, 0); // hackrf_stop_tx in a comment\n");
        CHECK(probe.find("hackrf_start_tx") != std::string::npos && probe.find("hackrf_stop_tx") == std::string::npos,
              "the check sees a call and skips a comment");
    }

    printf("rates\n");
    {
        // every rate the engine asks for (engine.cpp setMode, AnalogRx Fokus, rtl_tcp idle)
        const uint32_t rates[] = {1920000, 240000, 2048000, 250000, 2400000, 288000, 960000, 1200000};
        bool ok = true;
        std::string s;
        for (uint32_t r : rates) {
            const int k = hackrf::factor(r);
            const uint32_t hw = hackrf::hwRate(r);
            ok &= k >= 2 && hw == r * (uint32_t)k && hw >= hackrf::kMinHwRate && hw <= hackrf::kMaxHwRate && (uint64_t)r * (k - 1) < hackrf::kMinHwRate + r;
            char b[64];
            snprintf(b, sizeof b, " %.3f->%.3f", r / 1e6, hw / 1e6);
            s += b;
        }
        CHECK(ok, "each rate: the smallest multiple >= 2 and >= 2 MS/s (MS/s:%s)", s.c_str());
        CHECK(hackrf::hwRate(1920000) == 3840000 && hackrf::hwRate(240000) == 2160000, "radio 1.92 MS/s from 3.84, Fokus 240 kS/s from 2.16 MS/s");
        CHECK(hackrf::factor(16000000) == 1 && hackrf::hwRate(16000000) == 16000000 && hackrf::factor(20000001) == 0 && hackrf::factor(0) == 0, "television: 16 MS/s as they are, more than 20 MS/s refused");
        CHECK(hackrf::filter(16000000, 0.95) == 15000000, "television: filter of 15 MHz");
        CHECK(hackrf::filter(3840000) == 2500000 && hackrf::filter(2160000) == 1750000 && hackrf::filter(20000000) == 15000000,
              "baseband filter as libhackrf picks it: 2.5 MHz at 3.84 MS/s, 1.75 at 2.16, 15 at 20");
    }

    printf("decimation filter\n");
    for (int k : {2, 3, 7, 8, 9}) {
        hackrf::Decimator dec;
        dec.setup(k);
        const auto& h = dec.coefficients();
        double pass = 0, stop = -999;
        for (int i = 0; i <= 400; i++) {
            const double f = hackrf::Decimator::kPass / k * i / 400;
            pass = std::max(pass, std::fabs(responseDb(h, f)));
        }
        for (int i = 0; i <= 2000; i++) {
            const double f = hackrf::Decimator::kStop / k + (0.5 - hackrf::Decimator::kStop / k) * i / 2000;
            stop = std::max(stop, responseDb(h, f));
        }
        CHECK(pass < 0.05 && stop < -hackrf::Decimator::kStopDb, "k = %d, %d taps: flat within %.3f dB to %.2f of the output rate, from %.2f on %.1f dB or less",
              k, dec.taps(), pass, hackrf::Decimator::kPass, hackrf::Decimator::kStop, stop);
    }

    printf("samples through HackRfSdr\n");
    {
        int err = 1;
        HackRfSdr* d = HackRfSdr::open(open("/dev/null", O_RDONLY), &err);
        CHECK(d && err == 0 && d->describe() == "HackRF One" && !d->rtlTuner() && d->tunerType() == 0,
              "opened: «%s», no RTL tuner", d ? d->describe().c_str() : "-");
        CHECK(fakehrf::amp == 0 && fakehrf::antenna == 0 && fakehrf::lna == 16 && fakehrf::vga == 20,
              "at open: amplifier and antenna power off, LNA 16, VGA 20 dB (amp %d, antenna %d)", fakehrf::amp.load(), fakehrf::antenna.load());
        CHECK(d->setDirectSampling(2) == -1 && d->setDirectSampling(0) == 0 && d->setTunerBandwidth(300000) == -1,
              "no direct sampling, no tuner filter");

        // the radio's 1.92 MS/s: a station inside, a strong one outside that would fold onto
        // -620 kHz, a DC offset (LO leakage)
        CHECK(d->setSampleRate(1920000) == 0 && fakehrf::rate == 3840000.0, "1.92 MS/s asked: the HackRF runs at %.2f MS/s", fakehrf::rate.load() / 1e6);
        fakehrf::set({{300000, 40}, {1300000, 60}}, 0.7, 6, -4);
        Capture c;
        const uint64_t d0 = fakehrf::delivered;
        c.run(d, 3840000);  // 1 s at 1.92 MS/s
        const double got = (double)c.total / (double)(fakehrf::delivered - d0);
        CHECK(std::fabs(got - 0.5) < 0.01, "half the bytes come out (%.3f)", got);
        const size_t skip = 200000;  // past the first transfers (DC follows from the first one on)
        const double in = toneDb(c.buf, 1920000, 300000, skip), alias = toneDb(c.buf, 1920000, 1300000 - 1920000, skip);
        const double dc = toneDb(c.buf, 1920000, 0, skip);
        CHECK(std::fabs(in - 20 * std::log10(40.0)) < 0.2, "the station at +300 kHz keeps its level (%.2f dB, sent %.2f)", in, 20 * std::log10(40.0));
        CHECK(alias < 20 * std::log10(60.0) - 55, "the signal at +1.3 MHz is not folded onto -620 kHz (%.1f dB, %.1f below it)", alias, 20 * std::log10(60.0) - alias);
        CHECK(dc < 20 * std::log10(6.0) - 25, "the HackRF's own line at the centre is taken off (%.1f dB, offset sent %.1f dB)", dc, 20 * std::log10(7.2));

        // Fokus: 240 kS/s from 2.16 MS/s, a station at +50 kHz, one at +400 kHz outside
        CHECK(d->setSampleRate(240000) == 0 && fakehrf::rate == 2160000.0, "Fokus 240 kS/s: the HackRF runs at %.2f MS/s", fakehrf::rate.load() / 1e6);
        fakehrf::set({{50000, 30}, {400000, 60}}, 0.7);
        c.run(d, 480000);
        const double f50 = toneDb(c.buf, 240000, 50000, 100000), f400 = toneDb(c.buf, 240000, 400000 - 480000, 100000);
        CHECK(std::fabs(f50 - 20 * std::log10(30.0)) < 0.2 && f400 < 20 * std::log10(60.0) - 55,
              "Fokus: +50 kHz kept (%.2f dB), +400 kHz not folded onto -80 kHz (%.1f dB)", f50, f400);

        // the ADC level: a signal that clips outside the band is counted, though nothing of it
        // is left in what the engine gets
        std::atomic<uint64_t> clip{0}, seen{0};
        d->setLevelTap(&clip, &seen);
        d->setSampleRate(1920000);
        fakehrf::set({{1500000, 200}, {200000, 10}}, 0.7);
        c.run(d, 1000000);
        size_t railed = 0;
        for (size_t i = skip; i < c.buf.size(); i++) railed += c.buf[i] == 0 || c.buf[i] == 255;
        const double share = seen ? (double)clip / (double)seen : 0;
        CHECK(share > 0.3 && railed == 0, "clipping outside the band: %.0f %% of the ADC values counted, none at the rails after the filter", 100 * share);
        d->setLevelTap(nullptr, nullptr);

        // gain
        d->setGainMode(true);
        d->setGain(1100);
        const bool high = fakehrf::amp == 1 && fakehrf::lna + fakehrf::vga + 14 == 110;
        d->setGain(400);
        const bool mid = fakehrf::amp == 0 && fakehrf::lna == 40 && fakehrf::vga == 0;
        d->setGainMode(false);
        CHECK(high && mid && fakehrf::lna == 16 && fakehrf::vga == 20 && fakehrf::amp == 0,
              "gain 110 dB with the amplifier, 40 dB = LNA 40, back to the fixed 16/20 without it");
        CHECK(d->setBiasTee(true) == 0 && fakehrf::antenna == 1 && d->setBiasTee(false) == 0 && fakehrf::antenna == 0, "bias tee = antenna power, on and off");

        // ppm: frequency and rate
        d->setFrequency(1000000000);
        d->setPpm(10);
        CHECK(fakehrf::freq == hackrf::tuneHz(1000000000, 10) && fakehrf::freq == 999990000 && std::fabs(fakehrf::rate - 3840000 / 1.00001) < 0.01,
              "+10 ppm: 1 GHz asked as %llu Hz, the rate as %.2f Hz", (unsigned long long)fakehrf::freq.load(), fakehrf::rate.load());
        d->setPpm(0);
        CHECK(fakehrf::freq == 1000000000 && fakehrf::rate == 3840000.0, "0 ppm: back to the plain values");
        CHECK(d->setSampleRate(24000000) == -1 && fakehrf::rate == 3840000.0, "a rate that cannot be made is refused, the old one stays");
        CHECK(d->inFlightBytes() == (262144 + 32768) / 2, "samples in flight counted at the engine's rate (%zu bytes)", d->inFlightBytes());

        // a cancel left over from stopping the stream before (the engine repeats it until the reader
        // has gone) does not end the next stream: the engine resets the device first
        d->cancel();
        d->cancel();
        c.run(d, 100000);
        CHECK(c.buf.size() >= 100000, "a stale cancel before the next stream: it still runs (%zu bytes)", c.buf.size());
        d->cancel();
        CHECK(d->readAsync(&Capture::cb, &c, 0) == 0, "a cancel before readAsync without a reset in between: returns at once");

        // pulled out while receiving
        fakehrf::stopAfter = 3;
        const int r = c.run(d, 1u << 30);
        fakehrf::stopAfter = -1;
        CHECK(r == SdrDevice::kNoDevice, "the device stops while receiving: readAsync returns %d", r);
        delete d;
        CHECK(fakehrf::closed == 1, "closed");

        fakehrf::board = BOARD_ID_RAD1O;
        HackRfSdr* r1 = HackRfSdr::open(open("/dev/null", O_RDONLY), &err);
        CHECK(r1 && r1->describe() == "rad1o", "a rad1o names itself «%s»", r1 ? r1->describe().c_str() : "-");
        delete r1;
        fakehrf::failOpen = true;
        HackRfSdr* none = HackRfSdr::open(open("/dev/null", O_RDONLY), &err);
        fakehrf::failOpen = false;
        CHECK(!none && err < 0, "a device that cannot be opened: %d", err);
    }

    printf("gain table\n");
    {
        const auto g = hackrf::gains();
        bool ok = g.size() == 59 && g.front() == 0 && g.back() == 1160;
        for (int db = 0; db <= 116; db += 2) {
            const hackrf::Gain x = hackrf::gainFor(db);
            ok &= x.db() == db && x.lna % 8 == 0 && x.lna <= 40 && x.vga % 2 == 0 && x.vga <= 62 && x.amp == (db > 102);
        }
        CHECK(ok, "0 to 116 dB in 2 dB steps; LNA first in 8 dB steps, VGA the rest, amplifier only above 102 dB");
        CHECK(hackrf::gainNear(297).db() == 30 && hackrf::gainNear(-10).db() == 0 && hackrf::gainNear(5000).db() == 116, "nearest entry");
    }

    printf(fails ? "FAILED: %d\n" : "all passed\n", fails);
    return fails ? 1 : 0;
}
