// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

/**
 * Decoder for MFSK8, MFSK16, MFSK32 and MFSK64, a keyboard mode of radio amateurs which "Shortwave
 * Radiogram" also sends over broadcast stations, and for the pictures sent in it. One of 16 (MFSK8: 32)
 * tones at a time in Gray code, a convolutional code (K = 7, rate 1/2) with the bits of a symbol
 * spread over 30 (20) symbols, characters of 3 to 12 bits (IZ8BLY varicode).
 *
 * Path: baseband of [AudioBaseband]; every eighth of a symbol the power of all tones, a quarter of
 * their spacing apart. Where the strongest tone stands out most, averaged over the last symbols, are
 * clock and fine tuning. Which tone is the lowest nobody can see from outside: every place is decoded,
 * and how well the received bits fit the code tells the right one. The same figure is the squelch.
 *
 * A picture is announced in the text ("Pic:320x240C;") and follows at a fixed time as an FM signal,
 * 1 ms per point and colour, brightest at the highest tone. The baseband of the last seconds is kept,
 * as the announcement comes out of the decoder after the picture has begun.
 *
 * Own code; the code, varicode and the picture's timing after fldigi's source. Pure Java (no Android
 * classes) so it can be tested on a PC.
 */
public final class MfskDecoder extends AudioBaseband {
    private static final int PHASES = 8, FINE = 4;       // steps per symbol and per tone spacing
    private static final int POLY1 = 0x6d, POLY2 = 0x4f, STATES = 64;
    private static final int TRACE = 64;                 // bits the code's path is followed back
    private static final int WINDOW = 96;                // bits the squelch looks at, the one given out in their middle
    private static final int START = 2, END = 4;         // control characters round a transmission
    private static final int KEEP = 1 << 16;             // baseband kept: 10 s
    private static final int MAX_SIDE = 2048, MAX_POINTS = 1 << 21;

    /** Characters 0 to 255 as they are sent, in hexadecimal; every one ends in 00 and holds no 001. */
    private static final int[] VARICODE = {
        0x75C, 0x760, 0x768, 0x76C, 0x770, 0x774, 0x778, 0x77C, 0x0A8, 0x780, 0x7A0, 0x7A8, 0x7AC, 0x0AC, 0x7B0, 0x7B4,
        0x7B8, 0x7BC, 0x7C0, 0x7D0, 0x7D4, 0x7D8, 0x7DC, 0x7E0, 0x7E8, 0x7EC, 0x7F0, 0x7F4, 0x7F8, 0x7FC, 0x800, 0xA00,
        0x004, 0x1C0, 0x1FC, 0x2D8, 0x2A8, 0x2A0, 0x200, 0x1BC, 0x1F4, 0x1F0, 0x2B4, 0x1E0, 0x0A0, 0x1D8, 0x1D4, 0x1E8,
        0x0E0, 0x0F0, 0x140, 0x154, 0x174, 0x160, 0x16C, 0x1A0, 0x180, 0x1AC, 0x1EC, 0x1F8, 0x2C0, 0x1DC, 0x2BC, 0x1D0,
        0x280, 0x0BC, 0x100, 0x0D4, 0x0DC, 0x0B8, 0x0F8, 0x150, 0x158, 0x0C0, 0x1B4, 0x17C, 0x0F4, 0x0E8, 0x0FC, 0x0D0,
        0x0EC, 0x1B0, 0x0D8, 0x0B4, 0x0B0, 0x15C, 0x1A8, 0x168, 0x170, 0x178, 0x1B8, 0x2E8, 0x2D0, 0x2EC, 0x2D4, 0x2B0,
        0x2AC, 0x014, 0x060, 0x038, 0x034, 0x008, 0x050, 0x058, 0x030, 0x018, 0x080, 0x070, 0x02C, 0x040, 0x01C, 0x010,
        0x054, 0x078, 0x020, 0x028, 0x00C, 0x03C, 0x06C, 0x068, 0x074, 0x05C, 0x07C, 0x2DC, 0x2B8, 0x2E0, 0x2F0, 0xA80,
        0xAA0, 0xAA8, 0xAAC, 0xAB0, 0xAB4, 0xAB8, 0xABC, 0xAC0, 0xAD0, 0xAD4, 0xAD8, 0xADC, 0xAE0, 0xAE8, 0xAEC, 0xAF0,
        0xAF4, 0xAF8, 0xAFC, 0xB00, 0xB40, 0xB50, 0xB54, 0xB58, 0xB5C, 0xB60, 0xB68, 0xB6C, 0xB70, 0xB74, 0xB78, 0xB7C,
        0x2F4, 0x2F8, 0x2FC, 0x300, 0x340, 0x350, 0x354, 0x358, 0x35C, 0x360, 0x368, 0x36C, 0x370, 0x374, 0x378, 0x37C,
        0x380, 0x3A0, 0x3A8, 0x3AC, 0x3B0, 0x3B4, 0x3B8, 0x3BC, 0x3C0, 0x3D0, 0x3D4, 0x3D8, 0x3DC, 0x3E0, 0x3E8, 0x3EC,
        0x3F0, 0x3F4, 0x3F8, 0x3FC, 0x400, 0x500, 0x540, 0x550, 0x554, 0x558, 0x55C, 0x560, 0x568, 0x56C, 0x570, 0x574,
        0x578, 0x57C, 0x580, 0x5A0, 0x5A8, 0x5AC, 0x5B0, 0x5B4, 0x5B8, 0x5BC, 0x5C0, 0x5D0, 0x5D4, 0x5D8, 0x5DC, 0x5E0,
        0x5E8, 0x5EC, 0x5F0, 0x5F4, 0x5F8, 0x5FC, 0x600, 0x680, 0x6A0, 0x6A8, 0x6AC, 0x6B0, 0x6B4, 0x6B8, 0x6BC, 0x6C0,
        0x6D0, 0x6D4, 0x6D8, 0x6DC, 0x6E0, 0x6E8, 0x6EC, 0x6F0, 0x6F4, 0x6F8, 0x6FC, 0x700, 0x740, 0x750, 0x754, 0x758,
    };
    private static final short[] CHAR = new short[4096];
    /** Sent bits (first in bit 0) for the last seven bits of text. */
    private static final int[] CODE = new int[2 * STATES];

    static {
        java.util.Arrays.fill(CHAR, (short) -1);
        for (int i = 0; i < 256; i++) CHAR[VARICODE[i]] = (short) i;
        for (int i = 0; i < CODE.length; i++) CODE[i] = Integer.bitCount(i & POLY1) & 1 | (Integer.bitCount(i & POLY2) & 1) << 1;
    }

    /** A picture being received or finished; points not yet there are 0. */
    public static final class Picture {
        public final int width, height;
        public final boolean colour;
        public final int[] argb;
        int points;                                      // brightness values received
        boolean done;

        Picture(int width, int height, boolean colour) {
            this.width = width;
            this.height = height;
            this.colour = colour;
            argb = new int[width * height];
        }

        /** Lines received whole. */
        public int lines() {
            return points / (colour ? 3 : 1) / width;
        }

        /** Over: it came to its end or the signal was gone. */
        public boolean done() {
            return done;
        }

        void add(int v) {
            int line = width * (colour ? 3 : 1), row = points / line, in = points % line, at = row * width + in % width;
            argb[at] |= 0xFF000000 | (colour ? v << 16 - 8 * (in / width) : v * 0x10101);
            points++;
        }
    }

    private int baud, tones, bits, depth, reach, flush;
    private double spacing, symbol;                      // Hz; samples
    private int win, places, middle;                     // samples; places on the frequency grid; that of the lowest tone when tuned right
    private float[][] tabRe, tabIm;                      // [place][sample]: the tone's oscillator
    private float[] hRe, hIm;
    private int hPos;
    private double next;                                 // when the next step is due
    private long step, due;                              // steps so far, step of the next symbol
    private float[] power, usual;
    private float[][] clear;                             // [phase][fine place]: how far the strongest tone stands out
    private int phase, fine;                             // where that is most; [fine] counts on over whole tones
    private double noise, level;
    private Place[] tried;                               // the places the lowest tone may have
    private Place best;
    private boolean open;
    private long symbols;                                // symbols taken
    private final double[] ends = new double[1024], tuned = new double[1024];  // of the last ones: sample it ended with, Hz off the middle

    private final float[] keepRe = new float[KEEP], keepIm = new float[KEEP];
    StringBuilder to = out;                              // where the text goes
    private final StringBuilder tail = new StringBuilder();
    // picture
    private Picture picture, finished;
    private double picPos, picStep, picHz;               // next point, samples per point, Hz of brightness 128
    private float[] picLp;
    private double[] picRe, picIm;                       // filtered baseband of the last few samples
    private long picAt;                                  // filtered so far
    private double sumP, sumP2, sumRatio;
    private int sumN, blocks, heardPoints;
    private double heard;                                // when the signal was there last

    public MfskDecoder(double rate) {
        super(rate);
        configure(32);
    }

    /** MFSK8, 16, 32 or 64; starts afresh. */
    public void configure(int kind) {
        baud = kind;
        spacing = kind == 8 ? 7.8125 : kind == 16 ? 15.625 : kind == 32 ? 31.25 : 62.5;
        tones = kind == 8 ? 32 : 16;
        bits = kind == 8 ? 5 : 4;
        depth = kind == 8 ? 5 : 10;
        flush = kind == 64 ? 180 : 107;
        symbol = fs / spacing;
        win = (int) Math.round(symbol);
        reach = (int) Math.max(1, Math.round(65 / spacing));
        middle = (reach + 1) * FINE;
        places = 2 * middle + (tones - 1) * FINE + 1;
        tabRe = new float[places][win];
        tabIm = new float[places][win];
        for (int p = 0; p < places; p++) {
            double f = ((1 - tones) / 2.0 + (double) (p - middle) / FINE) * spacing;
            for (int i = 0; i < win; i++) {
                double a = -2 * Math.PI * f * i / fs;
                tabRe[p][i] = (float) (Math.cos(a) / win);
                tabIm[p][i] = (float) (Math.sin(a) / win);
            }
        }
        hRe = new float[2 * win];
        hIm = new float[2 * win];
        power = new float[places];
        // an odd number of bits: a pair may begin with the first or the second one
        int pairings = bits % 2 + 1;
        tried = new Place[(2 * reach + 1) * pairings];
        for (int i = 0; i < tried.length; i++) tried[i] = new Place(i / pairings - reach, i % pairings);
        endPicture();
        finished = null;
        resetSearch();
        restart();
    }

    /** One baseband sample of a front end shared with others. */
    void feed(double re, double im) {
        pos++;
        sample(re, im);
    }

    /** What came in until now belongs to another kind: no text from it; [sure]: nor while its remains let noise seem to fit. */
    void hold(boolean sure) {
        for (Place p : tried) p.held = Math.max(p.held, p.count + (sure ? TRACE + WINDOW : 0));
    }

    public int kind() {
        return baud;
    }

    void restart() {
        java.util.Arrays.fill(hRe, 0);
        java.util.Arrays.fill(hIm, 0);
        hPos = 0;
        next = pos + win;
        step = due = symbols = 0;
        usual = new float[places];
        clear = new float[PHASES][FINE];
        phase = fine = 0;
        noise = level = 0;
        open = false;
        for (Place p : tried) p.clear();
        best = tried[tried.length / 2];
        tail.setLength(0);
    }

    @Override
    public void setCenter(double hz) {
        super.setCenter(hz);
        if (tried != null) {
            endPicture();
            restart();
        }
    }

    /** How far off the signal is looked for, Hz either way. */
    public double searchHz() {
        return reach * spacing;
    }

    @Override
    void sample(double re, double im) {
        int k = (int) (pos & (KEEP - 1));
        keepRe[k] = (float) re;
        keepIm[k] = (float) im;
        if (picture != null) {
            picture();
            return;
        }
        hRe[hPos] = hRe[hPos + win] = (float) re;
        hIm[hPos] = hIm[hPos + win] = (float) im;
        if (++hPos == win) hPos = 0;
        if (pos < next) return;
        next += symbol / PHASES;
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
        clock();
        if (step >= due) symbol();
        step++;
    }

    /** Clock and fine tuning. A tone that stays (a carrier in the band) does not count. */
    private void clock() {
        float[] to = clear[(int) (step % PHASES)];
        for (int f = 0; f < FINE; f++) {
            float top = 0;
            for (int p = f; p < places; p += FINE) top = Math.max(top, power[p] - 2 * usual[p]);
            to[f] += (top - to[f]) * 0.06f;
        }
        for (int p = 0; p < places; p++) usual[p] += (power[p] - usual[p]) * (0.02f / PHASES);
        int at = Math.floorMod(fine, FINE);
        float now = clear[phase][at] * 1.03f;
        int bp = phase, bf = at;
        for (int p = 0; p < PHASES; p++)
            for (int f = 0; f < FINE; f++)
                if (clear[p][f] > now) {
                    now = clear[p][f];
                    bp = p;
                    bf = f;
                }
        due += Math.floorMod(bp - phase + PHASES / 2, PHASES) - PHASES / 2;
        phase = bp;
        fine += Math.floorMod(bf - at + FINE / 2, FINE) - FINE / 2;
        // drifted beyond a tone: the places tried move on when nothing is lost by it
        if (Math.abs(fine) > FINE || !open && (fine < -FINE / 2 || fine >= FINE / 2)) fine = Math.floorMod(fine + FINE / 2, FINE) - FINE / 2;
    }

    /** By how much of a step the clock is between the steps: how far a tone stands out falls evenly to both sides. */
    private double late() {
        float l = clear[(phase + PHASES - 1) % PHASES][Math.floorMod(fine, FINE)], m = clear[phase][Math.floorMod(fine, FINE)],
            r = clear[(phase + 1) % PHASES][Math.floorMod(fine, FINE)], d = m - Math.min(l, r);
        return d > 0 ? Math.max(-0.5, Math.min(0.5, 0.5 * (r - l) / d)) : 0;
    }

    private void symbol() {
        // called late when the clock has just moved back: the next one is on time again
        int off = (int) Math.floorMod(phase - step + PHASES / 2, (long) PHASES) - PHASES / 2;
        due = step + off + PHASES;
        int at = (int) (symbols & ends.length - 1);
        ends[at] = pos - 0.5 + (off + late()) * symbol / PHASES;
        tuned[at] = signalHz();
        for (Place p : tried) p.symbol();
        symbols++;
        Place top = best;
        for (Place p : tried) if (p.fit() > top.fit() + 0.02) top = p;
        if (top != best) {
            best = top;
            open = false;
        }
        boolean was = open;
        open = best.fit() > (open ? 0.93 : 0.95);                // noise: hardly ever above 0.92
        if (open && !was) best.begin();
        if (open) while (best.given < best.count - WINDOW / 2 && picture == null) best.give(best.given++);
        for (Place p : tried) p.given = Math.max(p.given, p.count - WINDOW / 2);
    }

    /** One place the lowest tone may have: its spreading undone, its code and text decoded. */
    private final class Place {
        final int offset, pairing;                       // tones off the middle; which bit of a symbol a pair begins with
        final float[][] spread;                          // [bit of the symbol][symbol]
        final float[] value = new float[bits], like = new float[tones];
        float[] metric = new float[STATES], old = new float[STATES];
        final long[] from = new long[256];               // per bit: the branch each state came by
        final float[] first = new float[256], second = new float[256];
        final long[] sent = new long[256];               // per bit: symbol it was sent in * 2 + its place there
        final byte[] text = new byte[256];
        final float[] agree = new float[256], all = new float[256];
        double sumAgree, sumAll;
        int counted;                                     // bits of the window in these sums
        float half;
        boolean haveHalf;
        int steps, last;                                 // pairs taken; the last seven bits decoded
        int count, given;                                // bits decoded, given out
        int shift;                                       // varicode register
        boolean begun;
        int mute, held;                                  // no text before this bit: after the end of a transmission, while another kind is received

        Place(int offset, int pairing) {
            this.offset = offset;
            this.pairing = pairing;
            spread = new float[bits][depth * (bits - 1) + 1];
        }

        void clear() {
            for (float[] s : spread) java.util.Arrays.fill(s, 0);
            java.util.Arrays.fill(metric, 0);
            java.util.Arrays.fill(agree, 0);
            java.util.Arrays.fill(all, 0);
            sumAgree = sumAll = counted = 0;
            haveHalf = pairing == 1;
            half = 0;
            count = given = steps = last = mute = held = 0;
            begin();
        }

        void symbol() {
            soft();
            int len = spread[0].length, now = (int) (symbols % len);
            for (int b = 0; b < bits; b++) {
                spread[b][now] = value[b];
                float v = spread[b][Math.floorMod(now - depth * (bits - 1 - b), len)];
                if (haveHalf && symbols >= (long) depth * (bits - 1)) pair(half, v, (symbols - (long) depth * (bits - 1)) * 2 + b / 2);
                half = v;
                haveHalf = !haveHalf;
            }
        }

        /** The bits of a symbol from the power of its tones, positive for 1: what a receiver without phase can know. */
        void soft() {
            int o = middle + fine + offset * FINE;
            float top = 0, sum = 0;
            for (int k = 0; k < tones; k++) {
                float p = at(o + k * FINE);
                sum += p;
                top = Math.max(top, p);
            }
            if (offset == best.offset && pairing == 0) {
                double n = (sum - top) / (tones - 1), g = noise == 0 ? 1 : 0.08;
                noise += (n - noise) * (n < noise * 0.3 ? Math.max(g, 0.3) : g);
                double l = top - n;
                level += (l - level) * (l < level * 0.2 ? Math.max(g, 0.3) : g);  // quick to see that the signal is gone
            }
            double scale = 2 * Math.sqrt(Math.max(level, 2 * noise)) / Math.max(noise * 1.1, 1e-20);
            for (int k = 0; k < tones; k++) {
                double x = scale * Math.sqrt(at(o + k * FINE));  // like: ln I0(x)
                like[k] = (float) (x < 2.2 ? x * x / 4 * (1 - x * x / 40) : x - 0.5 * Math.log(6.2832 * x) + 0.12 / x);
            }
            for (int b = 0; b < bits; b++) {
                double one = -1e9, zero = -1e9;
                for (int k = 0; k < tones; k++) {
                    int v = k ^ k >> 1;                   // the tones are numbered in Gray code
                    if ((v >> bits - 1 - b & 1) != 0) one = add(one, like[k]);
                    else zero = add(zero, like[k]);
                }
                value[b] = (float) Math.max(-10, Math.min(10, one - zero));
            }
        }

        private float at(int p) {
            return p >= 0 && p < places ? power[p] : (float) noise;
        }

        private double add(double a, double b) {
            double m = Math.max(a, b), d = Math.abs(a - b);
            return d > 8 ? m : m + Math.log1p(Math.exp(-d));
        }

        /** Two bits as sent: one step of the Viterbi decoder. */
        void pair(float a, float b, long when) {
            float[] t = old;
            old = metric;
            metric = t;
            long came = 0;
            float top = Float.NEGATIVE_INFINITY;
            int state = 0;
            for (int s = 0; s < STATES; s++) {
                int c0 = CODE[s], c1 = CODE[s + STATES];
                float m0 = old[s >> 1] + ((c0 & 1) != 0 ? a : -a) + ((c0 & 2) != 0 ? b : -b);
                float m1 = old[s + STATES >> 1] + ((c1 & 1) != 0 ? a : -a) + ((c1 & 2) != 0 ? b : -b);
                if (m1 > m0) came |= 1L << s;
                metric[s] = Math.max(m0, m1);
                if (metric[s] > top) {
                    top = metric[s];
                    state = s;
                }
            }
            for (int s = 0; s < STATES; s++) metric[s] -= top;
            int i = steps & 255;
            from[i] = came;
            first[i] = a;
            second[i] = b;
            sent[i] = when;
            if (steps++ < TRACE) return;
            for (int k = 0; k < TRACE; k++) state = (state | (int) (from[i - k & 255] >>> state & 1) << 6) >> 1;
            int j = i - TRACE & 255, bit = state & 1, n = count & 255, gone = n - WINDOW & 255;
            last = (last << 1 | bit) & 127;
            int c = CODE[last];
            float x = first[j], y = second[j];
            if (count >= WINDOW) {
                sumAgree -= agree[gone];
                sumAll -= all[gone];
                if (all[gone] > 0) counted--;
            }
            agree[n] = ((c & 1) != 0 ? x : -x) + ((c & 2) != 0 ? y : -y);
            all[n] = Math.abs(x) + Math.abs(y);
            // the same bits again and again fit always: zeros before the text, a carrier
            if ((last & 31) == last >> 2) agree[n] = all[n] = 0;
            else if (all[n] > 0) counted++;
            sumAgree += agree[n];
            sumAll += all[n];
            text[n] = (byte) bit;
            count++;                                      // bit number [n] belongs to the pair of the same number
        }

        /** How well the bits fit the code: 1 when no error had to be mended; less while there are few of them. */
        double fit() {
            return counted < WINDOW / 4 || sumAll < 1e-3 ? 0 : sumAgree / sumAll - 0.05 * (1 - (double) counted / WINDOW);
        }

        void begin() {
            shift = 1;
            begun = false;
        }

        void give(int n) {
            shift = (shift << 1 | text[n & 255]) & 0xFFFFF;
            if ((shift & 7) != 1) return;
            int v = shift >> 1;
            shift = 1;
            // only a character whose beginning was seen counts
            if (begun && v < CHAR.length && CHAR[v] > 0) {
                int c = CHAR[v];
                if (c == START) mute = held = 0;
                // what comes after the end of a transmission is noise that still fits a little
                else if (c == END) mute = n + 2 * WINDOW;
                else if (n >= mute && n >= held) character(c, sent[n & 255]);
            }
            begun = true;
        }
    }

    private void character(int c, long when) {
        if (c == 8) {
            if (to.length() > 0) to.setLength(to.length() - 1);
            return;
        }
        if (c != 10 && c < 32 || c >= 127 && c < 160) return;  // lines end with LF; CR stands round the text only
        to.append((char) c);
        tail.append((char) c);
        if (tail.length() > 40) tail.delete(0, tail.length() - 40);
        if (c == ';') announced(when);
    }

    // ------------------------------------------------------------------ pictures

    private static final java.util.regex.Pattern HEADER = java.util.regex.Pattern.compile("Pic:(\\d{1,4})x(\\d{1,4})(C)?(p[248])?;$");

    /** "Pic:320x240C;" or, with fewer samples to a point, "Pic:320x240Cp4;": [when] is where the bit after the ";" was sent. */
    private void announced(long when) {
        java.util.regex.Matcher m = HEADER.matcher(tail);
        if (baud == 8 || !m.find()) return;
        int w = Integer.parseInt(m.group(1)), h = Integer.parseInt(m.group(2)), samples = m.group(4) == null ? 8 : m.group(4).charAt(1) - '0';
        boolean colour = m.group(3) != null;
        tail.setLength(0);
        if (w == 0 || h == 0 || w > MAX_SIDE || h > MAX_SIDE || w * h > MAX_POINTS) return;
        // that bit and [flush] zeros fill whole symbols, then come 44 ms of the lowest tone
        long s = when >> 1;
        // Clock and tuning as they were while the tones still changed: the zeros are one steady tone and tell
        // no clock. The last bits of the text are spread over [depth] * (bits - 1) symbols from there on.
        long to = Math.min(symbols - 1, s + depth * (bits - 1L)), from = Math.max(Math.max(0, symbols - ends.length), to - 24);
        if (from > to) return;
        double[] end = new double[(int) (to - from) + 1], hz = new double[end.length];
        for (int i = 0; i < end.length; i++) {
            int k = (int) (from + i & ends.length - 1);
            end[i] = ends[k] + (s - from - i) * symbol;
            hz[i] = tuned[k];
        }
        java.util.Arrays.sort(end);
        java.util.Arrays.sort(hz);
        double start = end[end.length / 2] + 1 + (((when & 1) + 1 + flush) / 2 - 1) * symbol + 0.044 * fs;
        if (pos - start > KEEP - 4 * win) return;
        picHz = hz[hz.length / 2];
        picture = new Picture(w, h, colour);
        finished = null;
        picPos = start;
        picStep = samples / 8000.0 * fs;
        double cut = ((tones - 1) / 2.0 + 2) * spacing;
        int taps = (int) Math.round(1.6 * fs / cut) * 2 + 1;
        picLp = new float[taps];
        double sum = 0;
        for (int i = 0; i < taps; i++) {
            int k = i - taps / 2;
            double v = (0.54 - 0.46 * Math.cos(2 * Math.PI * (i + 0.5) / taps)) * (k == 0 ? 2 * cut / fs : Math.sin(2 * Math.PI * cut / fs * k) / (Math.PI * k));
            picLp[i] = (float) v;
            sum += v;
        }
        for (int i = 0; i < taps; i++) picLp[i] /= (float) sum;
        picRe = new double[64];
        picIm = new double[64];
        picAt = (long) Math.floor(start) - 2;
        sumP = sumP2 = sumRatio = 0;
        sumN = blocks = heardPoints = 0;
        heard = pos;
    }

    private void picture() {
        while (picture != null && picAt + picLp.length / 2 < pos) {
            picAt++;
            double re = 0, im = 0;
            for (int i = 0; i < picLp.length; i++) {
                int k = (int) (picAt + i - picLp.length / 2 & KEEP - 1);
                re += picLp[i] * keepRe[k];
                im += picLp[i] * keepIm[k];
            }
            picRe[(int) (picAt & 63)] = re;
            picIm[(int) (picAt & 63)] = im;
            steady(re * re + im * im);
            while (picture != null && picPos + picStep <= picAt - 2) point();
        }
    }

    /** One point: how far the phase turns on between its samples. */
    private void point() {
        double re = 0, im = 0;
        long a = (long) Math.ceil(picPos), b = Math.max(a + 1, (long) Math.ceil(picPos + picStep));
        for (long n = a; n < b; n++) {
            int i = (int) (n & 63), j = (int) (n + 1 & 63);  // a point's tone turns the phase up to the next sample
            re += picRe[i] * picRe[j] + picIm[i] * picIm[j];
            im += picRe[i] * picIm[j] - picIm[i] * picRe[j];
        }
        double hz = Math.atan2(im, re) * fs / (2 * Math.PI) - picHz;
        picture.add((int) Math.max(0, Math.min(255, Math.round(128 + 256 * hz / ((tones - 1) * spacing)))));
        picPos += picStep;
        if (picture.points < picture.width * picture.height * (picture.colour ? 3 : 1)) return;
        // text follows at once, in the clock and tuning of before
        double end = picPos, off = picHz, n = noise, l = level;
        Place place = best;
        endPicture();
        best = place;
        noise = n;
        level = l;
        fine = (int) Math.round((off / spacing - place.offset) * FINE);
        clear[0][Math.floorMod(fine, FINE)] = (float) l;
        next = end + symbol - 1;
        // what has come in since (a small picture is over before its announcement is decoded)
        long now = pos;
        for (pos = (long) Math.ceil(end); pos <= now; pos++) sample(keepRe[(int) (pos & KEEP - 1)], keepIm[(int) (pos & KEEP - 1)]);
        pos = now;
    }

    /** An FM signal keeps its strength, noise does not: some 15 s after the signal has gone the picture is over and ends there. */
    private void steady(double p) {
        sumP += p;
        sumP2 += p * p;
        if (++sumN < 0.1 * fs) return;
        sumRatio += sumP2 * sumN / Math.max(sumP * sumP, 1e-30) - 1;
        sumP = sumP2 = 0;
        sumN = 0;
        if (++blocks < 50) return;
        if (sumRatio / blocks < 0.85) {
            heard = pos;
            heardPoints = picture.points;
        }
        blocks = 0;
        sumRatio = 0;
        if (pos - heard > 12 * fs) {
            picture.points = heardPoints;
            endPicture();
        }
    }

    /** Ends the picture being received, if there is one; the text goes on. */
    public void endPicture() {
        if (picture == null) return;
        picture.done = true;
        finished = picture;
        picture = null;
        restart();
    }

    /** The picture being received, or null. */
    public Picture livePicture() {
        return picture;
    }

    /** A picture that has ended since the last call, or null. */
    public Picture takePicture() {
        Picture p = finished;
        finished = null;
        return p;
    }

    // ------------------------------------------------------------------ results

    @Override
    void searched() {}                                    // the code itself tells where the signal is

    /** Whether text is let through. */
    public boolean open() {
        return open && best.count >= best.held;
    }

    /** How well the bits fit the code, 0..1. */
    public float quality() {
        return (float) Math.max(0, Math.min(1, (best.fit() - 0.9) / 0.1));
    }

    double fit() {
        return best.fit();
    }

    /** The same without the discount for bits that say little. */
    double agreement() {
        return best.sumAll < 1e-3 ? 0 : best.sumAgree / best.sumAll;
    }

    /** How far the signal is off the middle, Hz. */
    public double signalHz() {
        if (picture != null) return picHz;
        int f = Math.floorMod(fine, FINE);
        double l = clear[phase][(f + FINE - 1) % FINE], m = clear[phase][f], r = clear[phase][(f + 1) % FINE], d = l - 2 * m + r;
        double part = d < 0 ? Math.max(-0.5, Math.min(0.5, 0.5 * (l - r) / d)) : 0;
        return (best.offset + (fine + part) / FINE) * spacing;
    }

    /** From the lowest to the highest tone, Hz. */
    public double bandwidth() {
        return (tones - 1) * spacing;
    }
}
