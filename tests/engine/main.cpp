// Engine host test: USB thread -> ring -> processing thread, stall watchdog and lost-stick handling,
// plus the rtl_tcp network source against a fake server on localhost, and a HackRF through the
// fake libhackrf (tests/hackrf/fake_hackrf.cpp).
#include <algorithm>
#include <chrono>
#include <cmath>
#include <vector>
#include <cstdio>
#include <fcntl.h>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>
#include "engine.h"
#include "fake_hackrf.h"
#include "wmbus_tx.h"
#include "rtl-sdr.h"
#include <arpa/inet.h>
#include <netinet/in.h>
#include <poll.h>
#include <string>
#include <sys/socket.h>
using namespace std::chrono;
static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

// Fake rtl_tcp server: sends the RTL0 header, then a byte counter at ~2 MB/s, and records commands.
struct FakeRtlTcp {
    int lfd = -1, port = 0;
    std::thread th;
    std::atomic<bool> quit{false}, garbage{false};
    std::mutex m;
    std::vector<std::pair<int, uint32_t>> cmds;
    bool has(int c, uint32_t v) { std::lock_guard<std::mutex> l(m); for (auto& x : cmds) if (x.first == c && x.second == v) return true; return false; }
    void start() {
        lfd = socket(AF_INET, SOCK_STREAM, 0);
        int one = 1;
        setsockopt(lfd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
        sockaddr_in a{};
        a.sin_family = AF_INET;
        a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        bind(lfd, (sockaddr*)&a, sizeof a);
        socklen_t len = sizeof a;
        getsockname(lfd, (sockaddr*)&a, &len);
        port = ntohs(a.sin_port);
        listen(lfd, 1);
        th = std::thread([this] {
            int c = accept(lfd, nullptr, nullptr);
            if (c < 0) return;
            if (garbage) { send(c, "HTTP/1.0 200", 12, MSG_NOSIGNAL); std::this_thread::sleep_for(milliseconds(300)); close(c); return; }
            uint8_t hdr[12] = {'R', 'T', 'L', '0'};
            uint32_t t = htonl(6), g = htonl(29);
            memcpy(hdr + 4, &t, 4);
            memcpy(hdr + 8, &g, 4);
            send(c, hdr, 12, MSG_NOSIGNAL);
            uint8_t buf[8192], k = 0, cb[5];
            size_t cbn = 0;
            while (!quit) {
                for (auto& b : buf) b = k++;
                if (send(c, buf, sizeof buf, MSG_NOSIGNAL) <= 0) break;
                pollfd p{c, POLLIN, 0};
                while (poll(&p, 1, 0) == 1 && recv(c, cb + cbn, 5 - cbn, MSG_DONTWAIT) > 0) {
                    // command bytes may arrive split, collect 5 at a time
                    cbn = 5;  // recv above reads up to the missing bytes; good enough on localhost
                    uint32_t v;
                    memcpy(&v, cb + 1, 4);
                    std::lock_guard<std::mutex> l(m);
                    cmds.push_back({cb[0], ntohl(v)});
                    cbn = 0;
                }
                std::this_thread::sleep_for(microseconds(4000));  // ~2 MB/s
            }
            close(c);
        });
    }
    void stop() { quit = true; if (th.joinable()) th.join(); close(lfd); }
};

static void tcpTests(Engine& e, const char* fifo) {
    // nothing listening: fails fast with -1
    {
        int s = socket(AF_INET, SOCK_STREAM, 0);
        sockaddr_in a{};
        a.sin_family = AF_INET;
        a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        bind(s, (sockaddr*)&a, sizeof a);
        socklen_t len = sizeof a;
        getsockname(s, (sockaddr*)&a, &len);
        int port = ntohs(a.sin_port);
        close(s);
        auto t0 = steady_clock::now();
        int r = e.openTcp("127.0.0.1", port, 2000);
        CHECK(r == -1 && steady_clock::now() - t0 < seconds(2), "rtl_tcp: no server -> %d", r);
    }
    // something else answers: -2
    {
        FakeRtlTcp g;
        g.garbage = true;
        g.start();
        int r = e.openTcp("127.0.0.1", g.port, 2000);
        CHECK(r == -2, "rtl_tcp: wrong server -> %d", r);
        g.stop();
    }
    // accepts but never sends the header (rtl_tcp busy with another client): -3
    {
        int l = socket(AF_INET, SOCK_STREAM, 0);
        sockaddr_in a{};
        a.sin_family = AF_INET;
        a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        bind(l, (sockaddr*)&a, sizeof a);
        socklen_t len = sizeof a;
        getsockname(l, (sockaddr*)&a, &len);
        listen(l, 1);
        int r = e.openTcp("127.0.0.1", ntohs(a.sin_port), 800);
        CHECK(r == -3, "rtl_tcp: busy server -> %d", r);
        close(l);
    }
    FakeRtlTcp srv;
    srv.start();
    int tuner = e.openTcp("127.0.0.1", srv.port, 2000);
    CHECK(tuner == 6 && e.isNetwork() && e.gains().size() == 29 && e.info().find("rtl_tcp 127.0.0.1") == 0 && e.info().find(", Tuner R828D") != std::string::npos,
          "rtl_tcp: connected, tuner %d, %zu gains, \"%s\"", tuner, e.gains().size(), e.info().c_str());
    // the server sends value = stream position mod 256, so an I sample (even position in the
    // FIFO) must always carry an even value, also across the gaps of a mode change
    std::atomic<uint64_t> got{0}, errors{0}, misaligned{0};
    std::thread reader([&] {
        int fd = open(fifo, O_RDONLY);
        uint8_t buf[65536], expect = 0;
        bool first = true;
        ssize_t n;
        uint64_t pos = 0;
        while ((n = read(fd, buf, sizeof buf)) > 0) {
            for (ssize_t i = 0; i < n; i++, pos++) {
                if (!first && buf[i] != expect) errors++;
                if ((buf[i] & 1) != (pos & 1)) misaligned++;
                first = false;
                expect = buf[i] + 1;
            }
            got += n;
        }
        close(fd);
    });
    e.raw.fifo.setPath(fifo);
    e.setMode(Mode::Ism);
    e.setHwFrequency(433920000);
    e.setGain(297);
    e.setPpm(0);  // the first correction of a connection goes out, also 0: the server keeps the last client's
    std::this_thread::sleep_for(milliseconds(1500));
    CHECK(got > 500000 && errors == 0 && e.msSinceData() >= 0 && e.msSinceData() < 500,
          "rtl_tcp: %.2f MB samples without gaps (errors %llu)", got / 1e6, (unsigned long long)errors.load());
    {
        uint64_t b0 = e.netBytes();
        std::this_thread::sleep_for(milliseconds(500));
        double mbit = (e.netBytes() - b0) * 8 / 0.5 / 1e6;
        CHECK(mbit > 5, "rtl_tcp: data rate counter %.1f Mbit/s", mbit);
    }
    CHECK(srv.has(0x02, 250000) && srv.has(0x01, 433920000) && srv.has(0x03, 1) && srv.has(0x04, 297),
          "rtl_tcp: rate, frequency and gain commands reached the server");
    {
        auto ppmCmds = [&] { int n = 0; std::lock_guard<std::mutex> l(srv.m); for (auto& c : srv.cmds) n += c.first == 0x05; return n; };
        const int first = ppmCmds();
        e.setPpm(0);
        e.setPpm(7);
        e.setPpm(7);
        std::this_thread::sleep_for(milliseconds(100));
        CHECK(first == 1 && srv.has(0x05, 0) && srv.has(0x05, 7) && ppmCmds() == 2,
              "rtl_tcp: ppm 0 sent once at the start (%d), a repeated value not again (%d more for 0, 7, 7)", first, ppmCmds() - first);
    }
    // I/Q alignment survives a mode change (samples are dropped while switching)
    e.setMode(Mode::Adsb);
    e.setMode(Mode::Ism);
    std::this_thread::sleep_for(milliseconds(800));
    uint64_t g0 = got;
    std::this_thread::sleep_for(milliseconds(500));
    CHECK(got > g0 && srv.has(0x02, 2400000) && misaligned == 0, "rtl_tcp: data flows again after mode change, I/Q aligned (%llu bytes off)", (unsigned long long)misaligned.load());
    {
        // level after a gain change over the network: nothing measured for 400 ms (the server's
        // queue may still hold samples at the old gain), then measured again
        double lv[3];
        e.setGain(328);
        std::this_thread::sleep_for(milliseconds(250));
        e.takeLevel(lv);
        CHECK(lv[2] <= 8192, "rtl_tcp: level 250 ms after a gain change: old samples skipped (%.0f counted)", lv[2]);
        std::this_thread::sleep_for(milliseconds(600));
        e.takeLevel(lv);
        CHECK(lv[2] > 50000, "rtl_tcp: level measured again after 400 ms (%.0f samples)", lv[2]);
        CHECK(srv.has(0x04, (uint32_t)-99) == false, "rtl_tcp: no negative gain sent so far");
        e.setGain(-99);  // FC0012's lowest step: a gain, not the tuner's AGC
        std::this_thread::sleep_for(milliseconds(100));
        uint32_t lastMode = 99;
        { std::lock_guard<std::mutex> l(srv.m); for (auto& c : srv.cmds) if (c.first == 0x03) lastMode = c.second; }
        CHECK(srv.has(0x04, (uint32_t)-99) && lastMode == 1, "rtl_tcp: -9.9 dB sent as a gain, tuner AGC not switched on (gain mode %u)", lastMode);
    }
    {
        // the osmocom protocol has no command for the tuner filter: none is sent, the state says so
        e.setMode(Mode::Analog);
        e.analogTune(145500000);
        e.refreshTunerFilter();
        int st[4];
        e.tunerFilter(st);
        bool other = false;
        { std::lock_guard<std::mutex> l(srv.m); for (auto& x : srv.cmds) other |= x.first > 0x0e; }
        CHECK(st[0] == -2 && !other, "rtl_tcp: no tuner filter command sent (state %d)", st[0]);
        e.setMode(Mode::Ism);
    }
    // server goes away: lost within the 5 s receive watchdog, close is quick
    srv.stop();
    auto t0 = steady_clock::now();
    while (!e.isLost() && steady_clock::now() - t0 < seconds(7)) std::this_thread::sleep_for(milliseconds(100));
    auto lostMs = duration_cast<milliseconds>(steady_clock::now() - t0).count();
    CHECK(e.isLost(), "rtl_tcp: server stop noticed after %lld ms", (long long)lostMs);
    t0 = steady_clock::now();
    e.close();
    auto closeMs = duration_cast<milliseconds>(steady_clock::now() - t0).count();
    CHECK(closeMs < 1500 && !e.isOpen(), "rtl_tcp: close took %lld ms", (long long)closeMs);
    reader.join();
}

// What Kotlin hands over as the USB descriptor: any open file will do for the fake driver.
static int stickFd() { return open("/dev/null", O_RDONLY | O_CLOEXEC); }
static bool fdOpen(int fd) { return fd >= 0 && fcntl(fd, F_GETFD) != -1; }

// The tuner filter per function (fake stick: R820T). It follows the function only: what the
// receiver uses around the stick centre plus 50 kHz (or 10 %) per side, the next step of the
// driver. Whole band for scanners/searches and the raw recording, automatic where narrowing does
// not help.
static void tunerFilterTests(Engine& e) {
    int st[4];
    auto state = [&] { e.tunerFilter(st); return st[0]; };
    {
        // what the receiver uses around the tuned frequency, with the AFC's real limit
        AnalogRx& a = e.analog;
        int nfm, am, cw, usb, wfm, sonde;
        a.setSondeDecoder(false);
        a.setDemod(Demod::NFM, 12500); nfm = a.usedHalfWidth();
        a.setDemod(Demod::AM, 6000); am = a.usedHalfWidth();
        a.setDemod(Demod::CW, 500); cw = a.usedHalfWidth();
        a.setDemod(Demod::USB, 2700); usb = a.usedHalfWidth();
        a.setDemod(Demod::WFM, 0); wfm = a.usedHalfWidth();
        a.setDemod(Demod::NFM, 15000); a.setSondeDecoder(true); sonde = a.usedHalfWidth(); a.setSondeDecoder(false);
        CHECK(nfm == 12500 && am == 6000 && cw == 750 && usb == 2800 && wfm == 100000 && sonde == 31500,
              "tuner filter: used half width NFM %d, AM %d (half the filter + AFC limit), CW %d, USB %d, WFM %d, sondes %d", nfm, am, cw, usb, wfm, sonde);
    }
    e.setTunerFilter(true);
    e.setTunerFilterWhole(false);
    e.setMode(Mode::Analog);
    e.analog.setSondeDecoder(false);
    e.analog.setDemod(Demod::NFM, 12500);
    e.analogTune(145500000);  // centre 145.8 MHz, station 300 kHz beside it
    e.refreshTunerFilter();   // jni.cpp does this after setDemod
    CHECK(fake::lastBw == 900000 && fake::appliedBw == 900000 && state() == 1 && st[1] == 900000,
          "tuner filter NFM 12.5 kHz 300 kHz off centre: request %lld, state %d, %d Hz", (long long)fake::lastBw.load(), st[0], st[1]);
    // the width changes only with the need: the same channel again writes nothing, a change skips
    // the settling in the spectrum
    int calls = fake::bwCalls;
    e.refreshTunerFilter();
    e.analogTune(145501000);
    CHECK(fake::bwCalls == calls, "tuner filter: unchanged width is not written again (%d writes)", fake::bwCalls - calls);
    e.analogTune(145640000);  // inside the window, 160 kHz from the centre: still covered, kept
    CHECK(fake::bwCalls == calls && fake::lastBw == 900000, "tuner filter: an NCO step that stays covered writes nothing, never narrows (%d writes)", fake::bwCalls - calls);
    // the gain control measures only what comes through the new width: a change restarts the level
    double lv[3];
    std::this_thread::sleep_for(milliseconds(200));
    e.takeLevel(lv);
    const bool measuring = lv[2] > 100000;
    uint32_t fl = e.spectrum.flushes();
    e.setTunerFilter(false);
    CHECK(fake::lastBw == 0 && e.spectrum.flushes() == fl + 1, "tuner filter change: the spectrum skips the settling (%u flushes)", e.spectrum.flushes() - fl);
    std::this_thread::sleep_for(milliseconds(5));
    e.takeLevel(lv);
    CHECK(measuring && lv[2] <= 16384, "level right after a tuner filter change: old samples skipped (%.0f counted)", lv[2]);
    e.refreshTunerFilter();  // the same width again: nothing written, nothing skipped
    std::this_thread::sleep_for(milliseconds(200));
    e.takeLevel(lv);
    CHECK(lv[2] > 100000, "level measured while the width stays (%.0f samples in 200 ms)", lv[2]);
    e.setTunerFilter(true);
    e.analogTune(145500000);
    e.analog.setDemod(Demod::WFM, 0);
    e.refreshTunerFilter();
    CHECK(fake::lastBw == 900000, "tuner filter WFM (+-100 kHz, 300 kHz off centre): %lld (900 kHz)", (long long)fake::lastBw.load());
    e.analog.setDemod(Demod::NFM, 15000);
    e.analog.setSondeDecoder(true);  // the sondes' wide AFC looks at +-24 kHz before the channel filter
    e.refreshTunerFilter();
    CHECK(fake::lastBw == 900000, "tuner filter sondes: %lld (900 kHz)", (long long)fake::lastBw.load());
    e.analog.setSondeDecoder(false);
    // scanner and searches: the whole band before the call returns, with the settling skipped
    fl = e.spectrum.flushes();
    e.setTunerFilterWhole(true);
    CHECK(fake::lastBw == 0 && state() == 0 && st[1] == 1950000 && e.spectrum.flushes() == fl + 1,
          "tuner filter while scanning: automatic at once (%lld, %d Hz)", (long long)fake::lastBw.load(), st[1]);
    e.setTunerFilterWhole(false);
    CHECK(fake::lastBw == 900000, "tuner filter after the scan: narrow again (%lld)", (long long)fake::lastBw.load());
    {
        // Pager wideband: its further channels come from the same input and must pass the filter
        // too. One 200 kHz above the station (100 kHz from the centre) is covered by the width in
        // force, and so is one outside the usable band (900 kHz from the centre: not decoded). One
        // 500 kHz below the station (800 kHz from the centre) needs more than 1.77 MHz. Without
        // the channels the filter is narrow again.
        const std::vector<std::string> fifos = {"/tmp/engine_test_p1", "/tmp/engine_test_p2", "/tmp/engine_test_p3"};
        calls = fake::bwCalls;
        e.setPagerChannels({144900000, 145500000, 145700000}, fifos);
        const bool nearKept = fake::lastBw == 900000 && fake::bwCalls == calls;
        e.setPagerChannels({145000000, 145500000, 145700000}, fifos);
        const int64_t wide = fake::lastBw;
        e.tunerFilter(st);
        const int wideHz = st[1];
        e.setPagerChannels({}, {});
        CHECK(nearKept && (wide == 0 || wide >= 1777600) && wideHz >= 1777600 && fake::lastBw == 900000,
              "tuner filter with wideband pager channels: near ones keep 900 kHz (%s), one 800 kHz from the centre: request %lld, %d Hz; without them %lld",
              nearKept ? "yes" : "no", (long long)wide, wideHz, (long long)fake::lastBw.load());
    }
    // the raw recording keeps the whole band from its first sample: what was taken before the width
    // changed, and while the tuner settles (40 ms, here 2 x 76.8 kB), does not go into the file
    // (the fake tags its samples: 0x55 before the change, 100 kB of 0x77 while the tuner settles, then 0xAA)
    const int64_t tx = fake::txFreq;
    fake::txFreq = 0;
    fake::filterChanged = false;
    fake::fillBefore = 0x55;
    std::this_thread::sleep_for(milliseconds(300));
    CHECK(e.recordIq("/tmp/engine_test_tf.cu8") && fake::lastBw == 0, "tuner filter during a raw recording: automatic at once (%lld)", (long long)fake::lastBw.load());
    std::this_thread::sleep_for(milliseconds(800));
    e.recordIq("");
    fake::fillBefore = -1;
    fake::txFreq = tx;
    {
        FILE* f = fopen("/tmp/engine_test_tf.cu8", "rb");
        size_t n = 0, early = 0;
        int c;
        while (f && (c = fgetc(f)) != EOF) { n++; if (c != 0xAA) early++; }
        if (f) fclose(f);
        CHECK(n > 100000 && early == 0, "raw recording starts after the width change and the settling: %zu bytes, %zu from before", n, early);
    }
    unlink("/tmp/engine_test_tf.cu8");
    // the record button while another call holds the engine's lock (as close() of a hung stick
    // does): it returns at once, the recording holds back every sample until the app's next poll
    // tick has set the whole band, then starts after the settling
    {
        const int64_t tx2 = fake::txFreq;
        fake::txFreq = 0;
        fake::filterChanged = false;
        fake::fillBefore = 0x55;
        std::atomic<bool> held{false};
        std::thread holder([&] { auto lk = e.lockForTest(); held = true; std::this_thread::sleep_for(milliseconds(700)); });
        while (!held) std::this_thread::sleep_for(milliseconds(5));
        auto r0 = steady_clock::now();
        const bool started = e.recordIq("/tmp/engine_test_tf2.cu8");
        const auto recMs = duration_cast<milliseconds>(steady_clock::now() - r0).count();
        std::this_thread::sleep_for(milliseconds(300));
        const uint64_t heldBack = e.iqRec.bytes();
        holder.join();
        e.setTunerFilterWhole(false);  // the app's poll tick
        const int64_t bwAfter = fake::lastBw;
        std::this_thread::sleep_for(milliseconds(800));
        e.recordIq("");
        fake::fillBefore = -1;
        fake::txFreq = tx2;
        FILE* f = fopen("/tmp/engine_test_tf2.cu8", "rb");
        size_t n = 0, early = 0;
        int c;
        while (f && (c = fgetc(f)) != EOF) { n++; if (c != 0xAA) early++; }
        if (f) fclose(f);
        unlink("/tmp/engine_test_tf2.cu8");
        CHECK(started && recMs < 400 && heldBack == 0 && bwAfter == 0 && n > 100000 && early == 0,
              "raw recording without the lock: returned in %lld ms, %llu bytes held back, width %lld after the next tick, %zu bytes, %zu from before",
              (long long)recMs, (unsigned long long)heldBack, (long long)bwAfter, n, early);
        CHECK(fake::lastBw == 900000, "tuner filter after that recording: narrow again (%lld)", (long long)fake::lastBw.load());
    }
    // a recording that cannot be opened does not hold the filter at the whole band
    CHECK(!e.recordIq("/nonexistent-dir/x.cu8") && fake::lastBw == 900000 && state() == 1, "raw recording that cannot start: the width stays (%lld)", (long long)fake::lastBw.load());
    CHECK(fake::lastBw == 900000, "tuner filter after the raw recording: narrow again (%lld)", (long long)fake::lastBw.load());
    e.setTunerFilter(false);
    CHECK(fake::lastBw == 0 && state() == 0, "tuner filter switched off: automatic");
    // direct sampling: no tuner in the path, nothing is written; leaving it sets the width again,
    // also an automatic one (librtlsdr sets the tuner up anew there)
    e.analog.setDemod(Demod::AM, 6000);
    e.setDirectSampling(true);
    calls = fake::bwCalls;
    e.analogTune(7100000);
    e.refreshTunerFilter();
    CHECK(fake::bwCalls == calls && state() == -3, "tuner filter in direct sampling: %d writes, state %d", fake::bwCalls - calls, st[0]);
    e.analogTune(145500000);
    CHECK(fake::bwCalls == calls + 1 && fake::lastBw == 0 && state() == 0, "tuner filter after leaving direct sampling, switched off: automatic written again (%d writes)", fake::bwCalls - calls);
    e.setTunerFilter(true);
    e.setDirectSampling(true);
    e.analogTune(7100000);
    e.analogTune(145500000);
    CHECK(fake::lastBw == 900000 && state() == 1, "tuner filter after leaving direct sampling: %lld, state %d", (long long)fake::lastBw.load(), st[0]);
    e.setDirectSampling(false);
    e.analogTune(145500000);
    // a write that fails: tried once, not again and again; the width is shown as unknown; a new need
    // tries at once
    fake::bwFails = true;
    calls = fake::bwCalls;
    for (int i = 0; i < 11; i++) e.setTunerFilter(false);  // automatic asked 11 times, every write fails
    const int failCalls = fake::bwCalls - calls;
    const int failState = state(), failWidth = st[1];
    fake::bwFails = false;
    e.setTunerFilter(true);
    CHECK(failCalls == 1 && failState == -6 && failWidth == 0 && state() == 1 && fake::lastBw == 900000,
          "tuner filter write fails: %d write for 11 updates, state %d, width %d; the next need is written (%lld)", failCalls, failState, failWidth, (long long)fake::lastBw.load());
    // ADS-B: the whole band; the new sample rate would bring back the last request (librtlsdr keeps
    // it), the engine sets the automatic width
    e.setMode(Mode::Adsb);
    CHECK(fake::lastBw == 0 && fake::appliedBw == 2400000 && state() == 0 && st[1] == 2430000,
          "tuner filter ADS-B: automatic, in force %lld Hz, %d Hz", (long long)fake::appliedBw.load(), st[1]);
    // DAB+: automatic (welle.io measures noise 788-954 kHz from the centre)
    e.setMode(Mode::Dab);
    CHECK(fake::lastBw == 0 && state() == 0, "tuner filter DAB+: automatic");
    // AIS: its two channels around 161.95 MHz: automatic is already the narrowest step
    e.setHwFrequency(161950000);
    e.setMode(Mode::Ais);
    CHECK(fake::lastBw == 0 && state() == 0 && st[1] == 350000, "tuner filter AIS: automatic, %d Hz", st[1]);
    // ACARS Europe: 131.525-131.850 MHz around 131.675 MHz
    e.setHwFrequency(131675000);
    e.acars.setChannels(131675000, {131525000, 131725000, 131825000, 131850000});
    e.setMode(Mode::Acars);
    CHECK(fake::lastBw == 550000 && state() == 1, "tuner filter ACARS Europe: %lld (550 kHz)", (long long)fake::lastBw.load());
    // Wireless M-Bus: its channel 868.95 MHz +-150 kHz, 250 kHz above the centre. A raw recording
    // running before ends on entering the mode, none starts in it (it would hold the meters'
    // identities), and the recogniser keeps nothing of a telegram after the mode is left
    const bool recBefore = e.recordIq("/tmp/engine_test_wmbus.cu8");
    e.setHwFrequency(WmbusRx::kCenterHz);
    e.setMode(Mode::Wmbus);
    CHECK(recBefore && !e.iqRec.active(), "Wireless M-Bus: the raw recording running before ended (%d)", (int)e.iqRec.active());
    CHECK(!e.recordIq("/tmp/engine_test_wmbus2.cu8") && !e.iqRec.active(), "Wireless M-Bus: no raw recording in the mode");
    std::this_thread::sleep_for(milliseconds(300));
    e.setMode(Mode::Idle);
    CHECK(e.wmbus.readersClear(), "Wireless M-Bus: the frame readers are empty after leaving the mode");
    remove("/tmp/engine_test_wmbus.cu8");
    remove("/tmp/engine_test_wmbus2.cu8");
    e.setMode(Mode::Idle);
    CHECK(fake::lastBw == 0, "tuner filter back to automatic when the function ends");
}

// Ordinary tuning moves the station by the NCO inside the band: the filter set at the last retune of
// the stick is kept while it covers the station, never narrowed, widened at most once per window;
// the next retune sets it afresh. Counts the writes over tuning sequences.
static void tunerFilterTuningTests(Engine& e) {
    struct Seq { const char* name; Demod d; int bw; int64_t start; int64_t step; int n; };
    const Seq seqs[] = {
        {"WFM 100 kHz up", Demod::WFM, 0, 100000000, 100000, 40},
        {"WFM 100 kHz down", Demod::WFM, 0, 104000000, -100000, 40},
        {"NFM 12.5 kHz up", Demod::NFM, 12500, 145000000, 12500, 120},
        {"AM 8.33 kHz up", Demod::AM, 8330, 118000000, 8333, 150},
    };
    e.setTunerFilter(true);
    e.setTunerFilterWhole(false);
    e.setMode(Mode::Analog);
    auto run = [&](const char* name, Demod d, int bw, const std::vector<int64_t>& hz) {
        e.analog.setDemod(d, bw);
        e.refreshTunerFilter();
        e.analogTune(hz[0]);
        int retunes = 0, writes = 0, extra = 0, narrowed = 0, windowWrites = 0;
        for (size_t i = 1; i < hz.size(); i++) {
            const int64_t c0 = e.centerFrequency();
            const int w0 = fake::bwCalls;
            const int64_t bw0 = fake::lastBw;
            e.analogTune(hz[i]);
            const int w = fake::bwCalls - w0;
            writes += w;
            if (e.centerFrequency() != c0) { retunes++; windowWrites = 0; if (w > 1) extra++; continue; }
            windowWrites += w;
            if (windowWrites > 1) extra++;  // more than one widening in this window
            if (w && bw0 != 0 && fake::lastBw != 0 && fake::lastBw < bw0) narrowed++;
        }
        CHECK(extra == 0 && narrowed == 0, "tuner filter while tuning, %s: %zu steps, %d retunes of the stick, %d writes (none narrowing by the NCO, at most one widening per window)",
              name, hz.size() - 1, retunes, writes);
        return writes;
    };
    for (auto& q : seqs) {
        std::vector<int64_t> hz;
        for (int i = 0; i <= q.n; i++) hz.push_back(q.start + i * q.step);
        run(q.name, q.d, q.bw, hz);
    }
    // a station followed between channels of a trunked system (NFM 12.5 kHz), hops within +-600 kHz
    {
        std::vector<int64_t> hz;
        const int64_t base = 851012500;
        const int off[] = {0, 500, -300, 125, 600, -450, 0, 237, -600, 312, 50, -125};
        for (int k = 0; k < 4; k++) for (int o : off) hz.push_back(base + o * 1000LL);
        run("trunking follow", Demod::NFM, 12500, hz);
    }
    // covered NCO steps write nothing at all: NFM 12.5 kHz, 10 steps beside the centre
    {
        e.analog.setDemod(Demod::NFM, 12500);
        e.refreshTunerFilter();
        e.analogTune(146000000);
        const int w0 = fake::bwCalls;
        for (int i = 1; i <= 10; i++) e.analogTune(146000000 + i * 12500);
        CHECK(fake::bwCalls == w0 && fake::lastBw == 900000, "tuner filter: 10 covered NCO steps, %d writes, %lld Hz", fake::bwCalls - w0, (long long)fake::lastBw.load());
        // one step past the cover: widened once to the whole NCO window, later steps write nothing
        e.analogTune(146000000 - 250000);
        const int w1 = fake::bwCalls;
        const int64_t widened = fake::lastBw;
        for (int i = 1; i <= 8; i++) e.analogTune(146000000 - 250000 - i * 12500);  // still inside the window
        CHECK(w1 == w0 + 1 && widened == 1550000 && fake::bwCalls == w1, "tuner filter: past the cover widened once to %lld Hz, then %d writes", (long long)widened, fake::bwCalls - w1);
        // the next retune of the stick sets it afresh
        // a satellite's Doppler shift: the station moves by the NCO, the stick is retuned only at the window's edge
        {
            e.analogTune(146000000);
            const int64_t c0 = e.analogFollow(146000040);
            bool still = true;
            for (int i = 2; i <= 200; i++) still = still && e.analogFollow(146000000 + i * 40) == c0;
            const int64_t c1 = e.analogFollow(149000000);
            CHECK(still && c1 != c0 && std::llabs(149000000 - c1) < 800000, "follow: 8 kHz in 40 Hz steps without a retune of the stick, 3 MHz away it is tuned afresh");
        }
        e.analogTune(150000000);
        CHECK(fake::lastBw == 900000, "tuner filter after a retune of the stick: %lld (900 kHz again)", (long long)fake::lastBw.load());
    }
}

// Wireless M-Bus and a lost stick: close() (the app calls it before it goes idle) leaves nothing of
// a telegram cut off in the middle in the recogniser. The stick stalls, so the recogniser is fed
// here alone: the first 60 octets of a long telegram.
static void wmbusCloseTest(Engine& e) {
    fake::stall = false;
    CHECK(e.open(stickFd()) > 0, "wmbus close: open");
    e.setHwFrequency(WmbusRx::kCenterHz);
    e.setMode(Mode::Wmbus);
    std::this_thread::sleep_for(milliseconds(300));
    fake::stall = true;
    std::this_thread::sleep_for(milliseconds(300));  // the ring runs empty
    std::mt19937 rng(5);
    wtx::Air air;
    wtx::setSnr(air, 30);
    std::vector<wtx::cf> x;
    wtx::noise(x, air, 0.3, rng);
    const size_t start = x.size();
    wtx::transmit(x, wtx::modeC(wtx::formatB(wtx::randomMeter(rng), wtx::randomData(rng, 200)), true), air, 0, rng);
    x.resize(start + (size_t)(32 + 32 + 60 * 8) * 12);
    for (size_t i = 0; i < x.size(); i += 16384) e.wmbus.process(x.data() + i, std::min<size_t>(16384, x.size() - i));
    const bool caught = !e.wmbus.readersClear();
    e.close();
    CHECK(caught && e.wmbus.readersClear(), "wmbus close: a telegram cut off by close() leaves the readers empty (caught mid-telegram %d)", (int)caught);
    fake::stall = false;
}

// Raw recording of the stick, then playing the file back as the sample source; WAV header.
static void recordingTests(Engine& e, const char* fifo) {
    std::string raw = std::string(fifo) + ".cu8";
    fake::stall = false;
    fake::slowControl = false;
    CHECK(e.open(stickFd()) > 0, "rec: open");
    e.setMode(Mode::Ism);  // 250 kS/s
    e.setHwFrequency(433920000);
    CHECK(e.recordIq(raw), "rec: raw recording started");
    std::this_thread::sleep_for(milliseconds(1200));
    e.recordIq("");
    FILE* f = fopen(raw.c_str(), "rb");
    std::vector<uint8_t> data;
    if (f) { uint8_t b[65536]; size_t n; while ((n = fread(b, 1, sizeof b, f)) > 0) data.insert(data.end(), b, b + n); fclose(f); }
    uint64_t seqErr = 0;
    for (size_t i = 1; i < data.size(); i++) if ((uint8_t)(data[i - 1] + 1) != data[i]) seqErr++;
    CHECK(data.size() > 400000 && seqErr == 0 && e.iqRec.dropped() == 0, "rec: %.2f MB recorded, %llu gaps", data.size() / 1e6, (unsigned long long)seqErr);
    {
        // Fokus switched during a raw recording of the radio: the rate changes, and the file (named
        // after one rate) ends with the old one; the same mode at the same rate keeps it
        e.setAnalogNarrow(false, false);
        e.setMode(Mode::Analog);
        e.analogTune(145500000);
        const std::string radio = raw + ".radio";
        const bool started = e.recordIq(radio);
        std::this_thread::sleep_for(milliseconds(200));
        e.setMode(Mode::Analog);
        const bool kept = e.iqRec.active();
        e.setAnalogNarrow(true, true);
        CHECK(started && kept && e.sampleRate() == (uint32_t)AnalogRx::kNarrowRate && !e.iqRec.active(),
              "rec: a new sample rate ends the raw recording (same rate: %s, after the change: %s)", kept ? "runs" : "ended", e.iqRec.active() ? "runs" : "ended");
        e.recordIq("");
        e.setAnalogNarrow(false, false);
        unlink(radio.c_str());
    }
    e.close();

    // playback: the file comes out of the FIFO in order, at about the recorded rate, in a loop
    CHECK(e.openFile(raw, 250000, 433920000) == 0 && e.info().find("Wiedergabe") == 0, "play: opened \"%s\"", e.info().c_str());
    std::atomic<uint64_t> got{0}, errs{0};
    std::thread reader([&] {
        int fd = open(fifo, O_RDONLY);
        uint8_t buf[65536], expect = 0;
        bool first = true;
        ssize_t n;
        while ((n = read(fd, buf, sizeof buf)) > 0) {
            for (ssize_t i = 0; i < n; i++) {
                // the loop point (end of file -> start) is allowed to jump
                if (!first && buf[i] != expect && buf[i] != data[0]) errs++;
                first = false;
                expect = buf[i] + 1;
            }
            got += n;
        }
        close(fd);
    });
    e.raw.fifo.setPath(fifo);
    e.setMode(Mode::Ism);
    e.setHwFrequency(100000000);  // ignored: the recording has its own centre
    std::this_thread::sleep_for(milliseconds(3000));
    double rate = got / 2.0 / 3.0;
    CHECK(rate > 200000 && rate < 300000 && errs == 0, "play: %.0f S/s (recorded 250000), %llu errors, centre %.2f MHz",
          rate, (unsigned long long)errs.load(), e.centerFrequency() / 1e6);
    CHECK(e.centerFrequency() == 433920000 && e.playbackProgress() >= 0, "play: centre stays at the recording, progress %.2f", e.playbackProgress());
    e.close();
    reader.join();
    unlink(raw.c_str());

    // WAV: header with the rate of the first block
    std::string wav = std::string(fifo) + ".wav";
    WavRecorder w;
    w.start(wav);
    std::vector<float> st(2 * 4800, 0.5f);
    for (int i = 0; i < 10; i++) w.writeFloat(st.data(), 4800, 32000);
    w.writeFloat(st.data(), 4800, 48000);  // other rate: left out
    std::this_thread::sleep_for(milliseconds(100));
    w.stop();
    f = fopen(wav.c_str(), "rb");
    uint8_t h[44] = {0};
    long sz = 0;
    if (f) { fread(h, 1, 44, f); fseek(f, 0, SEEK_END); sz = ftell(f); fclose(f); }
    uint32_t rateH, dataH;
    memcpy(&rateH, h + 24, 4);
    memcpy(&dataH, h + 40, 4);
    CHECK(!memcmp(h, "RIFF", 4) && rateH == 32000 && dataH == 10 * 4800 * 4 && sz == 44 + (long)dataH,
          "wav: %u Hz, %u data bytes, file %ld bytes", rateH, dataH, sz);
    unlink(wav.c_str());
}

// Playback in the radio: the recording's own rate and centre count, not what was set before it.
static void playbackRadioTest(Engine& e, const char* fifo) {
    std::string narrowFile = std::string(fifo) + ".n.cu8", wideFile = std::string(fifo) + ".w.cu8";
    for (auto& p : {narrowFile, wideFile}) {
        std::vector<uint8_t> z(400000, 127);
        FILE* f = fopen(p.c_str(), "wb");
        if (f) { fwrite(z.data(), 1, z.size(), f); fclose(f); }
    }
    // the stick, whole band, at 100 MHz: the spectrum is tagged there
    CHECK(e.open(stickFd()) > 0, "play radio: open");
    e.setAnalogNarrow(false, false);
    e.setMode(Mode::Analog);
    e.analog.setDemod(Demod::NFM, 12500);
    e.analogTune(100000000);
    std::this_thread::sleep_for(milliseconds(300));
    const int64_t stick = e.spectrum.currentCenter();
    // a recording made with Fokus (240 kS/s) in another band, played with Fokus off
    CHECK(e.openFile(narrowFile, AnalogRx::kNarrowRate, 145000000) == 0, "play radio: narrow recording opened");
    e.setMode(Mode::Analog);
    e.analogTune(145050000);
    std::this_thread::sleep_for(milliseconds(500));
    CHECK(e.sampleRate() == (uint32_t)AnalogRx::kNarrowRate, "play radio: a 240 kS/s recording runs at its rate with Fokus off (%u S/s)", e.sampleRate());
    CHECK(stick != 145000000 && e.spectrum.currentCenter() == 145000000,
          "play radio: the spectrum is tagged with the recording's centre (%lld, the stick before: %lld)", (long long)e.spectrum.currentCenter(), (long long)stick);
    e.close();
    // and one made without it, played with Fokus on
    e.setAnalogNarrow(true, false);
    CHECK(e.openFile(wideFile, AnalogRx::kInputRate, 145000000) == 0, "play radio: wide recording opened");
    e.setMode(Mode::Analog);
    e.analogTune(145050000);
    CHECK(e.sampleRate() == (uint32_t)AnalogRx::kInputRate, "play radio: a 1.92 MS/s recording runs at its rate with Fokus on (%u S/s)", e.sampleRate());
    e.close();
    // back on the stick the setting counts again
    CHECK(e.open(stickFd()) > 0, "play radio: stick again");
    e.setMode(Mode::Analog);
    CHECK(e.sampleRate() == (uint32_t)AnalogRx::kNarrowRate, "play radio: the stick takes the narrow input again (%u S/s)", e.sampleRate());
    e.close();
    e.setAnalogNarrow(false, false);
    unlink(narrowFile.c_str());
    unlink(wideFile.c_str());
}

// Raw recording while the storage stalls: the ring fills up and blocks are dropped. What is written
// must stay whole I/Q pairs (I bytes even, Q bytes odd here), otherwise the rest of the file has I and
// Q swapped. The stall is a FIFO whose reader does not read until all blocks were handed over.
static void stalledRecordingTest(const char* fifo) {
    std::atomic<bool> go{false};
    std::vector<uint8_t> got;
    std::thread reader([&] {
        int fd = open(fifo, O_RDONLY);
        while (!go) std::this_thread::sleep_for(milliseconds(5));
        uint8_t b[65536];
        ssize_t n;
        while ((n = read(fd, b, sizeof b)) > 0) got.insert(got.end(), b, b + n);
        close(fd);
    });
    FileRecorder rec;
    rec.start(fifo, 1u << 16);  // ring of 2^16 - 1 bytes, the same arithmetic as the app's 32 MiB
    std::vector<uint8_t> chunk(16384);
    uint8_t k = 0;
    auto block = [&] {
        for (size_t j = 0; j < chunk.size(); j += 2) { chunk[j] = (uint8_t)(2 * k); chunk[j + 1] = (uint8_t)(2 * k + 1); k++; }
        rec.write(chunk.data(), chunk.size());
    };
    for (int i = 0; i < 64; i++) block();  // 1 MB, far more than ring and pipe hold
    go = true;  // the storage is fast again: the recording goes on after the gap
    uint64_t accepted = 64 * chunk.size() - rec.dropped();
    for (int i = 0; i < 500 && rec.bytes() < accepted; i++) std::this_thread::sleep_for(milliseconds(10));
    for (int i = 0; i < 8; i++) block();
    rec.stop();
    reader.join();
    size_t swapped = 0;
    for (size_t i = 0; i + 1 < got.size(); i += 2)
        if ((got[i] & 1) || !(got[i + 1] & 1)) swapped++;
    CHECK(rec.dropped() > 0 && got.size() % 2 == 0 && rec.dropped() % chunk.size() == 0 && swapped == 0,
          "rec: storage stalls: %llu bytes dropped in whole blocks, %zu bytes written, %zu I/Q pairs swapped",
          (unsigned long long)rec.dropped(), got.size(), swapped);
}

// WAV recording where the file position cannot be read or set (a pipe here; a file over 2 GB on the
// 32-bit build behaves the same for ftell): the header written every megabyte must not land in the
// middle of the audio.
static void wavPositionUnknownTest(const char* fifo) {
    std::vector<uint8_t> got;
    std::thread reader([&] {
        int fd = open(fifo, O_RDONLY);
        uint8_t b[65536];
        ssize_t n;
        while ((n = read(fd, b, sizeof b)) > 0) got.insert(got.end(), b, b + n);
        close(fd);
    });
    WavRecorder w;
    w.start(fifo);
    std::vector<float> st(2 * 4800);
    for (size_t i = 0; i < st.size(); i += 2) { st[i] = 1000 / 32767.f; st[i + 1] = -1000 / 32767.f; }
    for (int i = 0; i < 80; i++) {  // 1.5 MB: one periodic header update
        w.writeFloat(st.data(), 4800, 48000);
        std::this_thread::sleep_for(milliseconds(2));
    }
    w.stop();
    reader.join();
    size_t bad = 0;
    for (size_t i = 44; i + 3 < got.size(); i += 4)
        if (got[i] != 0xE8 || got[i + 1] != 0x03 || got[i + 2] != 0x18 || got[i + 3] != 0xFC) bad++;
    CHECK(got.size() > (1u << 20) && (got.size() - 44) % 4 == 0 && bad == 0, "wav: file position unknown: %zu bytes, %zu frames damaged", got.size(), bad);
}

// A HackRF One in the engine (fake libhackrf): opened beside the RTL path, named without an RTL
// tuner, its gain table, every function's rate made from a multiple, the ADC's clipping in the
// level although the filter took the clipping signal away, Fokus, close.
static void hackRfTest(Engine& e) {
    const int closed = fakehrf::closed;
    fakehrf::realtime = true;
    fakehrf::set({{300000, 30}, {1500000, 200}}, 1.0);  // a station, and a strong signal outside the band that clips
    CHECK(e.openHackRf(stickFd()) == 0 && e.isOpen(), "HackRF: opened");
    CHECK(e.info() == "HackRF One" && e.gains().size() == 59, "HackRF: «%s» without an RTL tuner, %zu gain steps", e.info().c_str(), e.gains().size());
    e.setMode(Mode::Analog);
    e.analogTune(100000000);
    CHECK(fakehrf::rate == 3840000.0 && e.sampleRate() == 1920000, "HackRF radio: the engine at %u S/s, the HackRF at %.0f", e.sampleRate(), fakehrf::rate.load());
    std::this_thread::sleep_for(milliseconds(600));
    const int ms = e.msSinceData();
    CHECK(ms >= 0 && ms < 300, "HackRF: samples arrive (%d ms since the last)", ms);
    int st[4];
    e.tunerFilter(st);
    CHECK(st[0] == -1, "HackRF: no tuner filter to set (state %d)", st[0]);
    double lv[3];
    e.takeLevel(lv);
    std::this_thread::sleep_for(milliseconds(400));
    e.takeLevel(lv);
    CHECK(lv[2] > 100000 && lv[0] > 0.3, "HackRF: the level counts the clipping ADC (%.0f %% of %.0f samples)", 100 * lv[0], lv[2]);
    e.setGain(400);
    const bool manual = fakehrf::lna == 40 && fakehrf::vga == 0 && fakehrf::amp == 0;
    e.setGain(-1);
    CHECK(manual && fakehrf::lna == 16 && fakehrf::vga == 20, "HackRF: gain 40 dB = LNA 40; the tuner's AGC = fixed LNA 16, VGA 20");
    e.setAnalogNarrow(true, true);
    e.analogTune(100000000);
    CHECK(fakehrf::rate == 2160000.0 && e.sampleRate() == 240000, "HackRF Fokus: the engine at %u S/s, the HackRF at %.0f", e.sampleRate(), fakehrf::rate.load());
    e.setAnalogNarrow(false, true);
    e.setMode(Mode::Dab);
    CHECK(fakehrf::rate == 4096000.0, "HackRF DAB+: 2.048 MS/s from %.0f", fakehrf::rate.load());
    // after several mode changes (the engine repeats its cancel until the reader has gone) the stream runs
    std::this_thread::sleep_for(milliseconds(400));
    const int msDab = e.msSinceData();
    CHECK(msDab >= 0 && msDab < 300, "HackRF: samples arrive after the mode changes (%d ms since the last)", msDab);
    // DECT band occupancy: its rate, the window after a retune, bursts counted, no raw recording
    const bool recBefore = e.recordIq("/tmp/engine_test_dect.cu8");
    fakehrf::set({{864000, 25, 0, 368e-6, 0.01}}, 1.0);  // carrier 2 of window 1: one burst a frame
    e.setMode(Mode::Dect);
    const bool recEnded = !e.iqRec.active();
    e.setHwFrequency(DectRx::windowHz(1));
    CHECK(fakehrf::rate == 6912000.0 && e.sampleRate() == (uint32_t)DectRx::kInputRate && e.dect.stats().window == 1,
          "HackRF DECT: 3.456 MS/s from %.0f, window %d", fakehrf::rate.load(), e.dect.stats().window);
    CHECK(recBefore && recEnded && !e.recordIq("/tmp/engine_test_dect2.cu8") && !e.iqRec.active(),
          "DECT: the raw recording running before ended, none can start in the mode");
    std::this_thread::sleep_for(milliseconds(700));
    const DectRx::Stats ds = e.dect.stats();
    const double spf = ds.c[2].frames ? (double)ds.c[2].slots / (double)ds.c[2].frames : 0;
    CHECK(ds.c[2].frames >= 30 && std::fabs(spf - 1) < 0.1 && ds.c[3].slots == 0,
          "DECT through the engine: carrier 2 %.2f slots per frame over %llu frames, carrier 3 %llu slots", spf,
          (unsigned long long)ds.c[2].frames, (unsigned long long)ds.c[3].slots);
    // television: the HackRF's samples as they are, tuned beyond 4.29 GHz, and samples arrive
    fakehrf::realtime = false;
    e.setTv(true);
    e.setMode(Mode::Tv);
    e.setHwFrequency(5760000000LL);
    std::this_thread::sleep_for(milliseconds(300));
    CHECK(fakehrf::rate == 16e6 && e.sampleRate() == 16000000 && fakehrf::filterHz == 15000000u && fakehrf::freq == 5760000000ULL && e.tv.fm(),
          "HackRF television: %.0f S/s, filter %u Hz, %.0f MHz", fakehrf::rate.load(), fakehrf::filterHz.load(), (double)fakehrf::freq / 1e6);
    const int msTv = e.msSinceData();
    CHECK(msTv >= 0 && msTv < 300 && !e.tv.video.status().fields, "television: samples arrive (%d ms), no picture from noise", msTv);
    // digital television: the input rate asked for, no signal from noise; the player runs and stops with it
    for (int rate : {2400000, 10000000}) {
        e.setDvbs(rate, rate > 6000000 ? 5000000 : 333000, 0, 100000);
        e.setMode(Mode::Dvbs);
        e.setHwFrequency(741500000);
        std::this_thread::sleep_for(milliseconds(500));
        CHECK(e.sampleRate() == rate && fakehrf::rate == (rate < 6000000 ? 2.0 * rate : rate) && e.msSinceData() < 300 && e.dvbs.status().phase == 0 && e.dvbs.status().dropped == 0,
              "HackRF DVB-S: %d S/s (device %.0f), searching", (int)e.sampleRate(), fakehrf::rate.load());
    }
    for (int rate : {2400000, 10000000}) {
        e.setDvbt2(rate, rate > 6000000 ? 8000000 : 1700000, 0, -1);
        e.setMode(Mode::Dvbt2);
        e.setHwFrequency(594000000);
        std::this_thread::sleep_for(milliseconds(500));
        const auto s = e.dvbt2.status();
        CHECK(e.sampleRate() == rate && e.msSinceData() < 300 && !s.p1 && !s.packets && !s.dropped && s.bandwidth == (rate > 6000000 ? dvb::DvbT2Rx::k8 : dvb::DvbT2Rx::k1_7),
              "HackRF DVB-T2: %d S/s, searching", (int)e.sampleRate());
        e.setDvbt2(rate, rate > 6000000 ? 8000000 : 1700000, 0, 1);  // another stream while it runs
        CHECK(e.mode() == Mode::Dvbt2 && !e.dvbt2.state().empty(), "DVB-T2: another stream");
    }
    e.setTv(true);
    e.setMode(Mode::Tv);
    e.setTv(false);
    CHECK(!e.tv.fm() && e.mode() == Mode::Tv, "television: AM");
    e.setMode(Mode::Idle);
    unlink("/tmp/engine_test_dect.cu8");
    e.close();
    fakehrf::realtime = false;
    fakehrf::set({}, 0);
    CHECK(!e.isOpen() && fakehrf::closed == closed + 1, "HackRF: closed");
}

int main(int argc, char** argv) {
    const char* fifo = argc > 1 ? argv[1] : "/tmp/engine_test.fifo";
    unlink(fifo);
    mkfifo(fifo, 0600);
    Engine& e = Engine::get();
    // The checks below follow a counting byte pattern through the raw sinks. Its spectrum is a
    // comb of lines, which the spur filter would (rightly) take out of the non-analog modes and
    // so change the bytes. The filter has its own test (tests/spur); here it stays off.
    e.spurs.setEnabled(false);

    // 1) continuous stream through the ring must arrive complete and in order
    CHECK(e.open(stickFd()) > 0, "open");
    std::atomic<uint64_t> got{0}, errors{0};
    std::atomic<bool> stopReader{false};
    std::thread reader([&] {
        int fd = open(fifo, O_RDONLY);
        uint8_t buf[65536], expect = 0;
        ssize_t n;
        while ((n = read(fd, buf, sizeof buf)) > 0) {
            for (ssize_t i = 0; i < n; i++) {
                if (buf[i] != expect) errors++;
                expect = buf[i] + 1;
            }
            got += n;
        }
        close(fd);
    });
    e.raw.fifo.setPath(fifo);
    e.setMode(Mode::Adsb);  // 2.4 MS/s = 4.8 MB/s
    std::this_thread::sleep_for(seconds(3));
    int ms = e.msSinceData();
    CHECK(ms >= 0 && ms < 200, "watchdog sees fresh data while streaming (%d ms)", ms);
    uint64_t delivered = fake::delivered;
    std::this_thread::sleep_for(milliseconds(300));
    uint64_t received = got;
    CHECK(received + 2 * 65536 >= delivered && errors == 0,
          "ring passes %.1f MB without gaps (received %.1f MB, sequence errors %llu, overruns %llu)",
          delivered / 1e6, received / 1e6, (unsigned long long)errors.load(), (unsigned long long)e.overruns());

    // 1b) gain control: after a gain or frequency change the level counts only samples taken
    //     after it (the ring's backlog plus 40 ms of tuner settling are skipped)
    {
        double lv[3];
        e.takeLevel(lv);
        std::this_thread::sleep_for(milliseconds(200));
        e.takeLevel(lv);
        CHECK(lv[2] > 100000, "level measured while streaming (%.0f samples in 200 ms)", lv[2]);
        e.setGain(300);
        std::this_thread::sleep_for(milliseconds(5));
        e.takeLevel(lv);
        CHECK(lv[2] <= 16384, "level right after a gain change: old samples skipped (%.0f counted)", lv[2]);
        std::this_thread::sleep_for(milliseconds(300));
        e.takeLevel(lv);
        CHECK(lv[2] > 100000, "level measured again after the gain change (%.0f samples)", lv[2]);
        e.setHwFrequency(1090000000);
        std::this_thread::sleep_for(milliseconds(5));
        e.takeLevel(lv);
        CHECK(lv[2] <= 16384, "level right after a retune: old samples skipped (%.0f counted)", lv[2]);
    }

    // 2) stick hangs: watchdog must notice, control calls must stop, close must be fast
    fake::stall = true;
    auto t0 = steady_clock::now();
    while (e.msSinceData() <= 3000 && steady_clock::now() - t0 < seconds(6)) std::this_thread::sleep_for(milliseconds(150));
    ms = e.msSinceData();
    CHECK(ms > 3000, "stall detected after %d ms without samples", ms);
    int before = fake::controlCalls;
    e.setGain(300);
    e.setHwFrequency(433920000);
    e.setPpm(5);
    CHECK(fake::controlCalls == before, "no register writes to the hung stick (%d)", fake::controlCalls - before);
    t0 = steady_clock::now();
    e.close();
    auto closeMs = duration_cast<milliseconds>(steady_clock::now() - t0).count();
    CHECK(closeMs < 1500 && fake::closedAsLost, "close of hung stick took %lld ms, skipped deinit: %d", (long long)closeMs, (int)fake::closedAsLost);
    CHECK(e.msSinceData() == -1, "watchdog idle after close");
    reader.join();

    // 2b) a reader that never leaves the hung stick: closing must still end, and the engine must not
    //     wait for it without bound (it holds the engine's mutex meanwhile). The abandoned reader stays
    //     blocked while Kotlin closes its connection and opens the stick again under the same
    //     descriptor number, and while the new stick streams. When its call finally returns, librtlsdr
    //     reaps its transfers on the descriptor it was given: that must never name the new stick's file.
    //     The old stick's file is the write end of a pipe here: once no descriptor names it any more,
    //     its read end reports the end. On usbfs that last close releases the interface and the
    //     transfers, so the same stick can be opened again without unplugging it.
    {
        char pb[] = "/tmp/engine_test_stickB.XXXXXX";
        int pa[2];
        CHECK(pipe(pa) == 0, "hung reader: old stick's file");
        fcntl(pa[0], F_SETFL, O_NONBLOCK);
        int fa = pa[1], fb = mkstemp(pb);
        unlink(pb);
        CHECK(e.open(fa) > 0, "hung reader: open");
        rtlsdr_dev* oldDev = fake::lastOpened;
        e.setMode(Mode::Ism);
        std::this_thread::sleep_for(milliseconds(200));
        fake::hangDev = oldDev;
        std::atomic<bool> closed{false};
        auto t0 = steady_clock::now();
        std::thread closer([&] { e.close(); closed = true; });
        // the record button while close() waits for the hung stick: it does not wait with it
        std::this_thread::sleep_for(milliseconds(300));
        auto r0 = steady_clock::now();
        e.recordIq("/tmp/engine_test_hung.cu8");
        e.recordIq("");
        auto recMs = duration_cast<milliseconds>(steady_clock::now() - r0).count();
        unlink("/tmp/engine_test_hung.cu8");
        CHECK(!closed && recMs < 1000, "hung reader: the raw recording starts and stops in %lld ms while close() waits", (long long)recMs);
        while (!closed && steady_clock::now() - t0 < seconds(20)) std::this_thread::sleep_for(milliseconds(50));
        auto closeMs = duration_cast<milliseconds>(steady_clock::now() - t0).count();
        bool done = closed;
        if (!done) fake::hangDev = nullptr;  // let it go so the test can end
        closer.join();
        CHECK(done && !e.isOpen(), "hung reader: close returned after %lld ms (bounded wait, reader abandoned)", (long long)closeMs);
        // Kotlin closes the old connection; the new one gets the lowest free number, here the same one
        close(fa);
        char c;
        ssize_t eof = read(pa[0], &c, 1);
        CHECK(eof == 0, "hung reader: the old stick's file is released once Kotlin closes its connection (%s)",
              eof == 0 ? "no descriptor names it" : "still open in the engine");
        close(pa[0]);
        if (dup2(fb, fa) == fa) close(fb);
        int fNew = fa;
        fake::stall = false;
        CHECK(e.open(fNew) > 0 && fake::readersInside >= 1, "hung reader: stick reopened under descriptor %d while the old reader is still blocked", fNew);
        e.setMode(Mode::Ism);
        uint64_t d0 = fake::delivered;
        std::this_thread::sleep_for(milliseconds(500));
        CHECK(fake::delivered > d0 + 100000 && fake::hangDev == oldDev, "hung reader: new stick streams beside it (%.2f MB)", (fake::delivered - d0) / 1e6);
        int inside = fake::readersInside;
        fake::hangDev = nullptr;  // the old blocked call returns now
        t0 = steady_clock::now();
        while (fake::readersInside >= inside && steady_clock::now() - t0 < seconds(5)) std::this_thread::sleep_for(milliseconds(20));
        CHECK(fake::readersInside < inside && fake::foreignFdUse == 0,
              "hung reader: returned without reaching the new stick's file (%d wrong)", fake::foreignFdUse.load());
        d0 = fake::delivered;
        std::this_thread::sleep_for(milliseconds(300));
        CHECK(fake::delivered > d0 + 50000 && e.msSinceData() >= 0 && e.msSinceData() < 200, "hung reader: new stick still streams after the old reader returned");
        e.close();
        int closedFd = fake::lastClosedFd;
        CHECK(closedFd >= 0 && closedFd != fNew && !fdOpen(closedFd) && fdOpen(fNew),
              "hung reader: close released the engine's own descriptor %d, Kotlin's %d stays open", closedFd, fNew);
        close(fNew);
    }

    // 3) reconnect: stick works again after reopening
    fake::stall = false;
    fake::delivered = 0;
    CHECK(e.open(stickFd()) > 0, "reopen");
    before = fake::controlCalls;
    e.setGain(300);
    CHECK(fake::controlCalls > before, "register writes allowed again after reopen");
    got = 0; errors = 0;
    std::thread reader2([&] {
        int fd = open(fifo, O_RDONLY);
        uint8_t buf[65536];
        ssize_t n;
        while ((n = read(fd, buf, sizeof buf)) > 0) got += n;
        close(fd);
    });
    e.raw.fifo.setPath(fifo);
    e.setMode(Mode::Ism);
    std::this_thread::sleep_for(seconds(1));
    CHECK(got > 300000, "data flows after reconnect (%.2f MB)", got / 1e6);

    // 4) analog mode: DSP on the processing thread keeps up in real time
    e.setMode(Mode::Analog);
    e.analogTune(100000000);
    uint64_t ov0 = e.overruns();
    std::this_thread::sleep_for(seconds(2));
    CHECK(e.overruns() == ov0 && e.msSinceData() < 200, "analog demod keeps up, no samples dropped");

    // 4b) a function started again on the frequency it had: the stick must be tuned again, also when
    //     the frequency lies closer to 0 Hz than the offset window (long/medium wave, DCF77 on the
    //     narrow input). Kotlin's order: setAnalogNarrow + setMode on every function switch, then analogTune.
    {
        struct Case { const char* what; int64_t hz; bool narrow; } cases[] = {
            {"medium wave 648 kHz", 648000, false}, {"long wave 153 kHz", 153000, false}, {"DCF77 77.5 kHz, narrow input", 77500, true}};
        for (auto c : cases) {
            bool ok = true;
            int64_t want = 0, got = 0;
            for (int start = 0; start < 2; start++) {  // first start, then stop and start again
                fake::lastFreq = -1;
                e.setAnalogNarrow(false, false);
                e.setMode(Mode::Analog);
                e.setAnalogNarrow(c.narrow, true);
                got = e.analogTune(c.hz);
                want = c.hz + (c.narrow ? 50000 : 300000);
                ok &= got == want && fake::lastFreq == want && e.centerFrequency() == want;
                e.setMode(Mode::Idle);
            }
            CHECK(ok, "%s, started twice: centre %lld, stick tuned to %lld (want %lld)", c.what, (long long)got, (long long)fake::lastFreq.load(), (long long)want);
        }
        e.setAnalogNarrow(false, false);
        // 4c) the R820T's lowest stick centre (its PLL does not lock below LO 27.656 MHz, see
        //     tunerfilter::r82xxLowestCentre): a station near it is received with the centre at the
        //     limit, one further down is left where it was (no retune on every step) and reported
        e.setMode(Mode::Analog);
        int st[4];
        // with the tuner filter on (default) any of its narrower steps may come: the highest limit
        const int64_t wide = tunerfilter::r82xxLowestCentreAnyWidth(e.sampleRate());
        int64_t c1 = e.analogTune(26000000), c2 = e.analogTune(25600000);
        const int64_t tunedTo = fake::lastFreq;
        e.tunerFilter(st);
        const int64_t c3 = e.analogTune(25200000), c3b = e.analogTune(25195000);
        CHECK(c1 == 26300000 && c2 == wide && c2 - 25600000 < 668000 && tunedTo == c2 && st[2] == wide && st[3] == wide - 668000,
              "lowest centre at %d S/s: %.4f MHz (26.0 MHz -> centre %.3f, 25.6 MHz -> centre %.4f, stick %.4f, reported %d / station %d)",
              (int)e.sampleRate(), wide / 1e6, c1 / 1e6, c2 / 1e6, tunedTo / 1e6, st[2], st[3]);
        CHECK(c3 == 25500000 && c3b == c3, "a station below the reach (25.2 MHz) is tuned as before (centre %.4f MHz), no retune per step", c3 / 1e6);
        e.setDirectSampling(true);
        const int64_t c4 = e.analogTune(20000000);
        e.setDirectSampling(false);
        e.setTunerFilter(false);
        const int64_t c7 = e.analogTune(25400000);
        e.tunerFilter(st);
        CHECK(c7 == tunerfilter::r82xxLowestCentre(e.sampleRate()) && st[2] == c7, "tuner filter off: the automatic width's limit, 25.4 MHz -> centre %.4f MHz", c7 / 1e6);
        // a station right at the NCO's reach from the limit is not lifted (it would be retuned on
        // every call), one step inside it is, and a second call does not retune
        const int64_t reach = c7 - 668000;
        e.analogTune(26000000);
        const int64_t c8 = e.analogTune(reach);
        fake::lastFreq = -1;
        const int64_t c8b = e.analogTune(reach);
        const bool again = fake::lastFreq != -1;
        e.analogTune(26000000);
        const int64_t c9 = e.analogTune(reach + 1000);
        fake::lastFreq = -1;
        e.analogTune(reach + 1000);
        CHECK(c8 == reach + 300000 && c8b == c8 && !again && c9 == c7 && fake::lastFreq == -1,
              "at the reach (%.4f MHz): not lifted (centre %.4f), no retune on the next call; 1 kHz inside: centre at the limit %.4f MHz, kept",
              reach / 1e6, c8 / 1e6, c9 / 1e6);
        // switching the tuner filter on raises the limit: the centre is lifted again
        const int64_t c10 = e.analogTune(25600000);
        e.setTunerFilter(true);
        const int64_t c11 = e.centerFrequency();
        CHECK(c10 == c7 && c11 == tunerfilter::r82xxLowestCentreAnyWidth(e.sampleRate()) && fake::lastFreq == c11,
              "tuner filter switched on at 25.6 MHz: centre %.4f -> %.4f MHz (the filter's limit)", c10 / 1e6, c11 / 1e6);
        e.setAnalogNarrow(true, true);
        const int64_t narrow = tunerfilter::r82xxLowestCentre(e.sampleRate());
        const int64_t c5 = e.analogTune(25490000);
        e.analogTune(26000000);
        const int64_t c6 = e.analogTune(25470000);
        e.tunerFilter(st);
        CHECK(c4 == 20300000 && narrow == 25531500 && c5 == 25540000 && c6 == narrow && st[2] == narrow,
              "direct sampling below 24 MHz: no limit (centre %.3f); narrow input: lowest %.4f MHz, 25.49 -> %.4f, 25.47 -> %.4f",
              c4 / 1e6, narrow / 1e6, c5 / 1e6, c6 / 1e6);
        e.setAnalogNarrow(false, false);
        // an R828D: whether it is a V4 (no limit) is asked once when it is opened, not on every
        // tuning step (describe() reads the USB strings, control transfers under the engine's lock)
        e.close();
        fake::tuner = 6;
        e.open(stickFd());
        e.setMode(Mode::Analog);
        const int strings = fake::usbStrings;
        for (int k = 0; k < 20; k++) e.analogTune(25600000 + k * 12500);
        e.tunerFilter(st);
        CHECK(fake::usbStrings == strings && st[2] > 0, "R828D (not a V4): USB strings read %d times in 20 tuning steps, limit %d Hz", fake::usbStrings - strings, st[2]);
        // an RTL-SDR Blog V4 Lite: the driver reports an R820T, its name says V4, and it upconverts
        // below 28.8 MHz: no limit, a 40 m station is tuned as usual and gets no warning
        e.close();
        fake::tuner = 5;
        fake::v4Name = true;
        e.open(stickFd());
        e.setMode(Mode::Analog);
        const int64_t hf = e.analogTune(7100000);
        e.tunerFilter(st);
        CHECK(st[2] == 0 && st[3] == 0 && hf == 7400000, "V4 Lite (R820T named V4): no lowest centre (%d), 7.1 MHz -> centre %.3f MHz", st[2], hf / 1e6);
        e.close();
        fake::v4Name = false;
        e.open(stickFd());
        e.setMode(Mode::Idle);
        // after a reconnect the new stick is tuned too, even though the frequency did not change
        e.setMode(Mode::Analog);
        e.analogTune(648000);
        e.close();
        e.open(stickFd());
        fake::lastFreq = -1;
        int64_t got = e.analogTune(648000);
        CHECK(got == 948000 && fake::lastFreq == 948000, "reconnect: stick tuned again to %lld (centre %lld)", (long long)fake::lastFreq.load(), (long long)got);
    }

    // 5) scanner basis: after a retune the next clean spectrum shows a transmitter at the right bin
    {
        auto snrAt = [&](const float* spec, int64_t center, int64_t f, int bw, float floor) {
            const int n = Spectrum::N;
            double binHz = (double)e.sampleRate() / n;   // same formula as Scanner.kt
            auto bin = [&](int64_t hz) { return std::clamp((int)((hz - center) / binHz + n / 2), 0, n - 1); };
            int a = bin(f - std::max(bw / 2, (int)(binHz / 2))), b = std::max(bin(f + std::max(bw / 2, (int)(binHz / 2))), a);
            double sum = 0;
            for (int i = a; i <= b; i++) sum += std::pow(10.0, spec[i] / 10.0);
            return (float)(10 * std::log10(sum / (b - a + 1))) - floor;
        };
        auto floorOf = [](const float* spec) { std::vector<float> v(spec, spec + Spectrum::N); std::sort(v.begin(), v.end()); return v[v.size() / 4]; };
        e.setMode(Mode::Analog);
        fake::txFreq = 145500000;
        float spec[Spectrum::N];
        bool okAll = true;
        // channel above and below the centre (checks spectrum orientation) and outside the window
        struct Case { int64_t center; bool expect; } cases[] = {{145100000, true}, {145900000, true}, {147000000, false}, {145500000 - 400000, true}};
        for (auto c : cases) {
            uint32_t before = e.spectrum.peek(spec);
            e.setHwFrequency(c.center);
            uint32_t id;
            int waited = 0;
            while ((id = e.spectrum.peek(spec)) - before < 2 && waited < 1000) { std::this_thread::sleep_for(milliseconds(10)); waited += 10; }
            float fl = floorOf(spec);
            bool inWin = std::llabs(145500000 - c.center) < 700000;
            float s = inWin ? snrAt(spec, c.center, 145500000, 12500, fl) : 0;
            float other = snrAt(spec, c.center, c.center + (c.center < 145500000 ? -300000 : 300000), 12500, fl);
            bool ok = c.expect ? (s > 20 && other < 6) : (other < 6);
            printf("     centre %.1f MHz: transmitter %.1f dB, empty channel %.1f dB, %d ms\n", c.center / 1e6, s, other, waited);
            okAll &= ok;
        }
        CHECK(okAll, "spectrum after retune: transmitter found at the right frequency, empty channels quiet");
        tunerFilterTests(e);
        tunerFilterTuningTests(e);
        e.setMode(Mode::Analog);
        e.analog.setDemod(Demod::AM, 12000);
        // The "Störung" button and the tuned carrier (AM, 12 kHz). Only the carrier in the channel:
        // nothing is marked, the answer says it is the station's. A line marked earlier on that
        // frequency (tuned elsewhere then) is not notched, not reported as removed, and the scanner's
        // spectrum still shows the station. A whistle 5.6 kHz beside the carrier: the whistle is
        // marked and removed, the carrier stays.
        e.setHwFrequency(145100000);
        e.analogTune(145500000);
        e.analog.setDemod(Demod::AM, 12000);
        std::this_thread::sleep_for(milliseconds(1500));
        const float before = e.analog.signalDb();
        SpurMark onCarrier = e.markSpur(145500000, 6000);
        CHECK(onCarrier.code == SpurMark::AtCarrier && e.spurs.manualLines().empty(),
              "button on an AM station: its carrier is not marked (code %d), nothing stored", onCarrier.code);
        e.spurs.addManual(145500000, 2000);
        std::this_thread::sleep_for(milliseconds(2500));
        const float after = e.analog.signalDb();
        auto act = e.spurs.active();
        const bool notRep = act.size() == 1 && act[0].manual && !act[0].filtered;
        uint32_t pid = e.spectrum.peek(spec);
        (void)pid;
        const float scan = snrAt(spec, 145100000, 145500000, 12500, floorOf(spec));
        CHECK(std::fabs(after - before) < 1 && e.spursActive() == 0 && notRep && scan > 20,
              "line marked earlier on the tuned carrier: level %.1f -> %.1f dB, %d notches, listed as not removed: %s, scanner sees the station %.1f dB",
              before, after, e.spursActive(), notRep ? "yes" : "no", scan);
        e.spurs.removeManual(145500000);
        fake::tx2Freq = 145505600;
        std::this_thread::sleep_for(milliseconds(1500));
        SpurMark whistle = e.markSpur(145500000, 6000);
        std::this_thread::sleep_for(milliseconds(2500));
        act = e.spurs.active();
        const bool rem = act.size() == 1 && act[0].filtered && std::fabs(act[0].hz - 145505600) < 1875;
        const float withNotch = e.analog.signalDb();
        CHECK(whistle.code == SpurMark::Ok && std::fabs(whistle.hz - 145505600) < 1875 && e.spursActive() == 1 && rem && std::fabs(withNotch - before) < 1,
              "whistle 5.6 kHz beside the carrier: marked at %+.0f Hz from it, removed (%d notch), carrier level %.1f dB (before %.1f)",
              whistle.hz - 145500000, e.spursActive(), withNotch, before);
        for (auto& m : e.spurs.manualLines()) e.spurs.removeManual(m.hz);
        fake::tx2Freq = 0;
        // Tuned 5 kHz beside the station (AM does not need exact tuning): its carrier is the
        // strongest line in the channel. The button marks nothing; a line marked earlier on it is
        // not notched (the engine finds the carrier in the channel), not reported, no FILTER.
        e.analogTune(145505000);
        std::this_thread::sleep_for(milliseconds(1500));
        const float besideBefore = e.analog.signalDb();
        SpurMark beside = e.markSpur(145505000, 6000);
        e.spurs.addManual(145500000, 2000);
        std::this_thread::sleep_for(milliseconds(2500));
        const float besideAfter = e.analog.signalDb();
        act = e.spurs.active();
        const bool besideNotRep = act.size() == 1 && act[0].manual && !act[0].filtered;
        CHECK(beside.code == SpurMark::AtCarrier && std::fabs(beside.hz - 145500000) < 2400 && std::fabs(besideAfter - besideBefore) < 1 &&
              e.spursActive() == 0 && besideNotRep,
              "tuned 5 kHz beside the station: button gives code %d at %+.0f Hz from the carrier; carrier marked earlier: level %.1f -> %.1f dB, %d notches, listed as not removed: %s",
              beside.code, beside.hz - 145500000, besideBefore, besideAfter, e.spursActive(), besideNotRep ? "yes" : "no");
        // what the code-6 dialog advises for a lone line: mark it in SSB (no carrier there). USB
        // tuned 1 kHz below it: marked and removed; back in AM beside it, it is the carrier again
        for (auto& m : e.spurs.manualLines()) e.spurs.removeManual(m.hz);
        e.analog.setDemod(Demod::USB, 2700);
        e.analogTune(145499000);
        std::this_thread::sleep_for(milliseconds(1500));
        SpurMark ssb = e.markSpur(145499000, 6000);
        std::this_thread::sleep_for(milliseconds(2500));
        const int ssbNotches = e.spursActive();
        e.analog.setDemod(Demod::AM, 12000);
        e.analogTune(145505000);
        std::this_thread::sleep_for(milliseconds(2500));
        act = e.spurs.active();
        const bool amNotRep = act.size() == 1 && act[0].manual && !act[0].filtered;
        CHECK(ssb.code == SpurMark::Ok && std::fabs(ssb.hz - 145500000) < 1200 && ssbNotches == 1 && e.spursActive() == 0 && amNotRep,
              "the lone line marked in USB (code %d, %+.0f Hz): removed there (%d notch); in AM beside it again not removed (%d notches, listed as not removed: %s)",
              ssb.code, ssb.hz - 145500000, ssbNotches, e.spursActive(), amNotRep ? "yes" : "no");
        for (auto& m : e.spurs.manualLines()) e.spurs.removeManual(m.hz);
        // AFC on, tuned 5 kHz above the station: the passband follows the carrier, and the button
        // searches where the receiver listens. A whistle 5.6 kHz below the carrier is heard (inside
        // the corrected channel) and lies 3.7 kHz outside the nominal one.
        e.analog.setAfc(true);
        e.analogTune(145505000);
        fake::tx2Freq = 145494400;
        std::this_thread::sleep_for(milliseconds(2500));
        const float afc = e.analog.afcHz();
        SpurMark pulled = e.markSpur(145505000, 6000);
        CHECK(std::fabs(afc + 5000) < 500 && pulled.code == SpurMark::Ok && std::fabs(pulled.hz - 145494400) < 1875,
              "AFC pulled the channel by %+.0f Hz: the button marks the whistle in the corrected channel (code %d, %+.0f Hz from the carrier)",
              afc, pulled.code, pulled.hz - 145500000);
        e.analog.setAfc(false);
        fake::tx2Freq = 0;
        for (auto& m : e.spurs.manualLines()) e.spurs.removeManual(m.hz);
        fake::txFreq = 0;
    }

    // 5c) factory calibration (Werksabgleich): a sweep in Mode::Cal across 141-150 MHz with a fixed
    // line at 145.5 MHz and a weak one 230 kHz above whatever centre the stick is tuned to. The fixed
    // one is found at its frequency from two centres, the other as moving with the tuning, nothing
    // else; then the table steers the stick centre so a fixed line stays outside the tuner filter and
    // the wanted channel off a moving one.
    {
        fake::txFreq = 145500000;
        fake::relHz = 230000;
        e.setMode(Mode::Cal);
        e.cal.start(e.sampleRate());
        const double step = FactoryCal::step(e.sampleRate());
        int timeouts = 0;
        for (double c = 141000000; c <= 150000000; c += step) {
            CHECK(e.calTune((int64_t)c), "factory calibration: tuned to %.3f MHz", c / 1e6);
            int waited = 0;
            while (!e.cal.windowDone() && waited < 3000) { std::this_thread::sleep_for(milliseconds(5)); waited += 5; }
            if (!e.cal.windowDone()) timeouts++;
        }
        FactoryCal::Result r = e.cal.finish();
        int fixedOk = 0, tuningOk = 0, others = 0;
        for (auto& l : r.lines) {
            if (l.kind == 0 && std::fabs(l.hz - 145500000) < 500 && l.seen >= 2) fixedOk++;
            else if (l.kind == 1 && std::fabs(l.hz - 230000) < 500) tuningOk++;
            else { others++; printf("     other line: kind %d at %.0f Hz, %.1f dB, seen %d/%d\n", l.kind, l.hz, l.promDb, l.seen, l.looked); }
        }
        CHECK(timeouts == 0 && fixedOk == 1 && tuningOk == 1 && others == 0 && !r.antennaSuspect,
              "factory calibration: %d windows (%d timed out), fixed line at 145.5 MHz %d, moving line +230 kHz %d, others %d, antenna suspect %d",
              r.windows, timeouts, fixedOk, tuningOk, others, (int)r.antennaSuspect);
        fake::relHz = 0;
        e.setMode(Mode::Analog);
        e.analog.setDemod(Demod::NFM, 12500);
        e.analogTune(145000000);
        CHECK(e.centerFrequency() == 145300000, "no factory table: stick centre 300 kHz above the station (%lld)", (long long)e.centerFrequency());
        // a strong fixed line 600 kHz above the station: with the centre above the station it would be
        // inside the 700 kHz filter, with the centre below it is 900 kHz away, outside
        e.setFactoryTable({{145600000.0, 30.f}}, {});
        e.analogTune(146000000);
        e.analogTune(145000000);
        CHECK(e.centerFrequency() == 144700000 && fake::lastBw > 0 && fake::lastBw / 2 < 900000,
              "factory table: centre %lld (144.7 MHz) keeps the line at 145.6 MHz outside the %lld Hz filter", (long long)e.centerFrequency(), (long long)fake::lastBw.load());
        // a line 300 kHz below every centre: the station must not sit there (centre 300 kHz above it)
        e.setFactoryTable({}, {-300000.0});
        e.analogTune(146000000);
        e.analogTune(145000000);
        CHECK(e.centerFrequency() != 145300000 && std::llabs(e.centerFrequency() - 145000000) > 150000,
              "factory table: a line moving with the tuning keeps the channel off it (centre %lld)", (long long)e.centerFrequency());
        e.setFactoryTable({}, {});
        fake::txFreq = 0;
    }

    // 6) register access runs into timeouts: marked lost after the first one, later calls return at once
    fake::slowControl = true;
    e.setHwFrequency(434000000);
    auto t1 = steady_clock::now();
    e.setGain(200);
    e.setHwFrequency(435000000);
    auto ms2 = duration_cast<milliseconds>(steady_clock::now() - t1).count();
    CHECK(e.isLost() && ms2 < 50, "slow register access marks stick lost, next calls take %lld ms", (long long)ms2);
    fake::slowControl = false;
    e.close();
    reader2.join();

    // 7) network source
    tcpTests(e, fifo);

    // 8) recordings and playback
    recordingTests(e, fifo);
    playbackRadioTest(e, fifo);
    wmbusCloseTest(e);
    stalledRecordingTest(fifo);
    wavPositionUnknownTest(fifo);
    // 9) HackRF One / rad1o
    hackRfTest(e);
    unlink(fifo);
    printf(fails ? "ENGINE TEST FAILED (%d)\n" : "engine: all checks passed\n", fails);
    return fails ? 1 : 0;
}
