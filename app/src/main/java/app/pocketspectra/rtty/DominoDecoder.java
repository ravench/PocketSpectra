// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

import java.util.Arrays;

/**
 * Decoder for DominoEX, a keyboard mode of radio amateurs by Murray Greenman, ZL1BPU, and Con Wassilieff,
 * ZL2AFP, and for Thor by Dave Freese, W1HKJ, the same signal with error correction. One of 18 tones at a
 * time; what counts is the step from one tone to the next (IFK+): 2 to 17 tones up, around the end, for
 * the 4 bits of a symbol. The same tone never comes twice running, so a symbol's echo does no harm, and
 * being off tune by a few tones neither.
 *
 * DominoEX sends a character as 1 to 3 symbols. Thor sends the characters as bits (the Varicode of the
 * MFSK modes) through a convolutional code of rate 1/2 and an interleaver; DominoEX has the same as an
 * option (after MultiPSK). A second alphabet carries a text shown apart, usually call sign and locator,
 * while the operator does not type.
 *
 * Path: baseband of [AudioBaseband]; eight times a symbol the power of all tones in a window of one symbol,
 * a quarter of the tone width apart. Clock and frequency are those whose strongest tone stands out most over
 * some symbols, before and after the one decided, so the first characters are read too. The likelihood of
 * every tone gives that of every step, and from it soft bits for the Viterbi decoder. A carrier in the
 * signal is told by staying from one symbol to the next, and left out.
 *
 * Own code after the description of DominoEX by ZL1BPU and fldigi's source for the alphabets, Thor and the
 * order of the bits. Pure Java (no Android classes) so it can be tested on a PC.
 */
public final class DominoDecoder extends AudioBaseband {
    public enum Family { DOMINO, DOMINO_FEC, THOR }

    /** The speeds: symbols per second, tone spacing in symbol rates, depth of the interleaver, length of the code. */
    public enum Mode {
        DOMINO_MICRO(Family.DOMINO, "Micro", 2, 1, 0, 0),
        DOMINO_4(Family.DOMINO, "4", 8000 / 2048.0, 2, 0, 0),
        DOMINO_5(Family.DOMINO, "5", 11025 / 2048.0, 2, 0, 0),
        DOMINO_8(Family.DOMINO, "8", 8000 / 1024.0, 2, 0, 0),
        DOMINO_11(Family.DOMINO, "11", 11025 / 1024.0, 1, 0, 0),
        DOMINO_16(Family.DOMINO, "16", 8000 / 512.0, 1, 0, 0),
        DOMINO_22(Family.DOMINO, "22", 11025 / 512.0, 1, 0, 0),
        DOMINO_44(Family.DOMINO, "44", 11025 / 256.0, 2, 0, 0),
        DOMINO_88(Family.DOMINO, "88", 11025 / 128.0, 1, 0, 0),
        FEC_MICRO(DOMINO_MICRO), FEC_4(DOMINO_4), FEC_5(DOMINO_5), FEC_8(DOMINO_8), FEC_11(DOMINO_11),
        FEC_16(DOMINO_16), FEC_22(DOMINO_22), FEC_44(DOMINO_44), FEC_88(DOMINO_88),
        THOR_MICRO(Family.THOR, "Micro", 2, 1, 4, 7),
        THOR_4(Family.THOR, "4", 8000 / 2048.0, 2, 10, 7),
        THOR_5(Family.THOR, "5", 11025 / 2048.0, 2, 10, 7),
        THOR_8(Family.THOR, "8", 8000 / 1024.0, 2, 10, 7),
        THOR_11(Family.THOR, "11", 11025 / 1024.0, 1, 10, 7),
        THOR_16(Family.THOR, "16", 8000 / 512.0, 1, 10, 7),
        THOR_22(Family.THOR, "22", 11025 / 512.0, 1, 10, 7),
        THOR_25X4(Family.THOR, "25x4", 25, 4, 50, 15),
        THOR_50X1(Family.THOR, "50x1", 50, 1, 50, 15),
        THOR_50X2(Family.THOR, "50x2", 50, 2, 50, 15),
        THOR_100(Family.THOR, "100", 100, 1, 50, 15);

        public final Family family;
        public final String speed;
        public final double baud;
        final int spread, depth, constraint;

        Mode(Family family, String speed, double baud, int spread, int depth, int constraint) {
            this.family = family;
            this.speed = speed;
            this.baud = baud;
            this.spread = spread;
            this.depth = depth;
            this.constraint = constraint;
        }

        /** The same with MultiPSK's error correction. */
        Mode(Mode m) {
            this(Family.DOMINO_FEC, m.speed, m.baud, m.spread, 4, 7);
        }

        /** Width of the 18 tones, Hz. */
        public double bandwidth() {
            return TONES * baud * spread;
        }
    }

    static final int TONES = 18;
    private static final int PHASES = 8;                  // steps per symbol
    private static final int PER_BAUD = 4;                // frequencies per symbol rate
    private static final int BESIDE = 2;                  // tones looked at beyond either end

    private Mode mode;
    private double spacing;
    private int fine, reach, offsets, places;             // frequency grid: steps per tone spacing, offsets tried
    private int win, span;                                // window in samples; symbols looked ahead
    private float[][] tabRe, tabIm;
    private float[] hRe, hIm;
    private int hPos;
    private double next;
    // the last steps
    private int ring;
    private long step;
    private float[][] hist, raw;                          // power of all places, carriers taken out; as measured
    private byte[][] loudest;                             // [step][offset]: strongest tone
    private float[][] stand;                              // how much it stands out
    private float[][] fit;                                // the same averaged over span symbols of that phase
    private float[] stay;                                 // power that stays from one symbol to the next
    private double top, level;                            // averages of the strongest and of the mean power
    private float[] recordFit;                            // [symbol]: best fit of that time, its phase and offset
    private int[] recordPhase, recordOffset;
    private float[] slow;                                 // [offset]: fit over a long time, for the display
    private long last;                                    // step of the last symbol decided
    private boolean open;
    private float best;
    // from the steps to text
    private final float[] qa = new float[TONES], qb = new float[TONES], edge = new float[TONES], like = new float[16], soft = new float[4];
    private float[][] woven;
    private int wovenAt;
    private Viterbi viterbi;
    private int code;
    private float codeTrust;
    private int codeBits;
    private float usual;                                  // average of what a symbol tells
    private int nibbles, nibbleCount;
    private boolean nibblesGood, lastNewline;
    private final StringBuilder second = new StringBuilder();

    public DominoDecoder(double rate) {
        super(rate);
        Arrays.fill(edge, -1e9f);
        configure(Mode.DOMINO_11);
    }

    /** Kind and speed; starts afresh. */
    public void configure(Mode m) {
        mode = m;
        spacing = m.baud * m.spread;
        fine = PER_BAUD * m.spread;
        win = (int) Math.round(fs / m.baud);
        reach = (int) Math.round(searchHz() / spacing * fine);
        offsets = 2 * reach + 1;
        places = (TONES - 1 + 2 * BESIDE) * fine + offsets;
        span = m.constraint == 0 ? 12 : 20;
        ring = PHASES * (span + 11);
        tabRe = new float[places][win];
        tabIm = new float[places][win];
        for (int p = 0; p < places; p++) {
            double f = ((1 - TONES) / 2.0 - BESIDE + (double) (p - reach) / fine) * spacing;
            for (int i = 0; i < win; i++) {
                double a = -2 * Math.PI * f * i / fs;
                tabRe[p][i] = (float) (Math.cos(a) / win);
                tabIm[p][i] = (float) (Math.sin(a) / win);
            }
        }
        hRe = new float[2 * win];
        hIm = new float[2 * win];
        viterbi = m.constraint == 0 ? null : new Viterbi(m.constraint);
        resetSearch();
        restart();
    }

    private void restart() {
        hPos = 0;
        next = pos + win;
        step = 0;
        last = 0;
        hist = new float[ring][places];
        raw = new float[PHASES + 1][places];
        loudest = new byte[ring][offsets];
        stand = new float[ring][offsets];
        fit = new float[PHASES][offsets];
        stay = new float[places];
        slow = new float[offsets];
        recordFit = new float[span + 4];
        recordPhase = new int[span + 4];
        recordOffset = new int[span + 4];
        top = level = 0;
        open = false;
        best = 0;
        woven = new float[3 * mode.depth + 1][4];
        wovenAt = 0;
        if (viterbi != null) viterbi.reset();
        code = 1;
        codeTrust = codeBits = 0;
        usual = 0;
        nibbles = nibbleCount = 0;
        nibblesGood = lastNewline = false;
        second.setLength(0);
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
        next += fs / mode.baud / PHASES;
        float[] now = raw[(int) (step % raw.length)];
        for (int p = 0; p < places; p++) {
            float[] c = tabRe[p], s = tabIm[p];
            float yr = 0, yi = 0;
            for (int i = 0; i < win; i++) {
                float a = hRe[hPos + i], b = hIm[hPos + i];
                yr += a * c[i] - b * s[i];
                yi += a * s[i] + b * c[i];
            }
            now[p] = yr * yr + yi * yi;
        }
        carriers(now, raw[(int) ((step + 1) % raw.length)], hist[(int) (step % ring)]);
        rate((int) (step % ring));
        if (step % PHASES == PHASES - 1) {
            record();
            while (last + PHASES + PHASES / 2 <= step - (long) PHASES * span) decide();
        }
        step++;
    }

    /** Copies the powers, but those of a place that stays loud from symbol to symbol: the average there. */
    private void carriers(float[] now, float[] before, float[] to) {
        double a = 1.0 / (16 * PHASES), max = 0, sum = 0;
        int n = 0;
        for (int p = 0; p < places; p++) {
            stay[p] += (float) ((Math.min(now[p], before[p]) - stay[p]) * a);
            max = Math.max(max, now[p]);
        }
        top += (max - top) * a;
        for (int p = 0; p < places; p++) {
            boolean carrier = stay[p] > 0.25 * top;
            to[p] = carrier ? (float) level : now[p];
            if (!carrier) {
                sum += now[p];
                n++;
            }
        }
        if (n > 0) level += (sum / n - level) * a;
    }

    /** How far the strongest tone stands out at every offset, if it can follow the one a symbol before. */
    private void rate(int at) {
        float[] p = hist[at], mean = fit[(int) (step % PHASES)];
        float[] value = stand[(int) (step % stand.length)], gone = stand[(int) ((step + stand.length - (long) PHASES * span) % stand.length)];
        byte[] tone = loudest[at], before = loudest[(at + ring - PHASES) % ring];
        for (int o = 0; o < offsets; o++) {
            float sum = 0, max = 0;
            int k = 0;
            for (int t = 0; t < TONES; t++) {
                float e = p[o + (t + BESIDE) * fine];
                sum += e;
                if (e > max) {
                    max = e;
                    k = t;
                }
            }
            tone[o] = (byte) k;
            int up = (k - before[o] + TONES) % TONES;
            value[o] = up < 2 || sum <= 0 ? 0 : max / sum;
            mean[o] += (value[o] - gone[o]) / span;       // gone: the value of span symbols ago
        }
    }

    private void record() {
        int k = (int) (step / PHASES % recordFit.length);
        recordFit[k] = 0;
        float sum = 0;
        for (int o = 0; o < offsets; o++) {
            float most = 0;
            for (int p = 0; p < PHASES; p++) {
                float v = fit[p][o];
                most = Math.max(most, v);
                // the last symbols may not have used the tones at the end: the long average tells which offset is right
                if (v + 0.3f * slow[o] > sum) {
                    sum = v + 0.3f * slow[o];
                    recordFit[k] = v;
                    recordPhase[k] = p;
                    recordOffset[k] = o;
                }
            }
            slow[o] += (most - slow[o]) / 64;
        }
    }

    /** The next symbol, with the clock and frequency that fit best from now to span symbols later. */
    private void decide() {
        long target = last + PHASES;
        int b = -1;
        for (long k = target / PHASES; k <= step / PHASES; k++) {
            int i = (int) (k % recordFit.length);
            if (b < 0 || recordFit[i] > recordFit[b]) b = i;
        }
        best = recordFit[b];
        open = best > (open ? closeAt() : openAt());
        int shift = Math.floorMod(recordPhase[b] - (int) (target % PHASES), PHASES);
        long at = target + (shift >= PHASES / 2 ? shift - PHASES : shift);
        last = at;
        int o = recordOffset[b];
        if (at < PHASES) return;
        // the symbols next to it before or after must stand out too: there the transmission begins or ends
        float before = 0, after = 0;
        for (int i = 0; i < NEAR; i++) {
            if (at - (long) i * PHASES >= 0) before += stand[(int) ((at - (long) i * PHASES) % stand.length)][o];
            if (at + (long) i * PHASES <= step) after += stand[(int) ((at + (long) i * PHASES) % stand.length)][o];
        }
        boolean here = open && Math.max(before, after) / NEAR > NOTHING + (viterbi == null ? 0.4f : 0.3f) * (best - NOTHING);
        // signal and noise around it
        double sum = 0, max = 0;
        int n = 0;
        for (long s = at - 8 * PHASES; s <= Math.min(step, at + 8 * PHASES); s += PHASES) {
            if (s < 0) continue;
            float[] p = hist[(int) (s % ring)];
            float m = 0;
            for (int t = 0; t < TONES; t++) {
                float e = p[o + (t + BESIDE) * fine];
                sum += e;
                m = Math.max(m, e);
            }
            max += m;
            n++;
        }
        double noise = Math.max((sum - max) / n / (TONES - 1), 1e-20), signal = Math.max(max / n - noise, noise);
        likelihood(hist[(int) ((at - PHASES) % ring)], o, signal, noise, qa);
        likelihood(hist[(int) (at % ring)], o, signal, noise, qb);
        float all = 0;
        for (int s = 0; s < 16; s++) {
            float l = 0;
            for (int t = 0; t < TONES; t++) l += qa[t] * qb[(t + 2 + s) % TONES];
            like[s] = l;
            all += l;
        }
        if (viterbi == null) {
            int s = 0;
            for (int i = 1; i < 16; i++) if (like[i] > like[s]) s = i;
            nibble(s, here);
        } else {
            for (int i = 0; i < 4; i++) {
                float one = 0;
                for (int s = 0; s < 16; s++) if ((s >> (3 - i) & 1) != 0) one += like[s];
                soft[i] = here ? (float) Math.log((one + 1e-9) / (all - one + 1e-9)) : 0;
            }
            if (here) usual += (Math.abs(soft[0]) + Math.abs(soft[1]) + Math.abs(soft[2]) + Math.abs(soft[3]) - usual) / 16;
            unweave();
        }
    }

    /** Likelihood of each tone, 1 for the best: a sine of that power in noise, of unknown phase. */
    private void likelihood(float[] p, int o, double signal, double noise, float[] to) {
        double max = -1e9;
        for (int t = -BESIDE; t < TONES + BESIDE; t++) {
            double x = 2 * Math.sqrt(signal * p[o + (t + BESIDE) * fine]) / noise;
            double l = x < 3.75 ? Math.log(besselI0(x)) : x - 0.5 * Math.log(2 * Math.PI * x) + 0.125 / x;
            // a tone beyond the end stands for the one at the other: only if the offset is a tone wrong
            if (t < 0) edge[t + TONES] = (float) l - 3;
            else if (t >= TONES) edge[t - TONES] = (float) l - 3;
            else to[t] = (float) l;
        }
        for (int t = 0; t < TONES; t++) {
            to[t] = Math.max(to[t], edge[t]);
            max = Math.max(max, to[t]);
        }
        for (int t = 0; t < TONES; t++) to[t] = (float) (Math.exp(to[t] - max) + 1e-4);  // never quite sure: crashes, echoes
    }

    private static double besselI0(double x) {
        double y = x * x / 4, term = 1, sum = 1;
        for (int k = 1; k < 16; k++) {
            term *= y / (k * k);
            sum += term;
        }
        return sum;
    }

    // ------------------------------------------------------------------ DominoEX: 1 to 3 symbols a character

    private void nibble(int s, boolean here) {
        if (s < 8) {                                      // a new character begins: the last one is complete
            if (nibbleCount > 0 && nibbleCount <= 3 && nibblesGood) domino(nibbles, nibbleCount);
            nibbles = nibbleCount = 0;
            nibblesGood = true;
        }
        nibbles = (nibbles << 4 | s) & 0xfff;
        nibbleCount = Math.min(nibbleCount + 1, 4);
        nibblesGood &= here;
    }

    /** Characters of both alphabets, the shortest codes first (without control characters nobody sends). */
    private static final String ORDER = " etoainrslhdcumfpgybwvkxqzj,\b\rTSEAIOCRD0MP1LFNB2G3HU5W6X4YK87V9QJZ'!?.-="
            + "+/:)(;\"&@%$`_*|><\\^#{}[]~" + run(160, 255) + run(0, 7) + "\t\n" + run(11, 12) + run(14, 31) + run(127, 159);

    private static String run(int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int c = from; c <= to; c++) b.append((char) c);
        return b.toString();
    }

    private void domino(int v, int n) {
        int a = v >> 4 * (n - 1), b = v >> 4 & 7, c = v & 7, i;
        boolean other = n == 3 && a >= 3;
        if (n == 1) i = a;
        else if (n == 2) i = 8 + a * 8 + c;
        else if (a == 3) i = b == 0 ? c : 999;            // the second alphabet: the same codes, filled up in front
        else if (a == 4) i = 8 + b * 8 + c;
        else i = 72 + (a - (other ? 5 : 0)) * 64 + b * 8 + c;
        if (i < ORDER.length()) character(ORDER.charAt(i), other);
    }

    // ------------------------------------------------------------------ Thor: bits

    /** Undoes the interleaver: the first bit of a symbol comes 3 depths of it late, the last at once. */
    private void unweave() {
        int n = woven.length;
        System.arraycopy(soft, 0, woven[wovenAt], 0, 4);
        for (int i = 0; i < 4; i++) soft[i] = woven[Math.floorMod(wovenAt - (3 - i) * mode.depth, n)][i];
        wovenAt = (wovenAt + 1) % n;
        for (int i = 0; i < 4; i += 2) {
            int b = viterbi.decode(soft[i], soft[i + 1]);
            bit(b, viterbi.told > 0.35f * usual / 2 * viterbi.near ? viterbi.trust : 0);
        }
    }

    private static final int[] VARICODE = new int[4096];  // code -> place in the order, from 1
    /** Thor's second alphabet: blank to z in order, two codes left out. */
    private static final String THOR_SECOND = run(' ', '6') + "\0" + run('7', 'W') + "\0" + run('X', 'z');

    static {
        // the codes begin with 1, end with 00 and hold no 001, in order of their value
        int n = 0;
        for (int v = 4; v < 4096; v++) {
            boolean ok = (v & 3) == 0;
            for (int x = v; x > 1; x >>= 1) ok &= (x & 7) != 1;
            if (ok) VARICODE[v] = ++n;
        }
    }

    private void bit(int b, float trust) {
        code = (code << 1 | b) & 0xfffff;
        codeTrust += trust;
        codeBits++;
        if ((code & 7) != 1) return;
        int v = code >> 1;
        float t = codeTrust / codeBits;
        code = 1;
        codeTrust = codeBits = 0;
        if (t < TRUST || v >= VARICODE.length || VARICODE[v] == 0) return;
        int i = VARICODE[v] - 1;
        if (i >= ORDER.length()) {
            i -= ORDER.length();
            if (mode.family == Family.THOR && i < THOR_SECOND.length()) character(THOR_SECOND.charAt(i), true);
        } else if (mode.family == Family.DOMINO_FEC) {
            multiPsk(ORDER.charAt(i));
        } else {
            character(ORDER.charAt(i), false);
        }
    }

    /** MultiPSK sends its second alphabet (capitals only) in place of control characters. */
    private static final String MULTIPSK = "\0" + run(' ', '"') + "_" + run('$', '&') + "\0" + run('\'', '*') + "\0"
            + run('0', '9') + run('+', '/') + run(':', '<');
    private static final String MULTIPSK_UPPER = run('A', 'Z') + run('=', '@') + run('[', ']');

    private void multiPsk(char c) {
        if (c == '\b' || c == '\r' || c >= 32 && c < 127 || c >= 160) character(c, false);
        else if (c < MULTIPSK.length()) character(MULTIPSK.charAt(c), true);
        else if (c >= 127 && c - 127 < MULTIPSK_UPPER.length()) character(MULTIPSK_UPPER.charAt(c - 127), true);
    }

    private static final int NEAR = 4;
    private static final float NOTHING = 0.17f;           // how much the strongest tone stands out in noise

    /** Least agreement of the received bits with the code for a character to be printed. */
    private static final float TRUST = 0.5f;

    private void character(char c, boolean other) {
        StringBuilder to = other ? second : out;
        if (c == '\b') {
            if (to.length() > 0) to.setLength(to.length() - 1);
            return;
        }
        if (c == '\r') c = '\n';
        if (other) {
            if (c >= 32 && (c < 127 || c >= 160)) second.append(c);
            if (second.length() > SECOND_MAX) second.delete(0, second.length() - SECOND_MAX);
            return;
        }
        boolean again = c == '\n' && lastNewline;         // CR LF: one new line
        if (c != 0) lastNewline = c == '\n' && !again;
        if (again || c != '\n' && c < 32 || c >= 127 && c < 160) return;
        out.append(c);
    }

    /** Soft decision decoder for the convolutional code of rate 1/2; positive values stand for a 1. */
    private static final class Viterbi {
        final int constraint, states, back;
        final byte[] first, second;                       // [register]: the two bits sent
        float[] metric, other;
        final long[][] from;                              // [bit][state]: the older of the two ways here
        final float[][] seen;
        long count;
        final int near;                                   // bits after one that tell about it
        float trust, told;                                // of the last bit: how far the way through fits what came there, -1..1; how much came

        Viterbi(int constraint) {
            this.constraint = constraint;
            states = 1 << (constraint - 1);
            back = constraint * (constraint > 7 ? 12 : 9);
            near = 3 * constraint;
            int a = constraint > 7 ? 044735 : 0x6d, b = constraint > 7 ? 063057 : 0x4f;
            first = new byte[2 * states];
            second = new byte[2 * states];
            // not with Integer.bitCount: OpenJDK 21.0.13 fills such a table of bytes wrongly once the loop runs hot
            // (right with -XX:-UseSuperWord), and long Thor texts came out as nonsense on the PC
            for (int r = 1; r < 2 * states; r++) {
                int bit = Integer.numberOfTrailingZeros(r), rest = r & (r - 1);
                first[r] = (byte) (first[rest] ^ a >> bit & 1);
                second[r] = (byte) (second[rest] ^ b >> bit & 1);
            }
            metric = new float[states];
            other = new float[states];
            from = new long[back][Math.max(1, states / 64)];
            seen = new float[back][2];
        }

        void reset() {
            Arrays.fill(metric, 0);
            for (long[] f : from) Arrays.fill(f, 0);
            for (float[] s : seen) Arrays.fill(s, 0);
            count = 0;
        }

        int decode(float x, float y) {
            int at = (int) (count++ % back);
            long[] way = from[at];
            seen[at][0] = x;
            seen[at][1] = y;
            Arrays.fill(way, 0);
            float max = -1e30f;
            int state = 0;
            for (int s = 0; s < states; s++) {
                int r1 = s | states;
                float m0 = metric[s >> 1] + (first[s] != 0 ? x : -x) + (second[s] != 0 ? y : -y);
                float m1 = metric[r1 >> 1] + (first[r1] != 0 ? x : -x) + (second[r1] != 0 ? y : -y);
                if (m1 > m0) {
                    way[s >> 6] |= 1L << s;
                    m0 = m1;
                }
                other[s] = m0;
                if (m0 > max) {
                    max = m0;
                    state = s;
                }
            }
            for (int s = 0; s < states; s++) other[s] -= max;
            float[] t = metric;
            metric = other;
            other = t;
            float good = 0, all = 1e-6f;
            int bit = 0;
            for (int i = 0; i < back; i++) {
                int k = Math.floorMod(at - i, back);
                int r = state | ((from[k][state >> 6] >>> state & 1) != 0 ? states : 0);
                bit = state & 1;
                float u = seen[k][0], v = seen[k][1];
                if (i >= back - near) {
                    good += (first[r] != 0 ? u : -u) + (second[r] != 0 ? v : -v);
                    all += Math.abs(u) + Math.abs(v);
                }
                state = r >> 1;
            }
            trust = good / all;
            told = all;
            return bit;
        }
    }

    // ------------------------------------------------------------------ results

    static final int SECOND_MAX = 80;

    /** The last characters of the second alphabet, usually call sign and locator, over and over. */
    public String second() {
        return second.toString();
    }

    @Override
    void searched() {}                                    // the tones themselves tell where the signal is

    private float openAt() {
        return 0.30f;
    }

    private float closeAt() {
        return openAt() - 0.02f;
    }

    /** Whether text is let through. */
    public boolean open() {
        return open;
    }

    /** How clearly the tones stand out, 0..1. */
    public float quality() {
        return Math.max(0, Math.min(1, (best - 0.2f) / 0.7f));
    }

    /** Figure of the best clock and frequency, for the tests. */
    float best() {
        return best;
    }

    /** How far the signal is off the middle, Hz. */
    public double signalHz() {
        int o = reach;
        for (int i = 0; i < offsets; i++) if (slow[i] > slow[o]) o = i;
        return (o - reach) * spacing / fine;
    }

    public Mode mode() {
        return mode;
    }
}
