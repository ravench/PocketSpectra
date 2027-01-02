// SPDX-License-Identifier: GPL-2.0-or-later
// FreeDV receiver, see freedv_rx.h.
#include "freedv_rx.h"
#include <algorithm>
#include <cmath>
extern "C" {
#include "freedv_api.h"
#include "rade_rx.h"
#include "rade_rx_v2.h"
#include "fargan.h"
}


namespace {
constexpr int kDecim = 6;                                     // 48 -> 8 kHz
constexpr int kTaps = 121;
constexpr long long kHold = FreedvReceiver::kRate * 3 / 2;    // without sync this long: let go
constexpr int kApi[] = {FREEDV_MODE_1600, FREEDV_MODE_700C, FREEDV_MODE_700D, FREEDV_MODE_700E};
constexpr float kRadeLevel = 2.f * 0.707f / 3000;            // feed()'s level to the +-1 of RADE's real input
// unbroken sync a mode needs to win: the older modems have no error correction to tell them noise,
// and RADE V1 more than 50 Hz off keeps sync for just under a second at a time, with garbled speech
constexpr int kWin[FreedvReceiver::kModes] = {FreedvReceiver::kRate, FreedvReceiver::kRate, FreedvReceiver::kRate / 2, FreedvReceiver::kRate / 2, FreedvReceiver::kRate * 11 / 10, FreedvReceiver::kRate / 2};
}  // namespace

struct FreedvReceiver::Rx {
    FreedvReceiver* owner = nullptr;
    int mode = 0;
    struct freedv* f = nullptr;
    std::vector<short> in, speech;
    long long synced = 0;          // samples of unbroken sync
    std::string line;
    // RADE: one of the two receivers, the vocoder and its frames
    std::unique_ptr<rade_rx_state> v1;
    std::unique_ptr<rade_rx_v2_state> v2;
    std::unique_ptr<FARGANState> voc;
    std::vector<float> feat, eoo;
    std::vector<RADE_COMP> iq;
    ~Rx() { if (f) freedv_close(f); }

    bool openRade() {
        if (mode == RadeV1) {
            v1.reset(new rade_rx_state());
            if (rade_rx_init(v1.get(), nullptr, 3, 1, 1) != 0) return false;
            v1->verbose = 0;
            feat.resize((size_t)rade_rx_n_features_out(v1.get()));
            eoo.resize((size_t)rade_rx_n_eoo_bits(v1.get()));
            iq.resize((size_t)rade_rx_nin_max(v1.get()));
        } else {
            v2.reset(new rade_rx_v2_state());
            if (rade_rx_v2_init(v2.get(), 1) != 0) return false;
            feat.resize((size_t)rade_rx_v2_n_features_out());
            iq.resize((size_t)rade_rx_v2_nin_max());
        }
        speech.resize(feat.size() / RADE_NB_TOTAL_FEATURES * FARGAN_FRAME_SIZE);
        voc.reset(new FARGANState);
        prime();
        return true;
    }
    // the vocoder starts from a little silence
    void prime() {
        const float pcm[FARGAN_CONT_SAMPLES] = {}, z[5 * RADE_NB_TOTAL_FEATURES] = {};
        fargan_init(voc.get());
        fargan_cont(voc.get(), pcm, z);
    }
    int need() const { return v1 ? rade_rx_nin(v1.get()) : v2 ? rade_rx_v2_nin(v2.get()) : freedv_nin(f); }
    // one block of in through the modem; returns how much speech it gave
    int step(bool talk, int& sync, float& snr, bool& over) {
        over = false;
        if (f) {
            const int got = freedv_rx(f, speech.data(), in.data());
            freedv_get_modem_stats(f, &sync, &snr);
            return got;
        }
        for (size_t i = 0; i < in.size(); i++) iq[i] = {in[i] * kRadeLevel, 0.f};
        const int r = v1 ? rade_rx_process(v1.get(), feat.data(), eoo.data(), iq.data()) : rade_rx_v2_process(v2.get(), feat.data(), iq.data());
        sync = v1 ? rade_rx_sync(v1.get()) : v2->state == RADE_RX_V2_SYNC;
        snr = v1 ? rade_rx_snrdB_3k_est(v1.get()) : v2->snr_est_dB;
        over = (r & 2) != 0;  // the station said that it stops
        if (!(r & 1) || !talk) return 0;
        size_t n = 0;
        for (size_t i = 0; i + RADE_NB_TOTAL_FEATURES <= feat.size(); i += RADE_NB_TOTAL_FEATURES) {
            float pcm[FARGAN_FRAME_SIZE];
            fargan_synthesize(voc.get(), pcm, &feat[i]);
            for (float v : pcm) speech[n++] = (short)std::lround(std::max(-1.f, std::min(1.f, v)) * 32767);
        }
        return (int)n;
    }
};

FreedvReceiver::FreedvReceiver() : fir_(kTaps), hist_(kTaps) {
    double sum = 0;
    for (int i = 0; i < kTaps; i++) {
        const double t = i - (kTaps - 1) / 2.0, w = 0.54 - 0.46 * std::cos(2 * M_PI * i / (kTaps - 1)), fc = 3400.0 / 48000;
        fir_[(size_t)i] = (float)((t == 0 ? 2 * fc : std::sin(2 * M_PI * fc * t) / (M_PI * t)) * w);
        sum += fir_[(size_t)i];
    }
    for (float& v : fir_) v /= (float)sum;
}
FreedvReceiver::~FreedvReceiver() = default;

void FreedvReceiver::textRx(void* self, char c) {
    Rx* r = (Rx*)self;
    if (c == '\r' || c == '\n') {
        if (r->owner->won_ == r->mode && !r->line.empty()) {
            std::lock_guard<std::mutex> l(r->owner->mtx_);
            r->owner->st_.text = r->line;
        }
        r->line.clear();
    } else if (c >= 32 && c < 127 && r->line.size() < 80) r->line += c;
}

void FreedvReceiver::start(unsigned mask) {
    rx_.clear();
    std::fill(hist_.begin(), hist_.end(), 0.f);
    pos_ = 0;
    phase_ = 0;
    won_ = -1;
    now_ = lost_ = 0;
    level_ = 0;
    for (int m = 0; m < kModes; m++) {
        if (!(mask >> m & 1)) continue;
        std::unique_ptr<Rx> r(new Rx);
        r->owner = this;
        r->mode = m;
        if (m >= RadeV1) {
            if (r->openRade()) rx_.push_back(std::move(r));
            continue;
        }
        r->f = freedv_open(kApi[m]);
        if (!r->f) continue;
        freedv_set_squelch_en(r->f, true);
        freedv_set_callback_txt(r->f, textRx, nullptr, r.get());
        r->speech.resize((size_t)freedv_get_n_max_speech_samples(r->f));
        rx_.push_back(std::move(r));
    }
    std::lock_guard<std::mutex> l(mtx_);
    st_ = State();
}

void FreedvReceiver::retuned() {
    for (auto& r : rx_) {
        r->in.clear();
        r->line.clear();
        r->synced = 0;
        if (r->mode == M700D || r->mode == M700E) freedv_set_sync(r->f, FREEDV_SYNC_UNSYNC);
        if (r->mode >= RadeV1) r->openRade();
    }
    won_ = -1;
    level_ = 0;
    std::lock_guard<std::mutex> l(mtx_);
    st_ = State();
}

void FreedvReceiver::feed(const float* x, size_t n, std::vector<int16_t>& out) {
    for (size_t i = 0; i < n; i++) {
        hist_[pos_] = std::isfinite(x[i]) ? x[i] : 0.f;
        if (++pos_ == hist_.size()) pos_ = 0;
        if (++phase_ < kDecim) continue;
        phase_ = 0;
        now_++;
        float v = 0;
        for (size_t k = 0, p = pos_; k < fir_.size(); k++) { v += fir_[k] * hist_[p]; if (++p == hist_.size()) p = 0; }
        // the modems take 16-bit samples: a slow level control keeps a weak signal clear of the rounding
        // and follows no symbol; at the start it takes the level as it is
        level_ += (v * v - level_) * (level_ < v * v * 0.02f ? 0.05f : 1.f / 4000);
        const short s = (short)std::max(-32767.f, std::min(32767.f, v * 3000 / std::sqrt(level_ + 1e-14f)));
        for (auto& r : rx_) {
            if (won_ >= 0 && won_ != r->mode) continue;
            r->in.push_back(s);
            const int need = r->need();
            if ((int)r->in.size() < need) continue;
            int sync = 0;
            float snr = 0;
            bool over = false;
            const int got = r->step(won_ == r->mode, sync, snr, over);
            r->in.clear();
            // the modem of 1600 finds its short sync word in noise again and again: its SNR tells
            if (r->mode == M1600 && !(snr > 0)) sync = 0;
            r->synced = sync ? r->synced + need : 0;
            if (won_ < 0 && r->synced >= kWin[r->mode]) {
                won_ = r->mode;
                wide_ = won_ >= RadeV1;
                if (wide_) r->prime();
                lost_ = now_;
                for (auto& o : rx_) if (o != r) { o->in.clear(); o->synced = 0; }
            }
            if (won_ != r->mode) continue;
            if (sync) {
                lost_ = now_;
                out.insert(out.end(), r->speech.begin(), r->speech.begin() + got);
            }
            const bool gone = over || now_ - lost_ > kHold;
            if (gone) won_ = -1;
            std::lock_guard<std::mutex> l(mtx_);
            if (gone) st_ = State();
            else { st_.mode = won_; if (sync && std::isfinite(snr)) st_.snrDb = snr; }
        }
    }
}

FreedvReceiver::State FreedvReceiver::state() const {
    std::lock_guard<std::mutex> l(mtx_);
    return st_;
}
