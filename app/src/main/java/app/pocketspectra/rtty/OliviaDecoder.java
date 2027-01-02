// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

/**
 * Decoder for Olivia, the keyboard mode of radio amateurs by Pawel Jalocha, SP9VRC, for weak and
 * disturbed signals, and for its faster relative Contestia. One of 4 to 64 tones at a time, spaced as
 * far as the symbols are fast; the bits of 64 symbols (Contestia 32) make one character per bit of a
 * symbol, each as a Walsh function: 7 bits (6) of text in 64 (32) sent ones.
 *
 * Path: baseband of [AudioBaseband]; every quarter symbol the power of all tones, a quarter of their
 * spacing apart, in a window of two symbols (the shape they are sent with). Nothing on air marks where
 * a block begins, how the clock runs or how far off the signal is: every combination is decoded, and
 * how clearly the Walsh functions stand out, averaged over the last blocks, tells the right one. The
 * same figure is the squelch.
 *
 * Own code after "The Draft Specification For The Olivia HF Transmission System" (ARRL) and, for
 * Contestia and the order of the bits, the description in fldigi's source. Pure Java (no Android
 * classes) so it can be tested on a PC.
 */
public final class OliviaDecoder extends AudioBaseband {
    private static final long OLIVIA_CODE = 0xE257E6D0291574ECL, CONTESTIA_CODE = 0xEDB88320L;
    private static final int PHASES = 4, FINE = 4;       // steps per symbol and per tone spacing
    private static final double AVERAGE = 0.35;          // weight of the newest block

    private boolean contestia;
    private int tones, bits, block;
    private double bandwidth, spacing;
    private int win;                                     // window in samples: two symbols
    private int offsets, places;                         // frequencies tried; places on the frequency grid
    private float[][] tabRe, tabIm;                      // [place][sample]: window times the tone's oscillator
    private float[] hRe, hIm;
    private int hPos;
    private double next;
    private long step;                                   // quarter symbols so far
    private double[] power;
    private float[][][] soft;                            // [phase][offset][symbol of the block * bits + bit]
    private float[][][] fit;                             // [phase][offset][symbol the block ended with]
    private float[][][] newest;                          // the same of that block alone
    private byte[][][][] chars;                          // the characters of that block
    private float[] walsh, vote;
    private boolean[][] flip;                            // [character][symbol]: scrambling
    private long printed;                                // step of the last block given out
    private int bestPhase, bestOffset, bestSlot;
    private float best;
    private boolean open, escape, lastNewline;

    public OliviaDecoder(double rate) {
        super(rate);
        configure(32, 1000, false);
    }

    /** Number of tones (4 to 64), bandwidth in Hz (125 to 1000), Contestia instead of Olivia; starts afresh. */
    public void configure(int tones, double bandwidth, boolean contestia) {
        this.tones = tones;
        this.bandwidth = bandwidth;
        this.contestia = contestia;
        bits = 31 - Integer.numberOfLeadingZeros(tones);
        block = contestia ? 32 : 64;
        spacing = bandwidth / tones;
        double symbol = fs / spacing;
        win = (int) Math.round(2 * symbol);
        int reach = (int) Math.round(searchHz() / spacing * FINE);
        offsets = 2 * reach + 1;
        places = (tones - 1) * FINE + offsets;
        tabRe = new float[places][win];
        tabIm = new float[places][win];
        for (int p = 0; p < places; p++) {
            double f = ((1 - tones) / 2.0 + (double) (p - reach) / FINE) * spacing;
            for (int i = 0; i < win; i++) {
                double w = (1 - Math.cos(2 * Math.PI * (i + 0.5) / win)) / win, a = -2 * Math.PI * f * i / fs;
                tabRe[p][i] = (float) (w * Math.cos(a));
                tabIm[p][i] = (float) (w * Math.sin(a));
            }
        }
        flip = new boolean[bits][block];
        for (int c = 0; c < bits; c++)
            for (int t = 0; t < block; t++)
                flip[c][t] = ((contestia ? CONTESTIA_CODE : OLIVIA_CODE) >>> ((c * (contestia ? 5 : 13) + t) & (block - 1)) & 1) != 0;
        hRe = new float[2 * win];
        hIm = new float[2 * win];
        power = new double[places];
        walsh = new float[block];
        vote = new float[bits];
        resetSearch();
        restart();
    }

    private void restart() {
        hPos = 0;
        next = pos + win;
        step = 0;
        soft = new float[PHASES][offsets][block * bits];
        fit = new float[PHASES][offsets][block];
        newest = new float[PHASES][offsets][block];
        for (float[][] p : fit) for (float[] o : p) java.util.Arrays.fill(o, noise());
        chars = new byte[PHASES][offsets][block][bits];
        printed = 0;
        best = 0;
        open = escape = lastNewline = false;
        bestPhase = bestSlot = 0;
        bestOffset = offsets / 2;
    }

    @Override
    public void setCenter(double hz) {
        super.setCenter(hz);
        if (tabRe != null) restart();
    }

    /** How far off the signal is looked for, Hz either way. */
    public double searchHz() {
        return Math.max(spacing, Math.min(8 * spacing, 100));
    }

    @Override
    void sample(double re, double im) {
        hRe[hPos] = hRe[hPos + win] = (float) re;
        hIm[hPos] = hIm[hPos + win] = (float) im;
        if (++hPos == win) hPos = 0;
        if (pos < next) return;
        next += fs / spacing / PHASES;
        for (int p = 0; p < places; p++) {
            float[] c = tabRe[p], s = tabIm[p];
            float yr = 0, yi = 0;
            for (int i = 0; i < win; i++) {
                float a = hRe[hPos + i], b = hIm[hPos + i];
                yr += a * c[i] - b * s[i];
                yi += a * s[i] + b * c[i];
            }
            power[p] = yr * yr + yi * yi;
        }
        symbol((int) (step % PHASES), (int) (step / PHASES % block));
        step++;
    }

    private void symbol(int phase, int slot) {
        for (int o = 0; o < offsets; o++) {
            votes(o);
            System.arraycopy(vote, 0, soft[phase][o], slot * bits, bits);
            float m = decode(soft[phase][o], slot, chars[phase][o][slot]);
            newest[phase][o][slot] = m;
            fit[phase][o][slot] += (m - fit[phase][o][slot]) * (float) AVERAGE;
        }
        if (phase != PHASES - 1) return;
        // half a block after the best one ended nothing better can come any more: it is given out
        float top = 0;
        for (int p = 0; p < PHASES; p++)
            for (int o = 0; o < offsets; o++)
                for (int t = 0; t < block; t++)
                    if (fit[p][o][t] > top) {
                        top = fit[p][o][t];
                        bestPhase = p;
                        bestOffset = o;
                        bestSlot = t;
                    }
        best = top;
        if ((slot - bestSlot + block) % block != block / 2 || step - printed < (long) PHASES * block * 3 / 4) return;
        open = best > (open ? closeAt() : openAt());
        // the block itself must stand out a little too, or the station just went off
        if (open && newest[bestPhase][bestOffset][bestSlot] > noise() + 0.9f / (float) Math.sqrt(bits)) {
            printed = step;
            for (byte c : chars[bestPhase][bestOffset][bestSlot]) character(c);
        }
    }

    /** What the tones at offset [o] say about the bits of one symbol: positive for 0. */
    private void votes(int o) {
        double all = 0;
        java.util.Arrays.fill(vote, 0);
        for (int k = 0; k < tones; k++) {
            double e = power[o + k * FINE];
            e *= e;
            all += e;
            int v = k;                                    // the tones are numbered in Gray code
            v ^= v >> 4;
            v ^= v >> 2;
            v ^= v >> 1;
            for (int b = 0; b < bits; b++) vote[b] += (float) ((v >> b & 1) == 0 ? e : -e);
        }
        if (all > 0) for (int b = 0; b < bits; b++) vote[b] /= (float) all;
    }

    /** The block that ended with symbol [last]; returns how clearly its characters stand out. */
    private float decode(float[] s, int last, byte[] to) {
        double sum = 0;
        for (int c = 0; c < bits; c++) {
            double level = 0;
            for (int t = 0; t < block; t++) {
                float v = s[(last + 1 + t) % block * bits + (c + t) % bits];
                level += v * v;
                walsh[t] = flip[c][t] ? -v : v;
            }
            for (int d = 1; d < block; d *= 2)
                for (int p = 0; p < block; p += 2 * d)
                    for (int i = p; i < p + d; i++) {
                        float a = walsh[i], b = walsh[i + d];
                        walsh[i] = b + a;
                        walsh[i + d] = b - a;
                    }
            int at = 0;
            for (int t = 1; t < block; t++) if (Math.abs(walsh[t]) > Math.abs(walsh[at])) at = t;
            to[c] = (byte) (walsh[at] < 0 ? at + block : at);
            sum += level > 0 ? Math.abs(walsh[at]) / Math.sqrt(level) : noise();
        }
        return (float) (sum / bits);
    }

    /** Figure of a place where nothing is; without noise a signal reaches 8 (Contestia 5.7). */
    private float noise() {
        return contestia ? 2.55f : 2.9f;
    }

    // The best of all places reached 3.45 with 4 tones and 3.1 with 32 in hours of noise (Contestia 3.36
    // and 2.9); the figure of more characters at once swings less.
    private float openAt() {
        return noise() + (contestia ? 1.3f : 1.1f) / (float) Math.sqrt(bits);
    }

    private float closeAt() {
        return openAt() - 0.1f;
    }

    private void character(int c) {
        c &= 127;
        if (contestia) {
            if (c == 0) return;
            c = c == 59 ? ' ' : c == 60 ? '\n' : c == 61 ? 8 : c + 32;
        } else if (c == 127) {                            // the next character is one of the upper half (Latin-1)
            escape = true;
            return;
        } else if (escape) {
            c += 128;
        }
        escape = false;
        if (c == 8) {
            if (out.length() > 0) out.setLength(out.length() - 1);
            return;
        }
        if (c == 13) c = 10;
        boolean second = c == 10 && lastNewline;          // CR LF: one new line
        if (c != 0) lastNewline = c == 10 && !second;
        if (second || c != 10 && c < 32 || c >= 127 && c < 160) return;
        out.append((char) c);
    }

    @Override
    void searched() {}                                    // the blocks themselves tell where the signal is

    /** How clearly the characters stand out, 0..1. */
    public float quality() {
        double noise = noise();
        return (float) Math.max(0, Math.min(1, (best - noise) / (Math.sqrt(block) - noise)));
    }

    /** Whether text is let through. */
    public boolean open() {
        return open;
    }

    /** Best figure of all places, for the tests. */
    float best() {
        return best;
    }

    /** How far the signal is off the middle, Hz. */
    public double signalHz() {
        return (bestOffset - offsets / 2) * spacing / FINE;
    }

    public double bandwidth() {
        return bandwidth;
    }
}
