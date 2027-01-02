// Host test: decodes 48 kHz float32 audio from the radio path with the app's PskDecoder,
// NavtexDecoder or OliviaDecoder or DominoDecoder or Mt63Decoder and compares the text with what was sent (character error rate: edit distance /
// sent characters; characters NAVTEX marks as unreadable count as errors).
// Usage: java TextTest psk|navtex|olivia|domino|mt63 <in.f32> <ref.txt> [key=value ...]
//   baud=31.25       PSK: decoder setting
//   tones=32 bw=1000 contestia=0   Olivia: decoder setting
//   mode=THOR_16     DominoEX and Thor: decoder setting
//   second=<text>    DominoEX and Thor: what the second alphabet must have shown
//   bw=1000 long=1   MT63: decoder setting
//   cer=<max>        highest character error rate allowed (default 0: exact)
//   junk=<n>         up to n characters before and n after the text do not count (transmitter on and off)
//   offset=<Hz>      tuning error the frequency search must have found (+-tol, default 4 Hz)
//   reversed=1       NAVTEX: the tones must have been found the other way round
//   expect=none      noise, carrier or idle: at most maxchars=<n> characters (default 0) may come out
//   noise=<dB>       adds noise here: signal over noise in 3 kHz for an amplitude of 0.8 (sine)
//   table=1          print the error rate only (for the noise sweep)
import app.pocketspectra.rtty.AudioBaseband;
import app.pocketspectra.rtty.DominoDecoder;
import app.pocketspectra.rtty.Mt63Decoder;
import app.pocketspectra.rtty.NavtexDecoder;
import app.pocketspectra.rtty.OliviaDecoder;
import app.pocketspectra.rtty.PskDecoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class TextTest {
    /** The text without up to [junk] characters at either end, cut where it fits what was sent best. */
    static String trimmed(String got, String ref, int junk) {
        String best = got;
        for (int a = 0; a <= junk; a++)
            for (int b = 0; b <= junk && a + b <= got.length(); b++) {
                String s = got.substring(a, got.length() - b);
                if (distance(s, ref) < distance(best, ref)) best = s;
            }
        return best;
    }

    static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int c = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> o = new HashMap<>();
        for (int i = 3; i < args.length; i++) {
            String[] kv = args[i].split("=", 2);
            o.put(kv[0], kv[1]);
        }
        FloatBuffer fb = ByteBuffer.wrap(Files.readAllBytes(Paths.get(args[1]))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] audio = new float[fb.remaining()];
        fb.get(audio);
        if (o.containsKey("noise")) {
            double sigma = Math.sqrt(0.32 / Math.pow(10, Double.parseDouble(o.get("noise")) / 10) * 8);  // 24 kHz over 3 kHz
            java.util.Random r = new java.util.Random(31);
            for (int i = 0; i < audio.length; i++) audio[i] += (float) (sigma * r.nextGaussian());
        }
        String ref = new String(Files.readAllBytes(Paths.get(args[2])), StandardCharsets.UTF_8);

        boolean psk = args[0].equals("psk");
        PskDecoder p = psk ? new PskDecoder(48000) : null;
        OliviaDecoder oli = args[0].equals("olivia") ? new OliviaDecoder(48000) : null;
        DominoDecoder dom = args[0].equals("domino") ? new DominoDecoder(48000) : null;
        Mt63Decoder mt = args[0].equals("mt63") ? new Mt63Decoder(48000) : null;
        NavtexDecoder nav = psk || oli != null || dom != null || mt != null ? null : new NavtexDecoder(48000);
        if (psk) p.configure(Double.parseDouble(o.getOrDefault("baud", "31.25")));
        if (oli != null) oli.configure(Integer.parseInt(o.getOrDefault("tones", "32")), Double.parseDouble(o.getOrDefault("bw", "1000")), o.containsKey("contestia"));
        if (dom != null) dom.configure(DominoDecoder.Mode.valueOf(o.getOrDefault("mode", "DOMINO_11")));
        if (mt != null) mt.configure(Integer.parseInt(o.getOrDefault("bw", "1000")), o.getOrDefault("long", "1").equals("1"));
        AudioBaseband d = psk ? p : oli != null ? oli : dom != null ? dom : mt != null ? mt : nav;
        StringBuilder text = new StringBuilder();
        double offset = 0;
        float clearest = 0;
        boolean reversed = false;
        for (int i = 0; i < audio.length; i += 4096) {
            d.process(audio, i, Math.min(4096, audio.length - i));
            text.append(d.takeText());
            if (psk ? p.open() : oli != null ? oli.open() : dom != null ? dom.open() : mt != null ? mt.open() && mt.quality() >= clearest : nav.open()) {
                if (mt != null) clearest = mt.quality();  // MT63: where the text was clearest
                offset = oli != null ? oli.signalHz() : dom != null ? dom.signalHz() : mt != null ? mt.signalHz() : d.offsetHz();
                reversed = nav != null && nav.reversed();
            }
        }
        String got = text.toString();
        boolean ok;
        String what;
        if (o.getOrDefault("expect", "").equals("none")) {
            int max = Integer.parseInt(o.getOrDefault("maxchars", "0"));
            ok = got.length() <= max;
            what = String.format(Locale.ROOT, "%d Zeichen in %.0f s (höchstens %d)", got.length(), audio.length / 48000.0, max);
            if (!got.isEmpty()) what += " \"" + got.replace("\n", "\\n") + "\"";
        } else {
            int junk = Integer.parseInt(o.getOrDefault("junk", "0"));
            if (junk > 0) got = trimmed(got, ref, junk);
            double cer = distance(got, ref) / (double) ref.length();
            if (o.containsKey("table")) {
                System.out.printf(Locale.ROOT, "%.4f%n", cer);
                return;
            }
            ok = cer <= Double.parseDouble(o.getOrDefault("cer", "0"));
            what = String.format(Locale.ROOT, "CER %.2f %% (%d Zeichen), Ablage %+.1f Hz%s", 100 * cer, ref.length(), offset, reversed ? ", umgekehrt" : "");
            if (o.containsKey("offset")) {
                double want = Double.parseDouble(o.get("offset"));
                if (Math.abs(offset - want) > Double.parseDouble(o.getOrDefault("tol", "4"))) {
                    ok = false;
                    what += String.format(Locale.ROOT, " (erwartet %+.0f Hz)", want);
                }
            }
            if (o.containsKey("reversed") != reversed) {
                ok = false;
                what += " (falsche Polarität)";
            }
            if (o.containsKey("second") && !dom.second().contains(o.get("second"))) {
                ok = false;
                what += " (zweiter Text: \"" + dom.second() + "\")";
            }
            if (!ok) what += "\n--- empfangen:\n" + got + "\n--- gesendet:\n" + ref;
        }
        System.out.println((ok ? "OK   " : "FAIL ") + what);
        System.exit(ok ? 0 : 1);
    }
}
