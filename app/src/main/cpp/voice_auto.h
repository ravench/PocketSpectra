// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// Automatic choice of the digital voice mode ("Auto" in Digitale Sprache, and the rate of NXDN):
// the sync searches of all candidate decoders run side by side on the same channel, and a mode
// wins only when its decoder counts a frame that passed its own check after its sync word:
//   DMR     a burst with a Golay slot type or a QR-coded EMB (DmrDecoder::checked), twice
//   dPMR    a frame whose CCH passed Hamming and CRC-7 or carried the channel code (DpmrDecoder::syncs)
//   NXDN    a frame with a valid LICH and a SACCH/FACCH1/CAC CRC (NxdnDecoder::syncs), each rate
//   D-STAR  a header with its CRC or a data sync confirmed by the next one (DstarDecoder::syncs), three
//   YSF     a FICH through Golay and CRC (YsfDecoder::syncs)
//   P25     a header or voice data unit with a valid NID (P25VoiceDecoder::syncs); a control channel
//           has none and stays a recognised system. Or phase 2: a word between the time slots that names the next
//           one and stands in its place (P25Phase2Decoder::syncs), whether the bursts can be read or not
//   M17     an LSF with its CRC or a stream frame that passed its checks (M17Decoder::syncs)
// Then only the winner is fed (and its voice played); when it has counted nothing for kQuiet the
// others listen again beside it, and after kHold it is let go: every transmission is detected
// anew, so a shared channel or a mixed repeater shows each mode in turn. Until a mode wins no
// voice is played at all.
//
// Narrow modes (dPMR, NXDN48, D-STAR: 8 kHz) are fed from a narrow filter of their own while the
// receiver's channel filter is wider (12.5 kHz while detecting): they keep the 2-3 dB a wide
// filter would cost them.
//
// With kNetworks the systems the app shows but never decodes are recognised as well, only by
// their type: TETRA (a base station's continuous main carrier: TetraDecoder, recognising only and
// decoding no block, locked with a burst in nearly every timeslot), TETRA Direct
// Mode (TetraDmoDetector: synchronization bursts), Tetrapol (TetrapolDecoder locked) and P25 (frame
// sync with a valid NID). A cheap check on the samples before the channel filter decides whether
// their decoders run at all: the ratio of the fourth moment of the envelope to the square of the
// second, E|z|^4 / (E|z|^2)^2 (1 for a constant envelope, 2 for noise, about 1.2 for TETRA's
// pi/4-DQPSK; far more for the bursts of Direct Mode with the carrier off between them), and the
// share of the power inside the channel filter (TETRA is twice as wide as the 12.5 kHz channel). Nothing of these systems is decoded here beyond what their network display
// decoders already read, and nothing of it is passed on but the type.
// TETRA speech is a voice mode of its own (TetraVoice): fed with the 25 kHz channel while the check
// above says there may be TETRA, it wins as soon as somebody speaks; the kinds above then rest.
//
// With kFm a channel that carries only analogue FM plays as FM (fm(); AnalogRx's own NFM audio and
// tone detection): while a carrier is there (the receiver's squelch open and its signal detector
// sees the discriminator quieted) for kFmWait, no decoder counted a check within its window, no
// system was recognised in this transmission (one still shown from the one before does not
// count, and is forgotten once FM plays), the carrier is strong enough (it quiets the
// discriminator by kFmQuiet in the best fifth of the last second's pieces, the speech pauses: a
// weak signal's noise would make any data look like speech), and the discriminator looks like
// speech, not data:
//   - its level moves as speech does: the mean magnitude of 10 ms pieces (300 Hz-3 kHz, so a CTCSS
//     tone or DCS code does not fill the speech pauses; the magnitude, not the power, so the clicks
//     of a weak carrier move it little) over the last second, 80th percentile against the 20th,
//     squared, at least kFmDepth. 2FSK and 4FSK send a nearly constant level whatever the data, and
//     noise is constant too: 1.3-1.8 in the host test; slow 2FSK (1200 Bd and less) more, as its
//     runs of one symbol fall below 300 Hz: the check below keeps it out; speech 3 and far more;
//   - and the loudest fifth of those pieces does not cluster on
//     a few levels at a symbol rate (data in bursts on an otherwise unmodulated carrier, and slow
//     2FSK, move the level too; this is what keeps all data out): below 4 kHz (and
//     clipped at 4 times the mean magnitude of the last 5 ms, against clicks), the samples taken
//     at each phase of a symbol period (5, 10, 20 and 40 samples: 9600 to 1200 Bd) have a fourth
//     moment against their squared variance of at least kFmKurtosis at every phase. 2FSK sampled
//     at its symbol centres gives about 1, 4FSK about 1.5-2 (more with noise), speech 2.5 and more.
// kFmRun pieces in a row must pass.
// FM stays on until the carrier goes (the receiver's signal detector no longer sees it) or a voice
// mode wins. A gap under 200 ms (a fade) keeps the measurements, but what comes after it plays as
// FM only once kFmAfterGap pieces have come after the gap, the check passes again, and those
// pieces together do not cluster as data do (kurtosis at least kFmDataAfterGap: data after a fade
// has a constant level, so all of it is taken); a carrier gone for longer ends the transmission,
// and the next one starts afresh. A retune to another channel ends FM at once.
//
// Threads: feed() on the receiver's thread under its lock (AnalogRx::mtx_, as the decoders' own
// feeds and retunes), start() and stop() while nothing feeds; plays(), fm(), state() and retuned()
// from any thread.
#include "dsp.h"
#include "tetra_dmo.h"
#include <atomic>
#include <climits>
#include <cstdint>
#include <cstdlib>

class DmrDecoder;
class DpmrDecoder;
class NxdnDecoder;
class DstarDecoder;
class YsfDecoder;
class M17Decoder;
class TetraDecoder;
class TetrapolDecoder;
class P25Decoder;
class P25VoiceDecoder;
class P25Phase2Decoder;
class TetraVoice;

class VoiceAuto {
public:
    // the order of VoiceMode in the app (sdr/DigitalVoice.kt)
    enum Kind { Dmr, Dpmr, Nxdn48, Nxdn96, Dstar, Ysf, M17, P25Voice, TetraTalk, kKinds };
    enum System { NoSystem = -1, Tetra, TetraDmo, Tetrapol, P25, kSystems };
    static constexpr unsigned kNetworks = 1u << kKinds;
    static constexpr unsigned kFm = 1u << (kKinds + 1);  // play analogue FM when no digital signal is there
    static constexpr int kRate = 48000;
    struct Decoders {
        DmrDecoder* dmr = nullptr;
        DpmrDecoder* dpmr = nullptr;
        NxdnDecoder* nxdn48 = nullptr;
        NxdnDecoder* nxdn96 = nullptr;
        DstarDecoder* dstar = nullptr;
        YsfDecoder* ysf = nullptr;
        M17Decoder* m17 = nullptr;
        TetraDecoder* tetra = nullptr;
        TetrapolDecoder* tetrapol = nullptr;
        P25Decoder* p25 = nullptr;
        P25VoiceDecoder* p25Voice = nullptr;
        P25Phase2Decoder* p25Phase2 = nullptr;  // runs with p25Voice as one kind
        TetraVoice* tetraVoice = nullptr;  // fed with the 25 kHz channel while there may be TETRA on it
    };
    // mask: bit k = Kind k is a candidate, kNetworks = recognise the network systems; 0 stops.
    // Only while nothing feeds: the decoders of the mask are reset (NXDN set to its rate) by the
    // first feed(), on the thread that feeds them; detection starts afresh.
    void start(unsigned mask, const Decoders& d);
    void stop() { start(0, Decoders()); }
    bool on() const { return mask_.load() != 0; }
    // the receiver was tuned to hz (any thread): on another channel (half the 6.25 kHz spacing or
    // more away) detection starts afresh with the next block; fine tuning changes nothing (the
    // decoders handle the retune themselves)
    void retuned(int64_t hz) {
        const int64_t was = tunedHz_.exchange(hz);
        if (was == INT64_MIN || std::llabs(hz - was) >= 3125) {
            retuned_.store(true);
            fm_.store(false);  // the receiver's next block is of the new channel: no FM before it is checked
        }
        else tunedHz_.store(was);  // fine tuning: the channel stays where it began
    }
    // One block of n samples: pre = complex channel samples (48 kHz) before the receiver's channel
    // filter, chan = after it (width chanHz), disc = the FM discriminator of chan (1.0 = 10 kHz),
    // carrier = the receiver's squelch is open and its signal detector sees a carrier.
    void feed(const cf* pre, const cf* chan, const float* disc, size_t n, int chanHz, bool carrier);
    // with kFm: the receiver plays its own FM audio now (the channel carries analogue FM only)
    bool fm() const { return fm_.load(); }
    // voice frames of kind k may go to speech now: the mode that won (always true when off)
    bool plays(int k) const { return mask_.load() == 0 || kind_.load() == k; }
    // plays(k) for D-STAR, YSF and P25, which share one speech synthesis (mbelib) outside AnalogRx, and TETRA: true
    // when a frame of kind k may go to speech now; sets first when the synthesis must start afresh
    // (the decoder's first frame of a call, or another kind spoke last, e.g. Auto found D-STAR in
    // the middle of a call). Called on the thread that feeds the decoders.
    bool speaks(int k, bool& first) {
        // TETRA speaks only once it is sure of its call: with that it wins
        if (k == TetraTalk && mask_.load() && kind_.load() < 0) { kind_.store(k); lastHit_[k] = now_; }
        if (!plays(k)) return false;
        if (spoke_.exchange(k) != k) first = true;
        return true;
    }
    struct State {
        int kind = -1;            // the voice mode that won, -1: none
        int system = NoSystem;    // a network system recognised (only while no voice mode won)
        float dmoPerSecond = 0;   // TETRA DMO: bursts per second over the last 5 s
        long long dmoAgeMs = -1;  // since the last DMO burst, -1: none
        bool fm = false;          // plays analogue FM (fm())
    };
    State state() const;
    // the channel filter each kind is best with (the same as VoiceMode.filter)
    static int filterHz(int k) { return k == Dpmr || k == Nxdn48 || k == Dstar ? 8000 : k == M17 ? 10000 : k == TetraTalk ? 25000 : 12500; }
    // checks a kind needs within window(k) to win. D-STAR three: its data sync is short (24 bits,
    // three may be wrong) and two in their 420 ms rhythm also come from some other signals; a
    // third, or a header with its CRC and a data sync, does not
    static int needed(int k) { return k == Dmr ? 2 : k == Dstar ? 3 : 1; }
    static int64_t window(int k) { return k == Dstar ? kRate * 3 / 2 : kRate; }
    static constexpr int kNarrowHz = 8000;
    static constexpr size_t kBefore = kRate / 4;
    static constexpr int64_t kResume = kRate * 3 / 10;     // a decoder not fed this long starts afresh
    static int64_t quiet(int k) { return k == Dstar ? kRate : kRate * 4 / 10; }       // others listen again
    static int64_t hold(int k) { return k == Dstar ? kRate * 2 : kRate * 3 / 2; }     // let go
    // the pre-check over one window: the envelope ratio and the share of the power in the channel
    static constexpr int kCheckWin = kRate / 10;
    // TETRA (main carrier or the bursts of Direct Mode, whose gaps raise the ratio far above 2):
    // an envelope that is not constant and power outside the channel, more than noise has there
    static bool wideCandidate(float kappa, float inChannel) { return kappa > 1.1f && inChannel > kNoiseShare && inChannel < 0.88f; }
    static constexpr float kNoiseShare = 0.36f;  // noise alone: about 0.29 (the host test measures it)
    static bool narrowCandidate(float kappa, float inChannel) { return kappa < 1.5f && inChannel > 0.8f; }
    // FM: kFmPieces pieces of kFmPiece samples (1 s), the thresholds of the speech check (see above)
    static constexpr int kFmPiece = kRate / 100;
    static constexpr int kFmPieces = 100;
    static constexpr int64_t kFmWait = kRate;
    // dB the carrier quiets the discriminator (AnalogRx's signal detector measure, the best fifth of
    // the pieces): speech at the edge of the host test 18.2 and more (1.5 kHz deviation at noise
    // 0.5), data in bursts and a bare carrier from noise 0.8 on 13.0 and less
    static constexpr float kFmQuiet = 15.5f;
    static constexpr float kFmDepth = 2.f;
    static constexpr int kFmAfterGap = 20;  // pieces after a gap of the carrier before FM may play again (200 ms)
    static constexpr float kFmDataAfterGap = 2.f;  // kurtosis of all of them under this: data
    static constexpr float kFmKurtosis = 2.2f;
    static constexpr int kFmRun = 5;  // pieces in a row that pass the check (50 ms)
    // host test: what the speech check measured last (level depth, smallest kurtosis; 0: not measured)
    float lastFmDepth() const { return fmDepthLast_; }
    float lastFmKurtosis() const { return fmKurtLast_; }
    float lastFmQuiet() const { return fmQuietLast_; }
    // host test: what the pre-check measured over the last window
    float lastKappa() const { return lastKappa_; }
    float lastInChannel() const { return lastShare_; }
    // host test: which decoders were fed in the last block (bit k), network decoders from bit kKinds
    unsigned lastFed() const { return lastFed_; }
    // host test: the narrow modes take the receiver's discriminator instead of their own filter
    void setNarrowPathForTest(bool on) { narrowPath_ = on; }

private:
    long long evidence(int k) const;
    void resetKind(int k);
    void begin();      // the first feed() after start()
    void restart();    // after a retune
    void netDecide();
    void fmFeed(const float* disc, size_t n, int chanHz, bool carrier);
    void fmReset();     // a transmission ended: FM and its measures start afresh
    bool fmSpeech();    // the speech check over the last kFmPieces pieces
    float fmKurtosis(int last, float from) const;
    bool begun_ = false;
    bool narrowPath_ = true;
    std::atomic<bool> retuned_{false};
    std::atomic<int64_t> tunedHz_{INT64_MIN};
    Decoders d_;
    std::atomic<unsigned> mask_{0};
    std::atomic<int> kind_{-1}, system_{NoSystem};
    std::atomic<int> spoke_{-1};            // the kind speaks() last let through, -1: none since start()
    int64_t now_ = 0;                       // samples fed since start()
    long long seen_[kKinds] = {};           // evidence count at the last block
    int64_t hits_[kKinds][4] = {};          // sample of the last checks (ring of 4)
    int nHits_[kKinds] = {};
    int64_t lastHit_[kKinds] = {};
    int64_t fedAt_[kKinds] = {};            // end of the last block fed (-1: never)
    // narrow path
    dsp::DecimatorC narrow_;
    cf narrowPrev_{1, 0};
    std::vector<float> narrowDisc_;
    // network systems
    dsp::DecimatorC wide25_;                 // the 25 kHz channel of TETRA
    std::vector<cf> wideBuf_;
    std::vector<cf> before_;                 // the last kBefore samples, for a TETRA call's start
    TetraDmoDetector dmo_;
    double ePre_ = 0, ePre4_ = 0, eChan_ = 0;
    int nCheck_ = 0;
    float lastKappa_ = 0, lastShare_ = 0;
    int64_t tetraUntil_ = -1, netUntil_ = -1, narrowSince_ = -1;
    bool tetraFed_ = false, netFed_ = false;
    long long p25Syncs_ = 0, dmoSeen_ = 0;
    long tetraBursts_ = 0, tetraSlots_ = 0;  // TetraDecoder's counts at the last window
    int64_t sysAt_[kSystems] = {};
    bool sysSeen_[kSystems] = {};
    unsigned lastFed_ = 0;
    // DMO bursts per 0.5 s window, ten windows: the last 5 s
    long long dmoWin_[10] = {};
    int64_t dmoWinStart_ = 0;
    int dmoWinPos_ = 0;
    std::atomic<float> dmoRate_{0};
    std::atomic<long long> dmoLast_{-1}, nowPub_{0};
    // FM
    static constexpr int kFmBins = 40;       // phases of the symbol periods (all divide it)
    std::atomic<bool> fm_{false};
    bool fmCarrier_ = false, fmNet_ = false;  // carrier, a system recognised in this transmission
    int64_t fmSince_ = 0;                     // start of the carrier
    int fmRun_ = 0;
    float fmDc_ = 0, fmHp1_ = 0, fmHp2_ = 0, fmLp1_ = 0, fmLp2_ = 0, fmSym1_ = 0, fmSym2_ = 0, fmEnv_ = 0;
    int64_t fmGone_ = 0;                      // since the carrier went (a fade, or the end)
    float fmLevel_ = 0;
    int fmPos_ = 0;                           // sample in the current piece
    int fmCount_ = 0, fmNext_ = 0;            // pieces kept, the next to write
    int fmAfter_ = 0;                         // pieces since the carrier came or came back after a gap
    float fmPieces_[kFmPieces] = {};
    float fmMom_[kFmPieces][kFmBins][4] = {};  // per piece and phase: sums of y, y^2, y^3, y^4 (y: below 4 kHz, clipped)
    float fmQuiet_[kFmPieces] = {};            // per piece: dB the carrier quiets the discriminator
    float fmQLp_ = 0, fmQHf_ = 0;
    float fmDepthLast_ = 0, fmKurtLast_ = 0, fmQuietLast_ = 0;
};
