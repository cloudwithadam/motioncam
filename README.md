# MotionCam

A minimal motion-triggered security camera for a spare Android phone.
It records clips locally when something moves and sends alerts, with the clip attached, to [ntfy](https://ntfy.sh).

- No cloud account, no Google account, no app store: install the APK yourself.
- Tiny (under 1 MB), native Kotlin + CameraX, no UI frameworks.
- Designed to run unattended for days on a phone that stays plugged in.

> Status: early (v0.1). It works in a basic way but has not yet been tested on many devices.

## Features

- **Arm / Disarm**, with a 30 s delay after arming so you can leave the room.
- **Motion detection**: cheap frame differencing on a 320x240 grayscale stream, about 4 checks a second. A light switching on or off also triggers it.
- **Records only on motion**: 720p H.264 MP4, continues 10 s after motion stops, clips capped at 45 s / 14 MB.
- **ntfy alerts**:
  - an immediate "Motion detected" message (at most one a minute)
  - the MP4 clip as an attachment once it finishes
  - armed/disarmed messages and camera errors
- **Local storage** with automatic cleanup: clips are kept 14 days or up to 10 GB, oldest deleted first.
- **Runs with the screen off** as a foreground service.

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
2. Tap **Allow running in background (battery)** and accept.
3. Check your phone maker's own battery or app-sleeping settings and exclude MotionCam there too. Many brands kill background apps on top of standard Android; [dontkillmyapp.com](https://dontkillmyapp.com) has instructions per brand.
4. If your phone can limit charging (often called battery protection, e.g. stop at 80-85%), turn it on so the battery isn't held at 100% permanently.
5. On first launch the app generates a random ntfy topic. Subscribe to that topic in the ntfy app on your own phone, then tap **Send test notification**.
6. Point the camera, tick **Phone stands in landscape** if it does, tap **Arm**, and leave.

### Settings

| Setting | Default | Notes |
|---|---|---|
| ntfy server | `https://ntfy.sh` | Or your own ntfy server |
| ntfy topic | random `motioncam-...` | Anyone who knows the topic can read it: keep it long and unguessable |
| Trigger area % | 3 | % of the picture that must change. Lower = more sensitive |
| Landscape | off | Sets the recorded video's orientation |

Settings take effect the next time you arm.

## How it works

- `CamService` is a foreground service of type `camera`. It holds a partial wake lock and a Wi-Fi lock so detection and uploads keep working with the screen off.
- CameraX binds two streams to the rear camera: a small `ImageAnalysis` stream for detection and a `VideoCapture` stream that only records when triggered.
- `MotionDetector` averages brightness into a 32x24 grid and counts cells that changed compared with the previous check. Two motion checks in a row (about 0.5 s) start a recording.
- `Ntfy` sends messages and clip uploads on one background thread, retrying up to 3 times.
- Clips are stored in the app's own folder: `Android/data/dev.motioncam/files/Movies/`. Connect the phone to a computer over USB to copy them. They don't appear in the gallery and are deleted if the app is uninstalled.

The timing values (arm delay, clip length, bitrate, storage limits) are constants at the top of [`CamService.kt`](app/src/main/java/dev/motioncam/CamService.kt).

### ntfy.sh limits

The public ntfy.sh server has free-tier limits on attachment size (about 15 MB), total attachment storage, and how long attachments are kept (a few hours). Clips are capped to stay under the size limit; save any you want to keep from the ntfy app. For heavier use, run your own ntfy server or use a paid ntfy plan and change the server setting.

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
