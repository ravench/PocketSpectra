// Host test: decodes 48 kHz float32 audio from the radio path with the app's MfskReceiver, compares the
// text with what was sent (character error rate: edit distance / sent characters) and the picture point by point.
// Usage: java MfskTest <in.f32> <ref.txt> [key=value ...]
//   kind=0           0: MFSK16, 32 and 64 at once, else 8, 16, 32 or 64
//   cer=<max>        highest character error rate allowed (default 0: exact)
//   offset=<Hz>      tuning error that must have been found (+-tol, default 2 Hz)
//   rms=<max>        a picture must have come (<ref.txt>.rgb), its values this close to what was sent (of 255)
//   part=<0..1>      only this part of the picture's lines was sent and must be there, no more than 30 % too much
//   expect=none      no text and no picture may come out (noise, carrier, idle)
//   table=1          print the error rate only (for the noise sweep)
import app.pocketspectra.rtty.MfskDecoder;
import app.pocketspectra.rtty.MfskReceiver;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MfskTest {
    static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++)
                cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1, prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> o = new HashMap<>();
        for (int i = 2; i < args.length; i++) {
            String[] kv = args[i].split("=", 2);
            o.put(kv[0], kv[1]);
        }
        FloatBuffer fb = ByteBuffer.wrap(Files.readAllBytes(Paths.get(args[0]))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] audio = new float[fb.remaining()];
        fb.get(audio);
        String ref = new String(Files.readAllBytes(Paths.get(args[1])), StandardCharsets.UTF_8);
        MfskReceiver d = new MfskReceiver(48000);
        int kind = Integer.parseInt(o.getOrDefault("kind", "0"));
        if (kind != 0) d.configure(kind);
        StringBuilder text = new StringBuilder();
        MfskDecoder.Picture pic = null;
        double offset = 0;
        for (int i = 0; i < audio.length; i += 4096) {
            d.process(audio, i, Math.min(4096, audio.length - i));
            String t = d.takeText();
            text.append(t);
            MfskDecoder.Picture p = d.takePicture();
            if (p != null) pic = p;
            if (!t.isEmpty()) offset = d.signalHz();
        }
        String got = text.toString(), what;
        boolean ok;
        if (o.getOrDefault("expect", "").equals("none")) {
            ok = got.isEmpty() && pic == null;
            what = String.format(Locale.ROOT, "%d Zeichen in %.0f s", got.length(), audio.length / 48000.0);
            if (!got.isEmpty()) what += " \"" + got.replace("\n", "\\n") + "\"";
        } else {
            double cer = distance(got, ref) / (double) ref.length();
            if (o.containsKey("table")) {
                System.out.printf(Locale.ROOT, "%.4f%n", cer);
                return;
            }
            ok = cer <= Double.parseDouble(o.getOrDefault("cer", "0"));
            what = String.format(Locale.ROOT, "CER %.2f %% (%d Zeichen), Ablage %+.1f Hz", 100 * cer, ref.length(), offset);
            if (o.containsKey("offset") && Math.abs(offset - Double.parseDouble(o.get("offset"))) > Double.parseDouble(o.getOrDefault("tol", "2"))) {
                ok = false;
                what += " (erwartet " + o.get("offset") + " Hz)";
            }
            if (o.containsKey("rms")) {
                if (pic == null) {
                    ok = false;
                    what += ", kein Bild";
                } else {
                    byte[] sent = Files.readAllBytes(Paths.get(args[1] + ".rgb"));
                    double part = Double.parseDouble(o.getOrDefault("part", "1")), sum = 0;
                    int n = (int) (part * pic.height) * pic.width;
                    if (sent.length != 3 * pic.argb.length || pic.lines() < part * pic.height - 1 || pic.lines() > Math.min(1, part * 1.3) * pic.height + 1) ok = false;
                    for (int i = 0; i < Math.min(n, sent.length / 3); i++)
                        for (int c = 0; c < 3; c++) {
                            double e = (pic.argb[i] >> 16 - 8 * c & 255) - (sent[3 * i + c] & 255);
                            sum += e * e;
                        }
                    double rms = Math.sqrt(sum / (3 * n));
                    if (rms > Double.parseDouble(o.get("rms"))) ok = false;
                    what += String.format(Locale.ROOT, ", Bild %dx%d, %d Zeilen, Abweichung %.1f von 255", pic.width, pic.height, pic.lines(), rms);
                }
            }
            if (!ok) what += "\n--- empfangen:\n" + got + "\n--- gesendet:\n" + ref;
        }
        System.out.println((ok ? "OK   " : "FAIL ") + what);
        System.exit(ok ? 0 : 1);
    }
}
