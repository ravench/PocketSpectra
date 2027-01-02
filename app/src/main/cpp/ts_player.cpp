// SPDX-License-Identifier: GPL-2.0-or-later
// Player for a transport stream, see ts_player.h.
#include "ts_player.h"
#include <chrono>

int64_t TsPlayer::nowNs() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

void TsPlayer::start() {
    if (run_.exchange(true)) return;
    demux_.onPes = [this](TsDemux::Pes&& p) { pes(std::move(p)); };
    demux_.onService = [this] { flush(); };
    audio_.onPcm = [this](const float* p, size_t n, int rate) {
        if (aNext_ < 0) return;
        pcm_.push_back({aNext_, rate, std::vector<float>(p, p + 2 * n)});
        aNext_ += (int64_t)n * 90000 / rate;
        if (pcm_.size() > 2000) pcm_.pop_front();
    };
    thread_ = std::thread([this] { loop(); });
}

void TsPlayer::stop() {
    if (!run_.exchange(false)) return;
    wait_.notify_all();
    thread_.join();
    ring_.clear();
    flush();
    demux_.reset();
    std::lock_guard<std::mutex> l(mtx_);
    tables_.clear(); codecs_.clear();
    bytesIn_ = bytesAt_ = pics_ = picsAt_ = 0; rateT_ = 0; fps_ = 0; bitrate_ = 0;
}

void TsPlayer::restart() { forget_ = true; }
void TsPlayer::select(int service) { wanted_ = service; }

void TsPlayer::feed(const uint8_t* p, size_t n) {
    if (!run_ || ring_.free() < 188 * n) return;
    ring_.write(p, 188 * n);
    wait_.notify_one();
}

void TsPlayer::flush() {
    audio_.reset();
    pcm_.clear(); soft_.clear(); late_.clear();
    aNext_ = -1; lastPts_ = -1; lastCand_ = 0;
    off_ = 0;
    mpeg2_.reset();
    std::lock_guard<std::mutex> l(mtx_);
    units_.clear(); unitBytes_ = 0;
    needKey_ = true;
    size_ = TsDemux::Size();
}

// A PES packet with this time stamp is here: the clock must not be ahead of it
void TsPlayer::arrived(int64_t pts, int64_t lead) {
    const int64_t now = nowNs(), cand = now - pts * 100000 / 9 + lead;
    const int64_t off = off_.load();
    if (off == 0 || std::llabs(cand - lastCand_) > 5000000000ll) {  // start, or the sender's clock jumped
        if (off) {
            pcm_.clear(); soft_.clear();
            aNext_ = -1;
            std::lock_guard<std::mutex> l(mtx_);
            units_.clear(); unitBytes_ = 0;
            needKey_ = true;
        }
        late_.clear();
        off_ = cand + kMargin + 200000000;  // the start has shown little of the jitter yet
    }
    lastCand_ = cand;
    if (late_.empty() || now - late_.back().first > 500000000) late_.push_back({now, cand});
    else late_.back().second = std::max(late_.back().second, cand);
    while (now - late_.front().first > 20000000000ll) late_.pop_front();
    int64_t top = cand;
    for (const auto& x : late_) top = std::max(top, x.second);
    top += kMargin / 2;
    const int64_t o = off_.load();
    if (top > o) off_ = top + kMargin / 2;
    // less is enough by now: 2 ms a second closer, which no one hears or sees
    else if (o - top > kMargin && late_.size() > 30 && now - slewT_ > 100000000) { off_ = o - 200000; slewT_ = now; }
}

void TsPlayer::pes(TsDemux::Pes&& p) {
    if (!p.video) {
        if (p.codec != TsDemux::MpegAudio && p.codec != TsDemux::AacAdts && p.codec != TsDemux::AacLatm) return;
        if (p.pts >= 0) {
            if (aNext_ < 0 || std::llabs(p.pts - aNext_) > 9000) aNext_ = p.pts;
            arrived(p.pts, kAudioLead);
        }
        audio_.feed(p.codec, p.data.data(), p.data.size());
        return;
    }
    // decoding order: the time it is needed at is that of the DTS
    if (p.pts >= 0) { arrived(p.dts, 40000000); lastPts_ = p.pts; }
    Coded c{p.codec, p.pts, false, {}, std::move(p.data)};
    if (c.codec == TsDemux::Mpeg1Video || c.codec == TsDemux::Mpeg2Video) { soft_.push_back(std::move(c)); return; }
    if (c.codec != TsDemux::H264 && c.codec != TsDemux::H265) return;
    if (c.pts < 0) c.pts = lastPts_ < 0 ? 0 : lastPts_ += 3600;
    c.key = TsDemux::videoSize(c.codec, c.data.data(), c.data.size(), &c.size);
    std::lock_guard<std::mutex> l(mtx_);
    pics_++;
    if (c.key) size_ = c.size;
    // nobody takes them: keep what may still be shown, begin with a key picture later
    const int64_t now = nowNs();
    while (!units_.empty() && (unitBytes_ > (16u << 20) || showAt(units_.front().pts) < now - 1000000000)) {
        unitBytes_ -= units_.front().data.size();
        units_.pop_front();
        needKey_ = true;
    }
    unitBytes_ += c.data.size();
    units_.push_back(std::move(c));
}

long TsPlayer::videoUnit(uint8_t* out, size_t max, Unit* u) {
    std::lock_guard<std::mutex> l(mtx_);
    if (needKey_) while (!units_.empty() && !units_.front().key) { unitBytes_ -= units_.front().data.size(); units_.pop_front(); }
    if (units_.empty()) return 0;
    const Coded& c = units_.front();
    const size_t n = c.data.size();
    if (n > max) return -(long)n;
    memcpy(out, c.data.data(), n);
    *u = {c.codec, c.pts, needKey_ ? 2 : c.key ? 1 : 0, c.key ? c.size : size_};
    needKey_ = false;
    unitBytes_ -= n;
    units_.pop_front();
    return (long)n;
}

bool TsPlayer::picture(std::vector<uint32_t>& argb, Mpeg2Video::Size* s) {
    const int64_t off = off_.load();
    return off && mpeg2_.picture((nowNs() - off) * 9 / 100000, argb, s, nullptr);
}

void TsPlayer::loop() {
    std::vector<uint8_t> buf(188 * 256);
    uint64_t packetsSeen = 0;
    int64_t tablesT = 0;
    while (run_) {
        if (forget_.exchange(false)) {
            demux_.reset();
            flush();
            std::lock_guard<std::mutex> l(mtx_);
            tables_.clear(); codecs_.clear();
        }
        if (demux_.service() != wanted_ && wanted_) demux_.select(wanted_);
        const size_t n = ring_.read(buf.data(), std::min(buf.size(), ring_.available() / 188 * 188));
        for (size_t i = 0; i < n; i += 188) demux_.packet(&buf[i]);
        const int64_t now = nowNs(), off = off_.load();
        // MPEG-1/2 is decoded shortly before it is due: decoded pictures are large
        while (!soft_.empty() && (soft_.front().pts < 0 || soft_.front().pts * 100000 / 9 + off < now + 500000000)) {
            const Coded& c = soft_.front();
            mpeg2_.feed(c.data.data(), c.data.size(), c.pts);
            std::lock_guard<std::mutex> l(mtx_);
            const auto z = mpeg2_.size();
            size_ = {z.w, z.h, z.parW, z.parH};
            pics_++;
            soft_.pop_front();
        }
        while (!pcm_.empty() && pcm_.front().pts * 100000 / 9 + off - kAudioLead <= now) {
            const Chunk& c = pcm_.front();
            if (c.pts * 100000 / 9 + off - kAudioLead > now - 1000000000 && onAudio) onAudio(c.pcm.data(), c.pcm.size() / 2, c.rate);
            pcm_.pop_front();
        }
        if (now - tablesT > 300000000 || demux_.packets() < packetsSeen) {
            tablesT = now;
            std::string t;
            for (const auto& [id, s] : demux_.services()) {
                int v = 0, a = 0;
                for (const auto& st : s.streams) { if (!v && TsDemux::isVideo(st.codec)) v = st.codec; if (!a && TsDemux::isAudio(st.codec)) a = st.codec; }
                t += "\x1e" + std::to_string(id) + "\x1f" + s.name + "\x1f" + s.provider + "\x1f" + (s.scrambled ? "1" : "0") + "\x1f" + TsDemux::codecName(v) + "\x1f" + TsDemux::codecName(a);
            }
            std::lock_guard<std::mutex> l(mtx_);
            tables_ = t;
            bytesIn_ = demux_.packets() * 188;
            if (rateT_ == 0 || bytesIn_ < bytesAt_) { rateT_ = now; bytesAt_ = bytesIn_; picsAt_ = pics_; }
            else if (now - rateT_ > 3000000000ll) {
                const double s = (double)(now - rateT_) * 1e-9;
                bitrate_ = (int)((double)(bytesIn_ - bytesAt_) * 8 / s);
                fps_ = (float)((double)(pics_ - picsAt_) / s);
                rateT_ = now; bytesAt_ = bytesIn_; picsAt_ = pics_;
            }
            char b[200];
            snprintf(b, sizeof b, "%llu\x1f%llu\x1f%llu\x1f%d\x1f%d\x1f", (unsigned long long)demux_.packets(), (unsigned long long)demux_.gaps(),
                     (unsigned long long)demux_.scrambledPackets(), bitrate_, demux_.service());
            codecs_ = b + demux_.network();
            snprintf(b, sizeof b, "\x1f%s\x1f%d\x1f%d\x1f%d\x1f%d\x1f%.1f\x1f%s\x1f%d\x1f%d\x1f%llu", TsDemux::codecName(demux_.videoCodec()), size_.w, size_.h, size_.parW, size_.parH, (double)fps_,
                     TsDemux::codecName(demux_.audioCodec()), audio_.rate(), audio_.channels(), (unsigned long long)audio_.errors());
            codecs_ += b;
        }
        packetsSeen = demux_.packets();
        if (n < buf.size()) {
            std::unique_lock<std::mutex> l(waitMtx_);
            wait_.wait_for(l, std::chrono::milliseconds(n ? 3 : 10));
        }
    }
}

std::string TsPlayer::state() {
    std::lock_guard<std::mutex> l(mtx_);
    return codecs_.empty() ? "" : codecs_ + tables_;
}
