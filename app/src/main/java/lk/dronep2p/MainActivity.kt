package lk.dronep2p

import android.Manifest
import android.app.Activity
import android.os.Bundle
import android.content.pm.PackageManager
import android.view.ViewGroup
import android.widget.*
import org.webrtc.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var localSdp: EditText
    private lateinit var remoteSdp: EditText
    private lateinit var video: SurfaceViewRenderer
    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var capturer: VideoCapturer? = null
    private var source: VideoSource? = null
    private var helper: EglBase? = null
    private var localTrack: VideoTrack? = null
    private var isSender = false

    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 10)
        } else initWebRtc()
    }

    private fun buildUi() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }
        status = TextView(this).apply { text = "Ready — grant Camera permission"; textSize = 16f }
        val row = LinearLayout(this)
        val sender = Button(this).apply { text = "DRONE / SEND"; setOnClickListener { startSender() } }
        val receiver = Button(this).apply { text = "GROUND / RECEIVE"; setOnClickListener { startReceiver() } }
        row.addView(sender, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(receiver, LinearLayout.LayoutParams(0, -2, 1f))
        localSdp = EditText(this).apply {
            hint = "Local offer/answer appears here — copy all"
            minLines = 4; gravity = android.view.Gravity.TOP
        }
        remoteSdp = EditText(this).apply {
            hint = "Paste other phone's offer/answer here"
            minLines = 4; gravity = android.view.Gravity.TOP
        }
        val apply = Button(this).apply {
            text = "APPLY REMOTE SDP"
            setOnClickListener { applyRemote() }
        }
        video = SurfaceViewRenderer(this)
        layout.addView(status)
        layout.addView(row)
        layout.addView(TextView(this).apply { text = "1) Local SDP (copy to other phone)" })
        layout.addView(localSdp, LinearLayout.LayoutParams(-1, 0, 1f))
        layout.addView(TextView(this).apply { text = "2) Remote SDP (paste from other phone)" })
        layout.addView(remoteSdp, LinearLayout.LayoutParams(-1, 0, 1f))
        layout.addView(apply)
        layout.addView(video, LinearLayout.LayoutParams(-1, 260))
        setContentView(layout)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) initWebRtc()
        else status.text = "Camera permission required on Drone phone"
    }

    private fun initWebRtc() {
        if (factory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(this).createInitializationOptions()
        )
        helper = EglBase.create()
        video.init(helper!!.eglBaseContext, null)
        video.setMirror(true)
        val encoder = DefaultVideoEncoderFactory(helper!!.eglBaseContext, true, true)
        val decoder = DefaultVideoDecoderFactory(helper!!.eglBaseContext)
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoder).setVideoDecoderFactory(decoder).createPeerConnectionFactory()
        status.text = "WebRTC ready. Choose Drone or Ground."
    }

    private fun newPeer() {
        peer?.close()
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {
                runOnUiThread { status.text = "ICE: $s" }
            }
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) {
                    runOnUiThread { status.text = "ICE gathered. Copy Local SDP to other phone." }
                }
            }
            override fun onIceCandidate(c: IceCandidate?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onDataChannel(c: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track() as? VideoTrack
                track?.addSink(video)
            }
            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track() as? VideoTrack
                track?.addSink(video)
            }
        }
        peer = factory!!.createPeerConnection(iceServers, observer)
    }

    private fun startSender() {
        if (factory == null) { status.text = "Wait for WebRTC initialization"; return }
        isSender = true
        newPeer()
        val enumerator = Camera2Enumerator(this)
        val cameraName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
        if (cameraName == null) { status.text = "No camera found"; return }
        capturer = enumerator.createCapturer(cameraName, null)
        source = factory!!.createVideoSource(false)
        capturer!!.initialize(
            SurfaceTextureHelper.create("CaptureThread", helper!!.eglBaseContext),
            this, source!!.capturerObserver
        )
        capturer!!.startCapture(1280, 720, 30)
        localTrack = factory!!.createVideoTrack("drone-video", source)
        localTrack!!.addSink(video)
        val stream = factory!!.createLocalMediaStream("drone-stream")
        stream.addTrack(localTrack)
        peer!!.addStream(stream)
        peer!!.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {
                peer!!.setLocalDescription(object : SdpObserver {
                    override fun onSetSuccess() { waitForIceAndShow() }
                    override fun onSetFailure(e: String?) { showError(e) }
                    override fun onCreateSuccess(d: SessionDescription?) {}
                    override fun onCreateFailure(e: String?) { showError(e) }
                }, desc)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(e: String?) { showError(e) }
            override fun onSetFailure(e: String?) { showError(e) }
        }, MediaConstraints())
        status.text = "Creating offer..."
    }

    private fun startReceiver() {
        if (factory == null) { status.text = "Wait for WebRTC initialization"; return }
        isSender = false
        newPeer()
        status.text = "Ground receiver ready. Paste Drone offer, then Apply."
    }

    private fun applyRemote() {
        val text = remoteSdp.text.toString().trim()
        if (text.isEmpty() || peer == null) { status.text = "Choose Drone or Ground first; paste SDP"; return }
        val type = if (isSender) SessionDescription.Type.ANSWER else SessionDescription.Type.OFFER
        peer!!.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                if (!isSender) {
                    peer!!.createAnswer(object : SdpObserver {
                        override fun onCreateSuccess(desc: SessionDescription) {
                            peer!!.setLocalDescription(object : SdpObserver {
                                override fun onSetSuccess() { waitForIceAndShow() }
                                override fun onSetFailure(e: String?) { showError(e) }
                                override fun onCreateSuccess(d: SessionDescription?) {}
                                override fun onCreateFailure(e: String?) { showError(e) }
                            }, desc)
                        }
                        override fun onSetSuccess() {}
                        override fun onCreateFailure(e: String?) { showError(e) }
                        override fun onSetFailure(e: String?) { showError(e) }
                    }, MediaConstraints())
                } else runOnUiThread { status.text = "Answer applied. Connecting..." }
            }
            override fun onSetFailure(e: String?) { showError(e) }
            override fun onCreateSuccess(d: SessionDescription?) {}
            override fun onCreateFailure(e: String?) { showError(e) }
        }, SessionDescription(type, text))
    }

    private fun waitForIceAndShow() {
        Thread {
            val end = System.currentTimeMillis() + 18000
            while (peer?.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE &&
                System.currentTimeMillis() < end) Thread.sleep(200)
            val desc = peer?.localDescription
            runOnUiThread {
                if (desc != null) {
                    localSdp.setText(desc.description)
                    status.text = "SDP ready. Copy it to the other phone."
                } else status.text = "ICE gathering timeout — retry."
            }
        }.start()
    }

    private fun showError(e: String?) { runOnUiThread { status.text = "Error: ${e ?: "unknown"}" } }

    override fun onDestroy() {
        try { capturer?.stopCapture() } catch (_: Exception) {}
        peer?.close()
        localTrack?.dispose()
        source?.dispose()
        video.release()
        helper?.release()
        factory?.dispose()
        super.onDestroy()
    }
}
