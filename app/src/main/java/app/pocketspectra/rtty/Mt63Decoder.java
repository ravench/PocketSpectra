// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

/**
 * Decoder for MT63, the keyboard mode of radio amateurs by Pawel Jalocha, SP9VRC, that spreads every
 * character over the whole signal and over seconds: 64 carriers side by side, each keyed by whether its
 * phase turns from one symbol to the next. A character is one of 64 Walsh functions or its opposite
 * (7 bits), one bit of it on every carrier, and the bits go out over 32 symbols (short interleave) or
 * 64 (long). 500, 1000 and 2000 Hz wide it sends 5, 10 and 20 symbols, and so characters, a second.
 *
 * Path: baseband of [AudioBaseband] at 8 kHz; eight times a symbol a spectrum in the window the symbols
 * are sent with, in steps of an eighth of the carriers' spacing. Nothing on air marks where a symbol
 * begins or how far off the signal is: every combination is decoded, and how clearly the Walsh
 * functions stand out, averaged over [WINDOW] characters, tells the right one. The same figure is the
 * squelch. What is left of the tuning error shows in twice the phase, common to all carriers.
 *
 * Own code; signal format, interleave and symbol shape after fldigi (GPL-3.0-or-later, SP9VRC and W1HKJ).
 * Pure Java (no Android classes) so it can be tested on a PC.
 */
public final class Mt63Decoder extends AudioBaseband {
    /** Audio frequency of the middle of the signal: all of 2000 Hz fits into the receiver's audio. */
    public static final double AUDIO_CENTER = 1500;
    /** Width of the tuning display, Hz. */
    public static final double DISPLAY_SPAN = 2600;

    private static final int FS = 8000;
    private static final int CARRIERS = 64, STEPS = 8, FINE = 8;   // steps per symbol and per carrier spacing
    private static final int REACH = 8;                            // carriers looked at either way
    private static final int OFFSETS = 2 * REACH * FINE + 1;
    private static final int BINS = (CARRIERS - 1) * FINE + OFFSETS;
    private static final int ROWS = 64;                            // symbols kept: the longest interleave
    private static final int WINDOW = 17, HALF = WINDOW / 2;       // characters averaged; the middle one is given out
    /** The symbol shape as a sum of cosines, 0 in the middle; it lasts 4 periods of the carriers' spacing. */
    private static final double[] SHAPE = {0.2487825, 0.416434, 0.210799, 0.045966, 0.034483, 0.043677, 0.010955, -0.004581, -0.005125, -0.001095, 0.000101, -0.000407};

    // Figure of a place where nothing is: 2.6, and 2.9 for the best of all places (at most 3.1 in 2000 s); without noise a signal reaches 8
    private static final float NOISE = 2.6f;
    private static final float OPEN = NOISE + 0.7f, CLOSE = NOISE + 0.5f;
    private static final float HALF_OPEN = NOISE + 0.25f;          // the characters before and those after, each alone

    private int bandwidth;
    private double spacing;
    private int length;                                  // symbols the interleave spreads a character over
    private final int[] age = new int[CARRIERS];         // symbols after the first that the bit of a carrier goes out
    private int win, hop;                                // samples of the window and of an eighth of a symbol
    private float[] shape;
    // resampling to 8 kHz
    private double when;
    private final double[] xRe = new double[4], xIm = new double[4];
    private float[] hRe, hIm;
    private int hPos, wait;
    private double[] fRe, fIm;
    private long step;                                   // eighths of a symbol so far
    private final float[][] specRe = new float[STEPS][BINS], specIm = new float[STEPS][BINS];
    private final float[][] turnRe = new float[STEPS][BINS], turnIm = new float[STEPS][BINS];  // change of phase, over the power
    private final float[] level = new float[BINS];
    private final float[] rotRe = new float[BINS], rotIm = new float[BINS];
    private final float[][] twiceRe = new float[STEPS][OFFSETS], twiceIm = new float[STEPS][OFFSETS];
    private final byte[][][] soft = new byte[STEPS][OFFSETS][ROWS * CARRIERS];
    private final float[][][] fit = new float[STEPS][OFFSETS][WINDOW];
    private final byte[][][] chars = new byte[STEPS][OFFSETS][WINDOW];
    private final float[] walsh = new float[CARRIERS];
    private final float[] comb = new float[OFFSETS];     // power on the carriers' places
    private int found;                                   // the best character of the last [decode]
    private long printed;
    private int bestStep, bestOffset;
    private float best;
    private boolean open, escape, lastNewline;
    // UTF-8 sequence under way
    private int first, more, value;

    public Mt63Decoder(double rate) {
        super(rate, FS, 1350, DISPLAY_SPAN);
        super.setCenter(AUDIO_CENTER);
        configure(1000, true);
    }

    /** Bandwidth 500, 1000 or 2000 Hz; long or short interleave; starts afresh. */
    public void configure(int bandwidth, boolean longInterleave) {
        this.bandwidth = bandwidth;
        spacing = bandwidth / (double) CARRIERS;
        length = longInterleave ? 64 : 32;
        for (int i = 0, p = 0; i < CARRIERS; i++) {
            age[i] = (length - p) % length;
            p = (p + (longInterleave ? i + 1 : 4 + i % 4)) % length;
        }
        win = (int) (4 * FS / spacing);
        hop = FS * 100 / bandwidth / STEPS;              // a symbol is 100/bandwidth seconds long
        shape = new float[win];
        for (int i = 0; i < win; i++) {
            double v = SHAPE[0];
            for (int k = 1; k < SHAPE.length; k++) v += SHAPE[k] * Math.cos(2 * Math.PI * k * (i - win / 2) / win);
            shape[i] = (float) v;
        }
        hRe = new float[2 * win];
        hIm = new float[2 * win];
        fRe = new double[2 * win];
        fIm = new double[2 * win];
        for (int b = 0; b < BINS; b++) {
            double a = -2 * Math.PI * bin(b) * hop * STEPS / (2 * win);
            rotRe[b] = (float) Math.cos(a);
            rotIm[b] = (float) Math.sin(a);
        }
        resetSearch();
        restart();
    }

    /** Place [b] on the frequency grid as a bin of the transform: the lowest carrier is half the bandwidth below the middle. */
    private static int bin(int b) {
        return b - (CARRIERS / 2 + REACH) * FINE;
    }

    private void restart() {
        java.util.Arrays.fill(hRe, 0);
        java.util.Arrays.fill(hIm, 0);
        hPos = 0;
        when = 0;
        wait = hop;
        step = printed = 0;
        java.util.Arrays.fill(level, 0);
        for (int p = 0; p < STEPS; p++) {
            java.util.Arrays.fill(specRe[p], 0);
            java.util.Arrays.fill(specIm[p], 0);
            java.util.Arrays.fill(turnRe[p], 0);
            java.util.Arrays.fill(turnIm[p], 0);
            java.util.Arrays.fill(twiceRe[p], 0);
            java.util.Arrays.fill(twiceIm[p], 0);
            for (byte[] s : soft[p]) java.util.Arrays.fill(s, (byte) 0);
            for (float[] f : fit[p]) java.util.Arrays.fill(f, NOISE);
        }
        best = 0;
        open = escape = lastNewline = false;
        more = 0;
        bestStep = 0;
        bestOffset = OFFSETS / 2;
    }

    @Override
    public void setCenter(double hz) {
        super.setCenter(hz);
        restart();
    }

    /** How far off the signal is looked for, Hz either way. */
    public double searchHz() {
        return REACH * spacing;
    }

    @Override
    void sample(double re, double im) {
        if (fs == FS) {
            resampled(re, im);
            return;
        }
        for (int i = 0; i < 3; i++) {
            xRe[i] = xRe[i + 1];
            xIm[i] = xIm[i + 1];
        }
        xRe[3] = re;
        xIm[3] = im;
        for (; when < 1; when += fs / FS) resampled(cubic(xRe, when), cubic(xIm, when));
        when -= 1;
    }

    /** Between the two middle ones of four samples. */
    private static double cubic(double[] x, double t) {
        return -t * (t - 1) * (t - 2) / 6 * x[0] + (t + 1) * (t - 1) * (t - 2) / 2 * x[1]
            - (t + 1) * t * (t - 2) / 2 * x[2] + (t + 1) * t * (t - 1) / 6 * x[3];
    }

    private void resampled(double re, double im) {
        hRe[hPos] = hRe[hPos + win] = (float) re;
        hIm[hPos] = hIm[hPos + win] = (float) im;
        if (++hPos == win) hPos = 0;
        if (--wait > 0) return;
        wait = hop;
        int p = (int) (step % STEPS);
        phases(p);
        symbol(p, (int) (step / STEPS % ROWS), (int) (step / STEPS % WINDOW));
        if (p == STEPS - 1) choose();
        long due = (step - printed + STEPS / 2) / STEPS;
        if (p == bestStep && due > 0) {
            // two when the best place moved past its turn in between
            if (due > 1) give((int) (step / STEPS - 1 + WINDOW) % WINDOW);
            give((int) (step / STEPS % WINDOW));
        }
        step++;
    }

    /** Spectrum of the last window, and how the phase of every place changed over a symbol. */
    private void phases(int p) {
        for (int i = 0; i < win; i++) {
            fRe[i] = hRe[hPos + i] * shape[i];
            fIm[i] = hIm[hPos + i] * shape[i];
        }
        java.util.Arrays.fill(fRe, win, 2 * win, 0);
        java.util.Arrays.fill(fIm, win, 2 * win, 0);
        fft(fRe, fIm);
        float a = Math.max(1f / (step + 1), 1f / (12 * STEPS));   // about a dozen symbols
        float[] oldRe = specRe[p], oldIm = specIm[p], tRe = turnRe[p], tIm = turnIm[p];
        for (int b = 0; b < BINS; b++) {
            int k = bin(b) & (2 * win - 1);
            float re = (float) fRe[k], im = (float) fIm[k];
            level[b] += (re * re + im * im - level[b]) * a;
            float dRe = re * oldRe[b] + im * oldIm[b], dIm = im * oldRe[b] - re * oldIm[b];
            float g = level[b] > 0 ? 1 / level[b] : 0;
            tRe[b] = (dRe * rotRe[b] - dIm * rotIm[b]) * g;
            tIm[b] = (dRe * rotIm[b] + dIm * rotRe[b]) * g;
            oldRe[b] = re;
            oldIm[b] = im;
        }
    }

    /** The symbol that ends here and the character it completes, at every offset. */
    private void symbol(int p, int row, int slot) {
        int early = (p + STEPS / 2) % STEPS;             // every second carrier runs half a symbol ahead of the others
        for (int o = 0; o < OFFSETS; o++) {
            float c2 = 0, s2 = 0;
            for (int i = 0; i < CARRIERS; i++) {
                int q = (i & 1) == 0 ? early : p, b = o + i * FINE;
                float re = turnRe[q][b], im = turnIm[q][b], m = re * re + im * im;
                float g = m > 1 ? 1 / m : 1;             // a crash of static counts no more than a symbol
                c2 += (re * re - im * im) * g;
                s2 += 2 * re * im * g;
            }
            twiceRe[p][o] += (c2 - twiceRe[p][o]) / 16;
            twiceIm[p][o] += (s2 - twiceIm[p][o]) / 16;
            // beyond an eighth of a turn either way another offset is the right one
            double off = Math.max(-Math.PI / 4, Math.min(Math.PI / 4, Math.atan2(twiceIm[p][o], twiceRe[p][o]) / 2));
            float cs = (float) Math.cos(off) * 100, sn = (float) Math.sin(off) * 100;
            byte[] to = soft[p][o];
            for (int i = 0; i < CARRIERS; i++) {
                int q = (i & 1) == 0 ? early : p, b = o + i * FINE;
                to[row * CARRIERS + i] = (byte) Math.max(-127, Math.min(127, turnRe[q][b] * cs + turnIm[q][b] * sn));
            }
            fit[p][o][slot] = decode(to, row);
            chars[p][o][slot] = (byte) found;
        }
    }

    /** The character whose last bits came with symbol [row]; returns how clearly it stands out. */
    private float decode(byte[] s, int row) {
        int start = row - (length - 1) + ROWS;
        float power = 0;
        for (int i = 0; i < CARRIERS; i++) {
            float v = s[(start + age[i]) % ROWS * CARRIERS + i];
            power += v * v;
            walsh[i] = v;
        }
        for (int d = 1; d < CARRIERS; d *= 2)
            for (int p = 0; p < CARRIERS; p += 2 * d)
                for (int i = p; i < p + d; i++) {
                    float a = walsh[i], b = walsh[i + d];
                    walsh[i] = b + a;
                    walsh[i + d] = b - a;
                }
        int at = 0;
        for (int i = 1; i < CARRIERS; i++) if (Math.abs(walsh[i]) > Math.abs(walsh[at])) at = i;
        found = walsh[at] > 0 ? at + CARRIERS : at;
        return power > 0 ? (float) (Math.abs(walsh[at]) / Math.sqrt(power)) : NOISE;
    }

    /**
     * Once a symbol: the place where the characters stand out most. Half the symbol rate off (2.6 places)
     * every phase is turned over, and a strong signal reads as clearly there, each character as its
     * opposite (code + 64). Two things tell them apart: the power lies evenly to both sides of the
     * carriers' true places, and text turned over is full of characters nobody writes ([odd]).
     */
    private void choose() {
        for (int o = 0; o < OFFSETS; o++) {
            comb[o] = 0;
            for (int i = 0; i < CARRIERS; i++) comb[o] += level[o + i * FINE];
        }
        float top = 0;
        int before = bestOffset, stepBefore = bestStep;
        for (int o = 0; o < OFFSETS; o++) {
            // the comb repeats every FINE places: at the edges it goes on from the other side
            float least = Float.MAX_VALUE, all = 0, uneven = 0;
            for (int k = -3; k <= 4; k++) least = Math.min(least, comb(o + k));
            for (int k = 1; k <= 3; k++) {
                all += comb(o + k) + comb(o - k) - 2 * least;
                uneven += Math.abs(comb(o + k) - comb(o - k));
            }
            all += comb[o] - least;
            float even = all > 0 ? 1 - 0.5f * uneven / all : 1;
            if (Math.abs(o - before) <= 1) even *= 1.1f;     // a signal stays where it is
            for (int p = 0; p < STEPS; p++) {
                float m = 0;
                for (int i = 0; i < WINDOW; i++) m += odd(chars[p][o][i]) ? NOISE : fit[p][o][i];
                float score = (m / WINDOW - NOISE) * even * (p == stepBefore ? 1.05f : 1);
                if (score > top) {
                    top = score;
                    best = m / WINDOW;
                    bestStep = p;
                    bestOffset = o;
                }
            }
        }
        if (top == 0) best = 0;
    }

    private float comb(int o) {
        return comb[o < 0 ? o + FINE : o >= OFFSETS ? o - FINE : o];
    }

    /** Control characters without a use here, "@" and "`": what idling, capitals and spaces turn into. */
    private static boolean odd(int c) {
        return c == '@' || c == '`' || c < 32 && c != 0 && c != 8 && c != 10 && c != 13;
    }

    /** Gives out the middle one of the last characters at the best place. */
    private void give(int slot) {
        printed = step;
        open = best > (open ? CLOSE : OPEN);
        float[] f = fit[bestStep][bestOffset];
        float before = 0, after = 0;
        int middle = slot - HALF + WINDOW;
        for (int i = 1; i <= HALF; i++) {
            after += f[(middle + i) % WINDOW];
            before += f[(middle - i) % WINDOW];
        }
        middle %= WINDOW;
        // the characters on both sides must stand out too, or the station was not there yet or just went off
        // where one side is much clearer than the other the station just began or ended, and half a character is noise
        float least = NOISE + 0.1f * (best - NOISE) + 0.6f * Math.abs(after - before) / HALF;
        if (open && Math.min(before, after) / HALF > HALF_OPEN && f[middle] > least) character(chars[bestStep][bestOffset][middle]);
    }

    private void character(int c) {
        if (c == 127) {                                  // the next character is one of the upper half
            escape = true;
            return;
        }
        if (escape) c += 128;
        else if (c < 8) return;
        escape = false;
        // fldigi sends UTF-8, older programs Latin-1
        if (more > 0) {
            if (c >= 128 && c < 192) {
                value = value << 6 | c & 63;
                if (--more == 0) print(value);
                return;
            }
            more = 0;
            print(first);
        }
        if (c >= 0xC2 && c < 0xF0) {
            first = c;
            more = c < 0xE0 ? 1 : 2;
            value = c & (c < 0xE0 ? 31 : 15);
        } else print(c);
    }

    private void print(int c) {
        if (c == 8) {
            if (out.length() > 0) out.setLength(out.length() - 1);
            return;
        }
        if (c == 13) c = 10;
        boolean second = c == 10 && lastNewline;         // CR LF: one new line
        lastNewline = c == 10 && !second;
        if (second || c != 10 && c < 32 || c >= 127 && c < 160) return;
        out.append((char) c);
    }

    @Override
    void searched() {}                                   // the characters themselves tell where the signal is

    /** In dB over the quietest tenth: the signal may fill most of the display. */
    @Override
    public void spectrum(float[] dst) {
        spectrum(dst, quantile(span / 2, 0.1));
    }

    /** How clearly the characters stand out, 0..1. */
    public float quality() {
        return Math.max(0, Math.min(1, (best - NOISE) / (8 - NOISE)));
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
        double turns = Math.atan2(twiceIm[bestStep][bestOffset], twiceRe[bestStep][bestOffset]) / (4 * Math.PI);
        return (bestOffset - OFFSETS / 2) * spacing / FINE + turns * bandwidth / 100;
    }

    public int bandwidth() {
        return bandwidth;
    }
}
