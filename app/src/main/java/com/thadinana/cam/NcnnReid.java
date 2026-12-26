package com.thadinana.cam;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.InputStream;

/**
 * Person re-identification (OSNet-AIN x0.25 on NCNN, Vulkan GPU when possible). Gives a 512-number "fingerprint"
 * (embedding) for a picture of a person; two pictures of the same person give fingerprints that are close together.
 * Needs two files in the app assets (see native/voc/assets/README.txt):  reid.param  and  reid.bin
 * Not thread safe: call embed() from one thread only.
 */
final class NcnnReid {
    static final String PARAM = "reid.param", BIN = "reid.bin";
    static final int W = 128, H = 256;
    private static boolean libOk = false;
    private static String libErr = "";
    static {
        try { System.loadLibrary("voc_ncnn"); libOk = true; }
        catch (Throwable t) { libErr = "NCNN library not in this build"; }
    }

    private static native long nCreate(AssetManager am, String param, String bin, boolean vulkan);
    private static native float[] nEmbed(long h, int[] argb, int w, int hh);
    private static native String nInfo(long h);
    private static native void nDestroy(long h);

    volatile boolean ready = false;
    volatile String error = "";
    volatile String info = "";
    private long h = 0;

    static boolean present(Context ctx) {
        try (InputStream a = ctx.getAssets().open(PARAM); InputStream b = ctx.getAssets().open(BIN)) {
            return a.available() > 0 && b.available() > 0;
        } catch (Throwable t) { return false; }
    }

    NcnnReid(Context ctx) {
        if (!libOk) { error = "Re-ID: " + libErr; return; }
        if (!present(ctx)) { error = "Re-ID: " + PARAM + " / " + BIN + " not in app"; return; }
        try {
            h = nCreate(ctx.getAssets(), PARAM, BIN, true);
            if (h != 0 && !selfTest()) {                       // GPU gave nothing / NaN: use the CPU instead
                nDestroy(h); h = 0;
                h = nCreate(ctx.getAssets(), PARAM, BIN, false);
                if (h != 0 && !selfTest()) { nDestroy(h); h = 0; }
            }
            if (h == 0) { error = "Re-ID: model could not be loaded"; return; }
            info = nInfo(h);
            ready = true;
        } catch (Throwable t) {
            error = "Re-ID unavailable: " + t.getMessage();
        }
    }

    private boolean selfTest() {
        int[] px = new int[W * H];
        for (int i = 0; i < px.length; i++) { int v = 60 + (i * 7) % 120; px[i] = 0xFF000000 | (v << 16) | ((v * 3 & 255) << 8) | (255 - v); }
        float[] e = nEmbed(h, px, W, H);
        if (e == null || e.length < 16) return false;
        for (float v : e) if (Float.isNaN(v) || Float.isInfinite(v)) return false;
        return true;
    }

    /** px = ARGB crop of one person (any size). Returns the L2-normalised embedding or null. */
    float[] embed(int[] px, int w, int hh) {
        if (!ready || h == 0) return null;
        try {
            float[] e = nEmbed(h, px, w, hh);
            if (e == null || e.length == 0) return null;
            double s = 0;
            for (float v : e) s += (double) v * v;
            if (!(s > 1e-12)) return null;
            float inv = (float) (1.0 / Math.sqrt(s));
            float[] o = new float[e.length];
            for (int i = 0; i < e.length; i++) o[i] = e[i] * inv;
            return o;
        } catch (Throwable t) {
            error = "Re-ID embed: " + t.getMessage();
            return null;
        }
    }

    static float cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return -1f;
        float d = 0;
        for (int i = 0; i < a.length; i++) d += a[i] * b[i];
        return d;
    }

    void close() {
        ready = false;
        try { if (h != 0) nDestroy(h); } catch (Throwable ignored) { }
        h = 0;
    }
}
