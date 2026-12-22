# MotionCam

A minimal motion-triggered security camera for a spare Android phone.
It records clips locally when something moves and sends alerts, with the clip attached, to [ntfy](https://ntfy.sh).

- No cloud account, no Google account, no app store: install the APK yourself.
- Small (about 3 MB), native Kotlin + CameraX + Jetpack Compose.
- Designed to run unattended for days on a phone that stays plugged in.

> Status: early (v0.6). It works in a basic way but has not yet been tested on many devices.

## Features

- **Arm / Disarm**, with a 30 s delay after arming so you can leave the room.
- **Motion detection**: cheap frame differencing on a 640x480 stream, about 4 checks a second. A light switching on or off also triggers it.
- **Records only on motion**: 720p H.264 MP4, continues 10 s after motion stops, clips capped at 45 s. Full clips stay on the phone.
- **ntfy alerts**:
  - an immediate **"Motion detected" message with a snapshot photo** (at most one a minute)
  - a **"Motion summary" image** when the clip ends: a 3x3 grid of the clip's **busiest moments**, each with its time and **red boxes around what moved**. Quiet stretches (like the 10 s after motion stops) are skipped
  - optionally the MP4 itself instead, if your ntfy server accepts files that large (see [ntfy limits](#ntfy-limits))
  - armed/disarmed messages and camera errors
  - **power alerts**: "unplugged" as soon as the charger is disconnected (after 5 s, to ignore cable wiggles), "power restored", and low-battery warnings at 50 / 20 / 10 / 5 % while unplugged
  - a **"still running" message** every 4 hours while armed (2 / 4 / 8 / 12 h or off), with the number of motion clips since the last one, so silence means "nothing happened" and not "the camera died"
- **Phone status on every message**: each ntfy message ends with a line like
  `🔋 87% ⚡ plugged in · 🌡 34°C · 📶 good (-55 dBm) · 💾 41.2 GB free · armed 3h12m · 4 clips today`
- **Local storage** with automatic cleanup: clips are kept 14 days or up to 10 GB, oldest deleted first.
- **Runs with the screen off and the phone locked** as a foreground service.

### Screens

- **Status** (home): big live state (Stopped / Arming countdown / Armed / Recording timer), last motion, clips today and stored, how long it's been running, and health checks for power, Wi-Fi, battery restrictions and ntfy delivery.
- **Events**: the topic's recent messages read back from ntfy (ntfy.sh keeps about 12 hours), filterable by motion and system. Snapshots and summary images show inline while ntfy still has them; tap to play the full clip stored on the phone.
- **Clips**: everything stored on the phone, grouped by day with thumbnails, plus storage used. Tap to open the player.
- **Player**: play, seek, step to older/newer clips, share or delete.
- **Settings**: ntfy server and topic (copy, send test), what to send after each clip, the server's attachment limit and today's remaining ntfy allowance, a sensitivity slider with a live motion meter, orientation (auto or manual), arm delay, clip length, retention and storage limit, and a checklist of the battery settings that keep it running.

**Not included:** live view, audio, cloud storage or remote viewing of past clips.

## Requirements

- Android 11 or newer, with a rear camera
- Permanent power (an always-on camera drains a battery in hours)
- Wi-Fi with internet access, for ntfy alerts
- The [ntfy app](https://ntfy.sh) on the phone where you want to receive alerts

## Install

1. Get an APK: build one (see [Building](#building)) or download one from [Releases](../../releases) if one is published.
2. Install it on the camera phone:
   - **With a cable:** turn on Developer options and USB debugging, then run `adb install -r MotionCam.apk`.
   - **Without a cable:** copy the APK to the phone, open it, and allow "install unknown apps".

## Setup

1. Open MotionCam and allow **Camera** and **Notifications**.
2. In **Settings → Keep it running**, tap **Open** next to "Battery optimisation off" and accept.
3. Check your phone maker's own battery or app-sleeping settings and exclude MotionCam there too. Many brands kill background apps on top of standard Android; [dontkillmyapp.com](https://dontkillmyapp.com) has instructions per brand.
4. If your phone can limit charging (often called battery protection, e.g. stop at 80-85%), turn it on so the battery isn't held at 100% permanently.
5. On first launch the app generates a random ntfy topic. Copy it from Settings, subscribe to it in the ntfy app on your own phone, then tap **Send test**.
6. Tap **Arm** on the Status screen, stand the phone where it should watch (any way up), and leave. Orientation is detected when the countdown ends and shown on the Status screen.

### Settings

| Setting | Default | Notes |
|---|---|---|
| ntfy server | `https://ntfy.sh` | Or your own ntfy server |
| ntfy topic | random `motioncam-...` | Anyone who knows the topic can read it: keep it long and unguessable |
| After each clip | Summary image | Or "Full clip" for a paid ntfy plan or your own server |
| Server attachment limit | 2 MB | Nothing larger is uploaded. Free ntfy.sh allows 2 MB |
| Sensitivity | High (3 % of the picture) | Applies immediately, even while armed |
| Orientation | Auto | Detected from the motion sensor when the arm countdown ends, so video and pictures are upright whichever way the phone stands. Manual: Portrait / Top edge left / Top edge right / Upside down (use if the phone lies flat) |
| "Still running" message | 4 h | 2 / 4 / 8 / 12 h or off |
| Arm delay | 30 s | 10 / 30 / 60 / 120 s |
| Max clip length | 45 s | 15 / 30 / 45 s; capped to stay under the ntfy.sh attachment limit |
| Keep clips for | 14 days | 3 / 7 / 14 / 30 days |
| Storage limit | 10 GB | 2 / 5 / 10 / 20 GB; oldest clips are deleted first |

## How it works

- `CamService` is a foreground service of type `camera`. It holds a partial wake lock and a Wi-Fi lock so detection and uploads keep working with the screen off.
- CameraX binds two streams to the rear camera: a small `ImageAnalysis` stream (640x480) for detection and snapshots and a `VideoCapture` stream that only records when triggered.
- `Images` turns a detector frame into the snapshot and builds the summary image from the finished clip, re-compressing it until it fits the attachment limit.
- `MotionDetector` averages brightness into a 32x24 grid and counts cells that changed compared with the previous check. Two motion checks in a row (about 0.5 s) start a recording. It also returns boxes around the largest clusters of changed cells.
- During a recording every motion check is kept. `Moments` then picks the 9 summary frames: the strongest motion first, spaced out so one burst doesn't fill the grid, then fill-ins around the motion if the event was short.
- `Ntfy` sends messages and clip uploads on one background thread, retrying up to 3 times.
- Clips are stored in the app's own folder: `Android/data/dev.motioncam/files/Movies/`. Connect the phone to a computer over USB to copy them. They don't appear in the gallery and are deleted if the app is uninstalled.

Fixed tuning values (analysis rate, post-motion recording time, bitrate, alert cooldown) are constants at the top of [`CamService.kt`](app/src/main/java/dev/motioncam/CamService.kt).

### ntfy limits

Free ntfy.sh (no account) applies these limits per IP address. The server reports them at `https://ntfy.sh/v1/account`; these values were current in December 2026:

| Limit | Free ntfy.sh |
|---|---|
| Attachment size | 2 MB per file |
| Attachments stored at once | 20 MB |
| Attachments kept | 3 hours |
| Messages | 250 per day |
| Message history | 12 hours |
| Attachment traffic | about 350 MB per day |

MotionCam is built to fit them: each motion event is two messages (snapshot alert, then summary image), about 0.3-0.6 MB in total, and the "still running" message adds 6 a day at the default 4 hours. The Settings screen shows how much of today's allowance is left, and the app stops uploading rather than hitting a limit. If the server refuses something (too large, limit reached), the reason appears on the Status screen and the app doesn't keep retrying.

**Keep pictures past the 3-hour expiry:** in the ntfy app on the phone you receive alerts on, turn on **Settings > Auto download attachments** with a size limit of at least 2 MB. Attachments are then saved on that phone as they arrive, even overnight. Full-quality clips are always kept on the camera phone.

For full video in notifications, use a paid ntfy plan or [self-host ntfy](https://docs.ntfy.sh/install/) with a larger attachment limit, then set **After each clip: Full clip** and the matching attachment limit.

## Known limitations

- **No automatic start after a reboot.** Android 14+ doesn't let apps start the camera from the background, so after a reboot or power cut you need to open the app and tap Arm.
- **Poor in the dark.** Phone cameras see little in a dark room; a light switching on will still trigger it.
- **Wi-Fi drops aren't reported.** If the phone loses its connection, alerts stop until it's back. Wi-Fi networks with a login page can expire the login without warning.
- **Android always shows a camera-in-use indicator** (a green dot) while it runs.
- **False alarms** from big light changes, screens, curtains moving or pets. Adjust the trigger %.

## Building

Requirements: JDK 17 and the Android SDK (platform 36). Android Studio is not required.

```sh
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

### Signing

Release builds use your own key if `keystore/keystore.properties` exists; otherwise they fall back to the Android debug key. To use your own key:

```sh
mkdir -p keystore
keytool -genkeypair -keystore keystore/release.jks -alias motioncam \
  -keyalg RSA -keysize 2048 -validity 36500 -dname "CN=MotionCam"
cat > keystore/keystore.properties <<EOF
storePassword=YOUR_PASSWORD
keyPassword=YOUR_PASSWORD
keyAlias=motioncam
EOF
```

`keystore/` is git-ignored. Keep a backup of it: updates must be signed with the same key, or you have to uninstall the app (losing its settings and clips) before installing a new version.

## Privacy and legal

Video stays on the phone except for clips sent to your ntfy server. Recording people may be regulated where you live; check local rules before using it. Audio is deliberately not recorded.

## License

[MIT](LICENSE)
