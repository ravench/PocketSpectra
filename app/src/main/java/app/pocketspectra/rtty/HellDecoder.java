// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

import java.io.ByteArrayOutputStream;

/**
 * Hellschreiber: letters sent as pictures. A character is scanned column by column, bottom to top,
 * 14 half dots each (no stroke is shorter than two of them), at a fixed column rate; nothing marks
 * where a column or a line begins. The columns are therefore printed twice, one copy above the
 * other: whatever the phase, one of the two is whole. Black is a keyed tone (Feld-Hell and its
 * slower and faster kin) or, in the FSK modes, the lower of two tones.
 *
 * Out come columns of ROWS bytes, first sent first, 0 (white) to 255 (black). Unless [#setSquelch] is
 * off, columns come only while a signal stands out of the noise, with the last seconds before it.
 */
public final class HellDecoder extends AudioBaseband {
    /** Samples per column handed out: two for each half dot. */
    public static final int ROWS = 28;

    /** Column rates and, for the FSK modes, the usual shift (0: keyed tone). */
    public enum Mode {
        FELD(17.5, 0), SLOW(17.5 / 8, 0), X5(87.5, 0), FSK105(17.5, 55), FSK245(17.5, 245), HELL80(35, 300);

        public final double columns, shift;

        Mode(double columns, double shift) {
            this.columns = columns;
            this.shift = shift;
        }
    }

    private static final double BEFORE = 3, AFTER = 4;   // seconds printed around a signal

    private Mode mode = Mode.FELD;
    private boolean inverted, squelch = true;

    private double[] pre = {1};                          // FSK: the filter in front of the discriminator
    private double[] dot;                                // average over a dot
    private final double[] re = new double[RING], im = new double[RING];     // what is averaged
    private final double[] zRe = new double[RING], zIm = new double[RING];   // baseband, FSK only
    private static final int RING = 4096;
    private double lastRe, lastIm;
    private double nextRow, rowStep;
    private double peak, low, high;                      // levels: keyed tone; lower and upper frequency

    private final byte[] column = new byte[ROWS];
    private int row;
    private byte[][] waiting;                            // the last columns while nothing is printed
    private int waitPos, waitCount;
    private double silent;                               // seconds since the signal was last there
    private boolean printing, signal;
    private double strength;
    private final ByteArrayOutputStream columns = new ByteArrayOutputStream();

    public HellDecoder(double rate) {
        super(rate);
        configure(Mode.FELD, false);
    }

    /** Mode and polarity ([inverted]: the upper tone is black, or white is keyed); starts afresh. */
    public void configure(Mode mode, boolean inverted) {
        this.mode = mode;
        this.inverted = inverted;
        double half = 1 / (14 * mode.columns);           // seconds per half dot
        dot = hann(half * (mode.shift > 0 ? 2.2 : 3));
        if (mode.shift > 0) pre = hann(1 / (mode.shift / 2 + 0.25 / half));
        rowStep = fs / (mode.columns * ROWS);
        nextRow = pos + rowStep;
        row = 0;
        peak = 0;
        low = -mode.shift / 2;
        high = mode.shift / 2;
        waiting = new byte[(int) Math.ceil(BEFORE * mode.columns)][];
        waitPos = waitCount = 0;
        silent = 1e9;
        printing = signal = false;
        resetSearch();
    }

    /** Whether columns come only while there is a signal (default), or always. */
    public void setSquelch(boolean on) {
        squelch = on;
    }

    private double[] hann(double seconds) {
        int n = Math.max(1, Math.min(RING / 2, (int) Math.round(seconds * fs)));
        double[] w = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) sum += w[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / n);
        for (int i = 0; i < n; i++) w[i] /= sum;
        return w;
    }

    private static double at(double[] ring, double[] w, long end) {
        double s = 0;
        for (int i = 0; i < w.length; i++) s += w[i] * ring[(int) (end - i) & (RING - 1)];
        return s;
    }

    @Override
    void sample(double r, double i) {
        int k = (int) pos & (RING - 1);
        if (mode.shift > 0) {
            zRe[k] = r;
            zIm[k] = i;
            double a = at(zRe, pre, pos), b = at(zIm, pre, pos);
            // step of the phase, weighted with the power: noise in the gaps counts little
            re[k] = a * lastRe + b * lastIm;
            im[k] = b * lastRe - a * lastIm;
            lastRe = a;
            lastIm = b;
        } else {
            re[k] = r;
            im[k] = i;
        }
        if (pos < nextRow) return;
        nextRow += rowStep;
        double x = at(re, dot, pos), y = at(im, dot, pos);
        double ink = mode.shift > 0 ? tone(Math.atan2(y, x) * fs / (2 * Math.PI)) : keyed(Math.hypot(x, y));
        if (inverted) ink = 1 - ink;
        column[row] = (byte) Math.round(255 * Math.max(0, Math.min(1, ink)));
        if (++row == ROWS) {
            row = 0;
            column();
        }
    }

    /** Blackness of a keyed tone: its strength over the strongest of the last seconds. */
    private double keyed(double a) {
        if (a > peak) peak += 0.5 * (a - peak);
        else peak *= 1 - 0.4 / (mode.columns * ROWS);    // 2.5 s
        return peak > 0 ? a / peak * 1.1 - 0.05 : 0;
    }

    /** Blackness of a frequency between the two tones; they follow the signal, as tuning and shift vary. */
    private double tone(double f) {
        double s = mode.shift, slow = 0.7 / (mode.columns * ROWS);
        f = Math.max(-1.2 * s, Math.min(1.2 * s, f));
        low += (f < low ? 0.2 : slow) * (f - low);
        high += (f > high ? 0.2 : slow) * (f - high);
        double mid = (low + high) / 2, half = Math.max(high - low, 0.45 * s) / 2 * 0.9;
        return 0.5 - 0.5 * (f - mid) / half;
    }

    private void column() {
        silent = signal ? 0 : silent + 1 / mode.columns;
        boolean on = !squelch || silent < AFTER;
        if (on && !printing) {
            for (int i = waitCount; i > 0; i--) columns.write(waiting[(waitPos - i + waiting.length) % waiting.length], 0, ROWS);
            waitCount = 0;
        }
        printing = on;
        if (on) {
            columns.write(column, 0, ROWS);
        } else {
            waiting[waitPos] = column.clone();
            waitPos = (waitPos + 1) % waiting.length;
            waitCount = Math.min(waitCount + 1, waiting.length);
        }
    }

    /**
     * A keyed tone always leaves a line at its own frequency, far over the noise long before the
     * letters can be read; the FSK modes raise the noise over their whole width.
     */
    @Override
    void searched() {
        if (spectra < 4) {
            signal = false;
            return;
        }
        // the noise next to the signal: the receiver's filter falls off towards its edges
        double bin = fs / FFT;
        if (mode.shift > 0) {
            int n = (int) Math.round((mode.shift / 2 + 3.5 * mode.columns) / bin);
            int wide = n + (int) (300 / bin);
            double in = band(0, n), beside = (band(0, wide) - in) / (2 * (wide - n));
            strength = in / (2 * n + 1) / Math.max(beside, 1e-20);
            signal = strength > (signal ? 1.65 : 1.9);
            return;
        }
        double f = peak(0, (int) Math.round(50 / bin));
        strength = powerAt((int) Math.round(f / bin)) / Math.max(median(400), 1e-20);
        signal = strength > (signal ? 4.5 : 6);
        if (signal && Math.abs(f - afc) > 8) {
            afc = f;
            setMixer();
        }
    }

    /** Columns since the last call, ROWS bytes each, first sent (lowest) row first. */
    public byte[] takeColumns() {
        byte[] b = columns.toByteArray();
        columns.reset();
        return b;
    }

    /** Whether a signal stands out of the noise. */
    public boolean signal() {
        return signal;
    }

    /** How far, as a power ratio (tests). */
    public double strength() {
        return strength;
    }
}
