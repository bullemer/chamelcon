# Chameleon Stream

Unofficial, not affiliated with or endorsed by XbotGo.

Minimal Android app: XbotGo **Chameleon** gimbal does its on-device sport tracking, the phone camera
streams to a URL (rtmp://, rtsp://, srt://). Nothing else.

- Build: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk` (JDK 17, Android SDK in local.properties)
- Install: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
- Use: close the XbotGo app (gimbal allows one BLE connection) → Connect gimbal → choose mode (default Football 11v11, #11) → Start tracking → enter URL → Start stream.

For remote operation, select **Gimbal** and **SRT**, enter the laptop address and camera slot, tap **Save SRT settings** and enable **Follow dashboard settings**. In the updated Matchday Control Center, select the **Tracking (XbotGo, gimbal)** mount in **Cams**. Its camera card can start or stop the phone stream, connect or disconnect Bluetooth, and start or stop tracking. Keep the app open while waiting for a remote start. The card shows tracking feedback from the gimbal.

Protocol: see `Protocol.kt` (frame AA 55 | len | cmd | payload | CRC-16/XMODEM).
Tracking start = `p <modeId>`, `r maxSpan=1000,0,maxYaw=122,0`, `o 01`; stop = `o 00`.
Video: 1920×1080, 30 fps, 6 Mbit/s H.264 + AAC 128 kbit/s (RootEncoder 2.8.2).

Open / not yet done: which modes the Chameleon firmware actually supports (only #11 verified),
zoom hint from the gimbal ("Zoom1.4"), adjustable pan range/speed, background streaming (screen must stay on).

## Auto zoom (v0.2.0)
The Chameleon sends zoom targets (`q` packets, ratio × 1000). With "Auto zoom" on, the app glides the camera
zoom towards each target (0.02 per 20 ms, like the XbotGo app) and goes back to 1x when tracking stops.
With auto zoom off, pinch the preview to zoom by hand. Debug: `adb logcat -s ChameleonZoom`.
