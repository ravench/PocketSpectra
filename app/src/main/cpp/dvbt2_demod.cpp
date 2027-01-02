// SPDX-License-Identifier: GPL-2.0-or-later
#include "dvbt2_demod.h"
#include <algorithm>
#include <cmath>
#include <cstring>

namespace dvb::t2 {

namespace {


const double kNorm[4] = {2, 10, 42, 170};
const double kAngle[4] = {29.0 * M_PI / 180, 16.8 * M_PI / 180, 8.6 * M_PI / 180, 0.06241880999595735};

// bits y0, y2, ... of level i, counted from the most negative; the first one in the highest place
int levelBits(int i, int bits) {
    const int half = 1 << (bits - 1), u = i < half ? i : 2 * half - 1 - i;  // 0: the outermost
    return (i < half ? half : 0) | (u ^ (u >> 1));
}

// quality index -> SNR
float snrOf(int c) {
    const uint32_t b = (uint32_t)(c + kCsiBase) << 19 | 1u << 18;
    float f;
    memcpy(&f, &b, 4);
    return f;
}

struct Timer {
    double& to; double t0 = threadSeconds();
    explicit Timer(double& d) : to(d) {}
    ~Timer() { to += threadSeconds() - t0; }
};

int rateOf(const L1Plp& p, bool lite) {
    static const int r[8] = {R1_2, R3_5, R2_3, R3_4, R4_5, R5_6, R1_3, R2_5};
    if (lite ? (p.cod == 4 || p.cod == 5) : p.cod > 5) return -1;
    return r[p.cod & 7];
}

}  // namespace

// ---- SoftTable -----------------------------------------------------------------------------------

SoftTable::SoftTable(int mod) : bits(mod + 1), t_((size_t)(kY * kC)) {
    const int n = 1 << bits;
    const double unit = 1 / std::sqrt(kNorm[mod]), top = (n - 1) * unit, range = mod == kQpsk ? 3.0 : top + (mod == kQam256 ? 0.35 : 0.8);
    toIndex = (float)(kY / 2 / range / kCellScale);
    for (int c = 0; c < kC; c++) {
        const double snr = snrOf(4 * c + 1);
        for (int y = 0; y < kY; y++) {
            const double v = (y + 0.5 - kY / 2) * range / (kY / 2);
            double near = 1e300;
            for (int i = 0; i < n; i++) { const double d = v - (2 * i - n + 1) * unit; near = std::min(near, d * d); }
            double p[2][4] = {{0}};
            for (int i = 0; i < n; i++) {
                const double d = v - (2 * i - n + 1) * unit, e = std::exp(-(d * d - near) * snr);
                for (int b = 0; b < bits; b++) p[levelBits(i, bits) >> (bits - 1 - b) & 1][b] += e;
            }
            uint32_t w = 0;
            for (int b = 0; b < bits; b++) {
                const double l = std::log((p[0][b] + 1e-30) / (p[1][b] + 1e-30)) * 4;
                w |= (uint32_t)(uint8_t)(int8_t)std::lround(std::min(std::max(l, -127.0), 127.0)) << (8 * b);
            }
            t_[(size_t)(c * kY + y)] = w;
        }
    }
}
const SoftTable& SoftTable::get(int mod) {
    static const SoftTable t[4] = {SoftTable(0), SoftTable(1), SoftTable(2), SoftTable(3)};
    return t[mod];
}

// ---- Decoder -------------------------------------------------------------------------------------

void Decoder::start(int threads) {
    stop();
    stop_ = false;
    for (int i = 0; i < threads; i++) th_.emplace_back([this] { loop(); });
}

void Decoder::stop() {
    { std::lock_guard<std::mutex> lk(mx_); stop_ = true; }
    cv_.notify_all();
    for (auto& t : th_) t.join();
    th_.clear();
    std::lock_guard<std::mutex> lk(poolMx_);
    pool_.clear();  // tens of megabytes
}

void Decoder::wait() {
    std::unique_lock<std::mutex> lk(mx_);
    idle_.wait(lk, [this] { return q_.empty() && !busy_; });
}

std::shared_ptr<TiBlock> Decoder::blank() {
    std::lock_guard<std::mutex> lk(poolMx_);
    for (auto& b : pool_) if (b.use_count() == 1) return b;
    auto b = std::make_shared<TiBlock>();
    if (pool_.size() < 12) pool_.push_back(b);
    return b;
}

bool Decoder::push(std::shared_ptr<TiBlock> b) {
    if (th_.empty()) {
        for (int r = 0; r < b->blocks; r++) run({b, r, seqIn_++}, own_);
        return true;
    }
    {
        std::lock_guard<std::mutex> lk(mx_);
        if (!q_.empty() && (double)q_.size() * b->code->cells > 4e6) return false;
        for (int r = 0; r < b->blocks; r++) q_.push_back({b, r, seqIn_++});
    }
    cv_.notify_all();
    return true;
}

void Decoder::mark(Out&& o) {
    uint64_t seq;
    { std::lock_guard<std::mutex> lk(mx_); seq = seqIn_++; }
    finish(seq, std::move(o));
}
void Decoder::gap(int stream) { Out o; o.stream = stream; o.gap = true; mark(std::move(o)); }
void Decoder::restart() { Out o; o.restart = true; mark(std::move(o)); }

void Decoder::loop() {
    Work w;
    std::unique_lock<std::mutex> lk(mx_);
    for (;;) {
        cv_.wait(lk, [this] { return stop_ || !q_.empty(); });
        if (q_.empty()) break;
        Job j = std::move(q_.front());
        q_.pop_front();
        busy_++;
        lk.unlock();
        run(j, w);
        j.b.reset();
        lk.lock();
        busy_--;
        if (q_.empty() && !busy_) idle_.notify_all();
    }
}

// Cells of one FEC block back in order, to soft bits in the order of the codeword
void Decoder::soft(const TiBlock& b, int r, Work& w) {
    const PlpCode& c = *b.code;
    const int n = c.cells, shift = b.shifts[(size_t)r], m = 2 * (c.mod + 1), nb = c.mod + 1;
    if (w.cells.size() < (size_t)n + 1) w.cells.resize(32401);
    const Cell* in = b.cells.data() + (size_t)r * (size_t)n;
    Cell* x = w.cells.data();
    for (int q = 0; q < n; q++) { int a = c.cellAt[q] + shift; a -= a >= n ? n : 0; x[q] = in[a]; }
    w.llr.resize((size_t)(n * m));
    int8_t* out = w.llr.data();
    const SoftTable& t = SoftTable::get(c.mod);
    const uint16_t* at = c.bitsAt;
    const float unit = (float)(1 / std::sqrt(kNorm[c.mod]));
    const int levels = 1 << nb;
    w.seen.clear();
    w.error = 0; w.count = 0;
    auto look = [&](float i, float q) {  // distance to the nearest point
        auto slice = [&](float v) { const float k = std::round((v / unit + (float)(levels - 1)) / 2); return (2 * std::min(std::max(k, 0.f), (float)(levels - 1)) - (float)(levels - 1)) * unit; };
        const float a = i - slice(i), e = q - slice(q);
        w.error += a * a + e * e; w.count++;
        if (r < 4 && w.count <= 128) w.seen.push_back({i, q});
    };
    auto put = [&](uint32_t a, uint32_t e) {
        for (int k = 0; k < nb; k++) { out[at[2 * k]] = (int8_t)(a >> (8 * k)); out[at[2 * k + 1]] = (int8_t)(e >> (8 * k)); }
        at += m;
    };
    if (!c.rotated) {
        for (int q = 0; q < n; q++) {
            const uint32_t* row = t.row(x[q].c);
            put(row[t.index(x[q].i)], row[t.index(x[q].q)]);
        }
        for (int q = 0; q < 256; q++) look((float)x[q].i / kCellScale, (float)x[q].q / kCellScale);
        return;
    }
    x[n] = x[0];  // the imaginary part travels in the next cell
    const float cs = (float)std::cos(kAngle[c.mod]), sn = (float)std::sin(kAngle[c.mod]);
    float lev[16];
    int code[16];
    for (int i = 0; i < levels; i++) { lev[i] = (float)(2 * i - levels + 1) * unit; code[i] = levelBits(i, nb); }
    for (int q = 0; q < n; q++) {
        const float a = x[q].i, b2 = x[q + 1].q;
        const int ca = x[q].c, cb = x[q + 1].c;
        const float i = a * cs + b2 * sn, e = b2 * cs - a * sn;
        if (q < 256) look(i / kCellScale, e / kCellScale);
        if (std::abs(ca - cb) <= 6) {
            const uint32_t* row = t.row((ca + cb) / 2);
            put(row[t.index((int)i)], row[t.index((int)e)]);
            continue;
        }
        // Both parts of a point have their own noise: for every level of one the best of the other
        const float wa = snrOf(ca), wb = snrOf(cb), u = a / kCellScale, v = b2 / kCellScale;
        float mi[16], mq[16];
        const float dq = 1 / (wa * sn * sn + wb * cs * cs), di = 1 / (wa * cs * cs + wb * sn * sn), half = (float)(levels - 1) * 0.5f;
        for (int k = 0; k < levels; k++) {
            const float p = lev[k], ru = u - p * cs, rv = v - p * sn;
            float y = (wb * cs * rv - wa * sn * ru) * dq / unit * 0.5f + half;
            y = (float)(int)(std::min(std::max(y, 0.f), 2 * half) + 0.5f);
            y = (2 * y - 2 * half) * unit;
            const float f = ru + y * sn, g = rv - y * cs;
            mi[k] = wa * f * f + wb * g * g;
        }
        for (int k = 0; k < levels; k++) {
            const float p = lev[k], ru = u + p * sn, rv = v - p * cs;
            float y = (wa * cs * ru + wb * sn * rv) * di / unit * 0.5f + half;
            y = (float)(int)(std::min(std::max(y, 0.f), 2 * half) + 0.5f);
            y = (2 * y - 2 * half) * unit;
            const float f = ru - y * cs, g = rv - y * sn;
            mq[k] = wa * f * f + wb * g * g;
        }
        uint32_t w2[2];
        for (int d = 0; d < 2; d++) {
            const float* mm = d ? mq : mi;
            uint32_t z = 0;
            for (int bit = 0; bit < nb; bit++) {
                float best[2] = {1e30f, 1e30f};
                for (int k = 0; k < levels; k++) { float& s = best[code[k] >> (nb - 1 - bit) & 1]; s = std::min(s, mm[k]); }
                z |= (uint32_t)(uint8_t)(int8_t)(int)std::min(std::max((best[1] - best[0]) * 4, -127.f), 127.f) << (8 * bit);
            }
            w2[d] = z;
        }
        put(w2[0], w2[1]);
    }
}

void Decoder::run(const Job& j, Work& w) {
    const PlpCode& c = *j.b->code;
    double t0 = threadSeconds();
    soft(*j.b, j.r, w);
    double t1 = threadSeconds();
    Out o;
    o.stream = c.stream; o.kbch = c.bch->k(); o.error = w.error; o.cells = w.count; o.seen = w.seen;
    w.bits.resize((size_t)c.ldpc->n);
    const int it = w.ldpc.decode(*c.ldpc, w.llr.data(), w.bits.data(), maxIterations.load());
    o.iterations = it < 0 ? maxIterations.load() : it;
    double t2 = threadSeconds();
    // the outer code corrects what the inner one leaves; it is wrong now and then when that is a lot
    const int fixed = c.bch->decode(w.bits.data());
    o.ok = fixed >= 0;
    if (o.ok) {
        bbScramble(w.bits.data(), o.kbch);
        o.bits.assign(w.bits.begin(), w.bits.begin() + o.kbch);
    }
    finish(j.seq, std::move(o));
    const double t3 = threadSeconds();
    std::lock_guard<std::mutex> lk(outMx_);
    seconds[0] += t1 - t0; seconds[1] += t2 - t1; seconds[2] += t3 - t2;
}

void Decoder::finish(uint64_t seq, Out&& o) {
    std::lock_guard<std::mutex> lk(outMx_);
    if (seq != seqOut_) { done_.emplace(seq, std::move(o)); return; }
    deliver(o);
    seqOut_++;
    for (auto i = done_.begin(); i != done_.end() && i->first == seqOut_; i = done_.erase(i), seqOut_++) deliver(i->second);
}

void Decoder::deliver(Out& o) {
    if (o.restart) {
        for (auto& u : un_) { u = Unframe(); }
        for (int s = 0; s < 2; s++) un_[s].normal.onPacket = [this, s](const uint8_t* p, bool) { packet(s, p); };
        common_.clear();
        counts_.failing = 1;
        return;
    }
    Unframe& u = un_[o.stream];
    if (o.gap) { u.normal.lost(); u.synced = false; return; }
    counts_.iterations += (uint64_t)o.iterations;
    counts_.blocks++;
    if (o.stream == 0) counts_.failing += 0.1 * ((o.ok ? 0 : 1) - counts_.failing);
    if (o.stream == 0) {
        counts_.error += o.error; counts_.cells += o.cells;
        if (counts_.cells > 1e5) { counts_.error /= 2; counts_.cells /= 2; }
        if (!o.seen.empty()) {
            if (seen_.size() > 1500) seen_.erase(seen_.begin(), seen_.begin() + (long)o.seen.size());
            seen_.insert(seen_.end(), o.seen.begin(), o.seen.end());
        }
    }
    if (!o.ok) { counts_.bad++; u.normal.lost(); u.synced = false; return; }
    bbframe(o.stream, o.bits, o.kbch);
    if (!ts_.empty()) {
        counts_.packets += ts_.size() / 188;
        if (onTs) onTs(ts_.data(), ts_.size() / 188);
        ts_.clear();
    }
}

// BbDeframer knows the normal mode; the high efficiency mode is here (5.1.8, figure 6)
void Decoder::bbframe(int stream, const std::vector<uint8_t>& bits, int kbch) {
    Unframe& u = un_[stream];
    auto byteAt = [&](int pos) { int v = 0; for (int j = 0; j < 8; j++) v = v << 1 | bits[(size_t)(pos + j)]; return (uint8_t)v; };
    uint8_t h[10];
    for (int i = 0; i < 10; i++) h[i] = byteAt(8 * i);
    const int mode = crc8(h, 9) ^ h[9];
    if (mode == 0) { counts_.hem = false; u.synced = false; u.normal.frame(bits.data(), kbch); return; }
    if (mode != 1) { u.normal.lost(); u.synced = false; return; }
    counts_.hem = true;
    const int dfl = h[4] << 8 | h[5], syncd = h[7] << 8 | h[8];
    const bool npd = h[0] >> 2 & 1;
    if (h[0] >> 6 != 3 || dfl > kbch - 80 || dfl % 8) { u.synced = false; return; }
    const size_t len = 187 + (npd ? 1u : 0u);
    if (u.up.size() != len + 1) { u.up.assign(len + 1, 0); u.synced = false; }
    const int n = dfl / 8;
    int i = 0;
    if (syncd == 0xffff) { if (!u.synced) return; }
    else if (!u.synced || (u.have + (size_t)syncd / 8) % len) {
        u.synced = true; u.have = 0;
        i = syncd / 8;
        if (i > n) { u.synced = false; return; }
    }
    for (; i < n; i++) {
        u.up[1 + u.have++] = byteAt(80 + 8 * i);
        if (u.have < len) continue;
        u.have = 0;
        u.up[0] = 0x47;
        if (npd) {
            uint8_t z[188];
            memset(z, 0xff, sizeof z);
            z[0] = 0x47; z[1] = 0x1f; z[3] = 0x10;
            for (int k = u.up[len]; k > 0; k--) packet(stream, z);
        }
        packet(stream, u.up.data());
    }
}

// The common PLP's packets take the places of null packets (annex D), or go in between when the PLP
// has none. The exact place does not matter to a demultiplexer: they are not aligned by time stamps.
void Decoder::packet(int stream, const uint8_t* p) {
    const bool null = (p[1] & 0x1f) == 0x1f && p[2] == 0xff;
    if (stream == 1) {
        if (null) return;
        std::array<uint8_t, 188> a;
        memcpy(a.data(), p, 188);
        common_.push_back(a);
        return;
    }
    if (null) sinceNull_ = 0; else sinceNull_++;
    if (!common_.empty() && (null || sinceNull_ > 50 || common_.size() > 200)) {
        ts_.insert(ts_.end(), common_.front().begin(), common_.front().end());
        common_.pop_front();
        if (null) return;
    }
    ts_.insert(ts_.end(), p, p + 188);
}

// ---- Demod ---------------------------------------------------------------------------------------

Demod::Demod() {
    const size_t n = 27841 + 64;
    for (auto* v : {&hr_, &hi_, &tr_, &ti_}) v->assign(n, 0.f);
    cell_.resize(n);
    fec.restart();
}

void Demod::reset(bool fresh) {
    for (int s = 0; s < 2; s++) giveUp(s);
    postOk_ = false; shape_ = false;
    chosen_ = -2;
    noise_ = 0;
    f_.reset(); m_ = nullptr;
    period_ = 0;
    std::lock_guard<std::mutex> lk(mx_);
    const auto keep = s_;
    s_ = DvbT2Rx::Status();
    if (fresh) return;
    s_.frames = keep.frames; s_.l1Errors = keep.l1Errors; s_.dropped = keep.dropped;
}

void Demod::giveUp(int st) {
    Stream& t = st_[st];
    if (t.live && t.at && t.at < t.total) fec.gap(st);
    t.live = false;
    t.at = 0;
    t.ti.clear();
}

void Demod::symbol(const Symbol& s) {
    if (s.l < 0 || !s.f) { reset(); return; }
    if (s.f != f_) begin(s);
    if (s.l < m_->np2) preamble(s); else data(s);
}

void Demod::begin(const Symbol& s) {
    const bool next = f_ && s.f->number == lastNumber_ + 1 && !s.f->fresh;
    if (!next) for (int i = 0; i < 2; i++) giveUp(i);
    if (!f_ || s.f->map != f_->map) {
        m_ = s.f->map.get();
        const size_t slots = (size_t)(2 * m_->dy);
        pilots_ = (m_->kTot - 1) / m_->dx + 1;
        col_.assign(slots, Col());
        for (auto& c : col_) { c.r.assign((size_t)pilots_, 0.f); c.i = c.r; }
        p2Col_ = fcCol_ = col_[0];
        ringR_.assign((size_t)m_->dy + 1, std::vector<float>());
        ringI_ = ringR_;
        rot_.assign(2 * ringR_.size(), 0.f);
        p2Cells_.assign((size_t)m_->np2, std::vector<Cell>());
        noise_ = 0;
        postOk_ = false;
    }
    f_ = s.f;
    lastNumber_ = f_->number;
    if (f_->seconds > 0) period_ = period_ > 0 ? period_ + 0.2 * (f_->seconds - period_) : f_->seconds;
    for (auto& c : col_) c.l = -1;
    fcCol_.l = -1;
    done_ = m_->np2;
    got_ = m_->np2 - 1;
    address_ = 0;
}

// Y conj(H) / |H|^2 and |H|^2 / noise
static void equal(const float* __restrict yr, const float* __restrict yi, const float* __restrict hr, const float* __restrict hi, float inv,
                  int n, Cell* __restrict out) {
    int32_t* o = reinterpret_cast<int32_t*>(out);
    constexpr int B = 32;
    for (int k0 = 0; k0 < n; k0 += B) {
        int32_t a[B], b[B];
        for (int j = 0; j < B; j++) {
            const int k = k0 + j;
            const float p = hr[k] * hr[k] + hi[k] * hi[k] + 1e-30f, g = kCellScale / p;
            const float x = std::min(std::max((yr[k] * hr[k] + yi[k] * hi[k]) * g, -32000.f), 32000.f);
            const float y = std::min(std::max((yi[k] * hr[k] - yr[k] * hi[k]) * g, -32000.f), 32000.f);
            a[j] = ((int32_t)x & 0xffff) | (int32_t)((uint32_t)(int32_t)y << 16);
            const float q = p * inv;
            int32_t c;
            memcpy(&c, &q, 4);
            c = (c >> 19) - kCsiBase;
            b[j] = c < 0 ? 0 : c > 1000 ? 1000 : c;
        }
        for (int j = 0; j < B; j++) { o[2 * (k0 + j)] = a[j]; o[2 * (k0 + j) + 1] = b[j]; }
    }
}

void Demod::preamble(const Symbol& s) {
    {
        Timer t(seconds[0]);
        const int step = m_->dxP2, n = (m_->kTot - 1) / step + 1;
        const float amp = std::sqrt(step == 6 ? 37.f : 31.f) / 5, pn = FrameMap::pn(s.l) / amp;
        const int8_t* w = prbs().data() + (m_->mode.ext ? 0 : extCarriers(m_->mode.log2n));
        double p = 0;
        for (int j = 0; j < n; j++) {
            const float g = pn * w[j * step];
            tr_[(size_t)j] = s.re[(size_t)(j * step)] * g; ti_[(size_t)j] = s.im[(size_t)(j * step)] * g;
        }
        for (int j = 0; j < n; j++) {
            p += tr_[(size_t)j] * tr_[(size_t)j] + ti_[(size_t)j] * ti_[(size_t)j];
        }
        if (noise_ <= 0) { noise_ = f_->noise; power_ = (float)(p / n); }
        noise_ = std::max(noise_, power_ * 1e-5f);
        const float all = (float)(p / n);
        power_ += 0.3f * (std::max(all - noise_ / (amp * amp), all * 0.05f) - power_);
        ipP2_.init(step, n, f_->width, power_ * amp * amp / noise_);
        ipP2_.run(tr_.data(), ti_.data(), hr_.data(), hi_.data());
        equal(s.re.data(), s.im.data(), hr_.data(), hi_.data(), 1 / (noise_ * (1 + ipP2_.gain() / (amp * amp))), m_->kTot, cell_.data());
        p2Cells_[(size_t)s.l].assign(cell_.begin(), cell_.begin() + m_->kTot);
        if (s.l + 1 == m_->np2) for (int j = 0; j < pilots_; j++) {
            const float a = hr_[(size_t)(j * m_->dx)], b = hi_[(size_t)(j * m_->dx)];
            p2Col_.r[(size_t)j] = a * s.c + b * s.s; p2Col_.i[(size_t)j] = b * s.c - a * s.s;
        }
    }
    if (s.l + 1 < m_->np2) return;
    post();
    if (!postOk_) return;
    Timer t(seconds[1]);
    layout();
    for (int l = 0; l < m_->np2; l++) {
        std::swap(cell_, p2Cells_[(size_t)l]);
        cell_.resize(27841 + 64);
        deal(l, l1Cells_ / m_->np2);
        std::swap(cell_, p2Cells_[(size_t)l]);
    }
}

// L1-post, spread over the P2 symbols line by line
void Demod::post() {
    const L1Pre& pre = f_->pre;
    const int np = m_->np2;
    static const int kEta[4] = {1, 2, 4, 6};
    bool ok = false;
    L1Post x;
    if (pre.l1Mod < 4 && pre.postSize % np == 0 && (kL1PreCells + pre.postSize) / np <= m_->cP2) {
        const int eta = kEta[pre.l1Mod];
        std::vector<int8_t> llr((size_t)(pre.postSize * eta));
        for (int i = 0; i < pre.postSize; i++) {
            const int l = i % np, k = m_->map(l).cell[(size_t)(kL1PreCells / np + i / np)];
            const Cell& c = p2Cells_[(size_t)l][(size_t)k];
            if (eta == 1) { llr[(size_t)i] = (int8_t)std::lround(std::clamp((float)c.i / kCellScale * snrOf(c.c) * 16, -127.f, 127.f)); continue; }
            const SoftTable& t = SoftTable::get(pre.l1Mod - 1);
            const uint32_t *row = t.row(c.c), a = row[t.index(c.i)], b = row[t.index(c.q)];
            for (int e = 0; e < eta / 2; e++) { llr[(size_t)(i * eta + 2 * e)] = (int8_t)(a >> (8 * e)); llr[(size_t)(i * eta + 2 * e + 1)] = (int8_t)(b >> (8 * e)); }
        }
        ok = decodeL1Post(pre, llr.data(), np, x);
    }
    l1Cells_ = kL1PreCells + pre.postSize;
    if (ok) { post_ = std::move(x); postOk_ = true; }
    else {
        if (readPre) *readPre = true;
        if (postOk_) {
            // what the frame before said about this one, or else more of the same
            const int frames = std::max(pre.t2Frames, 1);
            const bool told = post_.nextFrame >= 0;
            post_.frame = told ? post_.nextFrame : (post_.frame + 1) % frames;
            if (told) { post_.subSliceInterval = post_.nextInterval; for (auto& p : post_.plp) { p.start = p.nextStart; p.blocks = p.nextBlocks; } }
            post_.nextFrame = -1;
        }
    }
    std::lock_guard<std::mutex> lk(mx_);
    s_.frames++;
    if (!ok) s_.l1Errors++;
    s_.locked = postOk_;
    s_.lite = pre.s1 >= 3;
    s_.gi = m_->mode.gi; s_.pp = m_->mode.pp; s_.extended = m_->mode.ext; s_.symbols = m_->mode.lf; s_.fef = pre.s2 & 1;
    s_.cellId = pre.cellId; s_.networkId = pre.networkId; s_.systemId = pre.systemId;
    s_.frameMs = period_ * 1000;
    s_.spreadUs = f_->spread;  // samples here, the caller knows the rate
}

void Demod::choose() {
    const bool lite = f_->pre.s1 >= 3;
    const int w = want.load();
    int at = -1;
    for (size_t i = 0; i < post_.plp.size(); i++) {
        const L1Plp& p = post_.plp[i];
        if (w >= 0 ? p.id == w : p.payload == 3 && (p.type == 1 || p.type == 2)) { at = (int)i; break; }
    }
    if (at < 0 && w < 0 && !post_.plp.empty()) at = 0;
    const int id = at < 0 ? -1 : post_.plp[(size_t)at].id;
    auto same = [](const L1Plp& a, const L1Plp& b) {
        return a.id == b.id && a.type == b.type && a.cod == b.cod && a.mod == b.mod && a.rotation == b.rotation && a.fec == b.fec &&
               a.interval == b.interval && a.ilLength == b.ilLength && a.ilType == b.ilType && a.firstFrame == b.firstFrame && a.group == b.group;
    };
    if (id == chosen_ && (at < 0 || (st_[0].index == at && same(st_[0].cfg, post_.plp[(size_t)at])))) return;
    chosen_ = id;
    for (int s = 0; s < 2; s++) { giveUp(s); st_[s] = Stream(); }
    if (at >= 0) {
        const L1Plp& p = post_.plp[(size_t)at];
        if (setStream(0, p)) st_[0].index = at;
        if (p.type) for (size_t i = 0; i < post_.plp.size(); i++)
            if (post_.plp[i].type == 0 && post_.plp[i].group == p.group && setStream(1, post_.plp[i])) { st_[1].index = (int)i; break; }
    }
    fec.restart();
    std::lock_guard<std::mutex> lk(mx_);
    s_.plp = id;
    s_.plps.clear();
    for (const L1Plp& p : post_.plp) {
        DvbT2Rx::Plp q;
        q.id = p.id; q.type = p.type; q.group = p.group; q.ts = p.payload == 3; q.shortFrame = p.fec == 0; q.rotated = p.rotation;
        q.hem = p.mode == 2; q.mod = p.mod; q.rate = rateOf(p, lite);
        q.tiBlocks = p.ilType ? 1 : p.ilLength; q.tiFrames = p.ilType ? p.ilLength : 1;
        s_.plps.push_back(q);
    }
}

bool Demod::setStream(int st, const L1Plp& p) {
    const bool lite = f_->pre.s1 >= 3;
    auto c = std::make_shared<PlpCode>();
    c->stream = st; c->mod = p.mod; c->rate = rateOf(p, lite); c->shortFrame = p.fec == 0; c->rotated = p.rotation;
    if (c->rate < 0 || p.mod > 3 || p.fec > 1 || p.interval < 1) return false;
    c->ldpc = LdpcCode::get(c->shortFrame, c->rate, true);
    c->bch = BchCode::get(c->shortFrame, c->rate, true);
    if (!c->ldpc || !c->bch) return false;
    c->cells = c->ldpc->n / modBits(p.mod);
    c->bitsAt = bitPermutation(c->shortFrame, p.mod, c->rate).data();
    c->cellAt = cellPermutation(c->cells).data();
    st_[st].cfg = p;
    st_[st].code = c;
    return true;
}

// The interleaving frame's time interleaver blocks and where this frame's share of it lies
void Demod::openFrame(int st) {
    Stream& t = st_[st];
    if (t.index < 0) return;
    const L1Plp& p = post_.plp[(size_t)t.index];
    const int since = post_.frame - p.firstFrame;
    if (since % p.interval || since < 0) return;
    const int pi = p.ilType ? std::max(p.ilLength, 1) : 1, part = since / p.interval % pi, n = t.code->cells;
    if (p.blocks == 0) { giveUp(st); return; }
    if ((int64_t)p.blocks * n % pi) return;
    if (part == 0) {
        giveUp(st);
        t.live = true; t.at = 0; t.block = 0; t.part = 0;
        t.total = (int64_t)p.blocks * n;
        t.ti.clear();
        const bool il = p.ilLength > 0;
        // without time interleaving the blocks come one after the other: in small groups, a frame may hold hundreds
        const int parts = il ? (p.ilType ? 1 : p.ilLength) : (p.blocks + 31) / 32;
        for (int s = 0; s < parts; s++) {
            const int nb = p.blocks / parts + (s >= parts - p.blocks % parts ? 1 : 0);
            if (!nb) continue;
            auto b = std::make_shared<TiBlock>();
            b->blocks = nb;
            if ((int64_t)nb * n > 1300000) { t.live = false; return; }
            t.ti.push_back(b);
        }
        if (!openTi(t)) { t.live = false; return; }
    } else if (!t.live || t.part != part || t.total != (int64_t)p.blocks * n) { giveUp(st); return; }
    t.part = part + 1;
    const int64_t share = t.total / pi;
    const int subs = p.type == 2 ? std::max(post_.subSlices, 1) : 1;
    for (int j = 0; j < subs; j++) {
        const int64_t from = p.start + (int64_t)j * post_.subSliceInterval * (subs > 1);
        slices_.push_back({(int)from, (int)(from + share / subs), st});
    }
}

bool Demod::openTi(Stream& t) {
    if (t.block >= t.ti.size()) return false;
    const int nb = t.ti[t.block]->blocks, n = t.code->cells;
    auto b = fec.blank();
    b->code = t.code; b->blocks = nb;
    if (b->cells.size() < (size_t)nb * (size_t)n) b->cells.resize((size_t)nb * (size_t)n);
    t.col = t.row = 0;
    if (t.cfg.ilLength > 0) {
        b->shifts = cellShifts(n, nb);
        t.rows = n / 5; t.cols = 5 * nb;
        t.colBase.resize((size_t)t.cols);
        for (int c = 0; c < t.cols; c++) t.colBase[(size_t)c] = (uint32_t)(c / 5 * n + c % 5 * t.rows);
    } else {
        // no time interleaving: cell after cell, seen as one row
        b->shifts.assign((size_t)nb, 0);
        t.rows = 1; t.cols = nb * n;
        t.colBase.resize((size_t)t.cols);
        for (int c = 0; c < t.cols; c++) t.colBase[(size_t)c] = (uint32_t)c;
    }
    t.ti[t.block] = b;
    return true;
}

void Demod::write(Stream& t, const uint16_t* k, int n) {
    while (n > 0 && t.live && t.block < t.ti.size()) {
        const int m = std::min(n, t.cols - t.col);
        const Cell* in = cell_.data();
        Cell* out = t.ti[t.block]->cells.data() + t.row;
        const uint32_t* base = t.colBase.data() + t.col;
        for (int i = 0; i < m; i++) out[base[i]] = in[k[i]];
        t.at += m; t.col += m; k += m; n -= m;
        if (t.col < t.cols) break;
        t.col = 0;
        if (++t.row < t.rows) continue;
        const int stream = t.code->stream;
        const int nb = t.ti[t.block]->blocks;
        if (!fec.push(std::move(t.ti[t.block]))) {
            fec.gap(stream);
            std::lock_guard<std::mutex> lk(mx_);
            s_.dropped += (uint64_t)nb;
        }
        t.block++;
        openTi(t);
    }
}

void Demod::layout() {
    choose();
    slices_.clear();
    for (int s = 0; s < 2; s++) openFrame(s);
    std::sort(slices_.begin(), slices_.end(), [](const Slice& a, const Slice& b) { return a.from < b.from; });
    slice_ = 0;
    shape_ = true;
    std::lock_guard<std::mutex> lk(mx_);
    for (size_t i = 0; i < s_.plps.size() && i < post_.plp.size(); i++) s_.plps[i].blocks = post_.plp[i].blocks;
    if (st_[0].index >= 0 && period_ > 0) {
        const L1Plp& p = post_.plp[(size_t)st_[0].index];
        const double b = (double)p.blocks * (st_[0].code->bch->k() - 80) / (p.ilType ? p.ilLength : 1) / p.interval / period_;
        s_.bitrate = b;
    }
}

// The cells of symbol l to the PLPs they belong to
void Demod::deal(int l, int first) {
    const auto& cell = m_->map(l).cell;
    const int n = m_->cells(l) - first, a = address_;
    address_ += n;
    while (slice_ < slices_.size()) {
        const Slice& s = slices_[slice_];
        if (s.from >= a + n) break;
        const int from = std::max(s.from, a), to = std::min(s.to, a + n);
        if (to > from) write(st_[s.stream], cell.data() + first + (from - a), to - from);
        if (s.to > a + n) break;
        slice_++;
    }
}

void Demod::data(const Symbol& s) {
    if (!postOk_ || !shape_) return;
    if (s.l != got_ + 1) return;
    {
        Timer t(seconds[0]);
        const size_t slot = (size_t)s.l % ringR_.size();
        ringR_[slot].assign(s.re.begin(), s.re.begin() + m_->kTot + 32);
        ringI_[slot].assign(s.im.begin(), s.im.begin() + m_->kTot + 32);
        rot_[2 * slot] = s.c; rot_[2 * slot + 1] = s.s;
        const bool closing = m_->closing && s.l == m_->mode.lf - 1;
        const int pp = m_->mode.pp, dx = m_->dx, dy = m_->dy;
        const float asp = pp <= 2 ? 4 / 3.f : pp <= 4 ? 7 / 4.f : 7 / 3.f, pn = FrameMap::pn(s.l) / asp;
        const int8_t* w = prbs().data() + (m_->mode.ext ? 0 : extCarriers(m_->mode.log2n));
        Col& c = closing ? fcCol_ : col_[(size_t)s.l % col_.size()];
        c.l = s.l;
        const int first = closing ? 0 : m_->phase(s.l), step = closing ? 1 : dy;
        for (int j = first; j < pilots_; j += step) {
            const int k = j * dx;
            const float g = pn * w[k], a = s.re[(size_t)k] * g, b = s.im[(size_t)k] * g;
            c.r[(size_t)j] = a * s.c + b * s.s; c.i[(size_t)j] = b * s.c - a * s.s;
        }
        if (!closing && s.l - dy >= m_->np2) {
            // the same pilots one round ago: what differs is noise (and movement)
            const Col& o = col_[(size_t)(s.l - dy) % col_.size()];
            double d = 0;
            int n = 0;
            for (int j = first; j < pilots_; j += step, n++) { const float a = c.r[(size_t)j] - o.r[(size_t)j], b = c.i[(size_t)j] - o.i[(size_t)j]; d += a * a + b * b; }
            noise_ += std::min(0.15f, 0.02f + (float)n / 8000) * ((float)(d / n / 2 * asp * asp) - noise_);
            noise_ = std::max(noise_, power_ * 1e-5f);
        }
        if (s.l == m_->np2) ip_.init(dx, pilots_, f_->width, power_ * asp * asp / noise_);
    }
    got_ = s.l;
    drain(s.l + 1 == m_->mode.lf ? s.l : s.l - m_->dy + 1);
}

void Demod::drain(int upTo) {
    for (; done_ <= upTo; done_++) one(done_);
}

// One symbol: the channel between the pilots before and after it, then its cells
void Demod::one(int l) {
    const size_t slot = (size_t)l % ringR_.size();
    {
        Timer t(seconds[0]);
        const int dy = m_->dy;
        if (m_->closing && l == m_->mode.lf - 1) { std::copy(fcCol_.r.begin(), fcCol_.r.end(), tr_.begin()); std::copy(fcCol_.i.begin(), fcCol_.i.end(), ti_.begin()); }
        else for (int p = 0; p < dy; p++) {
            const int before = l - ((m_->phase(l) - p + dy) % dy);
            int after = l + ((p - m_->phase(l) + dy) % dy);
            const Col& a = before < m_->np2 ? p2Col_ : col_[(size_t)before % col_.size()];
            const Col* b = nullptr;
            const int last = m_->mode.lf - 1;
            if (m_->closing && after >= last) { if (fcCol_.l == last) { b = &fcCol_; after = last; } }
            else if (after <= got_) b = &col_[(size_t)after % col_.size()];
            const int ta = before < m_->np2 ? m_->np2 - 1 : before;
            const float x = b && after > ta ? (float)(l - ta) / (float)(after - ta) : 0;
            for (int j = p; j < pilots_; j += dy) {
                const size_t i = (size_t)j;
                tr_[i] = b ? a.r[i] + x * (b->r[i] - a.r[i]) : a.r[i];
                ti_[i] = b ? a.i[i] + x * (b->i[i] - a.i[i]) : a.i[i];
            }
        }
        const float c = rot_[2 * slot], s = rot_[2 * slot + 1];
        for (int j = 0; j < pilots_; j++) { const float a = tr_[(size_t)j], b = ti_[(size_t)j]; tr_[(size_t)j] = a * c - b * s; ti_[(size_t)j] = b * c + a * s; }
        ip_.run(tr_.data(), ti_.data(), hr_.data(), hi_.data());
        const int pp = m_->mode.pp;
        const float asp = pp <= 2 ? 4 / 3.f : pp <= 4 ? 7 / 4.f : 7 / 3.f;
        equal(ringR_[slot].data(), ringI_[slot].data(), hr_.data(), hi_.data(), 1 / (noise_ * (1 + 0.7f * ip_.gain() / (asp * asp))), m_->kTot, cell_.data());
    }
    Timer t(seconds[1]);
    deal(l, 0);
}

void Demod::status(DvbT2Rx::Status& s) const {
    std::lock_guard<std::mutex> lk(mx_);
    s = s_;
    s.snr = noise_ > 0 ? 10 * std::log10(std::max(power_, 1e-20f) / noise_) : 0;
}

}  // namespace dvb::t2
