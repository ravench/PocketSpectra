// SPDX-License-Identifier: GPL-2.0-or-later
#include "dvbt2_rx.h"
#include "dvbt2_demod.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <thread>

namespace dvb {

double DvbT2Rx::elementaryRate(int bw) {
    switch (bw) {
        case k1_7: return 131e6 / 71;
        case k5: return 40e6 / 7;
        case k6: return 48e6 / 7;
        case k7: return 8e6;
        default: return 64e6 / 7;
    }
}
double DvbT2Rx::bandwidthHz(int bw) {
    static const double b[6] = {0, 1.7e6, 5e6, 6e6, 7e6, 8e6};
    return bw < 0 || bw > 5 ? 0 : b[bw];
}

struct DvbT2Rx::Impl {
    using Sym = std::shared_ptr<t2::Symbol>;
    struct Raw { std::vector<float> re, im; bool jump = false; };

    double fs = 10e6, offset = 0;
    int bandwidth = kAuto, profile = kAny;
    t2::Sync sync;
    t2::Demod demod;
    double dcR = 0, dcI = 0;
    std::vector<float> xr, xi;
    float level[256];

    bool threads = false;
    std::thread a, b;
    std::mutex mx;
    std::condition_variable cvA, cvB, cvIdle;
    std::deque<Raw> raw;
    std::vector<Raw> spare;
    std::deque<Sym> symbols;
    bool stop = false, busyA = false, busyB = false, jump = false;
    std::atomic<uint64_t> gaps{0};

    Impl() {
        for (int i = 0; i < 256; i++) level[i] = ((float)i - 127.5f) / 128;
        sync.onSymbol = [this](Sym s) { give(std::move(s)); };
        demod.readPre = &sync.readPre;
    }

    void give(Sym s) {
        if (!threads) { demod.symbol(*s); sync.recycle(std::move(s)); return; }
        std::unique_lock<std::mutex> lk(mx);
        cvIdle.wait(lk, [this] { return stop || symbols.size() < 24; });  // the first thread waits, its input queue has the reserve
        symbols.push_back(std::move(s));
        cvB.notify_one();
    }

    void loopA() {
        std::unique_lock<std::mutex> lk(mx);
        for (;;) {
            cvA.wait(lk, [this] { return stop || !raw.empty(); });
            if (stop) return;
            Raw r = std::move(raw.front());
            raw.pop_front();
            busyA = true;
            lk.unlock();
            if (r.jump) sync.setOffset(offset);
            sync.feed(r.re.data(), r.im.data(), r.re.size());
            lk.lock();
            busyA = false;
            if (spare.size() < 32) spare.push_back(std::move(r));
            cvIdle.notify_all();
        }
    }
    void loopB() {
        std::unique_lock<std::mutex> lk(mx);
        for (;;) {
            cvB.wait(lk, [this] { return stop || !symbols.empty(); });
            if (stop) return;
            Sym s = std::move(symbols.front());
            symbols.pop_front();
            busyB = true;
            cvIdle.notify_all();
            lk.unlock();
            demod.symbol(*s);
            sync.recycle(std::move(s));
            lk.lock();
            busyB = false;
            cvIdle.notify_all();
        }
    }

    // xr, xi: the block's samples; the converter's zero is followed very slowly
    void feed() {
        const size_t n = xr.size();
        if (!n) return;
        double r = 0, i = 0;
        for (size_t k = 0; k < n; k += 4096) {
            const size_t m = std::min<size_t>(4096, n - k);
            float a = 0, c = 0;
            for (size_t j = 0; j < m; j++) { a += xr[k + j]; c += xi[k + j]; }
            r += a; i += c;
        }
        const double g = std::min(0.5, (double)n / (fs * 0.2));
        dcR += g * (r / (double)n - dcR); dcI += g * (i / (double)n - dcI);
        const float a = (float)dcR, c = (float)dcI;
        for (size_t k = 0; k < n; k++) { xr[k] -= a; xi[k] -= c; }
        if (!threads) { sync.feed(xr.data(), xi.data(), n); return; }
        std::lock_guard<std::mutex> lk(mx);
        size_t waiting = 0;
        for (auto& q : raw) waiting += q.re.size();
        if ((double)waiting > fs * 0.7) {  // too slow: a clean gap is better than one here and there
            gaps++;
            raw.clear();
            jump = true;
        }
        Raw q;
        if (!spare.empty()) { q = std::move(spare.back()); spare.pop_back(); }
        q.re.assign(xr.begin(), xr.end()); q.im.assign(xi.begin(), xi.end());
        q.jump = jump;
        jump = false;
        raw.push_back(std::move(q));
        cvA.notify_one();
    }
};

DvbT2Rx::DvbT2Rx() : p_(new Impl) { setup(10e6); }
DvbT2Rx::~DvbT2Rx() { stop(); }

void DvbT2Rx::setup(double sampleRate, int bandwidth, int profile) {
    const bool was = p_->threads;
    const int n = was ? 2 : 0;
    stop();
    p_->fs = sampleRate; p_->bandwidth = bandwidth; p_->profile = profile;
    p_->dcR = p_->dcI = 0;
    p_->demod.reset(true);
    p_->demod.fec.clearCounts();
    p_->gaps = 0;
    p_->sync.init(sampleRate, bandwidth, profile, p_->offset);
    p_->demod.fec.onTs = [this](const uint8_t* d, size_t c) { if (onTs) onTs(d, c); };
    if (was) start(n);
}
void DvbT2Rx::setOffset(double hz) { p_->offset = hz; p_->sync.init(p_->fs, p_->bandwidth, p_->profile, hz); }
void DvbT2Rx::setPlp(int id) { p_->demod.want.store(id); }
void DvbT2Rx::setMaxIterations(int n) { p_->demod.fec.maxIterations.store(std::max(1, n)); }

void DvbT2Rx::start(int fecThreads) {
    stop();
    Impl& p = *p_;
    p.stop = false;
    p.threads = true;
    p.demod.fec.start(std::max(1, fecThreads));
    p.a = std::thread([&p] { p.loopA(); });
    p.b = std::thread([&p] { p.loopB(); });
}

void DvbT2Rx::stop() {
    Impl& p = *p_;
    if (!p.threads) return;
    { std::lock_guard<std::mutex> lk(p.mx); p.stop = true; }
    p.cvA.notify_all(); p.cvB.notify_all(); p.cvIdle.notify_all();
    p.a.join(); p.b.join();
    p.demod.fec.stop();
    p.raw.clear(); p.symbols.clear();
    p.threads = false;
}

void DvbT2Rx::flush() {
    Impl& p = *p_;
    if (!p.threads) return;
    std::unique_lock<std::mutex> lk(p.mx);
    p.cvIdle.wait(lk, [&p] { return p.raw.empty() && !p.busyA && p.symbols.empty() && !p.busyB; });
    lk.unlock();
    p.demod.fec.wait();
}

void DvbT2Rx::onSamples(const uint8_t* cu8, size_t nBytes) {
    Impl& p = *p_;
    const size_t n = nBytes / 2;
    p.xr.resize(n); p.xi.resize(n);
    for (size_t i = 0; i < n; i++) { p.xr[i] = p.level[cu8[2 * i]]; p.xi[i] = p.level[cu8[2 * i + 1]]; }
    p.feed();
}

void DvbT2Rx::process(const cf* z, size_t n) {
    Impl& p = *p_;
    p.xr.resize(n); p.xi.resize(n);
    for (size_t i = 0; i < n; i++) { p.xr[i] = z[i].real(); p.xi[i] = z[i].imag(); }
    p.feed();
}

DvbT2Rx::Status DvbT2Rx::status() const {
    Status s;
    p_->demod.status(s);
    const auto y = p_->sync.info();
    const auto c = p_->demod.fec.counts();
    s.p1 = y.p1; s.miso = y.miso; s.unsupported = y.miso;
    s.bandwidth = y.bandwidth; s.fft = y.fft;
    if (s.gi < 0) s.gi = y.gi;
    s.lite = y.p1 && y.s1 >= 3;
    if (!y.tracking) s.locked = false;
    s.cfoHz = y.cfoHz; s.ppm = y.ppm;
    s.spreadUs = s.spreadUs / elementaryRate(y.bandwidth) * 1e6;
    s.l1Errors += y.preErrors;
    s.blocks = c.blocks; s.blockErrors = c.bad; s.packets = c.packets;
    s.iterations = c.blocks ? (double)c.iterations / (double)c.blocks : 0;
    s.mer = c.error > 0 ? 10 * std::log10(c.cells / c.error) : 0;
    s.failing = c.failing;
    s.data = s.locked && c.blocks > c.bad;
    s.dropped += p_->gaps.load();
    for (auto& q : s.plps) if (q.id == s.plp && c.blocks) q.hem = c.hem;
    return s;
}

std::string DvbT2Rx::state() const {
    const Status s = status();
    const int stage = !s.p1 ? 0 : !s.locked ? 1 : s.data && s.failing < 0.05 ? 3 : 2;
    char b[400];
    snprintf(b, sizeof b, "%d\x1f%d\x1f%s\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%.1f\x1f%.0f\x1f%.1f\x1f%.1f\x1f%.1f\x1f%llu\x1f%llu\x1f%llu\x1f%llu\x1f%.0f\x1f%d\x1f",
             stage, s.fft, s.gi < 0 ? "" : t2::guardName(s.gi), s.pp, s.extended, s.lite, s.miso, s.cellId, s.networkId, s.systemId, s.snr, s.cfoHz, s.ppm,
             s.spreadUs, s.iterations, (unsigned long long)s.blocks, (unsigned long long)s.blockErrors, (unsigned long long)s.packets,
             (unsigned long long)s.dropped, s.bitrate, s.plp);
    std::string r = b;
    for (size_t i = 0; i < s.plps.size(); i++) {
        const Plp& p = s.plps[i];
        snprintf(b, sizeof b, "%s%d:%d:%s:%s:%d:%d:%d:%d:%d", i ? ";" : "", p.id, p.type, t2::modName(p.mod), p.rate < 0 ? "?" : rateName(p.rate), p.ts, p.rotated,
                 p.shortFrame, p.hem, p.blocks);
        r += b;
    }
    return r;
}

std::array<double, 8> DvbT2Rx::load() const {
    const auto& a = p_->sync.seconds;
    const auto& b = p_->demod.seconds;
    const auto& c = p_->demod.fec.seconds;
    return {a[0], a[1], a[2], b[0], b[1], c[0], c[1], c[2]};
}

void DvbT2Rx::constellation(std::vector<cf>& out) const { p_->demod.fec.constellation(out); }

}  // namespace dvb
