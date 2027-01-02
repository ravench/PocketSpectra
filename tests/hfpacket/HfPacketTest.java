// SPDX-License-Identifier: GPL-2.0-or-later
import app.pocketspectra.rtty.HfPacketDecoder;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * HfPacketDecoder on audio (48 kHz float32) against the frames sent (a line of hex digits each).
 * usage: HfPacketTest audio.f32 frames.txt [min=share of the frames, default 1] [bits=out]
 * bits: writes the bits of every receiver for packet_fec_test (receiver, number of bits, bits).
 * A frame that was not sent, or one that came twice, is always an error.
 */
public class HfPacketTest {
    public static void main(String[] a) throws Exception {
        double min = 1;
        ByteArrayOutputStream bits = null;
        String to = null;
        for (int i = 2; i < a.length; i++) {
            String v = a[i].substring(a[i].indexOf('=') + 1);
            if (a[i].startsWith("bits=")) { to = v; bits = new ByteArrayOutputStream(); } else min = Double.parseDouble(v);
        }
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(Path.of(a[0]))).order(ByteOrder.LITTLE_ENDIAN);
        float[] x = new float[b.remaining() / 4];
        b.asFloatBuffer().get(x);
        List<String> sent = new ArrayList<>(Files.readAllLines(Path.of(a[1])));
        int n = sent.size(), got = 0, wrong = 0;
        HfPacketDecoder d = new HfPacketDecoder(48000);
        for (int i = 0; i < x.length; i += 4096) {
            d.process(x, i, Math.min(4096, x.length - i));
            for (byte[] f : d.takeFrames()) {
                StringBuilder s = new StringBuilder();
                for (byte o : f) s.append(String.format("%02x", o & 0xFF));
                if (sent.remove(s.toString())) got++; else wrong++;
            }
            for (int k = 0; bits != null && k < HfPacketDecoder.BRANCHES; k++) {
                byte[] r = d.takeBits(k);
                if (r == null) continue;
                bits.write(k);
                bits.write(r.length >> 8);
                bits.write(r.length);
                bits.write(r);
            }
        }
        if (to != null) Files.write(Path.of(to), bits.toByteArray());
        boolean ok = wrong == 0 && got >= min * n;
        System.out.printf(Locale.ROOT, "%s %d von %d Rahmen, %d falsche oder doppelte%n", ok ? "OK  " : "FAIL", got, n, wrong);
        System.exit(ok ? 0 : 1);
    }
}
