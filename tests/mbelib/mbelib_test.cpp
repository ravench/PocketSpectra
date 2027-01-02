// mbelib host test (the AMBE+2 speech synthesis of DMR and dPMR, third_party/mbelib, local patch in
// docs/THIRD_PARTY.md): two frames in a row with the lowest pitch (b0 = 119, L = 56 harmonics).
// The spectral amplitudes of the frame before are interpolated at l * L(prev) / L(cur); for l = L
// that is index 56 with weight 0 for the next one, index 57, which is past the end of log2Ml[57].
// In the struct the next float is PHIl[0]: set to NaN here, the result must stay finite. The same
// read happens when the factor L(prev) / L(cur) rounds l = L to just above 56 (weight not 0 but a
// rounding error), and in the AMBE decoder of D-STAR and the IMBE decoder of System Fusion Voice FR:
// random frames through every decoder the app uses (as noise on the air gives them). Built with
// AddressSanitizer and UndefinedBehaviorSanitizer by run_all.sh, which stop at the first bad read.
// Last, the Hamming code of the IMBE frame: every single error has to be put right.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <random>
extern "C" {
#include "mbelib.h"
}

int main() {
    int fails = 0;
    mbe_parms cur, prev, enh;
    mbe_initMbeParms(&cur, &prev, &enh);
    char d[49];
    memset(d, 0, sizeof d);
    // b0 = 119 = 1110111: bits 0..3 and 37..39 of the 49 data bits
    const int b0[7] = {1, 1, 1, 0, 1, 1, 1};
    for (int i = 0; i < 4; i++) d[i] = (char)b0[i];
    for (int i = 0; i < 3; i++) d[37 + i] = (char)b0[4 + i];
    prev.L = 56;
    for (int l = 0; l < 57; l++) prev.log2Ml[l] = 1.f;
    prev.PHIl[0] = NAN;  // the float after log2Ml[56]
    int r = mbe_decodeAmbe2450Parms(d, &cur, &prev);
    bool finite = true;
    for (int l = 1; l <= cur.L; l++) finite &= std::isfinite(cur.log2Ml[l]) && std::isfinite(cur.Ml[l]);
    bool ok = r == 0 && cur.L == 56 && finite;
    printf("   %s lowest pitch twice: L = %d, spectral amplitudes %s\n", ok ? "OK  " : "FAIL", cur.L, finite ? "finite" : "not finite (read past log2Ml)");
    fails += !ok;
    // random frames: DMR/dPMR/NXDN and YSF V/D mode 1 (AMBE+2 frame), YSF V/D mode 2 (its 49 bits),
    // D-STAR (AMBE 3600x2400), YSF Voice FR (IMBE 7200x4400)
    std::mt19937 rng(1);
    static const char* kinds[4] = {"AMBE+2 3600x2450", "AMBE+2 2450 (49 Bits)", "AMBE 3600x2400", "IMBE 7200x4400"};
    for (int kind = 0; kind < 4; kind++) {
        mbe_initMbeParms(&cur, &prev, &enh);
        int notFinite = 0;
        const int n = 20000;
        for (int i = 0; i < n; i++) {
            float pcm[160];
            int errs = 0, errs2 = 0;
            char es[64], ad[49], id[88], a[4][24], m[8][23];
            for (auto& row : a) for (auto& b : row) b = (char)(rng() & 1);
            for (auto& row : m) for (auto& b : row) b = (char)(rng() & 1);
            for (auto& b : ad) b = (char)(rng() & 1);
            if (kind == 0) mbe_processAmbe3600x2450Framef(pcm, &errs, &errs2, es, a, ad, &cur, &prev, &enh, 3);
            else if (kind == 1) { errs2 = (int)(rng() % 28); mbe_processAmbe2450Dataf(pcm, &errs, &errs2, es, ad, &cur, &prev, &enh, 3); }
            else if (kind == 2) mbe_processAmbe3600x2400Framef(pcm, &errs, &errs2, es, a, ad, &cur, &prev, &enh, 3);
            else mbe_processImbe7200x4400Framef(pcm, &errs, &errs2, es, m, id, &cur, &prev, &enh, 3);
            for (float v : pcm) if (!std::isfinite(v)) { notFinite++; break; }
        }
        printf("   %s %d Zufallsrahmen %s: %d nicht endlich\n", notFinite ? "FAIL" : "OK  ", n, kinds[kind], notFinite);
        fails += notFinite != 0;
    }
    // Hamming(15,11) of IMBE 7200x4400: every single error of every code word is put right
    {
        int words = 0, wrong = 0;
        for (int v = 0; v < 32768; v++) {
            char w[15], o[15];
            for (int k = 0; k < 15; k++) w[k] = (char)(v >> k & 1);
            if (mbe_hamming1511(w, o) != 0) continue;
            words++;
            for (int p = 0; p < 15; p++) {
                char e[15];
                std::copy(w, w + 15, e);
                e[p] ^= 1;
                mbe_hamming1511(e, o);
                if (!std::equal(w, w + 15, o)) wrong++;
            }
        }
        const bool good = words == 2048 && !wrong;
        printf("   %s Hamming(15,11): %d code words, %d of %d single errors not put right\n", good ? "OK  " : "FAIL", words, wrong, words * 15);
        fails += !good;
    }
    // Hamming(15,11) of IMBE 7200x4400: every single error of every code word is put right
    {
        int words = 0, wrong = 0;
        for (int v = 0; v < 32768; v++) {
            char w[15], o[15];
            for (int k = 0; k < 15; k++) w[k] = (char)(v >> k & 1);
            if (mbe_hamming1511(w, o) != 0) continue;
            words++;
            for (int p = 0; p < 15; p++) {
                char e[15];
                std::copy(w, w + 15, e);
                e[p] ^= 1;
                mbe_hamming1511(e, o);
                if (!std::equal(w, w + 15, o)) wrong++;
            }
        }
        if (words != 2048 || wrong) { printf("hamming1511: %d words, %d wrong\n", words, wrong); fails++; }
    }
    printf(fails ? "MBELIB TEST FAILED (%d)\n" : "mbelib: all checks passed\n", fails);
    return fails ? 1 : 0;
}
