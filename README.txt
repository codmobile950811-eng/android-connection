ThadiNaNaCam - drone phone camera streamer
==========================================
Build: push this folder to a GitHub repo -> Actions -> "Build ThadiNaNaCam APK" -> download artifact ThadiNaNaCam-apk.

Use:
 1. Install the APK on the DRONE phone, open it, press START STREAMING (allow camera + notifications).
 2. Stream address:  http://<phone-ip>:8080/        (viewer page)
                     http://<phone-ip>:8080/stream  (MJPEG, use in <img>)
                     http://<phone-ip>:8080/snapshot.jpg
 3. Over 4G: install Tailscale on both phones (same account), use the 100.x.x.x address.
 4. Phone settings: Battery -> ThadiNaNaCam -> Unrestricted.

AI (same engine as ThadiNaNaGSC)
 - YOLO11n NCNN 416 (GPU), NanoTrack, ByteTrack, MediaPipe BlazePose (facing), Re-ID (optional).
 - Copy yolo11n416.param/.bin (and reid.param/.bin) from the GSC repo (native/voc/assets/) into app/src/main/assets/ BEFORE building.
 - All AI is OFF by default; the dashboard switches it on. TRACK alone runs only NanoTrack.

Auto-start / auto-restart
 - Open the app once after installing. Tap "Allow display over other apps" and "Disable battery optimisation".
 - Remove the screen lock PIN/pattern (Android sends BOOT_COMPLETED only after the first unlock).
 - Xiaomi/Oppo/Vivo/Huawei: also enable the vendor's "Autostart" switch for the app.
 - Boot always starts streaming. STOP STREAMING disables auto-restart until the next start or boot.
 - "Force stop" in Android settings disables everything until the app is opened by hand.
 - Crash log: Android/data/com.thadinana.cam/files/crash.txt
