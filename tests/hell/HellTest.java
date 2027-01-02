// Host test: decodes 48 kHz float32 audio from the radio path with the app's HellDecoder and reads the
// printed strip by machine: each place is compared with every letter of the transmitter's font, the
// column phase and the steps between the letters follow from the best fit. A letter counts as wrong
// when another one fits better; the reading eye does at least as well.
// Usage: java HellTest <in.f32> <ref.txt> mode=FELD [key=value ...]
//   invert=1   decoder setting        cer=<max>   highest share of wrong letters (default 0)
//   pgm=<file> writes the strip as a picture, printed twice as in the app
//   expect=none  at most maxcols=<n> columns (default 0) may be printed
import app.pocketspectra.rtty.HellDecoder;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class HellTest {
    static final int R = HellDecoder.ROWS, W = 7;
    static float[] v;                                    // the strip as one line of samples
    static final Map<Character, float[]> font = new HashMap<>();

    static float[] glyph(String def) {                   // 7 columns with the empty ones, mean removed
        String[] rows = def.split("\\|", -1);
        float[] g = new float[W * R];
        for (int x = 0; x < 5; x++) for (int y = 0; y < R; y++) {
            String r = rows[6 - y / 4];
            if (x < r.length() && r.charAt(x) == '#') g[(x + 1) * R + y] = 1;
        }
        float[] s = g.clone();                           // as smooth as the decoder's dots
        for (int i = 3; i < g.length - 3; i++) s[i] = (g[i - 2] + 2 * g[i - 1] + 2 * g[i] + 2 * g[i + 1] + g[i + 2]) / 8;
        return s;
    }

    static double misfit(int at, float[] g) {
        double e = 0;
        for (int i = 0; i < g.length; i++) {
            float a = at + i >= 0 && at + i < v.length ? v[at + i] : 0;
            e += (a - g[i]) * (a - g[i]);
        }
        return e / g.length;
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> o = new HashMap<>();
        for (int i = 2; i < args.length; i++) o.put(args[i].split("=", 2)[0], args[i].split("=", 2)[1]);
        FloatBuffer fb = ByteBuffer.wrap(Files.readAllBytes(Paths.get(args[0]))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] audio = new float[fb.remaining()];
        fb.get(audio);
        List<String> lines = Files.readAllLines(Paths.get(args[1]));
        String ref = lines.get(0);
        for (String l : lines.subList(1, lines.size())) font.put(l.charAt(0), glyph(l.substring(1)));

        HellDecoder d = new HellDecoder(48000);
        d.configure(HellDecoder.Mode.valueOf(o.getOrDefault("mode", "FELD")), o.containsKey("invert"));
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        double most = 0;
        for (int i = 0; i < audio.length; i += 4096) {
            d.process(audio, i, Math.min(4096, audio.length - i));
            all.write(d.takeColumns());
            most = Math.max(most, d.strength());
        }
        byte[] c = all.toByteArray();
        int n = c.length / R;
        if (o.containsKey("pgm")) {
            byte[] img = new byte[n * 2 * R];
            for (int x = 0; x < n; x++) for (int y = 0; y < 2 * R; y++) {
                int at = x * R + y;                      // the upper copy goes on where the lower one ends
                img[(2 * R - 1 - y) * n + x] = (byte) (255 - (at < c.length ? c[at] & 255 : 0));
            }
            ByteArrayOutputStream p = new ByteArrayOutputStream();
            p.write(("P5 " + n + " " + 2 * R + " 255\n").getBytes());
            p.write(img);
            Files.write(Paths.get(o.get("pgm")), p.toByteArray());
        }
        if (o.getOrDefault("expect", "").equals("none")) {
            boolean ok = n <= Integer.parseInt(o.getOrDefault("maxcols", "0"));
            System.out.printf(Locale.ROOT, "%s%d Spalten in %.0f s (Kennwert höchstens %.2f)%n", ok ? "OK   " : "FAIL ", n, audio.length / 48000.0, most);
            System.exit(ok ? 0 : 1);
        }
        v = new float[c.length];
        for (int i = 0; i < v.length; i++) v[i] = (c[i] & 255) / 255f;
        // where the first word starts: the place where the first letters fit best
        int at = 0;
        double best = 1e9;
        int length = 0;
        for (char l : ref.toCharArray()) length += R * (l == ' ' ? 5 : W);
        for (int s = 0; s < v.length - 0.99 * length; s++) {
            double e = 0;
            for (int k = 0, p = s; k < Math.min(9, ref.length()); k++) {
                e += misfit(p, font.get(ref.charAt(k)));
                p += R * (ref.charAt(k) == ' ' ? 5 : W);
            }
            if (e < best) { best = e; at = s; }
        }
        StringBuilder got = new StringBuilder();
        int wrong = 0;
        double follow = at;
        for (int k = 0; k < ref.length(); k++) {
            char want = ref.charAt(k);
            char is = '?';
            double e0 = 1e9;
            int p0 = (int) Math.round(follow);
            for (int p = p0 - 2; p <= p0 + 2; p++) for (Map.Entry<Character, float[]> g : font.entrySet()) {
                double e = misfit(p, g.getValue());
                if (e < e0) { e0 = e; is = g.getKey(); }
            }
            if (want == ' ') is = ' ';                   // a space is narrower than a letter: not judged
            else {
                double b = 1e9;                          // follow the clock on the letter that was sent
                int bp = p0;
                for (int p = p0 - 2; p <= p0 + 2; p++) { double e = misfit(p, font.get(want)); if (e < b) { b = e; bp = p; } }
                follow += 0.3 * (bp - p0);
            }
            got.append(is);
            if (is != want) wrong++;
            follow += R * (want == ' ' ? 5 : W);
        }
        double cer = wrong / (double) ref.replace(" ", "").length();
        if (o.containsKey("table")) { System.out.printf(Locale.ROOT, "%.3f%n", cer); return; }
        boolean ok = cer <= Double.parseDouble(o.getOrDefault("cer", "0"));
        System.out.printf(Locale.ROOT, "%s%.1f %% der Buchstaben falsch (%d), %d Spalten, Kennwert %.1f%n", ok ? "OK   " : "FAIL ", 100 * cer, ref.length(), n, most);
        if (!ok) System.out.println("--- gelesen:  " + got + "\n--- gesendet: " + ref);
        System.exit(ok ? 0 : 1);
    }
}
