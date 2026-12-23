package lk.dronep2p

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.webrtc.DataChannel
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var localSdp: EditText
    private lateinit var remoteSdp: EditText
    private lateinit var received: TextView
    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var isDroneSide = false
    private var roleChosen = false

    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(this).createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        buildUi()
        status.text = "WebRTC ready. Select a phone role."
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 18)
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val heading = TextView(this).apply {
            text = "DRONE P2P — CONNECTION TEST"
            textSize = 20f
        }
        status = TextView(this).apply { textSize = 16f; setPadding(0, 12, 0, 12) }
        val roleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val drone = Button(this).apply {
            text = "DRONE / OFFER"
            setOnClickListener { startDroneSide() }
        }
        val ground = Button(this).apply {
            text = "GROUND / ANSWER"
            setOnClickListener { startGroundSide() }
        }
        roleRow.addView(drone, LinearLayout.LayoutParams(0, -2, 1f))
        roleRow.addView(ground, LinearLayout.LayoutParams(0, -2, 1f))

        localSdp = EditText(this).apply {
            hint = "Your generated SDP appears here"
            minLines = 5
            gravity = Gravity.TOP
            textSize = 11f
        }
        remoteSdp = EditText(this).apply {
            hint = "Paste the other phone's SDP here"
            minLines = 5
            gravity = Gravity.TOP
            textSize = 11f
        }
        val copy = Button(this).apply {
            text = "COPY MY SDP"
            setOnClickListener {
                val value = localSdp.text.toString()
                if (value.isNotBlank()) {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("WebRTC SDP", value))
                    status.text = "SDP copied. Send it to the other phone."
                } else status.text = "No SDP yet. Start your role first."
            }
        }
        val apply = Button(this).apply {
            text = "APPLY OTHER PHONE SDP"
            setOnClickListener { applyRemoteSdp() }
        }
        val test = Button(this).apply {
            text = "SEND TEST MESSAGE"
            setOnClickListener { sendTestMessage() }
        }
        received = TextView(this).apply {
            text = "Received message: —"
            textSize = 16f
            setPadding(0, 12, 0, 12)
        }

        content.addView(heading)
        content.addView(status)
        content.addView(roleRow)
        content.addView(TextView(this).apply { text = "MY SDP (copy this to the other phone)" })
        content.addView(localSdp, LinearLayout.LayoutParams(-1, 260))
        content.addView(copy)
        content.addView(TextView(this).apply { text = "OTHER PHONE SDP (paste here)" })
        content.addView(remoteSdp, LinearLayout.LayoutParams(-1, 220))
        content.addView(apply)
        content.addView(test)
        content.addView(received)
        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
    }

    private fun createPeer() {
        dataChannel?.dispose()
        peer?.close()
        dataChannel = null
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                runOnUiThread { status.text = "Connection: $state" }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    runOnUiThread { status.text = "ICE gathering complete. Copy your SDP." }
                }
            }
            override fun onIceCandidate(candidate: org.webrtc.IceCandidate?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out org.webrtc.IceCandidate>?) {}
            override fun onAddStream(stream: org.webrtc.MediaStream?) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {
                if (channel != null) attachDataChannel(channel)
            }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {}
            override fun onTrack(transceiver: org.webrtc.RtpTransceiver?) {}
        }
        peer = factory?.createPeerConnection(iceServers, observer)
        if (peer == null) status.text = "ERROR: Could not create WebRTC peer."
    }

    private fun startDroneSide() {
        isDroneSide = true
        roleChosen = true
        localSdp.setText("")
        remoteSdp.setText("")
        received.text = "Received message: —"
        createPeer()
        val pc = peer ?: return
        val init = DataChannel.Init()
        val channel = pc.createDataChannel("drone-control-test", init)
        attachDataChannel(channel)
        status.text = "Drone side: creating connection offer..."
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null) { showError("Offer creation returned empty result"); return }
                pc.setLocalDescription(simpleSdpObserver("Offer set locally"), desc)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) { showError("Create offer: $error") }
            override fun onSetFailure(error: String?) { showError("Set offer: $error") }
        }, MediaConstraints())
    }

    private fun startGroundSide() {
        isDroneSide = false
        roleChosen = true
        localSdp.setText("")
        remoteSdp.setText("")
        received.text = "Received message: —"
        createPeer()
        status.text = "Ground side ready. Paste the Drone offer, then Apply."
    }

    private fun applyRemoteSdp() {
        val pc = peer
        val raw = remoteSdp.text.toString().trim()
        if (!roleChosen || pc == null) {
            status.text = "Select DRONE or GROUND first."
            return
        }
        if (raw.isEmpty()) {
            status.text = "Paste the other phone's SDP first."
            return
        }
        val type = if (isDroneSide) SessionDescription.Type.ANSWER else SessionDescription.Type.OFFER
        status.text = "Applying remote ${type.canonicalForm()}..."
        pc.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                if (!isDroneSide) createAndSetAnswer(pc)
                else runOnUiThread { status.text = "Answer applied. Waiting for P2P connection..." }
            }
            override fun onCreateSuccess(desc: SessionDescription?) {}
            override fun onCreateFailure(error: String?) { showError("Remote SDP: $error") }
            override fun onSetFailure(error: String?) { showError("Apply remote SDP: $error") }
        }, SessionDescription(type, raw))
    }

    private fun createAndSetAnswer(pc: PeerConnection) {
        pc.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null) { showError("Answer creation returned empty result"); return }
                pc.setLocalDescription(simpleSdpObserver("Answer set locally"), desc)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) { showError("Create answer: $error") }
            override fun onSetFailure(error: String?) { showError("Set answer: $error") }
        }, MediaConstraints())
    }

    private fun simpleSdpObserver(label: String) = object : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() { waitForIceAndShow(label) }
        override fun onCreateFailure(error: String?) { showError(error) }
        override fun onSetFailure(error: String?) { showError(error) }
    }

    private fun waitForIceAndShow(label: String) {
        Thread {
            val deadline = System.currentTimeMillis() + 25000
            while (peer?.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE &&
                System.currentTimeMillis() < deadline) Thread.sleep(250)
            val description = peer?.localDescription
            runOnUiThread {
                if (description != null) {
                    localSdp.setText(description.description)
                    status.text = "$label. ICE complete — copy your SDP to the other phone."
                } else status.text = "ICE gathering timed out. Try again."
            }
        }.start()
    }

    private fun attachDataChannel(channel: DataChannel) {
        dataChannel = channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                runOnUiThread { status.text = "Data channel: ${channel.state()}" }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val message = String(bytes, Charsets.UTF_8)
                runOnUiThread { received.text = "Received message: $message" }
            }
        })
    }

    private fun sendTestMessage() {
        val channel = dataChannel
        if (channel == null || channel.state() != DataChannel.State.OPEN) {
            status.text = "Data channel is not OPEN yet. Check the connection on both phones."
            return
        }
        val bytes = "DRONE-P2P-TEST-OK".toByteArray(Charsets.UTF_8)
        val buffer = DataChannel.Buffer(ByteBuffer.wrap(bytes), false)
        val sent = channel.send(buffer)
        status.text = if (sent) "Test message sent. Check the other phone." else "Message send failed."
    }

    private fun showError(error: String?) {
        runOnUiThread { status.text = "ERROR: ${error ?: "Unknown WebRTC error"}" }
    }

    override fun onDestroy() {
        dataChannel?.dispose()
        peer?.close()
        factory?.dispose()
        super.onDestroy()
    }
}
