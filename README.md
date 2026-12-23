# DroneP2P — Android WebRTC starter

This is an initial prototype scaffold. One APK runs in either Drone/Sender or Ground/Receiver mode.

## Build on GitHub
1. Create a new empty GitHub repository.
2. Upload all files/folders from this project to the repository root.
3. Open **Actions** and enable workflows if GitHub asks.
4. Run **Build Android APK** (or push to `main`).
5. Open the successful workflow run → Artifacts → `DroneP2P-debug-apk` and download it.
6. Install the APK on both phones. Allow Camera permission on the drone phone.

## First test (manual SDP exchange)
1. Both phones need internet access for STUN discovery.
2. On drone phone tap **DRONE / SEND** and wait for “SDP ready”.
3. Copy the Local SDP text to the Ground phone using any text-transfer method.
4. On ground phone tap **GROUND / RECEIVE**, paste the Drone offer into Remote SDP, tap Apply.
5. Copy Ground phone's Local SDP answer back to Drone phone's Remote SDP and tap Apply.

## Important limitations
- This is a development starter, not a finished flight-ready product.
- It uses Google's public STUN server. STUN is not a relay. Some mobile carrier CGNAT/firewall combinations will prevent direct P2P; without a TURN relay or your own reachable signaling/relay infrastructure, those cases cannot connect.
- Manual SDP copy is only for initial testing. QR exchange and automatic signaling are not included yet.
- Camera capture currently requests 720p30. 1080p30 selection, bitrate controls, reconnect, foreground service, robust lifecycle handling, and connection diagnostics are next steps.
- Keep the drone safely restrained and test on the ground. Do not rely on this prototype for piloting or safety-critical video.
