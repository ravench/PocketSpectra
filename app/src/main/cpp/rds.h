// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include "dsp.h"
#include <mutex>
#include <string>

// RDS (Radio Data System, IEC 62106) decoder working on the FM multiplex signal at 192 kHz:
// 57 kHz subcarrier -> complex baseband (12 kHz) -> Costas loop (BPSK) -> biphase matched
// filter + bit clock recovery -> differential decoding -> block sync with offset words and
// single-burst error correction -> group parser (PI, PS, RadioText, PTY, TP/TA, clock time).
class RdsDecoder {
public:
    struct Info {
        int pi = -1;
        std::string ps, rt;       // UTF-8
        std::string rtPartial;    // radio text still being assembled (missing chars as ·)
        int pty = -1;
        bool tp = false, ta = false, stereoFlag = false;
        std::string ct;           // "2026-11-20 14:05 +01:00" (local time as sent)
        bool synced = false;
        long groups = 0;
        float quality = 0;        // share of good blocks, 0..1
        int afCount = 0;
        long blocks = 0, goodBlocks = 0;
        int af[25] = {};          // alternative frequencies in 100 kHz units above 87.5 MHz (1..204)
    };

    RdsDecoder();
    void reset();
    void process(const float* mpx, size_t n);  // MPX at 192 kHz
    Info info();

private:
    void demodSample(cf z);
    void bit(int b);
    void acquire(int type);
    void block(uint32_t w, int idx);
    void group(const uint16_t* g, bool cValid, bool dValid);
    static uint16_t syndrome(uint32_t w);

    dsp::Nco mix_;
    dsp::DecimatorC dec1_, dec2_;
    std::vector<cf> tmp_, a_, b_;
    // Costas loop
    float phase_ = 0, freq_ = 0;
    // biphase matched filter / clock recovery at 12 kHz
    static constexpr float kFs = 12000.f;
    static constexpr float kSps = kFs / 1187.5f;  // samples per bit (10.105)
    std::vector<float> hist_;
    int hpos_ = 0;
    float prevY_ = 0, midY_ = 0;
    float clk_ = 0;
    int lastRaw_ = 0;
    // block sync
    uint32_t reg_ = 0;
    int bitsSince_ = 0, expect_ = 0;
    bool sync_ = false;
    int blocksInWin_ = 0, badInWin_ = 0;
    int sinceSync_ = 0, badSinceSync_ = 0, badRun_ = 0;  // false-lock and bit-slip detection
    unsigned recentBad_ = 0;  // last blocks, 1 = bad (newest in bit 0)
    uint16_t grp_[4] = {};
    bool valid_[4] = {};
    float quality_ = 0;
    long searchBits_ = 0;
    // state
    std::mutex mtx_;
    Info info_;
    char ps_[8], rt_[64];
    uint8_t psSeen_ = 0;
    // a changed name counts once it came in order 0-3 twice in a row (dynamic PS, see group())
    char psNext_[8];
    std::string psLast_;        // the last name complete in order
    int psNextAddr_ = -1;       // segment expected next, -1 = wait for segment 0
    bool psConfirmed_ = false;  // a name came in order twice
    uint32_t rtSeen_ = 0;  // received 2-character units
    int rtAB_ = -1;
    long groups_ = 0;
    int piCand_ = -1, piCount_ = 0;
    float pwr_ = 1e-6f, lastBit_ = 0, amp_ = 1e-6f;
    bool haveMid_ = false;
    // recent offset word matches while searching (bit position, block type)
    static constexpr int kHits = 8;
    long hitPos_[kHits] = {};
    int hitType_[kHits] = {};
    int hitN_ = 0;
};
