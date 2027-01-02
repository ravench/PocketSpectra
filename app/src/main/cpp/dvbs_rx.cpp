// SPDX-License-Identifier: GPL-2.0-or-later
// DVB-S/S2 receiver: search, threads and state, see dvbs_rx.h.
#include "dvbs_rx.h"
#include <chrono>
#include <cmath>
#include <sys/resource.h>

using namespace dvb;

static double nowS() {
    using namespace std::chrono;
    return duration<double>(steady_clock::now().time_since_epoch()).count();
}

const std::vector<int>& DvbsRx::commonRates() {
    static const std::vector<int> r{25000, 33000, 35000, 66000, 125000, 150000, 250000, 333000, 500000, 1000000, 1500000, 2000000, 3000000, 4000000, 5000000, 6000000, 8000000};
    return r;
}

DvbsRx::DvbsRx() = default;
DvbsRx::~DvbsRx() { stopThreads(); }

void DvbsRx::startThreads() {
    if (run_.exchange(true)) return;
    auto prio = [](int p) { setpriority(PRIO_PROCESS, 0, p); };
    threads_.emplace_back([this, prio] { prio(-8); demodLoop(); });
    const unsigned n = std::thread::hardware_concurrency() >= 4 ? 2 : 1;
    for (unsigned i = 0; i < n; i++) threads_.emplace_back([this, prio] { prio(-4); fecLoop(); });
}

void DvbsRx::stopThreads() {
    if (!run_.exchange(false)) return;
    { std::lock_guard<std::mutex> l(symMtx_); }
    { std::lock_guard<std::mutex> l(fecMtx_); }
    symCv_.notify_all(); symSpace_.notify_all(); fecCv_.notify_all(); fecSpace_.notify_all();
    for (auto& t : threads_) t.join();
    threads_.clear();
}

void DvbsRx::configure(uint32_t fs, int rs, double offsetHz, double rangeHz) {
    fs_ = fs; wantRs_ = rs; wantHz_ = offsetHz; range_ = rangeHz;
    reset();
}

void DvbsRx::reset() {
    stopThreads();
    syms_.clear(); jobs_.clear(); done_.clear();
    jobSeq_ = outSeq_ = 0; fecBusy_ = 0; busy_ = false; outGen_ = -1;
    bb_.reset();
    ph_ = Search;
    psd_.clear(); fftIn_.clear(); psdN_ = 0; skip_ = 0; cands_.clear(); candAt_ = 0;
    gen_++;
    header_ = false; good_ = 0; goodSeen_ = 0; goodGen_ = -1; carrierHz_ = 0; rolloff_ = 0; pkts_ = 0;
    tsGen_ = -1;
    std::lock_guard<std::mutex> l(stMtx_);
    rateT_ = 0; rateP_ = 0;
    st_ = Status();
    pts_.clear();
}

void DvbsRx::drain() {
    for (;;) {
        bool idle;
        { std::lock_guard<std::mutex> l(symMtx_); idle = syms_.empty() && !busy_; }
        if (idle) { std::lock_guard<std::mutex> l(fecMtx_); idle = jobs_.empty() && !fecBusy_; }
        if (idle || !run_) return;
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
}

// ---------------------------------------------------------------- processing thread

void DvbsRx::onSamples(const uint8_t* u8, size_t nBytes) {
    startThreads();
    const size_t n = nBytes / 2;
    if (in_.size() < n) in_.resize(n);
    cu8ToComplex(u8, in_.data(), n);
    switch (ph_) {
        case Search: search(in_.data(), n); break;
        case Measure: measure(in_.data(), n); break;
        default: {
            Block b{gen_, front_.symbolRate(), {}};
            b.s.reserve((size_t)((double)n * front_.symbolRate() / front_.inputRate()) + 16);
            front_.feed(in_.data(), n, b.s);
            const size_t got = b.s.size();
            {
                std::unique_lock<std::mutex> l(symMtx_);
                if (lossless_) symSpace_.wait(l, [&] { return syms_.size() < 3 || !run_; });
                // about a second of symbols may wait
                size_t wait = 0;
                for (auto& x : syms_) wait += x.s.size();
                if (!lossless_ && wait > std::max<size_t>((size_t)front_.symbolRate(), 200000)) {
                    std::lock_guard<std::mutex> g(stMtx_);
                    st_.dropped += got;
                } else syms_.push_back(std::move(b));
            }
            symCv_.notify_one();
            track(got);
        }
    }
}

void DvbsRx::search(const cf* x, size_t n) {
    // narrow signals need fine bins and a steady estimate
    constexpr size_t N = 4096;
    if (psd_.size() != N) { psd_.assign(N, 0); psdN_ = 0; }
    const int want = wantRs_ > 200000 ? 100 : 200;
    // at high rates not every sample is needed: the estimate takes about 0.35 s at any rate
    const size_t hop = std::max<size_t>(N, (size_t)(0.35 * fs_ / want));
    static const auto win = [] { std::vector<float> w(N); for (size_t i = 0; i < N; i++) w[i] = 0.5f - 0.5f * (float)std::cos(2 * M_PI * ((double)i + 0.5) / N); return w; }();
    for (size_t i = 0; i < n;) {
        if (skip_) { const size_t k = std::min(skip_, n - i); skip_ -= k; i += k; continue; }
        const size_t k = std::min(N - fftIn_.size(), n - i);
        fftIn_.insert(fftIn_.end(), x + i, x + i + k);
        i += k;
        if (fftIn_.size() < N) break;
        for (size_t j = 0; j < N; j++) fftIn_[j] *= win[j];
        fftInPlace(fftIn_);
        for (size_t j = 0; j < N; j++) psd_[j] += std::norm(fftIn_[(j + N / 2) % N]);
        fftIn_.clear();
        skip_ = hop - N;
        if (++psdN_ < want) continue;
        findSignals();
        std::fill(psd_.begin(), psd_.end(), 0.f);
        psdN_ = 0;
        if (!cands_.empty()) { candAt_ = (size_t)-1; next(); return; }
    }
}

void DvbsRx::findSignals() {
    const int N = (int)psd_.size();
    const double bin = (double)fs_ / N;
    // the stick's own line at its centre
    for (int j = N / 2 - 2; j <= N / 2 + 2; j++) psd_[(size_t)j] = 0.5f * (psd_[(size_t)(N / 2 - 4)] + psd_[(size_t)(N / 2 + 4)]);
    std::vector<double> sum((size_t)N + 1, 0);
    for (int j = 0; j < N; j++) sum[(size_t)j + 1] = sum[(size_t)j] + psd_[(size_t)j];
    auto mean = [&](double a, double b) {  // bins, clipped to the band
        const int i = std::max(0, std::min(N - 1, (int)std::lround(a))), k = std::max(i + 1, std::min(N, (int)std::lround(b)));
        return (sum[(size_t)k] - sum[(size_t)i]) / (k - i);
    };
    std::vector<double> rates;
    if (wantRs_) rates.push_back(wantRs_);
    else for (double r = 24000; r < 0.65 * fs_; r *= 1.12) rates.push_back(r);
    std::vector<Cand> all;
    for (double r : rates) {
        const double w = r / bin, step = std::max(1.0, w / 20);
        const double c0 = N / 2 + wantHz_ / bin, reach = range_ / bin;
        Cand best{0, 0, 0};
        double lastC = -1e9;
        for (double c = c0 - reach; c <= c0 + reach + 0.5; c += step) {
            if (c - 0.5 * w < 0 || c + 0.5 * w > N) continue;
            // six parts of the flat middle; one may be low (a notch of a reflected path)
            double lo = 1e30, second = 1e30;
            for (int k = 0; k < 6; k++) {
                const double p = mean(c + w * (-0.42 + 0.14 * k), c + w * (-0.42 + 0.14 * (k + 1)));
                if (p < lo) { second = lo; lo = p; } else if (p < second) second = p;
            }
            const double gap = std::max(2.0, 0.2 * w);
            const bool l = c - 0.68 * w - gap >= 0, q = c + 0.68 * w + gap <= N;
            const double ol = l ? mean(c - 0.68 * w - gap, c - 0.68 * w) : 0, oq = q ? mean(c + 0.68 * w, c + 0.68 * w + gap) : 0;
            // a signal as wide as the band has nothing beside it: judged by the band's very edges
            const double out = l || q ? std::max(ol, oq) : std::min(mean(0, 0.02 * N), mean(0.98 * N, N));
            const double sig = second / std::sqrt(std::max(1.0, 0.14 * w) * psdN_ / 1.5);
            if (second < 1.12 * out || second - out < 6 * sig) continue;
            const double s = (second - out) / sig;
            if (c - lastC > w) { if (best.score > 0) all.push_back(best); best = {0, 0, 0}; }
            lastC = c;
            if (s > best.score) best = {c, r, (float)s};
        }
        if (best.score > 0) all.push_back(best);
    }
    // edges at half the height: they lie half a symbol rate from the centre at any roll-off
    for (auto& a : all) {
        const double w = a.rs / bin;
        const double in = mean(a.hz - 0.35 * w, a.hz + 0.35 * w);
        const double out = std::min(mean(a.hz - 0.95 * w, a.hz - 0.7 * w), mean(a.hz + 0.7 * w, a.hz + 0.95 * w));
        const double half = 0.5 * (in + std::min(out, 0.9 * in)), sm = std::max(1.0, w * 0.05);
        double l = a.hz, r = a.hz;
        while (l > a.hz - 0.8 * w && l - sm > 0 && mean(l - sm, l + sm) > half) l -= 0.25 * sm;
        while (r < a.hz + 0.8 * w && r + sm < N && mean(r - sm, r + sm) > half) r += 0.25 * sm;
        const double c = 0.5 * (l + r), rw = r - l;
        if (std::fabs(c - a.hz) < 0.25 * w && rw > 0.6 * w && rw < 1.5 * w) {
            a.hz = c;
            if (!wantRs_) a.rs = rw * bin;
        }
        a.hz = (a.hz - N / 2) * bin;
    }
    // one of each: the best score wins over what overlaps it
    std::sort(all.begin(), all.end(), [](const Cand& a, const Cand& b) { return a.score > b.score; });
    cands_.clear();
    for (auto& a : all) {
        bool free = true;
        for (auto& b : cands_) if (std::fabs(a.hz - b.hz) < 0.4 * (a.rs + b.rs)) free = false;
        if (free) cands_.push_back(a);
    }
    // the nearest to the tuned frequency first
    std::stable_sort(cands_.begin(), cands_.end(), [&](const Cand& a, const Cand& b) {
        return std::max(0.0, std::fabs(a.hz - wantHz_) - a.rs / 2) < std::max(0.0, std::fabs(b.hz - wantHz_) - b.rs / 2);
    });
    if (cands_.size() > 8) cands_.resize(8);
}

void DvbsRx::next() {
    if (++candAt_ >= cands_.size()) {
        cands_.clear();
        candAt_ = 0;
        ph_ = Search;
        gen_++;
        std::lock_guard<std::mutex> l(stMtx_);
        const uint64_t dr = st_.dropped;
        st_ = Status();
        st_.dropped = dr;
        pts_.clear();
        return;
    }
    const Cand& c = cands_[candAt_];
    if (wantRs_) { begin(c.hz, wantRs_); return; }
    // the squared amplitude has a line at the symbol rate
    ph_ = Measure;
    meas_.setup(fs_, c.hz, 0.72 * c.rs, std::max(1, (int)std::floor(fs_ / (2.6 * c.rs))));
    sq_.clear(); sqPsd_.clear(); sqN_ = 0;
}

void DvbsRx::measure(const cf* x, size_t n) {
    constexpr size_t N = 65536;
    const Cand c = cands_[candAt_];
    float a[Channel::kBlock], b[Channel::kBlock];
    for (size_t at = 0; at < n; at += Channel::kBlock) {
        const size_t m = meas_.feed(x + at, std::min(Channel::kBlock, n - at), a, b);
        for (size_t i = 0; i < m; i++) sq_.push_back(cf(a[i] * a[i] + b[i] * b[i], 0));
        if (sq_.size() < N) continue;
        std::vector<cf> y(sq_.begin(), sq_.begin() + N);
        sq_.erase(sq_.begin(), sq_.begin() + N);
        float mean = 0;
        for (auto& v : y) mean += v.real();
        mean /= N;
        for (size_t i = 0; i < N; i++) y[i] = (y[i] - mean) * (0.5f - 0.5f * (float)std::cos(2 * M_PI * (double)i / N));
        fftInPlace(y);
        if (sqPsd_.empty()) sqPsd_.assign(N / 2, 0);
        for (size_t i = 0; i < N / 2; i++) sqPsd_[i] += std::norm(y[i]);
        sqN_++;
        // (with less than two samples a symbol the line folds back, f to fi - f)
        const double fi = meas_.rate(), bin = fi / N;
        auto fold = [&](double r) { return r > fi / 2 ? fi - r : r; };
        const double e0 = fold(0.86 * c.rs), e1 = fold(std::min(1.14 * c.rs, 0.97 * fi)), top = c.rs * 0.86 < fi / 2 && c.rs * 1.14 > fi / 2 ? fi / 2 : std::max(e0, e1);
        const size_t lo = std::max<size_t>(8, (size_t)(std::min(e0, e1) / bin)), hi = std::min((size_t)(top / bin), N / 2 - 2);
        double sum = 0;
        size_t k = lo;
        for (size_t i = lo; i < hi; i++) { sum += sqPsd_[i]; if (sqPsd_[i] > sqPsd_[k]) k = i; }
        const double ratio = sqPsd_[k] / (sum / (double)(hi - lo) + 1e-30);
        const double need = sqN_ == 1 ? 25 : sqN_ == 2 ? 16 : 11;
        if (ratio < need && sqN_ < 3) continue;
        double rs;
        if (ratio >= need) {
            // Hann window: the two highest bins give the place between them
            const double l = std::sqrt(sqPsd_[k - 1]), r = std::sqrt(sqPsd_[k + 1]), m0 = std::sqrt(sqPsd_[k]);
            const double q = std::max(l, r) / m0, d = std::max(0.0, std::min(0.5, (2 * q - 1) / (q + 1)));
            rs = ((double)k + (r > l ? d : -d)) * bin;
            if (std::fabs(fi - rs - c.rs) < std::fabs(rs - c.rs)) rs = fi - rs;
            // a usual rate, or round thousands, within a crystal's error
            double best = 0;
            for (int u : commonRates()) if (std::fabs(rs / u - 1) < 3e-4) best = u;
            const double k1 = std::round(rs / 1000) * 1000;
            if (best == 0 && std::fabs(rs / k1 - 1) < 1.5e-4) best = k1;
            if (best > 0) rs = best;
        } else {
            rs = commonRates()[0];
            for (int u : commonRates()) if (std::fabs(std::log(c.rs / u)) < std::fabs(std::log(c.rs / rs))) rs = u;
        }
        begin(c.hz, rs);
        return;
    }
}

void DvbsRx::begin(double hz, double rs) {
    ph_ = Try;
    gen_++;
    // before the standard is known the roll-off in between costs either of them little
    front_.setup(fs_, rs, hz, 0.30f);
    front_.setLoop(5e-3);
    trySyms_ = 0; lastGood_ = 0; goodSeen_ = 0; narrow_ = false;
    std::lock_guard<std::mutex> l(stMtx_);
    header_ = false; good_ = 0; rolloff_ = 0; carrierHz_ = 0;
    const uint64_t dr = st_.dropped;
    st_ = Status();
    st_.dropped = dr;
    st_.phase = 1; st_.symbolRate = rs; st_.offsetHz = hz;
    pts_.clear();
}

void DvbsRx::track(size_t n) {
    trySyms_ += n;
    const double rs = front_.symbolRate();
    // the clock loop pulls in fast, then narrows
    if (!narrow_ && trySyms_ > 8000) { narrow_ = true; front_.setLoop(rs < 1e5 ? 6e-4 : 4e-4); }
    const uint64_t g = good_.load();
    const bool mine = goodGen_.load() == gen_;
    const double hz = front_.baseHz() + carrierHz_.load();
    if (mine) {
        if (g != goodSeen_) { goodSeen_ = g; lastGood_ = trySyms_; }
        const int ro = rolloff_.load();
        if (ro > 0) front_.setRolloff((float)ro / 100);
        if (header_ && std::fabs(hz - front_.offsetHz()) > 0.002 * rs && std::fabs(hz - front_.baseHz()) < 0.5 * rs) front_.follow(hz);
        std::lock_guard<std::mutex> l(stMtx_);
        if (g && ph_ == Try) ph_ = Locked;
        if (ph_ == Locked) st_.phase = 2;
        st_.offsetHz = hz;
        st_.clockPpm = front_.clockPpm();
    }
    if (ph_ == Try) {
        // DVB-S2 needs two headers, up to 33282 symbols apart, then a whole frame
        const size_t most = (size_t)200000;
        if (trySyms_ > (header_ ? 3 * most : most)) next();
    } else if (trySyms_ - lastGood_ > std::max<size_t>(400000, (size_t)rs)) {
        // gone: once more at the same place, then the search
        const double at = std::fabs(hz - front_.offsetHz()) < 0.5 * rs ? hz : front_.offsetHz();
        cands_ = {{at, rs, 1}};
        candAt_ = 0;
        begin(at, rs);
    }
}

// ---------------------------------------------------------------- demodulator thread

void DvbsRx::demodLoop() {
    S2Demod s2;
    S1Demod s1;
    int gen = -1;
    double rs = 1e6;
    s2.onFrame = [&](S2Frame&& f) {
        std::unique_lock<std::mutex> l(fecMtx_);
        if (lossless_) fecSpace_.wait(l, [&] { return jobs_.size() < 8 || !run_; });
        if (jobs_.size() >= 24) {  // the decoder cannot keep up
            std::lock_guard<std::mutex> g(stMtx_);
            st_.badFrames++;
            st_.dropped += f.llr.size() / 2;
            return;
        }
        jobs_.emplace_back(jobSeq_++, Job{gen, std::move(f)});
        l.unlock();
        fecCv_.notify_one();
    };
    s1.onPacket = [&](const uint8_t* p, bool bad) {
        if (gen != gen_) return;
        packet(gen, p);
        if (!bad) { goodGen_ = gen; good_++; }
    };
    for (;;) {
        Block b;
        {
            std::unique_lock<std::mutex> l(symMtx_);
            busy_ = false;
            symCv_.wait(l, [&] { return !syms_.empty() || !run_; });
            if (!run_) return;
            b = std::move(syms_.front());
            syms_.pop_front();
            busy_ = true;
        }
        symSpace_.notify_one();
        if (b.gen != gen) {
            gen = b.gen; rs = b.rs;
            s2.reset(rs); s1.reset(rs);
        }
        if (!s1.locked()) s2.feed(b.s.data(), b.s.size());
        if (!s2.locked()) s1.feed(b.s.data(), b.s.size());
        const bool on2 = s2.locked(), on1 = !on2 && s1.locked();
        std::lock_guard<std::mutex> l(stMtx_);
        if (gen != gen_) continue;
        header_ = on1 || on2;
        if (on2) {
            carrierHz_ = (s2.inverted() ? -s2.freq() : s2.freq()) * rs;
            goodGen_ = gen;
            const int pls = s2.plscode(), m = pls >> 2;
            st_.standard = 2;
            if (pls >= 0 && m) {
                st_.mode = modcodName(m);
                st_.shortFrame = pls & 2;
                st_.pilots = pls & 1;
                st_.mer = s2.esn0();
                st_.margin = s2.esn0() - s2Threshold(m);
            }
            st_.inverted = s2.inverted();
            if (!s2.points.empty()) pts_ = s2.points;
        } else if (on1) {
            carrierHz_ = s1.freq() * rs;
            goodGen_ = gen;
            rolloff_ = 35;
            st_.standard = 1;
            st_.kind = 1;
            st_.rolloff = 35;
            st_.mode = std::string("QPSK ") + rateName(s1.rate());
            st_.mer = s1.mer();
            st_.ber = s1.ber();
            const int r = s1.rate();
            // EN 300 421 table 3, as Es/N0
            st_.margin = s1.mer() - (r == R1_2 ? 4.1f : r == R2_3 ? 5.9f : r == R3_4 ? 6.9f : r == R5_6 ? 7.9f : 8.5f);
            uint64_t c[3];
            s1.counts(c);
            st_.corrected = c[0]; st_.frames = c[1]; st_.badFrames = c[2];
            st_.inverted = s1.inverted();
            if (!s1.points.empty()) pts_ = s1.points;
        } else if (!s1.points.empty()) pts_ = s1.points;
    }
}

// ---------------------------------------------------------------- LDPC threads

void DvbsRx::fecLoop() {
    LdpcDecoder ldpc;
    for (;;) {
        std::pair<uint64_t, Job> j;
        size_t left;
        {
            std::unique_lock<std::mutex> l(fecMtx_);
            fecCv_.wait(l, [&] { return !jobs_.empty() || !run_; });
            if (!run_) return;
            j = std::move(jobs_.front());
            jobs_.pop_front();
            left = jobs_.size();
            fecBusy_++;
        }
        fecSpace_.notify_one();
        const S2Frame& f = j.second.f;
        const Modcod& m = modcod(f.modcod);
        const LdpcCode* c = LdpcCode::get(f.shortFrame, m.rate);
        const BchCode* b = BchCode::get(f.shortFrame, m.rate);
        Done d{j.second.gen, false, 0, 0, 0, {}};
        if (c && b) {
            d.bits.resize((size_t)c->n);
            // fewer tries when frames pile up
            const int most = lossless_ || left <= 4 ? 40 : left <= 12 ? 20 : 10;
            const int it = ldpc.decode(*c, f.llr.data(), d.bits.data(), most);
            d.iters = it < 0 ? most : it;
            const int e = b->decode(d.bits.data());
            d.ok = e >= 0;
            d.fixed = std::max(0, e);
            d.kbch = b->k();
            if (d.ok) bbScramble(d.bits.data(), d.kbch);
        }
        {
            std::lock_guard<std::mutex> l(outMtx_);
            done_.emplace(j.first, std::move(d));
            for (auto i = done_.begin(); i != done_.end() && i->first == outSeq_; i = done_.erase(i), outSeq_++) deliver(std::move(i->second));
        }
        std::lock_guard<std::mutex> l(fecMtx_);
        fecBusy_--;
    }
}

void DvbsRx::deliver(Done&& d) {
    if (d.gen != gen_) return;
    if (d.gen != outGen_) {
        outGen_ = d.gen;
        bb_.reset();
        bb_.onPacket = [this](const uint8_t* p, bool) { packet(outGen_, p); };
    }
    bool ok = d.ok;
    if (ok) ok = bb_.frame(d.bits.data(), d.kbch); else bb_.lost();
    const auto& i = bb_.info();
    std::lock_guard<std::mutex> l(stMtx_);
    if (d.gen != gen_) return;
    st_.frames++;
    if (!ok) st_.badFrames++;
    else {
        goodGen_ = d.gen;
        good_++;
        st_.corrected += (uint64_t)d.fixed;
        if (i.rolloff > 0) { rolloff_ = i.rolloff; st_.rolloff = i.rolloff; }
        st_.kind = i.ts ? 1 : 2;
        st_.isi = i.single ? -1 : i.isi;
    }
    st_.iterations += st_.frames == 1 ? (float)d.iters : 0.1f * ((float)d.iters - st_.iterations);
}

void DvbsRx::packet(int gen, const uint8_t* p) {
    std::lock_guard<std::mutex> l(tsWrite_);
    pkts_++;
    if (gen != tsGen_) { tsGen_ = gen; if (onNew) onNew(); }
    if (onTs) onTs(p, 1);
}

// ---------------------------------------------------------------- for the app

DvbsRx::Status DvbsRx::status() {
    std::lock_guard<std::mutex> l(stMtx_);
    const double t = nowS();
    const uint64_t p = pkts_;
    if (rateT_ == 0 || p < rateP_) { rateT_ = t; rateP_ = p; }
    else if (t - rateT_ > 2) {
        st_.bitrate = (int)((double)(p - rateP_) * 1504 / (t - rateT_));
        rateT_ = t; rateP_ = p;
    }
    st_.packets = p;
    return st_;
}

std::vector<cf> DvbsRx::points() {
    std::lock_guard<std::mutex> l(stMtx_);
    return pts_;
}

std::string DvbsRx::state() {
    const Status s = status();
    char b[600];
    snprintf(b, sizeof b, "%d\x1f%d\x1f%s\x1f%d\x1f%d\x1f%d\x1f%d\x1f%.0f\x1f%.0f\x1f%.1f\x1f%.2f\x1f%.2f\x1f%.5f\x1f%.1f\x1f%llu\x1f%llu\x1f%llu\x1f%llu\x1f%llu\x1f%d\x1f%d\x1f%d",
             s.phase, s.standard, s.mode.c_str(), s.shortFrame, s.pilots, s.inverted, s.rolloff, s.symbolRate, s.offsetHz, s.clockPpm,
             (double)s.mer, (double)s.margin, (double)s.ber, (double)s.iterations, (unsigned long long)s.frames, (unsigned long long)s.badFrames,
             (unsigned long long)s.corrected, (unsigned long long)s.packets, (unsigned long long)s.dropped, s.kind, s.isi, s.bitrate);
    return b;
}
