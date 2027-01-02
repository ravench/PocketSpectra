// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.rtty;

/**
 * MFSK of one kind or of several at once: "Shortwave Radiogram" sends its text as MFSK32 and most
 * pictures as MFSK64 in the same programme. One front end, a [MfskDecoder] for each kind; only the
 * right one finds bits that fit its code and gives text. While one receives a picture the others rest.
 */
public final class MfskReceiver extends AudioBaseband {
    MfskDecoder[] parts = {};
    private MfskDecoder shown, drawing;

    public MfskReceiver(double rate) {
        super(rate);
        configure(16, 32, 64);
    }

    /** The kinds to listen for, of 8, 16, 32 and 64; starts afresh. */
    public void configure(int... kinds) {
        for (MfskDecoder p : parts) keep(p);
        parts = new MfskDecoder[kinds.length];
        for (int i = 0; i < parts.length; i++) {
            parts[i] = new MfskDecoder(rate);
            parts[i].configure(kinds[i]);
            parts[i].to = out;
        }
        shown = parts[0];
        drawing = null;
        resetSearch();
    }

    private MfskDecoder.Picture finished;

    private void keep(MfskDecoder p) {
        p.endPicture();
        MfskDecoder.Picture done = p.takePicture();
        if (done != null) finished = done;
    }

    @Override
    public void setCenter(double hz) {
        super.setCenter(hz);
        if (parts == null) return;
        for (MfskDecoder p : parts) p.setCenter(hz);
        resetSearch();
    }

    @Override
    void sample(double re, double im) {
        if (drawing != null) {
            drawing.feed(re, im);
            if (drawing.livePicture() != null) return;
            for (MfskDecoder p : parts) if (p != drawing) {
                p.restart();
                p.hold(true);                            // the text goes on in the kind of the picture
            }
            drawing = null;
            return;
        }
        for (MfskDecoder p : parts) {
            if (p != shown && shown.open() && shown.agreement() > Math.min(0.98, p.agreement())) p.hold(shown.fit() > 0.98);
            p.feed(re, im);
            if (p.livePicture() != null) {
                shown = drawing = p;
                return;
            }
            if (p.open() ? !shown.open() || p.fit() > shown.fit() + 0.03 : !shown.open() && p.fit() > shown.fit() + 0.02) shown = p;
        }
    }

    @Override
    void searched() {}

    /** Ends the picture being received, if there is one; the text goes on. */
    public void endPicture() {
        for (MfskDecoder p : parts) keep(p);
    }

    /** The picture being received, or null. */
    public MfskDecoder.Picture livePicture() {
        return drawing == null ? null : drawing.livePicture();
    }

    /** A picture that has ended since the last call, or null. */
    public MfskDecoder.Picture takePicture() {
        for (MfskDecoder p : parts) {
            MfskDecoder.Picture done = p.takePicture();
            if (done != null) finished = done;
        }
        MfskDecoder.Picture p = finished;
        finished = null;
        return p;
    }

    /** Whether text is let through. */
    public boolean open() {
        return shown.open();
    }

    /** The kind received, or that fits best so far: 8, 16, 32 or 64. */
    public int kind() {
        return shown.kind();
    }

    /** How well the bits fit the code, 0..1. */
    public float quality() {
        return shown.quality();
    }

    /** How far the signal is off the middle, Hz. */
    public double signalHz() {
        return shown.signalHz();
    }

    /** From the lowest to the highest tone, Hz. */
    public double bandwidth() {
        return shown.bandwidth();
    }
}
