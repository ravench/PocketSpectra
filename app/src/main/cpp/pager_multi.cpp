// SPDX-License-Identifier: GPL-2.0-or-later
#include "pager_multi.h"
#include <algorithm>
#include <cmath>

void MultiNfm::set(const std::vector<int64_t>& hz, const std::vector<std::string>& fifos) {
    std::lock_guard<std::mutex> l(mtx_);
    ch_.clear();  // closes the FIFOs: the multimon-ng behind them see EOF
    const size_t n = std::min({hz.size(), fifos.size(), (size_t)kMaxChannels});
    for (size_t i = 0; i < n; i++) {
        auto c = std::make_unique<Channel>();
        c->hz = hz[i];
        c->fifo.setPath(fifos[i]);
        ch_.push_back(std::move(c));
    }
    on_.store(!ch_.empty());
}

void MultiNfm::setup(Channel& c, double off, int rate) {
    c.off = off;
    c.rate = rate;
    c.nco.setFreq(-off, rate);
    // first stage to about 240 kHz (1.92 MS/s: 8, the narrow 240 kS/s input: 1), then to 48 kHz
    const int d1 = std::max(1, rate / 240000);
    const float mid = (float)rate / d1;
    c.d1.init(d1, d1 > 1 ? 48 : 15, 20000.f, (float)rate);
    c.d2.init(std::max(1, (int)std::lround(mid / kChannelRate)), 63, 7000.f, mid);
    c.lp.init(1, 63, 8000.f, (float)kChannelRate);
    c.last = cf(1.f, 0.f);
}

void MultiNfm::run(Channel& c, const cf* x, size_t n) {
    if (c.buf.size() < n) {
        c.buf.resize(n);
        c.mid.resize(n + 16);
        c.nar.resize(n / 4 + 16);
        c.disc.resize(n / 4 + 16);
        c.filt.resize(n / 4 + 16);
    }
    std::copy(x, x + n, c.buf.begin());
    c.nco.mix(c.buf.data(), n);
    const size_t m1 = c.d1.process(c.buf.data(), n, c.mid.data());
    const size_t m = c.d2.process(c.mid.data(), m1, c.nar.data());
    // 1.0 = 10 kHz deviation, as AnalogRx's tap (nfmScale)
    const float scale = kChannelRate / (2 * dsp::kPi * 10000.f);
    for (size_t i = 0; i < m; i++) {
        const cf s = c.nar[i];
        c.pw += std::norm(s);
        const cf d = s * std::conj(c.last);
        c.last = s;
        float v = dsp::fastAtan2(d.imag(), d.real()) * scale;
        c.disc[i] = std::isfinite(v) ? v : 0.f;
    }
    c.pwN += m;
    if (c.pwN >= (size_t)kChannelRate / 4) {
        c.levelDb = 10.f * std::log10((float)(c.pw / c.pwN) + 1e-12f);
        c.pw = 0;
        c.pwN = 0;
    }
    c.lp.process(c.disc.data(), m, c.filt.data());
    c.out.clear();
    const double step = (double)kChannelRate / kTapRate;
    for (size_t i = 0; i < m; i++) {
        float v = c.filt[i];
        c.dc += 0.0002f * (v - c.dc);
        v -= c.dc;
        while (c.phase <= 1.0) {
            const float y = c.prev + (float)c.phase * (v - c.prev);
            c.out.push_back((int16_t)std::clamp(y * 20000.f, -32767.f, 32767.f));
            c.phase += step;
        }
        c.phase -= 1.0;
        c.prev = v;
    }
    c.fifo.write(c.out.data(), c.out.size() * sizeof(int16_t));
}

void MultiNfm::process(const cf* x, size_t n, int64_t center, int rate) {
    if (!on_.load(std::memory_order_relaxed)) return;
    std::lock_guard<std::mutex> l(mtx_);
    for (auto& cp : ch_) {
        Channel& c = *cp;
        const double off = (double)(c.hz - center);
        // the channel must lie inside the stick's usable band
        c.inside = std::fabs(off) < rate * 0.45 - 8000;
        if (!c.inside) { c.levelDb = -200; continue; }
        if (off != c.off || rate != c.rate) setup(c, off, rate);
        run(c, x, n);
    }
}

std::vector<uint64_t> MultiNfm::dropped() {
    std::lock_guard<std::mutex> l(mtx_);
    std::vector<uint64_t> r;
    for (auto& c : ch_) r.push_back(c->fifo.dropped());
    return r;
}

std::vector<float> MultiNfm::levels() {
    std::lock_guard<std::mutex> l(mtx_);
    std::vector<float> r;
    for (auto& c : ch_) r.push_back(c->inside ? c->levelDb : -200.f);
    return r;
}
