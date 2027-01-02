// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

import java.util.ArrayList;
import java.util.List;

/**
 * Packet radio on shortwave: AX.25 frames at 300 Bd, two-tone FSK with 200 Hz shift in SSB (NRZI,
 * so either sideband and either order of the tones reads the same).
 *
 * Packets are short bursts from stations tuned by hand, too short for a frequency search: [BRANCHES]
 * receivers side by side, [STEP] Hz apart, read every packet, and a frame that several of them get
 * counts once. Each: the two tones by a filter one bit long, compared as they are: 200 Hz apart at 300 Bd each
 * filter hears the other tone at 0.41, so tones levelled to their own peaks would decide worse when
 * one of them is weak; bit clock from the changes; NRZI; HDLC with bit stuffing.
 * A frame counts when its CRC-16/X.25 fits and it starts with an AX.25 address field.
 * The bits of every receiver are handed on ([#takeBits]) to the engine, which reads FX.25 and IL2P in them.
 *
 * Pure Java (no Android classes) so it can be tested on a PC.
 */
public final class HfPacketDecoder extends AudioBaseband {
    public static final double BAUD = 300, SHIFT = 200;
    public static final int BRANCHES = 9;
    static final double STEP = 25;               // +-100 Hz in all
    private static final int MAX_FRAME = 340;    // octets with the CRC: 10 addresses, control, PID, 256 of data
    private static final double SAME_S = 0.2;    // the branches end one frame within this time

    private final Branch[] branches = new Branch[BRANCHES];
    private final List<byte[]> frames = new ArrayList<>();
    private byte[] last;
    private long lastAt;

    public HfPacketDecoder(double rate) {
        super(rate);
        for (int i = 0; i < BRANCHES; i++) branches[i] = new Branch((i - BRANCHES / 2) * STEP);
    }

    /** Frames received since the last call, without their CRC. */
    public List<byte[]> takeFrames() {
        List<byte[]> r = new ArrayList<>(frames);
        frames.clear();
        return r;
    }

    /** Bits (0 or 1, as sent on the air) of one receiver since the last call, null when there are none. */
    public byte[] takeBits(int branch) {
        Branch b = branches[branch];
        if (b.rawLen == 0) return null;
        byte[] r = java.util.Arrays.copyOf(b.raw, b.rawLen);
        b.rawLen = 0;
        return r;
    }

    @Override
    void searched() {}

    @Override
    void sample(double re, double im) {
        for (Branch b : branches) b.sample(re, im);
    }

    private void frame(byte[] f) {
        if (last != null && pos - lastAt < SAME_S * fs && java.util.Arrays.equals(last, f)) return;
        last = f;
        lastAt = pos;
        frames.add(f);
    }

    /** CRC-16/X.25 of the first n octets. */
    static int crc(byte[] p, int n) {
        int c = 0xFFFF;
        for (int i = 0; i < n; i++) {
            c ^= p[i] & 0xFF;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >> 1) ^ 0x8408 : c >> 1;
        }
        return ~c & 0xFFFF;
    }

    /** Whether p starts with a whole AX.25 address field (2 to 10 callsigns), as PacketDecoder in the engine. */
    static boolean addresses(byte[] p, int n) {
        for (int a = 0; a < 10; a++) {
            if (n < (a + 1) * 7 + 1) return false;
            for (int i = 0; i < 6; i++) {
                int o = p[a * 7 + i] & 0xFF;
                if ((o & 1) != 0 || o >> 1 < 0x20 || o >> 1 > 0x7E) return false;
            }
            if ((p[a * 7 + 6] & 1) != 0) return a >= 1;
        }
        return false;
    }

    /** One receiver [offset] Hz beside the centre. */
    private final class Branch {
        private final double spb = fs / BAUD;    // samples per bit
        private final int n = (int) Math.round(spb);
        private final Tone up, down;
        private double prev, t;
        private boolean level;
        // HDLC
        private int shift, octet, bits, len;
        private boolean inFrame;
        private final byte[] buf = new byte[MAX_FRAME];
        private byte[] raw = new byte[64];       // bits not yet taken
        private int rawLen;

        Branch(double offset) {
            up = new Tone(offset + SHIFT / 2, n);
            down = new Tone(offset - SHIFT / 2, n);
        }

        void sample(double re, double im) {
            double v = up.level(re, im) - down.level(re, im);
            double before = t;
            t += 1;
            if (v > 0 != prev > 0) {             // a change: the edge of a bit, the clock moves towards it
                double at = before + prev / (prev - v);
                t -= 0.12 * (at < spb / 2 ? at : at - spb);
            }
            if (before < spb / 2 && t >= spb / 2) {
                boolean now = prev + (v - prev) * (spb / 2 - before) / (t - before) > 0;
                bit(now == level ? 1 : 0);       // NRZI: no change is a one
                level = now;
                if (rawLen == raw.length && rawLen < 4096) raw = java.util.Arrays.copyOf(raw, 2 * rawLen);
                if (rawLen < raw.length) raw[rawLen++] = (byte) (now ? 1 : 0);
            }
            if (t >= spb) t -= spb;
            prev = v;
        }

        private void bit(int b) {
            shift = shift << 1 | b;
            if ((shift & 0xFF) == 0x7E) {        // flag: ends a frame, starts the next
                if (inFrame && bits == 7 && len >= 17) end();
                inFrame = true;
                len = bits = octet = 0;
                return;
            }
            if (!inFrame) return;
            if ((shift & 0x7F) == 0x7F) {        // seven ones: abort
                inFrame = false;
                return;
            }
            if ((shift & 0x3F) == 0x3E) return;  // stuffed zero
            octet |= b << bits;
            if (++bits < 8) return;
            if (len == MAX_FRAME) {
                inFrame = false;
                return;
            }
            buf[len++] = (byte) octet;
            octet = bits = 0;
        }

        private void end() {
            int c = crc(buf, len - 2);
            if ((buf[len - 2] & 0xFF) != (c & 0xFF) || (buf[len - 1] & 0xFF) != c >> 8 || !addresses(buf, len - 2)) return;
            frame(java.util.Arrays.copyOf(buf, len - 2));
        }
    }

    /** Level of one tone: moving sum over a bit. */
    private final class Tone {
        private final double stepRe, stepIm;
        private final double[] re, im;
        private double oRe = 1, oIm = 0, sRe, sIm;
        private int at;

        Tone(double hz, int n) {
            double w = -2 * Math.PI * hz / fs;
            stepRe = Math.cos(w);
            stepIm = Math.sin(w);
            re = new double[n];
            im = new double[n];
        }

        double level(double xr, double xi) {
            double yr = xr * oRe - xi * oIm, yi = xr * oIm + xi * oRe;
            double r = oRe * stepRe - oIm * stepIm;
            oIm = oRe * stepIm + oIm * stepRe;
            oRe = r;
            sRe += yr - re[at];
            sIm += yi - im[at];
            re[at] = yr;
            im[at] = yi;
            if (++at == re.length) {
                at = 0;
                double g = 1 / Math.hypot(oRe, oIm);
                oRe *= g;
                oIm *= g;
            }
            return Math.hypot(sRe, sIm);
        }
    }
}
