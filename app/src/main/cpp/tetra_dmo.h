// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// TETRA Direct Mode (DMO, radio to radio without a base station) recognised by its bursts alone:
// counts DM synchronization bursts (DSB) and DM normal bursts (DNB) of a carrier and when the last
// one came. Own implementation after ETSI EN 300 396-2 V1.4.1, clause 9.4.3 (burst layout, table 15
// DNB and table 16 DSB; fields in 9.4.3.3: preambles P1, P2, P3, the frequency correction field,
// the normal training sequences 1 and 2 and the synchronization training sequence) and the
// pi/4-DQPSK of EN 300 392-2 clause 5 (18 kSym/s, the same as the trunked mode).
//
// Scope: nothing of a burst is read but its fixed fields. The scrambled blocks (SCH/S and SCH/H of
// a DSB with the DMAC-SYNC PDU, the blocks of a DNB with signalling or traffic) are never
// descrambled, decoded or stored: the detector only compares the phase steps of the received
// symbols with the known fields, so it cannot tell any address, call or content.
//
// A DSB: P3 (bits 1-12), phase adjustment (13-14), frequency correction (15-94), SCH/S (95-214),
// synchronization training sequence (215-252), SCH/H (253-468). A DNB: P1 or P2 (1-12), phase
// adjustment, block 1 (15-230), normal training sequence 1 or 2 (231-252), block 2. In both the
// training ends at bit 252; bursts of one DM channel keep the slot timing (510 bits = 255 symbols).
// A DSB is taken when its training sequence, frequency correction field and preamble all match;
// a DNB (whose fixed fields are short) only at the slot timing of a burst taken before.
// The trunked mode's synchronization burst has the same frequency correction and training
// sequence but no P3 in front (the end of training sequence 3); voice_auto.h also lets a locked
// trunked main carrier (TetraDecoder) win over this.
#include <complex>
#include <cstdint>
#include <functional>
#include <vector>

class TetraDmoDetector {
public:
    using cf = std::complex<float>;
    static constexpr int kRate = 48000;     // input: complex channel samples (25 kHz channel)
    static constexpr int kSps = 4;          // internal rate 72 kHz, 18 kSym/s
    static constexpr int kSlotSyms = 255;
    struct Stats {
        long long dsbs = 0, dnbs = 0;       // bursts found
        long long lastAt = -1;              // input sample (48 kHz, from reset()) of the last one, -1: none
        long long samples = 0;              // input samples fed since reset()
    };
    TetraDmoDetector() { reset(); }
    void reset();
    // Called from feed() for each burst taken: the 72 kHz sample of the last symbol of its training
    // sequence (bit 252). For the speech decoder (tetra_voice.h).
    void setBurstSink(std::function<void(long long at)> f) { sink_ = std::move(f); }
    void feed(const cf* x, size_t n);
    // receive thread only (the caller publishes what it needs)
    const Stats& stats() const { return st_; }

    // ---- the fixed fields as phase steps (units of pi/4, mod 8), shared with the host test ----
    static const uint8_t kP1[12], kP2[12], kP3[12], kNormal1[22], kNormal2[22], kSyncSeq[38];
    static int dphi(int b1, int b2) { return b1 == 0 ? (b2 == 0 ? 1 : 3) : (b2 == 1 ? 5 : 7); }

private:
    static constexpr int kRing = 4096;      // 72 kHz samples kept (a burst is 940)
    // the symbols (0-based) of a burst whose phase step is known: index into steps_, -1 unknown
    struct Pattern { std::vector<int> sym; std::vector<cf> w; };
    static Pattern make(const uint8_t* bits, int firstSym, int nSyms, bool skipFirst);
    // |sum (D/|D|) * conj(w)| / n over the pattern's n symbols, the burst's training ending at sample `end`
    float corr(const Pattern& p, long long end) const;
    void step(long long i);
    bool aligned(long long i) const;

    Pattern y_, fc_, p3_, n1_, n2_, p1_, p2_;
    std::vector<cf> x_, d_;                 // 72 kHz samples and their symbol-spaced differential products
    long long out_ = 0;                     // 72 kHz samples made so far
    cf prev_{0, 0};                         // the input sample before the current block
    long long in_ = 0;                      // input samples before the current block
    // DSB candidate: best training correlation so far and where
    float candR_ = 0;
    long long candAt_ = -1;
    long long anchor_ = -1;                 // 72 kHz sample of the training end of the last burst taken
    float level_ = 0;                       // mean power of the training of the bursts taken (smoothed)
    float power(const Pattern& p, long long end) const;  // mean |x|^2 over the pattern's symbols
    long long dnbCand_ = -1;                // slot position being looked at for a DNB
    float dnbBest_ = 0;
    long long dnbBestAt_ = -1;
    Stats st_;
    std::function<void(long long)> sink_;
};
