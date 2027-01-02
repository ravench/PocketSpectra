// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

/**
 * Common front end of the text decoders (RTTY, NAVTEX, PSK31, Olivia, Hell, MFSK, DominoEX, MT63): SSB audio at any sample rate, the
 * signal around [#center()] Hz. Mixes the centre to 0 Hz, lowpass, decimates to about 6 kHz (MT63 8 kHz) and hands
 * each baseband sample to [#sample]. A smoothed spectrum, which stays put while the mixer follows the
 * signal, serves the frequency search ([#searched]) and the tuning display.
 */
public abstract class AudioBaseband {
    /** Default audio frequency of the middle of the signal. */
    public static final double CENTER = 1000;
    /** Tuning display: SPEC_BINS values from CENTER - SPEC_SPAN/2 to CENTER + SPEC_SPAN/2. */
    public static final int SPEC_BINS = 120;
    public static final double SPEC_SPAN = 1800;

    static final int FFT = 1024;                 // about 5.9 Hz per bin at 6 kHz

    final double rate;
    final double fs;                             // sample rate after decimation
    final double span;                           // width of the tuning display, Hz
    private final int dec;
    double center = CENTER;
    double afc;                                  // Hz, mixer runs at center + afc
    long pos;                                    // sample count after decimation

    // mixer and decimating lowpass
    private double mixRe = 1, mixIm = 0, mixStepRe, mixStepIm;
    private final float[] lp;
    private final float[] hRe, hIm;
    private int hPos, decCount, renorm;
    // spectrum of the baseband derotated by the mixer correction
    private double deRe = 1, deIm = 0, deStepRe = 1, deStepIm = 0;
    private final double[] fftRe = new double[FFT], fftIm = new double[FFT], win = new double[FFT];
    private final double[] bbRe = new double[FFT], bbIm = new double[FFT];
    private final double[] power = new double[FFT];
    private int bbPos, bbCount;
    int spectra;                                 // spectra averaged since the last reset

    final StringBuilder out = new StringBuilder();

    AudioBaseband(double rate) {
        this(rate, 6000, 1100, SPEC_SPAN);
    }

    /** At least [least] samples a second after the decimation, passing +-[pass] Hz; [span]: width of the tuning display. */
    AudioBaseband(double rate, double least, double pass, double span) {
        this.rate = rate;
        this.span = span;
        dec = Math.max(1, (int) Math.floor(rate / least));
        fs = rate / dec;
        // lowpass at [pass] before decimation (Blackman windowed sinc)
        int taps = (int) Math.round(rate / 500) | 1;
        lp = new float[taps];
        double fc = pass / rate, sum = 0;
        for (int i = 0; i < taps; i++) {
            int k = i - taps / 2;
            double w = 0.42 - 0.5 * Math.cos(2 * Math.PI * i / (taps - 1)) + 0.08 * Math.cos(4 * Math.PI * i / (taps - 1));
            double h = k == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * k) / (Math.PI * k);
            lp[i] = (float) (h * w);
            sum += h * w;
        }
        for (int i = 0; i < taps; i++) lp[i] /= (float) sum;
        hRe = new float[taps * 2];
        hIm = new float[taps * 2];
        for (int i = 0; i < FFT; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / FFT);
        setMixer();
    }

    /** One baseband sample at fs; [#pos] counts them. */
    abstract void sample(double re, double im);

    /** A new averaged spectrum is there. */
    abstract void searched();

    /** Audio frequency of the middle of the signal (default CENTER); resets the frequency search. */
    public void setCenter(double hz) {
        center = hz;
        afc = 0;
        setMixer();
    }

    public double center() {
        return center;
    }

    /** Forgets spectrum and mixer correction. */
    final void resetSearch() {
        java.util.Arrays.fill(power, 0);
        spectra = 0;
        afc = 0;
        setMixer();
    }

    final void setMixer() {
        double w = -2 * Math.PI * (center + afc) / rate;
        mixStepRe = Math.cos(w);
        mixStepIm = Math.sin(w);
        deStepRe = Math.cos(2 * Math.PI * afc / fs);
        deStepIm = Math.sin(2 * Math.PI * afc / fs);
    }

    public final void process(float[] x, int off, int len) {
        final int taps = lp.length;
        for (int i = off; i < off + len; i++) {
            float a = x[i];
            float re = (float) (a * mixRe), im = (float) (a * mixIm);
            double r = mixRe * mixStepRe - mixIm * mixStepIm;
            mixIm = mixRe * mixStepIm + mixIm * mixStepRe;
            mixRe = r;
            if (++renorm == 4096) {
                renorm = 0;
                double g = 1 / Math.hypot(mixRe, mixIm);
                mixRe *= g;
                mixIm *= g;
            }
            // history twice over so the filter reads one contiguous run
            hRe[hPos] = hRe[hPos + taps] = re;
            hIm[hPos] = hIm[hPos + taps] = im;
            if (++hPos == taps) hPos = 0;
            if (++decCount < dec) continue;
            decCount = 0;
            double yr = 0, yi = 0;
            for (int k = 0; k < taps; k++) {
                yr += lp[k] * hRe[hPos + k];
                yi += lp[k] * hIm[hPos + k];
            }
            baseband(yr, yi);
        }
    }

    private void baseband(double re, double im) {
        pos++;
        // spectrum input: undo the mixer correction so the spectrum stays put while afc moves
        double dr = deRe * deStepRe - deIm * deStepIm;
        deIm = deRe * deStepIm + deIm * deStepRe;
        deRe = dr;
        if ((pos & 1023) == 0) {
            double g = 1 / Math.hypot(deRe, deIm);
            deRe *= g;
            deIm *= g;
        }
        bbRe[bbPos] = re * deRe - im * deIm;
        bbIm[bbPos] = re * deIm + im * deRe;
        bbPos = (bbPos + 1) & (FFT - 1);
        if (++bbCount == FFT / 2) {
            bbCount = 0;
            for (int i = 0; i < FFT; i++) {
                int k = (bbPos + i) & (FFT - 1);
                fftRe[i] = bbRe[k] * win[i];
                fftIm[i] = bbIm[k] * win[i];
            }
            fft(fftRe, fftIm);
            double a = spectra < 8 ? 1.0 / (spectra + 1) : 0.12;  // about 1.5 s
            spectra++;
            for (int i = 0; i < FFT; i++) power[i] += (fftRe[i] * fftRe[i] + fftIm[i] * fftIm[i] - power[i]) * a;
            searched();
        }
        sample(re, im);
    }

    final double powerAt(int k) {
        return power[k & (FFT - 1)];
    }

    /** Sum of the power within +-half bins of frequency f (Hz from the centre). */
    final double band(double f, int half) {
        int c = (int) Math.round(f / (fs / FFT));
        double s = 0;
        for (int k = c - half; k <= c + half; k++) s += powerAt(k);
        return s;
    }

    /** Frequency of the strongest bin near f, refined between bins. */
    final double peak(double f, int half) {
        double binHz = fs / FFT;
        int c = (int) Math.round(f / binHz), b = c;
        for (int k = c - half; k <= c + half; k++) if (powerAt(k) > powerAt(b)) b = k;
        double l = powerAt(b - 1), m = powerAt(b), r = powerAt(b + 1);
        double d = l - 2 * m + r;
        double frac = d < 0 ? 0.5 * (l - r) / d : 0;
        return (b + Math.max(-0.5, Math.min(0.5, frac))) * binHz;
    }

    final double median(double span) {
        return quantile(span, 0.5);
    }

    /** Power that the share [q] of the bins within +-span stays below. */
    final double quantile(double span, double q) {
        int k = (int) Math.ceil(span / (fs / FFT));
        double[] v = new double[2 * k + 1];
        for (int i = -k; i <= k; i++) v[i + k] = powerAt(i);
        java.util.Arrays.sort(v);
        return v[(int) (q * 2 * k)];
    }

    /** In-place radix-2 FFT. */
    static void fft(double[] re, double[] im) {
        int len = re.length;
        for (int i = 1, j = 0; i < len; i++) {
            int bit = len >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int size = 2; size <= len; size <<= 1) {
            double ang = -2 * Math.PI / size, wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < len; i += size) {
                double cr = 1, ci = 0;
                for (int k = 0; k < size / 2; k++) {
                    int p = i + k, q = p + size / 2;
                    double xr = re[q] * cr - im[q] * ci, xi = re[q] * ci + im[q] * cr;
                    re[q] = re[p] - xr; im[q] = im[p] - xi;
                    re[p] += xr; im[p] += xi;
                    double t = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = t;
                }
            }
        }
    }

    // ------------------------------------------------------------------ results

    /** Text decoded since the last call. */
    public final String takeText() {
        String s = out.toString();
        out.setLength(0);
        return s;
    }

    /** Mixer correction found by the frequency search, Hz. */
    public final double offsetHz() {
        return afc;
    }

    /** Tuning display: SPEC_BINS values in dB over the median, from center - span/2 upwards. */
    public void spectrum(float[] dst) {
        spectrum(dst, median(span / 2));
    }

    final void spectrum(float[] dst, double noise) {
        double binHz = fs / FFT, floor = Math.max(noise, 1e-20);
        for (int i = 0; i < SPEC_BINS; i++) {
            double f0 = -span / 2 + i * span / SPEC_BINS;
            int k0 = (int) Math.floor(f0 / binHz), k1 = (int) Math.floor((f0 + span / SPEC_BINS) / binHz);
            double p = 0;
            for (int k = k0; k <= Math.max(k0, k1); k++) p = Math.max(p, powerAt(k));
            dst[i] = p > 0 ? (float) (10 * Math.log10(p / floor)) : 0f;
        }
    }
}
