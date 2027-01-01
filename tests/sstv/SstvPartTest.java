// SPDX-License-Identifier: GPL-2.0-or-later
// Host test: every picture the app's SSTV decoder keeps from 48 kHz float32 audio, also those whose
// header was missed. Per picture one line: mode, size, whole or part, and where its lines sit in the
// reference (rows from the top, mean error per colour value). Then the total.
// Usage: java SstvPartTest <in.f32> <ref.ppm or -> <out prefix or -> [begin_s end_s]
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import xdsopl.robot36.SstvBridge;

public class SstvPartTest {
    static int[] ref; static int rw, rh;

    static void readPpm(String f) throws IOException {
        byte[] b = Files.readAllBytes(Paths.get(f));
        String[] h = new String(b, 0, 40, "ISO-8859-1").split("\\s+");
        rw = Integer.parseInt(h[1]); rh = Integer.parseInt(h[2]);
        int o = b.length - 3 * rw * rh;
        ref = new int[rw * rh];
        for (int i = 0; i < ref.length; i++) ref[i] = (b[o + 3 * i] & 255) << 16 | (b[o + 3 * i + 1] & 255) << 8 | (b[o + 3 * i + 2] & 255);
    }

    static double err(int a, int b) {
        return (Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) + Math.abs((a & 255) - (b & 255))) / 3.0;
    }

    static int count;

    static void show(int[] p, int w, int h, String mode, boolean whole, String out) throws IOException {
        String fit = "";
        if (ref != null && w == rw) {
            double best = 1e9; int at = 0;
            for (int d = -8; d <= rh - 8; d++) {
                double e = 0; long n = 0;
                for (int y = Math.max(0, -d); y < h && y + d < rh; y += 3) for (int x = 4; x < w - 4; x += 5) { e += err(p[y * w + x], ref[(y + d) * w + x]); n++; }
                if (n > 0 && 4 * n > (long) h / 3 * (w / 5) * 3 && e / n < best) { best = e / n; at = d; }
            }
            fit = String.format(java.util.Locale.ROOT, " ab Zeile %d, Fehler %.1f", at, best);
        }
        System.out.println(mode.replace('–', '-') + " " + w + "x" + h + (whole ? " ganz" : " Teil") + fit);
        if (!out.equals("-")) try (OutputStream o = new BufferedOutputStream(new FileOutputStream(out + count + ".ppm"))) {
            o.write(("P6\n" + w + " " + h + "\n255\n").getBytes());
            for (int i = 0; i < w * h; i++) { o.write(p[i] >> 16 & 255); o.write(p[i] >> 8 & 255); o.write(p[i] & 255); }
        }
        count++;
    }

    public static void main(String[] a) throws Exception {
        if (!a[1].equals("-")) readPpm(a[1]);
        FloatBuffer fb = ByteBuffer.wrap(Files.readAllBytes(Paths.get(a[0]))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        if (a.length > 4) { fb.limit(Math.min(fb.limit(), (int) (Double.parseDouble(a[4]) * 48000))); fb.position((int) (Double.parseDouble(a[3]) * 48000)); }
        SstvBridge d = new SstvBridge(48000);
        float[] block = new float[1024];
        while (fb.remaining() >= block.length) {
            fb.get(block);
            d.process(block);
            SstvBridge.Picture e = d.ended();
            if (e != null) show(e.pixels, e.width, e.height, e.mode, false, a[2]);
            if (d.complete()) { show(d.pixels(), d.width(), d.height(), d.modeName(), true, a[2]); d.reset(); }
        }
        d.stop();
        SstvBridge.Picture e = d.ended();
        if (e != null) show(e.pixels, e.width, e.height, e.mode, false, a[2]);
        System.out.println(count + " Bilder");
    }
}
