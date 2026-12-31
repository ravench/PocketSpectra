// SPDX-License-Identifier: GPL-2.0-or-later
// Speech synthesis with mbelib -> 8 kHz audio: AMBE+2 (3600x2450) frames of DMR/dPMR/NXDN and System
// Fusion V/D mode 1, D-STAR's AMBE (3600x2400), System Fusion's V/D mode 2 (AMBE+2 2450 without the
// codec's FEC) and Voice FR as well as NXDN's full rate (EFR), both IMBE 7200x4400. One object per
// speaker: the codec keeps state.
// Level control, 8 -> 48 kHz and the playout buffer are in voice_out.h (tested on the host).
// Only built into the app (PS_WITH_MBE); the host tests check the frames, not the codec.
#pragma once
#include <cstdint>
#include <memory>
#include <vector>

struct mbe_parameters;

class DmrVoice {
public:
    DmrVoice();
    ~DmrVoice();
    void reset();
    // one 72-bit frame in mbelib's 4x24 layout -> 160 samples at 8 kHz (mbelib's float scale)
    void frame(const char fr[4][24], float pcm8k[160]);
    // D-STAR: one 72-bit AMBE frame in mbelib's 4x24 layout -> 160 samples
    void dstar(const char fr[4][24], float pcm8k[160]);
    // System Fusion V/D mode 2: the 49 bits; repaired = triples corrected (more than 3: the last sound is repeated)
    void ambeData(const char d[49], int repaired, float pcm8k[160]);
    // System Fusion Voice FR and NXDN EFR: one 144-bit IMBE frame in mbelib's 8x23 layout -> 160 samples
    void imbe(const char fr[8][23], float pcm8k[160]);

private:
    std::unique_ptr<mbe_parameters> cur_, prev_, enh_;
};
