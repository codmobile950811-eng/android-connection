package com.thadinana.cam;

import android.content.Context;
import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Object tracking + AI detection for the N3 video. Works on the NV21 frame the plugin already
 * builds (so no extra decoding). Boxes are painted straight into that frame before JPEG encoding.
 */
final class TrackEngine {
    private static final int TRACK_W = 256;

    final Tracker tracker = new Tracker();
    private interface Backend {
        boolean ready();
        java.util.List<Detector.Det> detect(Bitmap b);
        void close();
    }
    private volatile Backend backend;
    private volatile boolean closed = false;
    // ---- ByteTrack: persistent ids for every detected object; lockId = the id NanoTrack is following
    final ByteTrack bt = new ByteTrack();
    private volatile List<ByteTrack.Trk> btOut = new ArrayList<>();
    private volatile int lockId = -1;
    volatile String model = "none";
    private ExecutorService detExec;
    private final AtomicBoolean detBusy = new AtomicBoolean(false);
    private volatile List<Detector.Det> dets = new ArrayList<>();
    private volatile long detSeq = 0, detTimeMs = 0;
    private long detHandled = 0, lastDetMs = 0;
    volatile boolean detOn = true;
    volatile int detRate = 5;
    private volatile String trackLabel = null;
    private volatile float[] pendingInit = null;
    private volatile float[] pendingTap = null;
    private volatile boolean manualBox = false;
    private byte[] gray;
    private byte[] curNv; private int curOw, curOh;
    volatile String error = "";

    private Context appCtx;
    volatile int modelPref = 0;                     // 0 = YOLO11n (TFLite), 1 = EfficientDet, 2 = YOLO11n NCNN/Vulkan (chosen by the user, never switched automatically)
    private long lostSince = 0;

    // ---- NanoTrack (optional; falls back to the built-in tracker) ----
    // ---- facing direction (MediaPipe Pose on a crop of the tracked person; display only) ----
    volatile boolean poseOn = false;
    private PoseEstimator pose;
    private boolean poseTried = false;
    private final java.util.concurrent.atomic.AtomicBoolean poseBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
    private ExecutorService poseExec;
    private long lastPoseMs = 0;
    volatile String faceLabel = "";
    volatile int faceAng = -1;
    volatile String poseError = "";
    private final String[] faceHist = new String[5];
    private int faceHistN = 0;
    private long faceMs = 0;

    void setPose(boolean on) { poseOn = on; if (!on) { faceLabel = ""; faceAng = -1; faceHistN = 0; } }

    private void maybePose(byte[] nv, int ow, int oh, long now) {
        if (!poseOn || tracker.state != Tracker.TRACKING) { if (now - faceMs > 1500) faceLabel = ""; return; }
        if (trackLabel != null && !"person".equals(trackLabel)) return;
        if (poseBusy.get() || now - lastPoseMs < 200) return;
        if (!poseTried && appCtx != null) {
            poseTried = true;
            final ExecutorService pinit = Executors.newSingleThreadExecutor();
            poseExec = pinit;
            pinit.execute(() -> { PoseEstimator pn = new PoseEstimator(appCtx); if (closed) { pn.close(); return; } pose = pn; if (!pn.ready) poseError = pn.error; });
            return;
        }
        PoseEstimator pe = pose;
        if (pe == null || !pe.ready || poseExec == null) return;
        lastPoseMs = now;
        float pad = 0.18f;
        float x0 = Math.max(0f, tracker.nx - tracker.nw * pad), y0 = Math.max(0f, tracker.ny - tracker.nh * pad);
        float x1 = Math.min(1f, tracker.nx + tracker.nw * (1 + pad)), y1 = Math.min(1f, tracker.ny + tracker.nh * (1 + pad));
        int cx = (int) (x0 * ow), cy = (int) (y0 * oh), cw = (int) ((x1 - x0) * ow), ch = (int) ((y1 - y0) * oh);
        if (cw < 32 || ch < 32) return;
        float sc = Math.min(1f, 384f / Math.max(cw, ch));
        int w = Math.max(2, (int) (cw * sc)), h = Math.max(2, (int) (ch * sc));
        int[] px = new int[w * h];
        int base = ow * oh;
        for (int y = 0; y < h; y++) {
            int sy = Math.min(oh - 1, cy + y * ch / h);
            for (int x = 0; x < w; x++) {
                int sx = Math.min(ow - 1, cx + x * cw / w);
                int Y = nv[sy * ow + sx] & 0xFF;
                int ci = base + (sy >> 1) * ow + (sx & ~1);
                int V = (nv[ci] & 0xFF) - 128, U = (nv[ci + 1] & 0xFF) - 128;
                int r = clamp(Y + (int) (1.402f * V)), g = clamp(Y - (int) (0.344f * U + 0.714f * V)), b = clamp(Y + (int) (1.772f * U));
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        final Bitmap bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        final ExecutorService pex = poseExec;
        if (closed || pex == null) return;
        poseBusy.set(true);
        try { pex.execute(() -> {
            try {
                FacingEstimator.Result r = pe.estimate(bmp);
                if (!pe.error.isEmpty()) poseError = pe.error;
                String lab = (r != null && r.ok) ? r.label : "?";
                faceHist[faceHistN++ % faceHist.length] = lab;
                // majority of the last readings (smooths flicker)
                String best = lab; int bc = 0;
                for (String a : faceHist) { if (a == null) continue; int c = 0; for (String b2 : faceHist) if (a.equals(b2)) c++; if (c > bc) { bc = c; best = a; } }
                faceLabel = best;
                faceAng = (r != null && r.ok) ? Math.round(r.angle) : -1;
                faceMs = System.currentTimeMillis();
            } finally {
                poseBusy.set(false);
            }
        }); } catch (java.util.concurrent.RejectedExecutionException e) { poseBusy.set(false); }
    }


    // ---- Re-ID: find the locked person again after it was lost (OSNet fingerprints, runs only while sampling / searching) ----
    volatile boolean reidOn = true;
    volatile float reidTh = 0.62f;                   // cosine similarity needed to accept a match
    private NcnnReid reid;
    private boolean reidTried = false;
    private ExecutorService reidExec;
    private final AtomicBoolean reidBusy = new AtomicBoolean(false);
    private final List<float[]> gallery = java.util.Collections.synchronizedList(new ArrayList<float[]>());
    private static final int GALLERY_MAX = 12, GALLERY_ANCHORS = 4;
    private static final long SEARCH_DELAY_MS = 1000, SEARCH_MAX_MS = 60000;
    private int galleryRr = 0;
    private long lastSampleMs = 0, lostAt = 0, searchStartMs = 0, lastSearchMs = 0, foundMs = 0;
    volatile int rs = 0;                              // 0 idle, 1 searching, 2 found (shown for 3 s), 3 gave up
    volatile String reidError = "";
    volatile float reidSim = -1f;
    private float[] candBox = null;                   // used only on the Re-ID thread
    private int candStreak = 0;
    private volatile boolean reidRelock = false;      // the next pendingInit comes from Re-ID (keep the gallery and the old id)
    private int lastLockId = -1;

    void setReid(boolean on) { reidOn = on; if (!on) { rs = 0; } }
    void setReidTh(int pct) { reidTh = Math.max(0.40f, Math.min(0.90f, pct / 100f)); }

    private boolean reidReady() { NcnnReid r = reid; return r != null && r.ready; }
    /** Re-ID decides about re-locking (so the old "only one of its kind" guess must stay quiet). */
    private boolean reidGate() { return reidOn && reidReady() && gallery.size() >= 3 && "person".equals(trackLabel); }

    private void ensureReid() {
        if (reidTried || appCtx == null || closed) return;
        reidTried = true;
        if (reidExec == null) reidExec = Executors.newSingleThreadExecutor();
        final ExecutorService ex = reidExec;
        try { ex.execute(() -> {
            NcnnReid r = new NcnnReid(appCtx);
            if (closed) { r.close(); return; }
            reid = r;
            reidError = r.ready ? "" : r.error;
        }); } catch (java.util.concurrent.RejectedExecutionException e) { reidTried = false; }
    }

    private void resetGallery() { gallery.clear(); galleryRr = 0; lastSampleMs = 0; rs = 0; lostAt = 0; candBox = null; candStreak = 0; }

    /** ARGB crop (box in normalised frame coordinates) of the NV21 frame, stretched to NcnnReid.W x NcnnReid.H. */
    private static int[] cropArgb(byte[] nv, int ow, int oh, float bx, float by, float bw, float bh) {
        int cx = Math.max(0, Math.min(ow - 2, Math.round(bx * ow))), cy = Math.max(0, Math.min(oh - 2, Math.round(by * oh)));
        int cw = Math.max(8, Math.min(ow - cx, Math.round(bw * ow))), ch = Math.max(8, Math.min(oh - cy, Math.round(bh * oh)));
        int w = NcnnReid.W, h = NcnnReid.H;
        int[] px = new int[w * h];
        int base = ow * oh;
        for (int y = 0; y < h; y++) {
            int sy = Math.min(oh - 1, cy + y * ch / h);
            for (int x = 0; x < w; x++) {
                int sx = Math.min(ow - 1, cx + x * cw / w);
                int Y = nv[sy * ow + sx] & 0xFF;
                int ci = base + (sy >> 1) * ow + (sx & ~1);
                int V = (nv[ci] & 0xFF) - 128, U = (nv[ci + 1] & 0xFF) - 128;
                int r = clamp(Y + (int) (1.402f * V)), g = clamp(Y - (int) (0.344f * U + 0.714f * V)), b = clamp(Y + (int) (1.772f * U));
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return px;
    }

    /** Similarity of one embedding to the gallery: mean of the best three cosine values. */
    private float gallerySim(float[] e) {
        float b1 = -1, b2 = -1, b3 = -1; int n = 0;
        synchronized (gallery) {
            for (float[] g : gallery) {
                float c = NcnnReid.cosine(e, g); n++;
                if (c > b1) { b3 = b2; b2 = b1; b1 = c; } else if (c > b2) { b3 = b2; b2 = c; } else if (c > b3) b3 = c;
            }
        }
        if (n == 0) return -1;
        if (n == 1) return b1;
        if (n == 2) return (b1 + b2) / 2f;
        return (b1 + b2 + b3) / 3f;
    }

    /** Called every frame. While tracking: collect clean pictures of the target. While lost: look for it again. */
    private void reidTick(byte[] nv, int ow, int oh, long now) {
        if (!reidOn || closed) { if (rs != 0) rs = 0; return; }
        int st = tracker.state;
        if (st == Tracker.OFF) { lostAt = 0; if (rs != 0) rs = 0; return; }
        if (!"person".equals(trackLabel)) return;                  // Re-ID is for people only
        ensureReid();
        if (!reidReady()) return;
        if (st == Tracker.TRACKING) {
            lostAt = 0;
            if (rs == 1) { rs = 2; foundMs = now; }
            else if ((rs == 2 && now - foundMs > 3000) || rs == 3) rs = 0;
            sampleTarget(nv, ow, oh, now);
            return;
        }
        // ---- LOST
        if (lostAt == 0) lostAt = now;
        if (gallery.size() < 3 || !"person".equals(trackLabel)) return;
        if (now - lostAt < SEARCH_DELAY_MS) return;
        if (rs != 1 && rs != 3) { rs = 1; searchStartMs = now; candBox = null; candStreak = 0; reidSim = -1f; }
        if (rs == 3) return;
        if (now - searchStartMs > SEARCH_MAX_MS) { rs = 3; return; }
        if (reidBusy.get() || now - lastSearchMs < 250 || now - detTimeMs > 1500) return;
        // candidates: persons seen by the detector, largest first
        List<Detector.Det> L = dets, cands = new ArrayList<>();
        for (Detector.Det d : L) if ("person".equals(d.label) && d.score >= 0.40f && d.h >= 0.10f) cands.add(d);
        if (cands.isEmpty()) { candStreak = 0; candBox = null; return; }
        java.util.Collections.sort(cands, (a, b) -> Float.compare(b.w * b.h, a.w * a.h));
        if (cands.size() > 4) cands = new ArrayList<>(cands.subList(0, 4));
        final int n = cands.size();
        final int[][] crops = new int[n][];
        final float[][] boxes = new float[n][];
        for (int i = 0; i < n; i++) {
            Detector.Det d = cands.get(i);
            boxes[i] = new float[]{d.x, d.y, d.w, d.h};
            crops[i] = cropArgb(nv, ow, oh, d.x, d.y, d.w, d.h);
        }
        lastSearchMs = now;
        final ExecutorService ex = reidExec; final NcnnReid r = reid;
        if (ex == null || r == null) return;
        reidBusy.set(true);
        try { ex.execute(() -> {
            try {
                if (closed || rs != 1) return;
                float best = -1, second = -1; int bi = -1;
                for (int i = 0; i < n; i++) {
                    float[] e = r.embed(crops[i], NcnnReid.W, NcnnReid.H);
                    if (e == null) continue;
                    float sim = gallerySim(e);
                    if (sim > best) { second = best; best = sim; bi = i; } else if (sim > second) second = sim;
                }
                if (!r.error.isEmpty()) reidError = r.error;
                if (bi < 0) { candStreak = 0; candBox = null; return; }
                reidSim = best;
                boolean good = best >= reidTh && (second < 0 || best - second >= 0.04f);
                if (!good) { candStreak = 0; candBox = null; return; }
                float[] bb = boxes[bi];
                if (candBox != null && iou(candBox[0], candBox[1], candBox[2], candBox[3], bb[0], bb[1], bb[2], bb[3]) > 0.25f) candStreak++;
                else candStreak = 1;
                candBox = bb;
                if (candStreak >= 2 && rs == 1 && !closed) {            // same person matched twice in a row: lock on again
                    candStreak = 0;
                    trackLabel = "person";
                    reidRelock = true;
                    pendingInit = new float[]{bb[0], bb[1], bb[2], bb[3]};
                    rs = 2; foundMs = System.currentTimeMillis();
                }
            } finally {
                reidBusy.set(false);
            }
        }); } catch (java.util.concurrent.RejectedExecutionException e) { reidBusy.set(false); }
    }

    /** Takes a clean picture of the tracked person now and then (nobody overlapping, whole body inside the frame). */
    private void sampleTarget(byte[] nv, int ow, int oh, long now) {
        if (lockId < 0 || reidBusy.get()) return;
        long gap = gallery.size() < 8 ? 350 : 4000;
        if (now - lastSampleMs < gap || now - detTimeMs > 1500) return;
        ByteTrack.Trk lt = bt.byId(lockId);
        if (lt == null || lt.state != ByteTrack.TRACKED || !"person".equals(lt.label)) return;
        if (lt.x < 0.01f || lt.y < 0.01f || lt.x + lt.w > 0.99f || lt.y + lt.h > 0.99f || lt.h < 0.12f || lt.w < 0.04f) return;
        for (ByteTrack.Trk o : btOut)
            if (o.id != lockId && "person".equals(o.label) && iou(lt.x, lt.y, lt.w, lt.h, o.x, o.y, o.w, o.h) > 0.03f) return;
        lastSampleMs = now;
        final int[] crop = cropArgb(nv, ow, oh, lt.x, lt.y, lt.w, lt.h);
        final ExecutorService ex = reidExec; final NcnnReid r = reid;
        if (ex == null || r == null) return;
        final int lockAtStart = lockId;
        reidBusy.set(true);
        try { ex.execute(() -> {
            try {
                if (closed || lockAtStart != lockId) return;
                float[] e = r.embed(crop, NcnnReid.W, NcnnReid.H);
                if (e == null) { if (!r.error.isEmpty()) reidError = r.error; return; }
                synchronized (gallery) {
                    if (gallery.size() < 8) { gallery.add(e); return; }
                    float mx = -1; for (float[] g : gallery) mx = Math.max(mx, NcnnReid.cosine(e, g));
                    if (mx > 0.93f) return;                              // nothing new in this view
                    if (gallery.size() < GALLERY_MAX) gallery.add(e);
                    else gallery.set(GALLERY_ANCHORS + (galleryRr++ % (GALLERY_MAX - GALLERY_ANCHORS)), e);
                }
            } finally {
                reidBusy.set(false);
            }
        }); } catch (java.util.concurrent.RejectedExecutionException e) { reidBusy.set(false); }
    }

    private NanoTracker nano;
    private boolean nanoTried = false;
    volatile int trackerPref = 0;                    // 0 = NanoTrack (if available), 1 = built-in ZNCC
    private boolean nanoActive = false;              // nano was initialised on the current target
    private int nanoLow = 0;
    volatile String trackerName = "zncc";
    volatile String nanoError = "";

    private boolean wantNano() {
        if (trackerPref != 0) return false;
        if (!nanoTried && appCtx != null) {
            nanoTried = true;
            nano = new NanoTracker(appCtx);
            if (!nano.ready) nanoError = nano.error;
        }
        return nano != null && nano.ready;
    }
    private void initNano(byte[] nv, int ow, int oh, float x, float y, float w, float h) {
        nanoActive = false; nanoLow = 0;
        if (wantNano() && nano.init(nv, ow, oh, x, y, w, h)) { nanoActive = true; trackerName = "nano"; }
        else { trackerName = "zncc"; if (nano != null && !nano.ready) nanoError = nano.error; }
    }

    void start(Context ctx, int pref) {
        if (detExec != null) return;
        closed = false;
        appCtx = ctx.getApplicationContext();
        modelPref = pref;
        detExec = Executors.newSingleThreadExecutor();
        detExec.execute(this::loadBackend);
    }

    /** Switch the detection model (runs on the detector thread, after any detection in progress). */
    void setModel(int pref) {
        if (pref == modelPref || detExec == null) return;
        modelPref = pref;
        final Backend old = backend;
        backend = null;
        model = "loading";
        detExec.execute(() -> {
            try { if (old != null) old.close(); } catch (Throwable ignored) { }
            loadBackend();
        });
    }

    private void loadBackend() {
        error = "";
        Context app = appCtx;
        if (modelPref == 2) {                                    // YOLO11n 416 on NCNN (Vulkan GPU if possible)
            final NcnnYolo n = new NcnnYolo(app);
            if (n.ready && !closed) {
                backend = new Backend() {
                    public boolean ready() { return n.ready; }
                    public java.util.List<Detector.Det> detect(Bitmap b) { return n.detect(b); }
                    public void close() { n.close(); }
                };
                model = "yolo11n-ncnn-" + n.info;
                return;
            }
            error = n.error;
            model = "none";                          // chosen but not usable: do NOT silently switch
            return;
        }
        if (modelPref == 0) {
            if (YoloDetector.present(app)) {
                final YoloDetector y = new YoloDetector(app);
                if (y.ready) {
                    backend = new Backend() {
                        public boolean ready() { return y.ready; }
                        public java.util.List<Detector.Det> detect(Bitmap b) { return y.detect(b); }
                        public void close() { y.close(); }
                    };
                    model = "yolo11n";
                    return;
                }
                error = y.error;
            } else {
                error = "yolo11n.tflite not in app";
            }
            model = "none";                          // YOLO was chosen but is not usable: do NOT silently switch
            return;
        }
        final Detector m = new Detector(app);
        if (!m.ready) { error = m.error; model = "none"; return; }
        backend = new Backend() {
            public boolean ready() { return m.ready; }
            public java.util.List<Detector.Det> detect(Bitmap b) { return m.detect(b); }
            public void close() { m.close(); }
        };
        model = "efficientdet";
    }

    /**
     * Stops everything. The native models (YOLO/TFLite, NCNN, MediaPipe pose) must never be closed while a worker
     * thread is still inside them (that was the STOP -> START crash), so the threads are waited for first.
     * If a thread does not finish in time the models are left open (a small leak) instead of crashing the app.
     */
    void close() {
        closed = true;
        tracker.stop();
        ExecutorService de = detExec, pe = poseExec, re = reidExec;
        detExec = null; poseExec = null; reidExec = null;
        if (de != null) de.shutdownNow();
        if (pe != null) pe.shutdownNow();
        if (re != null) re.shutdownNow();
        boolean detDone = true, poseDone = true, reidDone = true;
        try { if (de != null) detDone = de.awaitTermination(4, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { detDone = false; Thread.currentThread().interrupt(); }
        try { if (pe != null) poseDone = pe.awaitTermination(4, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { poseDone = false; Thread.currentThread().interrupt(); }
        try { if (re != null) reidDone = re.awaitTermination(4, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { reidDone = false; Thread.currentThread().interrupt(); }
        NcnnReid rd = reid;
        reid = null; reidTried = false;
        if (reidDone) { try { if (rd != null) rd.close(); } catch (Throwable ignored) { } }
        reidBusy.set(false); resetGallery(); lastLockId = -1; reidError = ""; reidSim = -1f;
        Backend b = backend;
        backend = null;
        if (detDone) { try { if (b != null) b.close(); } catch (Throwable ignored) { } }
        PoseEstimator p = pose;
        pose = null; poseTried = false;
        if (poseDone) { try { if (p != null) p.close(); } catch (Throwable ignored) { } }
        detBusy.set(false); poseBusy.set(false);
        pendingInit = null; pendingTap = null; trackLabel = null; lockId = -1;
        synchronized (bt) { bt.reset(); }
        btOut = new ArrayList<>();
        dets = new ArrayList<>();
        model = "none";
    }

    // ------------------------------------------------------------ commands (from the HTTP server)
    void startBox(float x, float y, float w, float h) {
        manualBox = true; trackLabel = null;
        pendingInit = new float[]{x, y, w, h};
    }

    boolean busyTrack() { return pendingInit != null || pendingTap != null; }

    void tap(float x, float y) {
        pendingTap = new float[]{x, y};
    }

    void setTracker(int pref) { trackerPref = pref == 1 ? 1 : 0; if (trackerPref == 1) { nanoActive = false; trackerName = "zncc"; } }

    void stopTrack() {
        nanoActive = false; lockId = -1; lastLockId = -1;
        pendingInit = null; pendingTap = null; trackLabel = null; tracker.stop();
        reidRelock = false; resetGallery();
    }

    void setDet(Boolean on, Integer rate) {
        if (on != null) detOn = on;
        if (rate != null) detRate = Math.max(1, Math.min(30, rate));
    }

    // ------------------------------------------------------------ per frame
    /** nv21 is ow x oh (NV21). Runs tracker, feeds the detector, then paints boxes into nv21. */
    void process(byte[] nv21, int ow, int oh, long nowMs) {
        curNv = nv21; curOw = ow; curOh = oh;
        boolean tracking = tracker.state != Tracker.OFF || pendingInit != null || pendingTap != null;
        if (detOn || tracking) maybeDetect(nv21, ow, oh, nowMs);
        if (tracking) runTracker(nv21, ow, oh);
        maybePose(nv21, ow, oh, nowMs);
        reidTick(nv21, ow, oh, nowMs);
        drawOverlay(nv21, ow, oh);
    }

    private void runTracker(byte[] nv, int ow, int oh) {
        int gw = TRACK_W, gh = Math.max(8, Math.round(TRACK_W * (float) oh / ow));
        if (gray == null || gray.length != gw * gh) gray = new byte[gw * gh];
        float fx = ow / (float) gw, fy = oh / (float) gh;
        for (int y = 0; y < gh; y++) {
            int sy = Math.min(oh - 2, (int) (y * fy)) * ow;
            for (int x = 0; x < gw; x++) {
                int sx = Math.min(ow - 2, (int) (x * fx));
                int a = nv[sy + sx] & 0xFF, b = nv[sy + sx + 1] & 0xFF,
                    c = nv[sy + ow + sx] & 0xFF, d = nv[sy + ow + sx + 1] & 0xFF;
                gray[y * gw + x] = (byte) ((a + b + c + d) >> 2);
            }
        }
        float[] tp = pendingTap;
        if (tp != null) { pendingTap = null; handleTap(tp[0], tp[1]); }
        float[] p = pendingInit;
        if (p != null) {
            pendingInit = null;
            tracker.init(gray, gw, gh, p[0], p[1], p[2], p[3]);
            lockId = bt.bestId(p[0], p[1], p[2], p[3], 0.40f);
            if (reidRelock) {                                   // found again by Re-ID: keep the gallery and show the old id number
                reidRelock = false;
                if (lockId >= 0 && lastLockId >= 0 && lockId != lastLockId && bt.renumber(lockId, lastLockId)) lockId = lastLockId;
            } else {                                            // a new target chosen by the user: start a new gallery
                resetGallery();
                lastLockId = lockId;
            }
            initNano(nv, ow, oh, p[0], p[1], p[2], p[3]);
            if (trackLabel == null || manualBox) {
                manualBox = false; trackLabel = null; float bi = 0.5f;
                for (Detector.Det d : dets) {
                    float i = iou(p[0], p[1], p[2], p[3], d.x, d.y, d.w, d.h);
                    if (i > bi) { bi = i; trackLabel = d.label; }
                }
            }
        } else {
            if (nanoActive && nano != null && nano.ready) {
                float[] r = nano.update(nv, ow, oh);
                if (r != null && nano.score >= 0.30f) {
                    nanoLow = 0;
                    tracker.force(Tracker.TRACKING, nano.score, r[0], r[1], r[2], r[3]);
                } else {
                    if (r != null) tracker.force(tracker.state, nano.score, r[0], r[1], r[2], r[3]);
                    if (++nanoLow > 12) tracker.force(Tracker.LOST, nano.score, tracker.nx, tracker.ny, tracker.nw, tracker.nh);
                }
                if (!nano.ready) { nanoActive = false; trackerName = "zncc"; nanoError = nano.error; }
            } else {
                tracker.update(gray, gw, gh);
            }
            reconcile(gray, gw, gh);
        }
    }

    private void maybeDetect(byte[] nv, int ow, int oh, long now) {
        Backend d = backend;
        ExecutorService ex = detExec;
        if (closed || !detOn || d == null || !d.ready() || detBusy.get() || ex == null) return;
        if (now - lastDetMs < 1000L / Math.max(1, detRate)) return;
        lastDetMs = now;
        int w = Math.min(ow, 640), h = Math.max(2, Math.round(oh * (w / (float) ow)));
        int[] px = new int[w * h];
        int base = ow * oh;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sx = Math.min(ow - 1, x * ow / w), sy = Math.min(oh - 1, y * oh / h);
                int Y = nv[sy * ow + sx] & 0xFF;
                int ci = base + (sy >> 1) * ow + (sx & ~1);
                int V = (nv[ci] & 0xFF) - 128, U = (nv[ci + 1] & 0xFF) - 128;
                int r = clamp(Y + (int) (1.402f * V)), g = clamp(Y - (int) (0.344f * U + 0.714f * V)), b = clamp(Y + (int) (1.772f * U));
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        final Bitmap in = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        detBusy.set(true);
        try { ex.execute(() -> {
            try {
                List<Detector.Det> all = d.detect(in);
                List<Detector.Det> shown = new ArrayList<>();
                for (Detector.Det x : all) if (x.score >= 0.35f) shown.add(x);
                long tnow = System.currentTimeMillis();
                bt.update(all, tnow);
                btOut = bt.active(tnow);
                dets = shown;
                detTimeMs = tnow;
                detSeq++;
            } finally {
                detBusy.set(false);
            }
        }); } catch (java.util.concurrent.RejectedExecutionException e) { detBusy.set(false); }
    }

    private static int clamp(int v) { return v < 0 ? 0 : Math.min(255, v); }

    private static float iou(float ax, float ay, float aw, float ah, float bx, float by, float bw, float bh) {
        float x1 = Math.max(ax, bx), y1 = Math.max(ay, by), x2 = Math.min(ax + aw, bx + bw), y2 = Math.min(ay + ah, by + bh);
        float inter = Math.max(0, x2 - x1) * Math.max(0, y2 - y1);
        float uni = aw * ah + bw * bh - inter;
        return uni <= 0 ? 0 : inter / uni;
    }

    private void handleTap(float tx, float ty) {
        List<Detector.Det> L = dets;
        Detector.Det best = null; float bestA = 9f;
        for (Detector.Det d : L)
            if (tx >= d.x && tx <= d.x + d.w && ty >= d.y && ty <= d.y + d.h && d.w * d.h < bestA) { best = d; bestA = d.w * d.h; }
        if (best == null) {
            float bd = 0.15f;
            for (Detector.Det d : L) {
                float dd = (float) Math.hypot(d.x + d.w / 2 - tx, d.y + d.h / 2 - ty);
                if (dd < bd) { bd = dd; best = d; }
            }
        }
        if (best == null) { error = "no detected object there (draw a box instead)"; return; }
        trackLabel = best.label;
        pendingInit = new float[]{best.x, best.y, best.w, best.h};
    }

    /** Detection-driven tracking: every new detection of the same class re-anchors the tracker. */
    private void reconcile(byte[] g, int gw, int gh) {
        if (detSeq == detHandled) return;
        detHandled = detSeq;
        long now = System.currentTimeMillis();
        if (now - detTimeMs > 1500) return;
        String lab = trackLabel;
        if (tracker.state == Tracker.OFF) return;
        // 1) follow the persistent ByteTrack id (survives other people walking past, short occlusions)
        if (lockId >= 0) {
            ByteTrack.Trk lt = bt.byId(lockId);
            if (lt != null && lt.state == ByteTrack.TRACKED && now - detTimeMs < 1500) {
                boolean ok;
                if (tracker.state == Tracker.TRACKING) {
                    float ov = iou(tracker.nx, tracker.ny, tracker.nw, tracker.nh, lt.x, lt.y, lt.w, lt.h);
                    if (ov > 0.65f) return;                      // NanoTrack is already on it: leave it alone (smooth)
                    ok = ov > 0.15f;                             // drifted a little: re-anchor on the same id
                } else ok = true;                                // lost: jump back to the same id
                if (ok) {
                    lostSince = 0;
                    tracker.init(g, gw, gh, lt.x, lt.y, lt.w, lt.h);
                    if (curNv != null) initNano(curNv, curOw, curOh, lt.x, lt.y, lt.w, lt.h);
                    return;
                }
            }
            if (lt != null && tracker.state == Tracker.TRACKING) return;     // id still alive but hidden: keep following with NanoTrack
        }
        if (lab == null) return;
        List<Detector.Det> L = dets;
        float tx = tracker.nx + tracker.nw / 2f, ty = tracker.ny + tracker.nh / 2f;
        Detector.Det pick = null;
        if (tracker.state == Tracker.TRACKING) {
            lostSince = 0;
            float bi = 0.2f;
            for (Detector.Det d : L) {
                if (!lab.equals(d.label)) continue;
                float i = iou(tracker.nx, tracker.ny, tracker.nw, tracker.nh, d.x, d.y, d.w, d.h);
                if (i > bi) { bi = i; pick = d; }
            }
        } else {                                                  // LOST: look for the same kind of object again
            if (reidGate()) return;                               // a person with a Re-ID gallery: only Re-ID may take it back
            if (lostSince == 0) lostSince = now;
            float bi = 0.05f, bd = 0.20f;
            int same = 0; Detector.Det only = null;
            for (Detector.Det d : L) {
                if (!lab.equals(d.label)) continue;
                same++; only = d;
                float i = iou(tracker.nx, tracker.ny, tracker.nw, tracker.nh, d.x, d.y, d.w, d.h);
                if (i > bi) { bi = i; pick = d; }
            }
            if (pick == null) {
                for (Detector.Det d : L) {
                    if (!lab.equals(d.label)) continue;
                    float dd = (float) Math.hypot(d.x + d.w / 2 - tx, d.y + d.h / 2 - ty);
                    if (dd < bd) { bd = dd; pick = d; }
                }
            }
            if (pick == null && same == 1 && now - lostSince < 5000) pick = only;   // the only one of its kind
        }
        if (pick != null) {
            tracker.init(g, gw, gh, pick.x, pick.y, pick.w, pick.h); lostSince = 0;
            if (curNv != null) initNano(curNv, curOw, curOh, pick.x, pick.y, pick.w, pick.h);
        }
    }

    // ------------------------------------------------------------ status
    String json() {
        int st = tracker.state;
        StringBuilder sb = new StringBuilder();
        sb.append("\"track\":{\"state\":").append(pendingInit != null && st == Tracker.OFF ? 3 : st)
          .append(",\"score\":").append(String.format(java.util.Locale.ROOT, "%.2f", tracker.score))
          .append(",\"x\":").append(String.format(java.util.Locale.ROOT, "%.4f", tracker.nx))
          .append(",\"y\":").append(String.format(java.util.Locale.ROOT, "%.4f", tracker.ny))
          .append(",\"w\":").append(String.format(java.util.Locale.ROOT, "%.4f", tracker.nw))
          .append(",\"h\":").append(String.format(java.util.Locale.ROOT, "%.4f", tracker.nh)).append("}");
        sb.append(",\"det\":{\"on\":").append(detOn).append(",\"rate\":").append(detRate)
          .append(",\"ready\":").append(backend != null && backend.ready())
          .append(",\"model\":\"").append(model).append("\"")
          .append(",\"dm\":").append(modelPref)
          .append(",\"tm\":").append(trackerPref)
          .append(",\"tk\":\"").append(trackerName).append("\"")
          .append(",\"pose\":").append(poseOn ? 1 : 0)
          .append(",\"face\":\"").append(faceLabel).append("\"")
          .append(",\"fa\":").append(faceAng)
          .append(",\"n\":").append(dets.size())
          .append(",\"lock\":").append(lockId)
          .append(",\"ids\":").append(btOut.size())
          .append(",\"reid\":{\"on\":").append(reidOn ? 1 : 0).append(",\"rdy\":").append(reidReady() ? 1 : 0)
          .append(",\"g\":").append(gallery.size()).append(",\"rs\":").append(rs == 2 && System.currentTimeMillis() - foundMs > 3000 ? 0 : rs)
          .append(",\"sim\":").append(String.format(java.util.Locale.ROOT, "%.2f", reidSim)).append(",\"th\":").append(Math.round(reidTh * 100)).append("}")
          .append(",\"label\":\"").append(trackLabel == null ? "" : trackLabel).append("\"}");
        return sb.toString();
    }

    // ------------------------------------------------------------ painting boxes into NV21
    private void drawOverlay(byte[] nv, int ow, int oh) {
        long now = System.currentTimeMillis();
        if (detOn && now - detTimeMs < 1500) {
            for (ByteTrack.Trk d : btOut) {
                if (tracker.state != Tracker.OFF && iou(tracker.nx, tracker.ny, tracker.nw, tracker.nh, d.x, d.y, d.w, d.h) > 0.5f) continue;
                int[] c = "person".equals(d.label) ? new int[]{157, 183, 45}
                        : isVehicle(d.label) ? new int[]{210, 51, 160} : new int[]{177, 66, 184};
                rect(nv, ow, oh, d.x, d.y, d.w, d.h, c, 2);
                digits(nv, ow, oh, d.x, d.y, d.id, c);
            }
        }
        int st = tracker.state;
        if (st != Tracker.OFF) {
            int[] tc = st == Tracker.TRACKING ? new int[]{182, 94, 42} : new int[]{118, 95, 226};
            rect(nv, ow, oh, tracker.nx, tracker.ny, tracker.nw, tracker.nh, tc, 3);
            if (lockId >= 0) digits(nv, ow, oh, tracker.nx, tracker.ny, lockId, tc);
        }
    }

    // tiny 3x5 digit font for the ids (no text rendering is available on the raw NV21 frame)
    private static final String[] FONT = {"111101101101111", "010110010010111", "111001111100111", "111001111001111", "101101111001001",
            "111100111001111", "111100111101111", "111001001001001", "111101111101111", "111101111001111"};
    private static void digits(byte[] nv, int ow, int oh, float nx, float ny, int n, int[] yuv) {
        String t = Integer.toString(Math.max(0, n));
        int sc = Math.max(2, oh / 160);                      // pixel size of one font dot
        int cw = 4 * sc, chh = 5 * sc;
        int x0 = Math.max(0, Math.round(nx * ow)), y0 = Math.round(ny * oh) - chh - 4;
        if (y0 < 2) y0 = Math.round(ny * oh) + 4;
        for (int k = 0; k < t.length(); k++) {
            String g = FONT[t.charAt(k) - '0'];
            for (int gy = 0; gy < 5; gy++)
                for (int gx = 0; gx < 3; gx++)
                    if (g.charAt(gy * 3 + gx) == '1')
                        for (int dy = 0; dy < sc; dy++)
                            for (int dx = 0; dx < sc; dx++)
                                px(nv, ow, oh, x0 + k * cw + gx * sc + dx, y0 + gy * sc + dy, yuv);
        }
    }

    private static boolean isVehicle(String l) {
        return l.equals("car") || l.equals("bus") || l.equals("truck") || l.equals("motorcycle")
                || l.equals("bicycle") || l.equals("train") || l.equals("boat") || l.equals("airplane");
    }

    private static void rect(byte[] nv, int ow, int oh, float nx, float ny, float nw, float nh, int[] yuv, int t) {
        int x0 = Math.max(0, Math.round(nx * ow)), y0 = Math.max(0, Math.round(ny * oh));
        int x1 = Math.min(ow - 1, Math.round((nx + nw) * ow)), y1 = Math.min(oh - 1, Math.round((ny + nh) * oh));
        if (x1 - x0 < 4 || y1 - y0 < 4) return;
        for (int k = 0; k < t; k++) {
            for (int x = x0; x <= x1; x++) { px(nv, ow, oh, x, y0 + k, yuv); px(nv, ow, oh, x, y1 - k, yuv); }
            for (int y = y0; y <= y1; y++) { px(nv, ow, oh, x0 + k, y, yuv); px(nv, ow, oh, x1 - k, y, yuv); }
        }
    }

    private static void px(byte[] nv, int ow, int oh, int x, int y, int[] yuv) {
        if (x < 0 || y < 0 || x >= ow || y >= oh) return;
        nv[y * ow + x] = (byte) yuv[0];
        int ci = ow * oh + (y >> 1) * ow + (x & ~1);
        nv[ci] = (byte) yuv[2];
        nv[ci + 1] = (byte) yuv[1];
    }
}
