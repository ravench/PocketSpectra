// SPDX-License-Identifier: GPL-2.0-or-later
// See tetra_voice.h.
#include "tetra_voice.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
extern "C" {
#include "openacelp.h"
}

struct TetraVoice::Talk {
    oa_dec_t codec;
    tetra::SpeechJudge judge;
    int fit = 0;                    // good checksums against bad ones
    long long at = -1;              // last burst with a good one
    std::vector<int16_t> held;      // speech before the judge was sure
    void clear() {
        oa_dec_init(&codec, &oa_tables_tetra);
        judge.reset();
        fit = 0;
        held.clear();
    }
};

namespace {
uint32_t take(const std::vector<uint8_t>& b, size_t& at, int n) {
    uint32_t v = 0;
    for (int i = 0; i < n; i++, at++) v = v << 1 | (at < b.size() ? b[at] : 0u);
    return v;
}
}  // namespace

TetraVoice::TetraVoice() : talks_(new Talk[kTalks]) {
    v_.setTrafficSink([this](const float* soft, bool full, int slot, uint32_t ecc, long long at) {
        // block 1: bits 15-230, block 2: bits 283-498 (EN 300 392-2, table 9.7)
        float s[432];
        std::copy(soft + 15, soft + 231, s);
        std::copy(soft + 283, soft + 499, s + 216);
        speech(slot - 1, s, full, ecc, at, 3);
    });
    d_.setBurstSink([this](long long at) { due_.push_back(at + TetraDecoder::kFilterDelay - 125LL * TetraDecoder::kSps); });
    reset();
}
TetraVoice::~TetraVoice() = default;

void TetraVoice::reset() {
    v_.reset();
    d_.reset();
    due_.clear();
    next_ = done_ = -1;
    for (int k = 0; k < kTalks; k++) { talks_[k].clear(); talks_[k].at = -1; }
    if (cur_ >= 0) finish();
    sync_ = Sync();
    phase0_ = -1;
    out_.clear();
}

void TetraVoice::retuned(int64_t hz) {
    if (tunedHz_ != INT64_MIN && std::llabs(hz - tunedHz_) < 6250) return;  // fine tuning
    tunedHz_ = hz;
    reset();
}

void TetraVoice::feed(const cf* x, size_t n) {
    for (size_t k; n > 0; x += k, n -= k) {
        k = std::min(n, (size_t)960);
        v_.feed(x, k);
        d_.feed(x, k);
        while (!due_.empty()) {
            float soft[511];
            const int type = v_.directBurst(due_.front(), soft);
            if (type < 0) break;
            if (type > 0) direct(due_.front(), type, soft);
            due_.erase(due_.begin());
        }
        // a weak burst the detector missed: read where it must be
        if (next_ >= 0) {
            float soft[511];
            const bool read = std::llabs(done_ - next_) < kSlot / 2;
            const int type = v_.directBurst(next_, soft);
            if (type >= 0) {
                const long long at = next_;
                next_ = cur_ >= 4 ? next_ + 4 * kSlot : -1;
                if (type > 1 && !read && !frame18(at)) direct(at, type, soft);
            }
        }
        if (cur_ >= 0 && v_.samples72() - heard_ > kHang) finish();
        if (sync_.ok && v_.samples72() - syncAt_ > 72000LL * 5) sync_.ok = false;  // OCCUPIED comes every 6 frames, 0.34 s
    }
}

TetraVoice::Sync TetraVoice::parseSync(const std::vector<uint8_t>& s, const std::vector<uint8_t>& h) {
    // EN 300 396-3 clause 9.1.1, tables 21 and 22
    Sync r;
    size_t at = 4;
    if (s.size() < 60 || h.size() < 124 || take(s, at, 2) != 0) return r;
    at = 4 + 2 + 2 + 2 + 2;
    r.slot = (int)take(s, at, 2);
    r.frame = (int)take(s, at, 5);
    r.encryption = (int)take(s, at, 2);
    at = 10 + 1;
    if (take(h, at, 1)) at += 4;  // fragmented: how many slots follow
    at += 2;
    if (take(h, at, 2) != 2) r.dst = take(h, at, 24);
    if (take(h, at, 2) != 2) r.src = take(h, at, 24);
    r.mni = take(h, at, 24);
    r.message = (int)take(h, at, 5);
    r.ok = true;
    return r;
}

// frame 18 of a Direct Mode call carries no speech
bool TetraVoice::frame18(long long at) const {
    const long long slots = sync_.slot + (long long)std::floor((double)(at - syncAt_) / kSlot + 0.5);
    return ((sync_.frame - 1 + (slots >= 0 ? slots / 4 : (slots - 3) / 4)) % 18 + 18) % 18 == 17;
}

void TetraVoice::direct(long long start, int type, const float* soft) {
    if (type == 1) {
        std::vector<uint8_t> s, h;
        if (!TetraDecoder::decodeBlock(soft + 95, 120, 0, s) || !TetraDecoder::decodeBlock(soft + 253, 216, 0, h)) return;
        const Sync y = parseSync(s, h);
        if (!y.ok) return;
        const bool ours = cur_ >= 4;
        if (y.message == 14 || y.message == 15) {  // RELEASE, TX CEASED: the speech is over
            if (ours) finish();
            sync_.ok = false;
            return;
        }
        if (y.message != 8 && y.message != 9 && y.message != 12 && y.message != 13) return;  // SETUP (PRES), CONNECT ACK, OCCUPIED
        good_++;
        if (ours && sync_.ok && (y.src != sync_.src || y.encryption != sync_.encryption)) finish();  // somebody else
        if (!sync_.ok || y.src != sync_.src) for (int k = 4; k < kTalks; k++) talks_[k].clear();
        const bool more = ours && y.dst != sync_.dst;
        sync_ = y;
        syncAt_ = start;
        if (y.encryption && cur_ < 0) this->start(4, true);
        if (cur_ >= 4) {
            heard_ = std::max(heard_, start);
            if (more) { call_.dst = y.dst; emit(Event::Update); }
        }
        return;
    }
    if (!sync_.ok || sync_.encryption) return;  // without the call's scrambling code nothing can be read
    if (phase0_ < 0 || start - phase0_ > 72000LL * 10) phase0_ = start;
    // a repeater on one frequency sends the same speech again in another slot
    const long long slots = (start - phase0_ + kSlot / 2) / kSlot;
    phase0_ = start - (slots % 4) * kSlot;
    float s[432];
    std::copy(soft + 15, soft + 231, s);
    std::copy(soft + 253, soft + 469, s + 216);
    speech(4 + (int)(slots % 4), s, type == 2, sync_.code(), start, 2);
    done_ = start;
    if (cur_ == 4 + slots % 4 && heard_ == start) next_ = start + 4 * kSlot;
}

// need: how many good checksums more than bad ones make a slot one with speech
void TetraVoice::speech(int k, const float* soft, bool full, uint32_t ecc, long long at, int need) {
    Talk& t = talks_[k];
    if (t.at >= 0 && at - t.at > kHang) t.clear();
    uint8_t bits[2][tetra::kSpeechBits];
    bool ok[2];
    float metric = 0;
    if (full) {
        ok[0] = ok[1] = tetra::speechDecode(soft, true, ecc, bits[0], bits[1]);
    } else {
        // Half slot: the first is signalling; the second speech or signalling too. Its checksum is
        // short: only in a call and when the coded bits fit.
        ok[0] = false;
        ok[1] = t.fit >= need && tetra::speechDecode(soft + 216, false, ecc, bits[1], nullptr, &metric) && metric > 0.7f;
    }
    if (ok[1]) {
        t.fit = std::min(t.fit + 1, 6);
        t.at = at;
        if (t.fit >= need) good_++;  // one alone may fit by chance
        for (int f = ok[0] ? 0 : 1; f < 2; f++) t.judge.frame(bits[f]);
    } else if (full) {
        t.fit = std::max(t.fit - 1, 0);
        if (t.fit == 0 && k != cur_) { t.clear(); return; }
    }
    if (t.at < 0) return;
    int16_t pcm[2 * OA_FRAME_SAMPLES];
    for (int f = 0; f < 2; f++) oa_dec_frame(&t.codec, bits[f], !ok[f], pcm + f * OA_FRAME_SAMPLES);
    if (k == cur_) {
        if (ok[1]) heard_ = at;
        // turned out encrypted (or the key came on in the middle), or the other way round
        if (!call_.encrypted && t.judge.noise()) { call_.encrypted = true; emit(Event::Update); }
        else if (call_.encrypted && k < 4 && t.judge.speech()) { call_.encrypted = false; emit(Event::Update); }
        // a lost slot or two are bridged; after that the call is over or gone
        if (!call_.encrypted && at - heard_ <= 9LL * kSlot) play(pcm, 2 * OA_FRAME_SAMPLES);
        return;
    }
    if (cur_ >= 0) { t.held.clear(); return; }
    t.held.insert(t.held.end(), pcm, pcm + 2 * OA_FRAME_SAMPLES);
    if (t.held.size() > 8000 * 3 / 10) t.held.erase(t.held.begin(), t.held.end() - 8000 * 3 / 10);
    if (t.fit < need) return;
    if (t.judge.noise()) {
        t.held.clear();
        heard_ = at;
        start(k, true);
    } else if (t.judge.speech()) {
        heard_ = at;
        start(k, false);
        play(t.held.data(), t.held.size());
        t.held.clear();
    }
}

void TetraVoice::play(const int16_t* pcm, size_t n) {
    for (size_t i = 0; i < n; i++) out_.push_back(pcm[i]);
    size_t i = 0;
    for (; i + 160 <= out_.size(); i += 160) {
        if (sink_) sink_(&out_[i], first_);
        first_ = false;
    }
    out_.erase(out_.begin(), out_.begin() + (long)i);
}

void TetraVoice::start(int k, bool encrypted) {
    cur_ = k;
    first_ = true;
    out_.clear();
    call_ = Event();
    call_.direct = k >= 4;
    call_.encrypted = encrypted;
    if (call_.direct) {
        heard_ = std::max(heard_, syncAt_);
        call_.mcc = (int)(sync_.mni >> 14);
        call_.mnc = (int)(sync_.mni & 0x3FFF);
        if (sync_.encryption != 1) { call_.src = sync_.src; call_.dst = sync_.dst; }  // 1: the addresses are encrypted too
    } else {
        const TetraDecoder::Cell c = v_.cell();
        call_.slot = k + 1;
        call_.mcc = c.mcc;
        call_.mnc = c.mnc;
    }
    emit(Event::Start);
}

void TetraVoice::finish() {
    emit(Event::End);
    talks_[cur_].clear();
    cur_ = -1;
}

void TetraVoice::emit(Event::Kind k) {
    call_.kind = k;
    std::lock_guard<std::mutex> l(mtx_);
    if (events_.size() < 200) events_.push_back(call_);
}

std::vector<TetraVoice::Event> TetraVoice::poll() {
    std::lock_guard<std::mutex> l(mtx_);
    std::vector<Event> r;
    r.swap(events_);
    return r;
}
