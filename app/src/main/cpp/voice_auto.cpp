// SPDX-License-Identifier: GPL-2.0-or-later
// Automatic choice of the digital voice mode, see voice_auto.h.
#include "voice_auto.h"
#include "dmr.h"
#include "dpmr.h"
#include "dstar.h"
#include "m17.h"
#include "nxdn.h"
#include "p25.h"
#include "p25_voice.h"
#include "p25p2_voice.h"
#include "tetra_voice.h"
#include "tetra.h"
#include "tetrapol.h"
#include "ysf.h"
#include <algorithm>
#include <cstring>

namespace {
constexpr int64_t kNetOpen = VoiceAuto::kRate * 3;          // a network decoder runs this long after the last candidate window
constexpr int64_t kNarrowWait = VoiceAuto::kRate * 3 / 10;  // a constant envelope this long without a voice mode: Tetrapol, P25
constexpr int64_t kSysHold = VoiceAuto::kRate * 3;          // a system is shown this long after its last sign
constexpr int64_t kDmoHold = VoiceAuto::kRate * 10;         // Direct Mode: between transmissions too
constexpr int64_t kDmoWin = VoiceAuto::kRate / 2;
// FM discriminator scale of the receiver: 1.0 = 10 kHz
constexpr float kDiscScale = (float)VoiceAuto::kRate / (2 * dsp::kPi * 10000.f);
// FM speech check: the level only between ~300 Hz and ~3 kHz: no DC, no CTCSS tone or DCS code
// (they would raise the floor of the speech pauses), no FM noise above
const float kFmDcK = 1.f - std::exp(-2 * dsp::kPi * 20.f / VoiceAuto::kRate);
const float kFmHpK = 1.f - std::exp(-2 * dsp::kPi * 300.f / VoiceAuto::kRate);
const float kFmLpK = 1.f - std::exp(-2 * dsp::kPi * 3000.f / VoiceAuto::kRate);
constexpr int64_t kFmGone = VoiceAuto::kRate / 5;  // the carrier gone this long ends the transmission (AnalogRx's squelch hang)
// the symbol levels below ~4 kHz: the FM noise above them would hide the clusters of a weak signal;
// clipped at 4 times their mean magnitude of the last ~5 ms (clicks of a weak carrier)
const float kFmSymK = 1.f - std::exp(-2 * dsp::kPi * 4000.f / VoiceAuto::kRate);
const float kFmEnvK = 1.f - std::exp(-1.f / (0.005f * VoiceAuto::kRate));
}

void VoiceAuto::start(unsigned mask, const Decoders& d) {
    d_ = d;
    begun_ = false;
    retuned_.store(false);
    kind_.store(-1);
    spoke_.store(-1);
    system_.store(NoSystem);
    dmoRate_.store(0);
    dmoLast_.store(-1);
    nowPub_.store(0);
    fm_.store(false);
    mask_.store(mask);
}

void VoiceAuto::begin() {
    const unsigned mask = mask_.load();
    now_ = 0;
    for (int k = 0; k < kKinds; k++) {
        seen_[k] = 0;
        nHits_[k] = 0;
        lastHit_[k] = 0;
        fedAt_[k] = -1;
        if (mask & (1u << k)) {
            resetKind(k);
            seen_[k] = evidence(k);
        }
    }
    if (d_.tetra) d_.tetra->setRecogniseOnly(true);  // no block of any burst is decoded here
    tetraBursts_ = tetraSlots_ = 0;
    narrow_.init(1, 127, kNarrowHz / 2.f, (float)kRate);
    narrowPrev_ = cf(1, 0);
    wide25_.init(1, 127, 12500.f, (float)kRate);
    dmo_.reset();
    ePre_ = ePre4_ = eChan_ = 0;
    nCheck_ = 0;
    lastKappa_ = lastShare_ = 0;
    tetraFed_ = netFed_ = false;
    p25Syncs_ = 0;
    dmoSeen_ = 0;
    lastFed_ = 0;
    restart();
    begun_ = true;
}

void VoiceAuto::restart() {
    kind_.store(-1);
    system_.store(NoSystem);
    for (int k = 0; k < kKinds; k++) nHits_[k] = 0;
    for (int s = 0; s < kSystems; s++) { sysAt_[s] = 0; sysSeen_[s] = false; }
    tetraUntil_ = netUntil_ = narrowSince_ = -1;
    before_.clear();
    std::fill(std::begin(dmoWin_), std::end(dmoWin_), 0);
    dmoWinStart_ = now_;
    dmoWinPos_ = 0;
    dmoRate_.store(0);
    dmoLast_.store(-1);
    fmReset();
}

long long VoiceAuto::evidence(int k) const {
    switch (k) {
        case Dmr: return d_.dmr ? d_.dmr->checked() : 0;
        case Dpmr: return d_.dpmr ? d_.dpmr->syncs() : 0;
        case Nxdn48: return d_.nxdn48 ? d_.nxdn48->syncs() : 0;
        case Nxdn96: return d_.nxdn96 ? d_.nxdn96->syncs() : 0;
        case Dstar: return d_.dstar ? d_.dstar->syncs() : 0;
        case Ysf: return d_.ysf ? d_.ysf->syncs() : 0;
        case M17: return d_.m17 ? d_.m17->syncs() : 0;
        case P25Voice: return (d_.p25Voice ? d_.p25Voice->syncs() : 0) + (d_.p25Phase2 ? d_.p25Phase2->syncs() : 0);
        default: return 0;
    }
}

void VoiceAuto::resetKind(int k) {
    switch (k) {
        case Dmr: if (d_.dmr) d_.dmr->reset(); break;
        case Dpmr: if (d_.dpmr) d_.dpmr->reset(); break;
        case Nxdn48: if (d_.nxdn48) d_.nxdn48->setRate(2400); break;
        case Nxdn96: if (d_.nxdn96) d_.nxdn96->setRate(4800); break;
        case Dstar: if (d_.dstar) d_.dstar->reset(); break;
        case Ysf: if (d_.ysf) d_.ysf->reset(); break;
        case M17: if (d_.m17) d_.m17->reset(); break;
        case P25Voice: if (d_.p25Voice) d_.p25Voice->reset(); if (d_.p25Phase2) d_.p25Phase2->reset(); break;
        case TetraTalk: if (d_.tetraVoice) d_.tetraVoice->reset(); break;
        default: break;
    }
}

VoiceAuto::State VoiceAuto::state() const {
    State s;
    s.kind = kind_.load();
    s.system = system_.load();
    s.dmoPerSecond = dmoRate_.load();
    const long long last = dmoLast_.load();
    s.dmoAgeMs = last < 0 ? -1 : (nowPub_.load() - last) * 1000 / kRate;
    s.fm = fm_.load();
    return s;
}

void VoiceAuto::feed(const cf* pre, const cf* chan, const float* disc, size_t n, int chanHz, bool carrier) {
    const unsigned mask = mask_.load();
    if (!mask || n == 0) return;
    if (!begun_) begin();
    if (retuned_.exchange(false)) restart();
    const int w = kind_.load();
    const bool quietW = w >= 0 && now_ - lastHit_[w] > quiet(w);
    unsigned fed = 0;
    for (int k = 0; k < kKinds; k++)
        if ((mask & (1u << k)) && (w < 0 || quietW || k == w) && k != TetraTalk) fed |= 1u << k;  // TETRA: below, with the networks
    // the narrow modes' own filter, while the receiver's is wider
    bool narrow = false;
    if (narrowPath_ && chanHz > kNarrowHz + 500)
        for (int k = 0; k < kKinds; k++) narrow = narrow || ((fed & (1u << k)) && filterHz(k) == kNarrowHz);
    if (narrow) {
        if (narrowDisc_.size() < n) narrowDisc_.resize(n);
        if (wideBuf_.size() < n) wideBuf_.resize(n);
        narrow_.process(pre, n, wideBuf_.data());
        for (size_t i = 0; i < n; i++) {
            const cf d = wideBuf_[i] * std::conj(narrowPrev_);
            narrowPrev_ = wideBuf_[i];
            const float v = dsp::fastAtan2(d.imag(), d.real()) * kDiscScale;
            narrowDisc_[i] = std::isfinite(v) ? v : 0.f;
        }
    }
    const int64_t end = now_ + (int64_t)n;
    for (int k = 0; k < kKinds; k++) {
        if (!(fed & (1u << k))) continue;
        if (fedAt_[k] >= 0 && now_ - fedAt_[k] > kResume) {
            // not fed for a while: what it holds is of another transmission
            resetKind(k);
            seen_[k] = evidence(k);
        }
        fedAt_[k] = end;
        const float* x = narrow && filterHz(k) == kNarrowHz ? narrowDisc_.data() : disc;
        switch (k) {
            case Dmr: if (d_.dmr) d_.dmr->feed(x, n); break;
            case Dpmr: if (d_.dpmr) d_.dpmr->feed(x, n); break;
            case Nxdn48: if (d_.nxdn48) d_.nxdn48->feed(x, n); break;
            case Nxdn96: if (d_.nxdn96) d_.nxdn96->feed(x, n); break;
            case Dstar: if (d_.dstar) d_.dstar->feed(x, n); break;
            case Ysf: if (d_.ysf) d_.ysf->feed(x, n); break;
            case M17: if (d_.m17) d_.m17->feed(x, n); break;
            case P25Voice: if (d_.p25Voice) d_.p25Voice->feed(x, n); if (d_.p25Phase2) d_.p25Phase2->feed(x, n); break;
            default: break;
        }
    }
    now_ = end;
    // the checks counted in this block
    for (int k = 0; k < kKinds; k++) {
        if (!(fed & (1u << k))) continue;
        const long long e = evidence(k);
        for (long long c = seen_[k]; c < e && c < seen_[k] + 4; c++) {
            hits_[k][nHits_[k] % 4] = now_;
            nHits_[k]++;
        }
        if (e > seen_[k]) lastHit_[k] = now_;
        seen_[k] = e;
    }
    int best = -1, bestCount = 0;
    for (int k = 0; k < kKinds; k++) {
        if (!(fed & (1u << k)) || k == w) continue;
        int c = 0;
        for (int j = 0; j < std::min(nHits_[k], 4); j++) c += now_ - hits_[k][j] <= window(k);
        if (c >= needed(k) && c > bestCount) { best = k; bestCount = c; }
    }
    if (best >= 0) {
        kind_.store(best);
        system_.store(NoSystem);
    } else if (w >= 0 && now_ - lastHit_[w] > hold(w)) {
        kind_.store(-1);
    }
    lastFed_ = fed;

    if (mask & kNetworks) {
        for (size_t i = 0; i < n; i++) {
            const float p = std::norm(pre[i]);
            ePre_ += p;
            ePre4_ += (double)p * p;
            eChan_ += std::norm(chan[i]);
        }
        nCheck_ += (int)n;
        if (nCheck_ >= kCheckWin) {
            const double m2 = ePre_ / nCheck_;
            lastKappa_ = m2 > 1e-20 ? (float)(ePre4_ / nCheck_ / (m2 * m2)) : 0.f;
            lastShare_ = ePre_ > 1e-20 ? (float)(eChan_ / ePre_) : 0.f;
            ePre_ = ePre4_ = eChan_ = 0;
            nCheck_ = 0;
            if (wideCandidate(lastKappa_, lastShare_)) {
                if (!tetraFed_ && d_.tetra) { d_.tetra->reset(); tetraBursts_ = tetraSlots_ = 0; }
                if (!tetraFed_ && d_.tetraVoice && (mask & (1u << TetraTalk))) {
                    // who calls whom is said in the first 60 ms, before this check has seen them
                    d_.tetraVoice->reset();
                    if (!before_.empty()) {
                        if (wideBuf_.size() < before_.size()) wideBuf_.resize(before_.size());
                        wide25_.process(before_.data(), before_.size(), wideBuf_.data());
                        d_.tetraVoice->feed(wideBuf_.data(), before_.size());
                        before_.clear();
                    }
                }
                tetraUntil_ = now_ + kNetOpen;
            }
            if (narrowCandidate(lastKappa_, lastShare_)) {
                if (narrowSince_ < 0) narrowSince_ = now_;
            } else {
                narrowSince_ = -1;
            }
            if (narrowSince_ >= 0 && now_ - narrowSince_ >= kNarrowWait && kind_.load() < 0) {
                if (!netFed_) {
                    if (d_.tetrapol) d_.tetrapol->reset();
                    if (d_.p25) d_.p25->reset();
                    p25Syncs_ = 0;
                }
                netUntil_ = now_ + kNetOpen;
            }
        }
        const bool voice = kind_.load() >= 0 && kind_.load() != TetraTalk;
        unsigned netFed = 0;
        tetraFed_ = !voice && now_ < tetraUntil_;
        if (tetraFed_) {
            if (wideBuf_.size() < n) wideBuf_.resize(n);
            wide25_.process(pre, n, wideBuf_.data());
            if (d_.tetra) d_.tetra->feed(wideBuf_.data(), n);
            dmo_.feed(wideBuf_.data(), n);
            if (d_.tetraVoice && (mask & (1u << TetraTalk))) {
                d_.tetraVoice->feed(wideBuf_.data(), n);
                if (d_.tetraVoice->talking()) {  // one that is encrypted wins too, silent
                    kind_.store(TetraTalk);
                    system_.store(NoSystem);
                    lastHit_[TetraTalk] = now_;
                    tetraUntil_ = now_ + kNetOpen;  // with TETRA's channel filter the check above sees nothing outside it
                }
            }
            netFed |= 1u << (kKinds + Tetra) | 1u << (kKinds + TetraDmo);
        } else if (mask & (1u << TetraTalk)) {
            before_.insert(before_.end(), pre, pre + n);
            if (before_.size() > 2 * kBefore) before_.erase(before_.begin(), before_.end() - (long)kBefore);
        }
        netFed_ = !voice && now_ < netUntil_;
        if (netFed_) {
            if (d_.tetrapol) d_.tetrapol->feed(chan, n);
            if (d_.p25) d_.p25->feed(chan, n);
            netFed |= 1u << (kKinds + Tetrapol) | 1u << (kKinds + P25);
        }
        lastFed_ |= netFed;
        if (nCheck_ == 0) netDecide();
    }
    if (mask & kFm) fmFeed(disc, n, chanHz, carrier);
    nowPub_.store(now_);
}

void VoiceAuto::fmReset() {
    fm_.store(false);
    fmCarrier_ = fmNet_ = false;
    fmRun_ = 0;
    fmDc_ = fmHp1_ = fmHp2_ = fmLp1_ = fmLp2_ = fmSym1_ = fmSym2_ = fmEnv_ = fmLevel_ = fmQLp_ = fmQHf_ = 0;
    fmGone_ = 0;
    fmPos_ = fmCount_ = fmNext_ = fmAfter_ = 0;
    std::memset(fmMom_[0], 0, sizeof fmMom_[0]);
    fmDepthLast_ = fmKurtLast_ = 0;
}

// after feed() has decided on the voice modes and systems of this block (now_ is its end)
void VoiceAuto::fmFeed(const float* disc, size_t n, int chanHz, bool carrier) {
    if (!carrier) {
        if (!fmCarrier_) return;
        // FM stops at once: what comes after the gap may be something else and has to pass the
        // speech check on its own. A short gap (a fade) keeps what was measured before it; a
        // carrier gone for longer ends the transmission: the next one is detected anew
        fm_.store(false);
        fmRun_ = 0;
        if (fmAfter_ > 0 || fmPos_ > 0) {
            fmAfter_ = 0;
            fmPos_ = 0;  // the piece begun before the gap is dropped
            fmLevel_ = fmQHf_ = 0;
            std::memset(fmMom_[fmNext_], 0, sizeof fmMom_[fmNext_]);
        }
        if ((fmGone_ += (int64_t)n) >= kFmGone) fmReset();
        return;
    }
    fmGone_ = 0;
    if (!fmCarrier_) { fmCarrier_ = true; fmSince_ = now_ - (int64_t)n; }
    if (kind_.load() >= 0) { fm_.store(false); fmRun_ = 0; }
    // TETRA, Tetrapol, P25 seen in this transmission: never FM in it (one still shown from the
    // transmission before does not count)
    for (int k = 0; k < kSystems; k++) fmNet_ = fmNet_ || (sysSeen_[k] && sysAt_[k] >= fmSince_);
    if (fmNet_) { fm_.store(false); fmRun_ = 0; }
    for (size_t i = 0; i < n; i++) {
        const float x = disc[i];
        fmDc_ += kFmDcK * (x - fmDc_);
        fmHp1_ += kFmHpK * (x - fmHp1_);
        const float h1 = x - fmHp1_;
        fmHp2_ += kFmHpK * (h1 - fmHp2_);
        fmLp1_ += kFmLpK * (h1 - fmHp2_ - fmLp1_);
        fmLp2_ += kFmLpK * (fmLp1_ - fmLp2_);
        fmLevel_ += std::fabs(fmLp2_);
        const float hz = x * 10000.f;  // as AnalogRx's signal detector: the FM noise above ~8 kHz
        fmQLp_ += 0.65f * (hz - fmQLp_);
        fmQHf_ += (hz - fmQLp_) * (hz - fmQLp_);
        fmSym1_ += kFmSymK * (x - fmDc_ - fmSym1_);
        fmSym2_ += kFmSymK * (fmSym1_ - fmSym2_);
        fmEnv_ += kFmEnvK * (std::fabs(fmSym2_) - fmEnv_);
        const float y = std::clamp(fmSym2_, -4 * fmEnv_, 4 * fmEnv_), y2 = y * y;
        float* m = fmMom_[fmNext_][fmPos_ % kFmBins];
        m[0] += y; m[1] += y2; m[2] += y2 * y; m[3] += y2 * y2;
        if (++fmPos_ < kFmPiece) continue;
        fmPieces_[fmNext_] = fmLevel_ / kFmPiece;
        fmQuiet_[fmNext_] = 20.f * std::log10(0.3f * (float)std::max(chanHz, 1000) / 2.f / (std::sqrt(fmQHf_ / kFmPiece) + 1e-3f));
        fmQHf_ = 0;
        fmNext_ = (fmNext_ + 1) % kFmPieces;
        fmCount_ = std::min(fmCount_ + 1, kFmPieces);
        fmAfter_ = std::min(fmAfter_ + 1, kFmPieces);
        std::memset(fmMom_[fmNext_], 0, sizeof fmMom_[fmNext_]);
        fmLevel_ = 0;
        fmPos_ = 0;
        if (fm_.load() || fmNet_ || kind_.load() >= 0) continue;
        // no decoder counted a check within its window: the sync search found nothing
        bool checked = false;
        for (int k = 0; k < kKinds; k++) checked = checked || (nHits_[k] > 0 && now_ - lastHit_[k] <= window(k));
        if (checked || now_ - fmSince_ < kFmWait || fmCount_ < kFmPieces || !fmSpeech()) { fmRun_ = 0; continue; }
        if (++fmRun_ >= kFmRun) {
            fm_.store(true);
            // a system still shown from the transmission before is not on the channel now
            for (int k = 0; k < kSystems; k++) sysSeen_[k] = false;
            system_.store(NoSystem);
        }
    }
}

// the smallest kurtosis over the phases of the symbol periods, of the last `last` complete pieces
// whose level is at least `from`
float VoiceAuto::fmKurtosis(int last, float from) const {
    double acc[kFmBins][4] = {};
    int pieces = 0;
    for (int i = 0; i < last; i++) {
        const int j = (fmNext_ - 1 - i + kFmPieces) % kFmPieces;
        if (fmPieces_[j] < from) continue;
        pieces++;
        for (int b = 0; b < kFmBins; b++)
            for (int q = 0; q < 4; q++) acc[b][q] += fmMom_[j][b][q];
    }
    if (pieces == 0) return 0;
    double kmin = 1e9;
    for (int period : {5, 10, 20, 40}) {
        const double count = (double)pieces * (kFmPiece / kFmBins) * (kFmBins / period);
        for (int r = 0; r < period; r++) {
            double s[4] = {};
            for (int b = r; b < kFmBins; b += period)
                for (int q = 0; q < 4; q++) s[q] += acc[b][q];
            const double mu = s[0] / count, e2 = s[1] / count, e3 = s[2] / count, e4 = s[3] / count;
            const double var = e2 - mu * mu;
            const double m4 = e4 - 4 * mu * e3 + 6 * mu * mu * e2 - 3 * mu * mu * mu * mu;
            kmin = std::min(kmin, var > 1e-12 ? m4 / (var * var) : 1.0);
        }
    }
    return (float)kmin;
}

bool VoiceAuto::fmSpeech() {
    // a carrier strong enough: how far it quiets the discriminator in its best fifth of the pieces
    // (the speech pauses: speech itself leaks into the measure), at least kFmQuiet
    float q[kFmPieces];
    std::copy(fmQuiet_, fmQuiet_ + kFmPieces, q);
    std::sort(q, q + kFmPieces);
    fmQuietLast_ = q[kFmPieces * 4 / 5];
    fmDepthLast_ = fmKurtLast_ = 0;
    if (fmQuietLast_ < kFmQuiet) return false;
    float p[kFmPieces];
    std::copy(fmPieces_, fmPieces_ + kFmPieces, p);
    std::sort(p, p + kFmPieces);
    const float lo = p[kFmPieces / 5], hi = p[kFmPieces * 4 / 5];
    fmDepthLast_ = hi * hi / std::max(lo * lo, 1e-20f);  // as a ratio of powers
    fmKurtLast_ = 0;
    if (fmDepthLast_ < kFmDepth) return false;
    // the loudest fifth: do its samples cluster at some phase of a symbol period?
    // (not fmNext_, the piece being filled)
    fmKurtLast_ = fmKurtosis(kFmPieces - 1, hi);
    if (fmKurtLast_ < kFmKurtosis) return false;
    // after a gap of the carrier within the second: what came after it is no data of its own
    // (all of it, not only the loud part: data after a fade has a constant level)
    if (fmAfter_ < kFmPieces - 1) {
        if (fmAfter_ < kFmAfterGap) return false;
        if (fmKurtosis(fmAfter_, 0.f) < kFmDataAfterGap) return false;
    }
    return true;
}

void VoiceAuto::netDecide() {
    if (tetraFed_ && d_.tetra) {
        // a base station's main carrier sends a burst in every timeslot; Direct Mode radios in one
        // or two of four, which the decoder may also lock to
        const TetraDecoder::Stats st = d_.tetra->stats();
        const long bursts = st.bursts - tetraBursts_, slots = st.burstSlots - tetraSlots_;
        if (st.locked && slots >= 8 && bursts * 10 >= slots * 7) { sysAt_[Tetra] = now_; sysSeen_[Tetra] = true; }
        if (slots >= 8 || !st.locked) { tetraBursts_ = st.bursts; tetraSlots_ = st.burstSlots; }
    }
    const auto& ds = dmo_.stats();
    const long long bursts = ds.dsbs + ds.dnbs;
    if (bursts > dmoSeen_) {
        if (ds.dsbs >= 2 || (ds.dsbs >= 1 && ds.dnbs >= 2)) { sysAt_[TetraDmo] = now_; sysSeen_[TetraDmo] = true; }
        dmoLast_.store(now_);
    }
    // bursts per second over the last ten half-second windows
    if (now_ - dmoWinStart_ >= kDmoWin) {
        dmoWinPos_ = (dmoWinPos_ + 1) % 10;
        dmoWin_[dmoWinPos_] = 0;
        dmoWinStart_ = now_;
    }
    dmoWin_[dmoWinPos_] += bursts - dmoSeen_;
    long long sum = 0;
    for (long long v : dmoWin_) sum += v;
    dmoRate_.store((float)sum / 5.f);
    dmoSeen_ = bursts;
    if (netFed_) {
        if (d_.tetrapol && d_.tetrapol->stats().locked) { sysAt_[Tetrapol] = now_; sysSeen_[Tetrapol] = true; }
        const long long s = d_.p25 ? d_.p25->stats().syncs : 0;
        if (s > p25Syncs_ && s >= 2) { sysAt_[P25] = now_; sysSeen_[P25] = true; }
        p25Syncs_ = s;
    }
    if (kind_.load() >= 0) { system_.store(NoSystem); return; }
    int sys = NoSystem;
    int64_t latest = -1;
    for (int s = 0; s < kSystems; s++) {
        if (!sysSeen_[s] || now_ - sysAt_[s] > (s == TetraDmo ? kDmoHold : kSysHold)) continue;
        if (s == TetraDmo && sys == Tetra) continue;  // a trunked main carrier has these bursts too
        if (s == Tetra || sysAt_[s] > latest) { sys = s; latest = sysAt_[s]; }
    }
    system_.store(sys);
}
