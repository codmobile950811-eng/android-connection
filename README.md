# Drone P2P — connection-only test

This build intentionally has **no camera, microphone, or video code**. The first goal is to verify that two Android phones can establish a WebRTC peer-to-peer data-channel connection over their separate mobile internet connections.

## Build with GitHub Actions
1. Upload all project files to the root of a GitHub repository (replace the previous project files).
2. Open **Actions** and run **Build Android APK** or push a commit to `main`.
3. Download `DroneP2P-debug-apk` from the successful workflow run's Artifacts section.
4. Install the same APK on both phones.

## Connection test (manual SDP exchange)
1. Both phones need mobile internet access. For the first test, keep Wi-Fi off and use the separate SIM/data connections.
2. On Phone 1 tap **DRONE / OFFER**. Wait until ICE gathering is complete, then tap **COPY MY SDP**.
3. Transfer the copied offer text to Phone 2 (for example, paste it into a message to yourself or another text-transfer method).
4. On Phone 2 tap **GROUND / ANSWER**, paste Phone 1's offer into the remote SDP box, then tap **APPLY OTHER PHONE SDP**.
5. Wait until Phone 2 shows its answer SDP. Tap **COPY MY SDP** and transfer that answer text back to Phone 1.
6. On Phone 1 paste the answer into the remote SDP box and tap **APPLY OTHER PHONE SDP**.
7. Wait for the data channel state to become `OPEN` on both phones. Tap **SEND TEST MESSAGE** on either phone. The other phone should show `DRONE-P2P-TEST-OK`.

## Important notes
- This is only a connection/data-channel test. It deliberately does not request camera permission and does not open the camera.
- Google public STUN is used for NAT discovery. STUN does not relay traffic. Some carrier CGNAT/firewall combinations may block direct P2P; those cases need a TURN relay, which may have hosting/bandwidth costs.
- Manual SDP exchange is temporary. QR-based exchange or automatic signaling can be added after the basic connection works.
- Do not use this prototype for flight control or safety-critical functions.
