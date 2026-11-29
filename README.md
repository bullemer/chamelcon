<p align="center">
  <img src="docs/icon.svg" width="120" alt="Chameleon Stream icon">
</p>

<h1 align="center">Chameleon Stream</h1>

<p align="center">
  A small Android app that lets an <b>XbotGo Chameleon</b> gimbal track the game<br>
  while your phone streams it live over <b>SRT, RTMP or RTSP</b>.
</p>

<p align="center">
  <a href="https://github.com/bullemer/chameleon-stream/releases/latest"><img src="https://img.shields.io/github/v/release/bullemer/chameleon-stream?label=download%20APK" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3ddc84" alt="Android 8.0+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT license"></a>
</p>

> **Unofficial.** Not affiliated with or endorsed by XbotGo. The gimbal protocol was worked out
> from Bluetooth captures of the official app. Use it at your own risk.

---

## Why

The Chameleon does its player tracking on the device itself. The phone only has to tell it to
start and then point the camera. The official app records or streams to a fixed set of
platforms. Chameleon Stream does one thing: **gimbal tracks, phone streams to any URL you
choose**, such as your own MediaMTX/OBS/vMix server, YouTube or Twitch over RTMP, or a
production switcher over SRT.

## Features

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

## Install

1. Download `chameleon-stream-<version>.apk` from the
   [latest release](https://github.com/bullemer/chameleon-stream/releases/latest).
2. Open it on the phone and allow installs from that source.
3. Grant camera, microphone, Bluetooth and notification permissions on first start.

Requires Android 8.0 (API 26) or newer. Tested on a Pixel 8 and a Xiaomi 14T.

## Quick start

1. **Close the XbotGo app.** The gimbal accepts only one Bluetooth connection.
2. Mount the phone, switch the Chameleon on, open Chameleon Stream.
3. Tap **Connect gimbal**, choose the sport mode, then tap **Start tracking**.
4. Enter a stream target:
   - **SRT**: server address and camera slot (`cam1` to `cam6`), or paste a full `srt://…` link
   - **URL**: e.g. `rtmp://a.rtmp.youtube.com/live2/<stream-key>`
5. Tap **Start stream**.

Keep the phone plugged in for full matches. 1080p streaming plus tracking drains a battery
quickly.

## Remote control

In SRT mode the app talks to a control server at `http://<server>:5000/api/camera-report/<cam>`.
It reports battery, temperature and zoom, and gets back tally, zoom requests, actions (start or
stop the stream, connect the gimbal, start tracking) and stream settings. Turn on
**Follow dashboard settings** to let the server set mode, resolution, bitrate and latency.
Changes that need a stream restart wait until the camera is no longer on air.

The SRT stream itself is plain MediaMTX style (`streamid=publish:camN`, port 8890), so any SRT
receiver works without the dashboard.

## Build from source

```bash
git clone https://github.com/bullemer/chameleon-stream.git
cd chameleon-stream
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

Full details are in [`Protocol.kt`](app/src/main/java/de/xbg/chameleonstream/Protocol.kt) and
[`GimbalBle.kt`](app/src/main/java/de/xbg/chameleonstream/GimbalBle.kt).

## Status

Personal project, used at real matches. Football 11v11 is the only mode tested on a real
Chameleon. Reports for other modes and firmware versions are welcome as issues.

## License

[MIT](LICENSE). XbotGo and Chameleon are trademarks of their respective owner.
