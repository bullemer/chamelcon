<p align="center">
  <img src="docs/icon.png" width="120" alt="Chamelcon icon">
</p>

<h1 align="center">Chamelcon</h1>

<p align="center">
  <b>Cham</b>eleon + Fal<b>con</b>: a small Android app for live streaming with XbotGo cameras:<br>
  the <b>Chameleon</b> gimbal tracks while your phone streams, or the <b>Falcon</b> films<br>
  and your phone forwards its picture, over <b>SRT, RTMP or RTSP</b>.
</p>

<p align="center">
  <a href="https://github.com/bullemer/chamelcon/releases/latest"><img src="https://img.shields.io/github/v/release/bullemer/chamelcon?label=download%20APK" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3ddc84" alt="Android 8.0+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT license"></a>
</p>

> **Formerly "Chameleon Stream".** Renamed in 0.17.0 because the app now serves both the
> XbotGo Chameleon and the XbotGo Falcon.

> **Unofficial.** Not affiliated with or endorsed by XbotGo. The protocols were worked out
> from captures of the official app and the devices' own traffic. Use it at your own risk.

<p align="center">
  <img src="docs/screenshots/start-screen.png" width="32%" alt="Start screen: choose Chameleon gimbal, XbotGo Falcon or phone camera">
  <img src="docs/screenshots/falcon-live.png" width="32%" alt="Falcon screen: connection status, sport mode, SD-card recording">
  <img src="docs/screenshots/phone-camera.png" width="32%" alt="Phone camera screen: tripod or handheld">
</p>
<p align="center"><sub>Network names and addresses in the screenshots are placeholders.</sub></p>

---

## Why

The Chameleon does its player tracking on the device itself. The phone only has to tell it to
start and then point the camera. The official app records or streams to a fixed set of
platforms. Chamelcon does one thing: **gimbal tracks, phone streams to any URL you
choose**, such as your own MediaMTX/OBS/vMix server, YouTube or Twitch over RTMP, or a
production switcher over SRT.

The **Falcon** films on its own (two cameras, on-device tracking). Chamelcon connects to it
over Wi-Fi, takes its live picture and forwards it **unchanged** to your own server or any RTMP
address, so the Falcon can be one camera in a multi-camera production.

## Three ways to use it

The app starts with a choice:

| Choice | What films | What the phone does |
|---|---|---|
| **Chameleon gimbal** | the phone, on the Chameleon | streams; the gimbal tracks |
| **XbotGo Falcon** | the Falcon | controls it and forwards its stream |
| **Phone camera** | the phone, on a tripod or handheld | streams |

## Features (Chameleon and phone camera)

- **On-device tracking control**: connect over Bluetooth, choose a sport mode, start or stop tracking.
  Football 11v11 is the default and verified. The other modes come from the official app's
  table, and the app shows whether the firmware accepts each one.
- **Auto zoom**: the gimbal sends zoom targets, and the app glides the phone camera to them,
  as the official app does.
- **Manual aim**: hold-to-move pan/tilt buttons. A tilt you set during tracking is remembered
  and restored each time tracking starts.
- **Streaming** via [RootEncoder](https://github.com/pedroSG94/RootEncoder):
  - SRT (with AES passphrase), RTMP, RTSP
  - H.264, or H.265 over SRT (about 40 % less bitrate)
  - 480p to 2160p at 30 fps, keyframe every second
- **Built for matchdays**:
  - runs as a foreground service, so streaming continues with the screen off
  - reconnects endlessly when the network or server drops
  - battery and thermal status shown in the app
- **Three camera modes**, each with its own resolution and camera slot:

  | Mode | Use |
  |---|---|
  | **Gimbal** | Chameleon tracks, auto zoom |
  | **Fixed** | tripod, ultra-wide on the whole pitch, framing remembered |
  | **Reporter** | handheld, free zoom, front/back camera switchable while live |

- **Optional dashboard link** (SRT mode): long-polls a control server for tally (ON AIR frame,
  badge, vibration), remote zoom, remote start/stop and stream settings. See [Remote control](#remote-control).

## Features (XbotGo Falcon)

Tested with Falcon firmware **6.2.1**. No XbotGo app or account needed.

- **Connection status** at a glance: connected or not, and how: via the Falcon's own hotspot,
  a shared Wi-Fi (router at the pitch) or the phone's hotspot. One **Connect** button finds the
  Falcon: Bluetooth tells the app which Falcon is nearby, and a search of the network finds its
  address. Shows firmware, battery, sport mode, SD card and recording state.
- **Live**: in-app preview; sport mode (the list comes from the Falcon); SD-card recording
  (record, pause, resume, stop); send the picture live without re-encoding:
  - to [Matchday Control Center](https://github.com/bullemer/matchday-control-center) (broadcast-control) or any MediaMTX over SRT (own
    camera slot), or any RTMP/SRT URL
  - resolution and bitrate chosen in the app (1080p 8 Mbit/s down to 360p); the Falcon encodes,
    the phone only forwards, so there is no extra delay or quality loss
  - keeps sending with the screen off
- **Recordings**: the SD card over Wi-Fi: play, download to the phone, delete.
- **Pitch**: set the boundary the Falcon tracks in. The Falcon takes three photos; you tap the
  corners and the halfway line, and the app saves them as camera angles.
- **Falcon on Wi-Fi**: list of the networks the Falcon sees, password dialog, saved networks
  with "Forget". The Falcon keeps its own hotspot as a fallback.

Not supported: the Falcon's AI boxes. Firmware 6.2.1 sends only video and audio to the phone.

## Install

1. Download `chamelcon-<version>.apk` from the
   [latest release](https://github.com/bullemer/chamelcon/releases/latest).
2. Open it on the phone and allow installs from that source.
3. Grant camera, microphone, Bluetooth and notification permissions on first start.

Coming from Chameleon Stream (0.16 or older)? Chamelcon installs as a separate app with a new
app id. Enter your stream target again, then uninstall the old app.

Requires Android 8.0 (API 26) or newer. Tested on a Pixel 8, a Xiaomi 14T and (Falcon) a
Galaxy S25 Ultra with Android 16.

## Quick start

1. **Close the XbotGo app.** The gimbal accepts only one Bluetooth connection.
2. Mount the phone, switch the Chameleon on, open Chamelcon.
3. Tap **Connect gimbal**, choose the sport mode, then tap **Start tracking**.
4. Enter a stream target:
   - **SRT**: server address and camera slot (`cam1` to `cam6`), or paste a full `srt://…` link
   - **URL**: e.g. `rtmp://a.rtmp.youtube.com/live2/<stream-key>`
5. Tap **Start stream**.

Keep the phone plugged in for full matches. 1080p streaming plus tracking drains a battery
quickly.

### Falcon

1. Switch the Falcon on. Close the XbotGo app (the Falcon serves one controller at a time).
2. First time: connect the phone to the Falcon's hotspot (`Xbt-F-…`, the same network the
   XbotGo app uses), open Chamelcon, choose **XbotGo Falcon**, tap **Connect**.
3. Optional, recommended at the pitch: **Setup → Add Wi-Fi network …** puts the Falcon on your
   router or the phone's hotspot. Then connect the phone to the same network and tap **Connect**.
   From then on the phone does not need the Falcon's hotspot: with Bluetooth on, **Connect**
   recognises the Falcon and finds it on the shared network.
4. **Live**: pick the quality, set the destination under **Setup**, tap **Start sending**.

## Remote control

The control server is [Matchday Control Center](https://github.com/bullemer/matchday-control-center), a Linux dashboard for
multi-camera matchday streaming: camera switching, scoreboard, replays, and streaming to
YouTube and others. Chamelcon is its phone app for XbotGo cameras; it also works without it.

In SRT mode the app talks to a control server at `http://<server>:5000/api/camera-report/<cam>`.
It reports battery, temperature and zoom, and gets back tally, zoom requests, actions (start or
stop the stream, connect the gimbal, start tracking) and stream settings. Turn on
**Follow dashboard settings** to let the server set mode, resolution, bitrate and latency.
Changes that need a stream restart wait until the camera is no longer on air.

The SRT stream itself is plain MediaMTX style (`streamid=publish:camN`, port 8890), so any SRT
receiver works without the dashboard.

## Build from source

```bash
git clone https://github.com/bullemer/chamelcon.git
cd chamelcon
./gradlew assembleRelease          # JDK 17, Android SDK path in local.properties
adb install -r app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest        # unit tests
```

Useful log tags: `adb logcat -s ChameleonZoom ChameleonCams`.

## Gimbal protocol (short version)

Bluetooth LE service `AE30`. Commands are written to characteristic `AE01` (write without
response), and replies arrive as notifications on `AE02`.

```
AA 55 | len (u16 LE, payload+1) | cmd | payload | CRC-16/XMODEM (LE, over all bytes before)
```

| Cmd | Meaning |
|---|---|
| `p <mode>` | select tracking mode, gimbal replies `F <mode> …` |
| `r …` | capture parameters (max span, max yaw) |
| `o 01` / `o 00` | start / stop on-device tracking |
| `A …` | motor speed (manual aim) |
| `q` (rx) | zoom target, int32 LE ÷ 1000 |
| `x` (rx) | debug text (includes current tilt) |

Full details are in [`Protocol.kt`](app/src/main/java/de/xbg/chamelcon/Protocol.kt) and
[`GimbalBle.kt`](app/src/main/java/de/xbg/chamelcon/GimbalBle.kt).

## Falcon protocol (short version)

Control runs over the Falcon's own MQTT broker (port 1883, no login). Short topic codes such
as `AZR`→`AZA` (firmware version), `BPR`→`BPA` (sport modes), `AVR` (set mode), `ALR` (record),
`ULWSR`/`ULWCR` (scan/join Wi-Fi; the password is sent Base64-encoded) and JSON topics for the
pitch boundary (`ElecFence…`).

The live picture: the phone sends `_connect` and `_startPushStream` (a protobuf with its own
address, an SRT port and a bitrate ladder) under `capture/<falcon-id>/<controller-id>/`. The
Falcon then connects to the phone as an SRT caller and sends one RTP packet per SRT message:
H.264 with a small non-standard prefix, AAC audio. The SD card is served over HTTP (port 80).

Discovery: the Falcon advertises over Bluetooth LE with its id (`Xbt-F-…`, also its hotspot
name) as local name and in the manufacturer data. The advertisement does not carry its address
on a router, so the app searches the local network for the MQTT port.

Details are in the [`falcon`](app/src/main/java/de/xbg/chamelcon/falcon) package, starting
with [`FalconProtocol.kt`](app/src/main/java/de/xbg/chamelcon/falcon/FalconProtocol.kt).

## Status

Personal project, used at real matches. Football 11v11 is the only mode tested on a real
Chameleon. Falcon support is new: live preview, sending, sport modes, pitch scan and the Wi-Fi
list are tested on a Falcon with firmware 6.2.1; SD-card recording and the Recordings tab are
not tested yet. Reports for other modes and firmware versions are welcome as issues.

## License

[MIT](LICENSE). XbotGo, Chameleon and Falcon are trademarks of their respective owner.
