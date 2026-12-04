<p align="center">
  <img src="docs/icon.png" width="120" alt="Chamelcon icon">
</p>

<h1 align="center">Chamelcon</h1>

<p align="center">
  <b>Cham</b>eleon + Fal<b>con</b>: a small Android app for live streaming with XbotGo cameras:<br>
  the <b>Chameleon</b> gimbal tracks while your phone streams, or the <b>Falcon</b> films<br>
  and your phone forwards its picture: to <b>YouTube, Facebook, Twitch</b> or your own server<br>
  (SRT, RTMP, RTSP), with <b>recording to the phone</b> or to <b>your own cloud storage</b>.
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
  <img src="docs/screenshots/start-screen.png" width="24%" alt="Start screen: choose Chameleon gimbal, XbotGo Falcon or phone camera">
  <img src="docs/screenshots/falcon-live.png" width="24%" alt="Falcon screen: connection status, sport mode, SD-card recording">
  <img src="docs/screenshots/phone-camera.png" width="24%" alt="Phone camera screen: tripod or handheld">
  <img src="docs/screenshots/phone-camera-destination.png" width="24%" alt="Phone camera screen: YouTube stream key and cloud recording">
</p>
<p align="center"><sub>Network names and addresses in the screenshots are placeholders.</sub></p>

---

## New in 0.21

- **[Recording to the phone](#recording-to-the-phone-all-three-ways)** in all three modes, straight into
  the gallery. "Record only" works without any cloud storage.
- **[Mute and microphone choice](#sound-mute-and-microphone-all-three-ways)**, including the phone's
  microphone for commentary over the Falcon's picture.
- **Falcon camera settings** from the app: rotation range, follow the play, auto zoom, zoom
  by hand, time of day in the picture, anti-flicker, white balance lock, and the quality and
  format of the SD recording. See [Features (XbotGo Falcon)](#features-xbotgo-falcon).
- **Falcon SD card**: recording now starts without a pitch boundary (it did not before), a
  refused recording says why, the free space is shown, and a card the Falcon cannot use can be
  formatted from the app.
- **Chameleon**: rotation range and turning speed.
- **Phone camera**: brightness, exposure lock, white balance lock, and 50 or 60 frames per
  second where the camera supports it.

## Why

The Chameleon does its player tracking on the device itself. The phone only has to tell it to
start and then point the camera. The official app records or streams to a fixed set of
platforms. Chamelcon does one thing: **gimbal tracks, phone streams where you choose**:
YouTube, Facebook or Twitch with just a stream key, your own MediaMTX/OBS/vMix server, or a
production switcher over SRT.

The **Falcon** films on its own (two cameras, on-device tracking). Chamelcon connects to it
over Wi-Fi, takes its live picture and forwards it **unchanged** to your own server, YouTube,
Facebook or Twitch, so the Falcon can be one camera in a multi-camera production or stream on
its own. The Falcon's own settings, its SD-card recording and its Wi-Fi are handled in the
same app, so the XbotGo app and an XbotGo account are not needed.

## Three ways to use it

The app starts with a choice:

| Choice | What films | What the phone does |
|---|---|---|
| **Chameleon gimbal** | the phone, on the Chameleon | streams; the gimbal tracks |
| **XbotGo Falcon** | the Falcon | controls it and forwards its stream |
| **Phone camera** | the phone, on a tripod or handheld | streams |

## Live platforms (all three ways)

Pick **YouTube**, **Facebook** or **Twitch** and paste the stream key from the platform's
dashboard. The app adds the platform's server and always uses the encrypted connection (RTMPS).

| Platform | Where the key is | Note |
|---|---|---|
| YouTube | YouTube Studio → Create → Go live → Stream | no limit set by the app |
| Facebook | Live video → Streaming software | up to 1080p and 6 Mbit/s |
| Twitch | Creator Dashboard → Settings → Stream | up to 1080p and 6 Mbit/s |
| Other | any `rtmp://`, `rtmps://` or `srt://` address | the phone-camera screens also take `rtsp://` |
| Record only | no key | nothing is sent live, see [Recording to the phone](#recording-to-the-phone-all-three-ways) and [Cloud recording](#cloud-recording-all-three-ways) |

- The app keeps the stream within the platform's limits: for Facebook and Twitch the Falcon is
  asked for at most 6 Mbit/s whatever quality is chosen, and the phone camera refuses more than 1080p.
- Keys are stored encrypted on the phone (Android Keystore) and shared by all screens: enter each once.
- The key never appears in the status line or the notification.
- One live destination at a time. To reach several platforms at once, send to
  [Matchday Control Center](https://github.com/bullemer/matchday-control-center) and restream from there.
- These platforms take H.264; H.265 stays an SRT option.

Signing in to a platform instead of pasting a key is planned, not built yet.

## Recording to the phone (all three ways)

Tick **Also record to the phone** on the streaming screen and what is sent is also saved on
the phone, in the same quality and without a second encoder. No account and no setup.

- **Where**: the phone's gallery, album **Chamelcon** (folder `Movies/Chamelcon`), named
  `Chamelcon_<date>_<time>_<mode>.mp4`. On Android 9 and older the files are in the app's own
  folder `Android/data/de.xbg.chamelcon/files/Movies/Recordings`.
- **Without going live**: choose "Record only (no live stream)" as the destination. With
  nothing ticked it records to the phone.
- **With a Falcon** the phone saves the Falcon's picture as it arrives. This is separate from
  the recording on the Falcon's own SD card.
- **Long recordings**: a new file starts every 30 minutes (`…_2.mp4`, `…_3.mp4`), so a
  recording that is cut short by an empty battery loses the last part only. A file appears in
  the gallery when it is complete.
- **Storage**: recording stops by itself when less than 500 MB are free. The line under the
  switch shows the free space. An hour at 1080p and 8 Mbit/s takes about 3.6 GB.
- Recording runs even when the live destination is unreachable, and together with cloud
  recording if both are ticked.

## Cloud recording (all three ways)

While a live stream runs, the app can also record it and upload it to **your own bucket**.

- **Storage**: anything S3-compatible: Amazon S3, Google Cloud Storage (HMAC key), Cloudflare R2,
  Backblaze B2, Wasabi, or your own MinIO/Garage server. **Save + test** checks the bucket.
- **Recording**: the stream itself is saved as MP4 pieces of 2 to 15 minutes, in the same quality,
  without a second encoder. Every piece plays on its own. Recording runs even when the live
  destination is unreachable.
- **Record only**: choose "Record only (no live stream)" as the destination to record without
  going live. It records to what is ticked (phone, cloud or both).
- **Upload**: during the stream, only on Wi-Fi, or after the stream. Uploads run in the background,
  survive an app restart and resume a piece where they stopped. An optional speed limit
  (1, 2 or 4 Mbit/s) applies while a stream runs, so the upload leaves room for the live picture.
- **Status where you film**: the streaming screens and the start screen show the running upload,
  what is waiting, and a warning when an upload fails.
- **Phone storage**: copies are deleted after upload unless you choose to keep them; kept copies
  can be removed with one button. Recording stops by itself when storage runs low.
- **Layout in the bucket**: `<folder>/<date>/<date_time_mode>/part-001.mp4`, `part-002.mp4`, …
- Access keys are stored encrypted on the phone. Use a key that may only write to that bucket.

Uploading during the stream shares the phone's upload with the live stream. On a weak
connection choose "after the stream" or "only on Wi-Fi".

## Sound: mute and microphone (all three ways)

- **Mute sound** is a button next to the stream status (phone camera, Chameleon) and next to the sound choice (Falcon). While it is on, the stream and the recordings on the phone and in the cloud carry silence; the picture goes on. The button turns red and reads **Sound is OFF**, and the badge on the picture says so too. Mute is never saved: after a restart the app has sound again.
- **Microphone** lets you take the sound from something other than the built-in microphone: a headset on the cable, a USB microphone, or the USB receiver of a wireless one (clip-on microphones for reporters). The list shows what is connected right now; a microphone plugged in during a stream appears at once, and one that is pulled out falls back to Android's own choice. Bluetooth headsets are not offered: Android only gives them to apps in telephone quality.
- **With a Falcon** the sound normally comes from the Falcon's own microphone. Under **Live** you can choose a microphone of the phone instead, for example for commentary. The phone's sound replaces the Falcon's in the stream and in the recordings on the phone and in the cloud; it is a few tenths of a second ahead of the picture, because the Falcon's picture needs that long to arrive. The recording on the Falcon's SD card is made by the Falcon and always has its own sound.

## Features (Chameleon and phone camera)

- **On-device tracking control**: connect over Bluetooth, choose a sport mode, start or stop tracking.
  Football 11v11 is the default and verified. The other modes come from the official app's
  table, and the app shows whether the firmware accepts each one.
- **Rotation range and turning speed**: two sliders set how far the gimbal turns to the sides
  (60° to 150°) and how quickly it follows (20 % to 100 %). A smaller range keeps the camera on
  the pitch, a lower speed gives a calmer picture. Changes apply at once and are remembered.
- **Picture** (phone camera and Chameleon): **Brightness** makes the picture lighter or darker
  than the camera would choose (floodlights, bright sky); **Lock exposure** and **Lock white
  balance** freeze what the camera has set, so brightness and colours do not shift during a
  match. Brightness is remembered; the locks start open after every app start.
- **Frames per second**: 30, plus 50 or 60 where the phone's camera holds that rate at the
  chosen resolution. 50 and 60 send half as much data again.
- **Auto zoom**: the gimbal sends zoom targets, and the app glides the phone camera to them,
  as the official app does.
- **Manual aim**: hold-to-move pan/tilt buttons. A tilt you set during tracking is remembered
  and restored each time tracking starts.
- **Streaming** via [RootEncoder](https://github.com/pedroSG94/RootEncoder):
  - SRT (with AES passphrase), RTMP/RTMPS, RTSP; YouTube, Facebook and Twitch by stream key
  - H.264, or H.265 over SRT (about 40 % less bitrate)
  - 480p to 2160p at 30 fps (50 or 60 where the camera holds it), keyframe every second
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
- **Falcon hotspot without the XbotGo app**: Setup shows the hotspot's name and password, and
  **Join Falcon hotspot** connects the app to it directly (Android 10+, Android asks once). Only
  Chamelcon uses that connection; mobile data stays available for sending to the internet.
  After leaving the hotspot the app looks for the Falcon on the phone's normal Wi-Fi by itself.
- **Live preview** in the app. It stays in place while the controls beside it scroll.
- **Sport mode**: the list comes from the Falcon.
- **Camera settings**, kept by the Falcon for each sport mode and not changeable while it
  records on its card:
  - rotation range, how far the Falcon turns (40° to 150°); the Falcon has no speed setting
  - follow the play on/off (off gives a fixed picture) and auto zoom on/off
  - zoom by hand: 1x, 2x, 3x and single steps
  - the time of day in the picture on/off (the XbotGo logo has no switch in the Falcon)
  - anti-flicker (automatic, 50 Hz, 60 Hz) and white balance lock
- **Recording on the Falcon's SD card**: record, pause, resume, stop, with the recorded time
  and the free space on the card.
  - quality (1080p, 2.7K, 4K, 1080p at 60 fps, as the sport mode allows) and format (H.265 or
    H.264); neither changes the live picture
  - a recording keeps to the pitch boundary when one is set under **Pitch**, and starts
    without one otherwise
  - if the Falcon refuses to record, the reason is shown: no card, card must be formatted,
    card full (under 1 GB free), battery too low, too hot, busy
  - a card the Falcon cannot use (red card symbol on its display) can be formatted from the
    app: **Format SD card …** on the Live tab and under Setup. This erases the card.
- **Sending live** without re-encoding:
  - to [Matchday Control Center](https://github.com/bullemer/matchday-control-center) (broadcast-control) or any MediaMTX over SRT (own
    camera slot), to YouTube, Facebook or Twitch by stream key, or any RTMP/SRT URL
  - resolution and bitrate chosen in the app (1080p 8 Mbit/s down to 360p); the Falcon encodes,
    the phone only forwards, so there is no extra delay or quality loss
  - keeps sending with the screen off
  - the phone can record the same picture to its gallery or to cloud storage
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
   - **YouTube · Twitch · URL**: pick the platform and paste its stream key, or enter a full URL
5. Optional: tick **Also record to the cloud** (bucket settings under **Cloud …**).
6. Tap **Start stream**.

Keep the phone plugged in for full matches. 1080p streaming plus tracking drains a battery
quickly.

### Falcon

1. Switch the Falcon on. Close the XbotGo app (the Falcon serves one controller at a time).
2. First time: open Chamelcon, choose **XbotGo Falcon**, tap **Connect**. If the Falcon is not
   on a network the phone is on, the app offers to join the Falcon's hotspot (`Xbt-F-…`); the
   button is also under **Setup → Falcon hotspot**. On Android 8 or 9 join the hotspot in the
   Wi-Fi settings with the password shown there.
3. Optional, recommended at the pitch: **Setup → Add Wi-Fi network …** puts the Falcon on your
   router or the phone's hotspot. Then connect the phone to the same network and tap **Connect**.
   From then on the phone does not need the Falcon's hotspot: with Bluetooth on, **Connect**
   recognises the Falcon and finds it on the shared network.
4. **Live**: pick the quality, set the destination under **Setup**, tap **Start sending**.

## Remote control

The control server is [Matchday Control Center](https://github.com/bullemer/matchday-control-center), a Linux dashboard for
multi-camera matchday streaming: camera switching, scoreboard, replays, and streaming to
YouTube and others. Chamelcon is its phone app for XbotGo cameras; it also works without it.

For the scoreboard there is [Score67](https://github.com/bullemer/score67-de)
([score67.de](https://score67.de)): a live scoreboard for football, basketball and tennis,
controlled from a phone. Matchday Control Center can put its overlay on the video, and its
OBS overlay link works in OBS Studio and other mixers too. Chamelcon itself only sends the camera picture.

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
| `r …` | capture parameters: turning speed (200 to 1000) and rotation range in degrees (60 to 150) |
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

Settings and recording, as used since 0.21:

| Topic | What it does |
|---|---|
| `ANR`→`ANA`, `AOR` | read and set the settings of the current sport mode in one binary block: time stamp, resolution of the SD recording, auto zoom, auto tracking, rotation range, anti-flicker. The app sends the Falcon's own block back with only the changed bytes replaced. Refused while recording. |
| `ALR` → `AMR` | record command (start, pause, resume, stop) and its result with an error code. A start that asks for the pitch boundary is refused with 1070 when none is set; 1001 no card, 1002 card must be formatted, 1000 card full, 1010 battery, 1080/1081 heat, 1030 busy. |
| `AKR`→`AKA` | record state and seconds recorded (no error code) |
| `CSR`→`CSA` | SD card: usable or not, size and free space in tenths of a GB (little-endian, unlike the rest) |
| `AGR`→`AGA` | format the SD card (exFAT); takes up to a minute and a half |
| `DBR`, `DCR`→`DCA` | zoom by hand (step, or jump to 1x/2x/3x) and the current zoom, 10 to 30 for 1.0x to 3.0x |
| `WBLR`/`GWBLR`, `CMSR`/`CMGR`, `CRR` | white balance lock, format of the SD recording (H.264/H.265) and the anti-flicker choices |

After switching on, the Falcon has no sport mode and reports empty settings until one is set.

The live picture: the phone sends `_connect` and `_startPushStream` (a protobuf with its own
address, an SRT port and a bitrate ladder) under `capture/<falcon-id>/<controller-id>/`. The
Falcon then connects to the phone as an SRT caller and sends one RTP packet per SRT message:
H.264 with a small non-standard prefix, and AAC audio with several frames per packet, each
behind its own small header (length, timestamp). The SD card is served over HTTP (port 80).

Hotspot: every Falcon has its own network name (`Xbt-F-` plus six hex digits derived from the
unit) and a fixed WPA2 password derived from that name (first 11 hex digits of
SHA-256(name + a fixed salt)). The firmware sets it on every start and the official app
computes it the same way, so it cannot be changed.

Discovery: the Falcon advertises over Bluetooth LE with its id (`Xbt-F-…`, also its hotspot
name) as local name and in the manufacturer data. The advertisement does not carry its address
on a router, so the app searches the local network for the MQTT port.

Details are in the [`falcon`](app/src/main/java/de/xbg/chamelcon/falcon) package, starting
with [`FalconProtocol.kt`](app/src/main/java/de/xbg/chamelcon/falcon/FalconProtocol.kt).

## Status

Personal project, used at real matches. Football 11v11 is the only mode tested on a real
Chameleon. Falcon support is new: live preview, sending, sport modes, pitch scan and the Wi-Fi
list are tested on a Falcon with firmware 6.2.1, and so is joining its hotspot from the app
(Galaxy S25 Ultra: the phone leaves its normal Wi-Fi while joined; sending to the internet over
mobile data in that state is not tested). SD-card recording (start, pause, stop) and the
Recordings tab (list, play, download) are tested with a 32 GB card.

New in 0.21: recording to the phone, mute, the choice of microphone, rotation range and
turning speed, picture settings of the phone camera (brightness, locks, frame rate), camera
settings of the Falcon and formatting its SD card. Tested on a Galaxy S25 Ultra with a Falcon
(firmware 6.2.1): every Falcon setting, zoom, formatting, SD recording, recording the Falcon's
picture to the phone with its own sound, muted and with the phone's microphone, and the phone
camera at 60 frames per second with brightness and locks. Not tested: the Chameleon sliders on
a real gimbal, Android versions before 16, phone and cloud recording together.

Fixed in 0.21: recording on the Falcon's SD card did not start unless a pitch boundary was set
(the app always asked for a recording inside the boundary, and the Falcon refuses that without
one), and the reason disappeared from the screen after a few seconds. Confirmed on the Falcon.

New in 0.19: stream keys and cloud recording. Recording and upload are tested with the phone
camera and the Falcon against a self-hosted S3 server; the platform servers are checked for
reachability, but a full broadcast with a real YouTube, Facebook or Twitch key and uploads to
Amazon S3, Google Cloud Storage and Cloudflare R2 still wait for their first real use. Falcon
audio was broken in earlier versions (every frame undecodable) and is fixed in 0.19.

New in 0.20: record only, platform limits, upload speed limit, upload status on the streaming
screens, clean-up of kept copies; all tested with the phone camera and the Falcon.

Reports for other modes, firmware versions, platforms and storage providers are welcome as issues.

## License

[MIT](LICENSE). XbotGo, Chameleon and Falcon are trademarks of their respective owner.
