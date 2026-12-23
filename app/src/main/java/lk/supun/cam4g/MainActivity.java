package lk.supun.cam4g;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.*;
import org.webrtc.*;

import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private EglBase egl;
    private PeerConnectionFactory factory;
    private Thread session;
    private EditText dbUrl, code, turnUrl, turnUser, turnPass;
    private TextView status;
    private FrameLayout videoBox;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                .builder(getApplicationContext()).createInitializationOptions());
        egl = EglBase.create();
        factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 48, 24, 24);
        dbUrl = field(root, "Firebase database URL", "db");
        turnUrl = field(root, "TURN url (optional) turn:host:3478", "turnUrl");
        turnUser = field(root, "TURN user (optional)", "turnUser");
        turnPass = field(root, "TURN password (optional)", "turnPass");
        code = field(root, "Code (viewer types it here)", null);

        LinearLayout buttons = new LinearLayout(this);
        button(buttons, "Camera", () -> {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            } else start(true);
        });
        button(buttons, "Viewer", () -> start(false));
        button(buttons, "Stop", () -> { stop(); status.setText("Stopped"); });
        root.addView(buttons);

        status = new TextView(this);
        status.setTextSize(20);
        status.setTextIsSelectable(true);
        root.addView(status);
        videoBox = new FrameLayout(this);
        root.addView(videoBox, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    private EditText field(LinearLayout parent, String hint, String key) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        if (key != null) {
            e.setTag(key);
            e.setText(getPreferences(MODE_PRIVATE).getString(key, ""));
        }
        parent.addView(e);
        return e;
    }

    private void button(LinearLayout parent, String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        parent.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) start(true);
    }

    private String text(EditText e) { return e.getText().toString().trim(); }

    private void say(Thread owner, String s) {
        runOnUiThread(() -> { if (session == owner) status.setText(s); });
    }

    private void stop() {
        if (session != null) session.interrupt();
        session = null;
    }

    private void start(boolean isCamera) {
        String db = text(dbUrl);
        String room = isCamera ? newCode() : text(code).toUpperCase(Locale.ROOT);
        if (!db.startsWith("https://") || room.length() != 8) {
            status.setText("Enter the https:// database URL" + (isCamera ? "" : " and the 8 letter code"));
            return;
        }
        SharedPreferences.Editor ed = getPreferences(MODE_PRIVATE).edit();
        for (EditText e : new EditText[]{dbUrl, turnUrl, turnUser, turnPass}) {
            ed.putString((String) e.getTag(), text(e));
        }
        ed.apply();
        stop();

        List<PeerConnection.IceServer> ice = new ArrayList<>();
        ice.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer());
        ice.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer());
        if (!text(turnUrl).isEmpty()) {
            ice.add(PeerConnection.IceServer.builder(text(turnUrl))
                    .setUsername(text(turnUser)).setPassword(text(turnPass)).createIceServer());
        }

        SurfaceViewRenderer view = new SurfaceViewRenderer(this);
        view.init(egl.getEglBaseContext(), null);
        view.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
        videoBox.removeAllViews();
        videoBox.addView(view, new FrameLayout.LayoutParams(-1, -1));

        Signaling signaling = new Signaling(db, room);
        session = new Thread(() -> run(isCamera, room, ice, view, signaling));
        status.setText("Starting...");
        session.start();
    }

    private static String newCode() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 8; i++) s.append(chars.charAt(r.nextInt(chars.length())));
        return s.toString();
    }

    private void run(boolean isCamera, String room, List<PeerConnection.IceServer> ice,
                     SurfaceViewRenderer view, Signaling signaling) {
        Thread me = Thread.currentThread();
        PeerConnection pc = null;
        CameraVideoCapturer capturer = null;
        SurfaceTextureHelper helper = null;
        VideoSource source = null;
        VideoTrack local = null;
        try {
            CountDownLatch gathered = new CountDownLatch(1);
            PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(ice);
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            pc = factory.createPeerConnection(config, new PeerConnection.Observer() {
                @Override public void onSignalingChange(PeerConnection.SignalingState s) { }
                @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
                    if (s == PeerConnection.IceConnectionState.FAILED) {
                        say(me, "Connection failed. A TURN server is probably needed.");
                    } else say(me, "Connection: " + s);
                }
                @Override public void onIceConnectionReceivingChange(boolean b) { }
                @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
                    if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown();
                }
                @Override public void onIceCandidate(IceCandidate c) { }
                @Override public void onIceCandidatesRemoved(IceCandidate[] c) { }
                @Override public void onAddStream(MediaStream s) { }
                @Override public void onRemoveStream(MediaStream s) { }
                @Override public void onDataChannel(DataChannel d) { }
                @Override public void onRenegotiationNeeded() { }
                @Override public void onAddTrack(RtpReceiver r, MediaStream[] s) {
                    if (r.track() instanceof VideoTrack) ((VideoTrack) r.track()).addSink(view);
                }
            });
            if (pc == null) throw new IllegalStateException("Could not create connection. Check TURN url.");

            if (isCamera) {
                Camera2Enumerator cameras = new Camera2Enumerator(this);
                String name = cameras.getDeviceNames()[0];
                for (String n : cameras.getDeviceNames()) {
                    if (cameras.isBackFacing(n)) { name = n; break; }
                }
                capturer = cameras.createCapturer(name, null);
                helper = SurfaceTextureHelper.create("capture", egl.getEglBaseContext());
                source = factory.createVideoSource(false);
                capturer.initialize(helper, getApplicationContext(), source.getCapturerObserver());
                capturer.startCapture(1280, 720, 30);
                local = factory.createVideoTrack("video", source);
                local.addSink(view);
                pc.addTrack(local, Collections.singletonList("cam"));

                setLocal(pc, gathered, true);
                signaling.put("offer", pc.getLocalDescription().description);
                say(me, "Code: " + room + "\nWaiting for viewer...");
                String answer = signaling.await("answer");
                setRemote(pc, SessionDescription.Type.ANSWER, answer);
                signaling.delete();
            } else {
                say(me, "Looking for camera...");
                setRemote(pc, SessionDescription.Type.OFFER, signaling.await("offer"));
                setLocal(pc, gathered, false);
                signaling.put("answer", pc.getLocalDescription().description);
                say(me, "Connecting...");
            }
            while (true) Thread.sleep(1000);
        } catch (InterruptedException ignored) {
            // Stop was pressed
        } catch (Exception e) {
            say(me, "Error: " + e.getMessage());
        } finally {
            if (isCamera) signaling.delete();
            if (capturer != null) {
                try { capturer.stopCapture(); } catch (InterruptedException ignored) { }
                capturer.dispose();
            }
            if (pc != null) pc.dispose();
            if (local != null) local.dispose();
            if (source != null) source.dispose();
            if (helper != null) helper.dispose();
            runOnUiThread(() -> { view.release(); videoBox.removeView(view); });
        }
    }

    private static class Sdp implements SdpObserver {
        final CompletableFuture<SessionDescription> result = new CompletableFuture<>();
        @Override public void onCreateSuccess(SessionDescription d) { result.complete(d); }
        @Override public void onSetSuccess() { result.complete(null); }
        @Override public void onCreateFailure(String s) { result.completeExceptionally(new RuntimeException(s)); }
        @Override public void onSetFailure(String s) { result.completeExceptionally(new RuntimeException(s)); }
    }

    /** Creates the offer or answer, applies it, then waits so all ICE candidates are inside the SDP. */
    private static void setLocal(PeerConnection pc, CountDownLatch gathered, boolean offer) throws Exception {
        Sdp create = new Sdp();
        if (offer) pc.createOffer(create, new MediaConstraints());
        else pc.createAnswer(create, new MediaConstraints());
        SessionDescription d = create.result.get(15, TimeUnit.SECONDS);
        Sdp set = new Sdp();
        pc.setLocalDescription(set, d);
        set.result.get(15, TimeUnit.SECONDS);
        gathered.await(10, TimeUnit.SECONDS);
    }

    private static void setRemote(PeerConnection pc, SessionDescription.Type type, String sdp) throws Exception {
        Sdp set = new Sdp();
        pc.setRemoteDescription(set, new SessionDescription(type, sdp));
        set.result.get(15, TimeUnit.SECONDS);
    }

    @Override
    protected void onDestroy() {
        stop();
        super.onDestroy();
    }
}
