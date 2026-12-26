# Minimal View for JBL Link View

Turn a JBL Link View smart display (Android Things 7) into a Spotify Connect, AirPlay and Bluetooth speaker with synced lyrics.

![Now-playing screen on the speaker](docs/now-playing.png)

| Home screen | Control panel | Apps |
|---|---|---|
| ![Home screen](docs/home.png) | ![Control panel](docs/controls.png) | ![App list](docs/apps.png) |

All screenshots were captured on a real speaker. The lyrics are blurred here because they are copyrighted; on the speaker they are sharp and follow the music. The album cover belongs to its owner and is shown only to illustrate the interface.

## What's inside

- **Minimal View** (`MinimalView.apk`): a minimal home screen with album art, synced lyrics from [LRCLIB](https://lrclib.net), a clock, a control panel, and an icon that shows whether the music comes from Spotify, AirPlay or Bluetooth.
- **Spotify Speaker** (`SpotifySpeaker.apk`): Spotify Connect through Spotify Soloist, AirPlay 1 through Shairport Sync, the Bluetooth name and volume, and automatic screen dimming. It also restores the last volume after a restart (20% if none is saved yet).
- **`setup-new-speaker.command`**: a macOS installer that takes a speaker from the retail demo to the finished setup.

## Status

- Minimal View 2.15 and Spotify Speaker 1.12 run on one real speaker. Spotify sign-in after a restart, remembered volume, synced lyrics, the control panel and custom speaker names were checked there. AirPlay playback also works there, including track info, cover art and lyrics. Play/pause and the volume keys on the speaker also control the iPhone.
- Bluetooth playback was checked on that speaker with one Android phone: track info, lyrics, cover art, play/pause and next. The normal volume came back when the phone disconnected; switching to Spotify or AirPlay while the phone stays connected has not been checked yet.
- The installer `setup-new-speaker.command` has **only been tested against a simulated speaker**. Treat it as experimental.

## Requirements

- A JBL Link View running firmware `NIJ1.180321.013`. The installer stops on any other firmware.
- A Mac, a USB data cable, and Android platform-tools (`adb` and `fastboot`) in your `PATH`.
- Spotify Premium and **your own Soloist API key**. Never share this key. Without it, the installer stops at the Spotify step.
- A speaker that already accepts `adb` connections.

If the retail demo blocks `adb`, the installer needs a separate recovery kit: a `myimage.img` data image and its matching `adbkey`. This repository **does not include or distribute** those files. The same goes for the Gboard keyboard; without it, you may not be able to type a Wi-Fi password on the speaker. If you have a kit, point the `KIT` variable at it:

```
$KIT/adb/.android/adbkey
$KIT/**/myimage.img            # any folder inside the kit
$KIT/JBL/apks/Gboard.apk
```

## Install

Check the speaker without changing anything:

```bash
bash setup-new-speaker.command --check
```

Install:

```bash
bash setup-new-speaker.command
```

The installer removes the retail demo, installs both apps, turns off Google Play Services, asks for a speaker name, Wi-Fi and your Soloist key, then checks the result. The key goes straight over USB and is never saved on the Mac.

What you will be asked:

| Prompt | Type |
|---|---|
| Continue, or restart the speaker | `yes` |
| Allow erasing the data partition (only if `adb` is blocked) | `ERASE` |
| Speaker name | A name, or Enter for `JBL Link View` |
| Soloist key | Paste the key; nothing is shown |

### Risks

- Flashing the data image **erases everything on the speaker** and cannot be undone. The installer always asks first.
- The speaker may refuse the image while its bootloader is locked. The installer never unlocks the bootloader and never roots the device.
- Google Assistant and the original on-screen software will no longer work as before.
- `adb` over Wi-Fi (port 5555) may be left open on the speaker. Only use it on a network you trust.
- You are responsible for your own device.

## Build from source

No Gradle needed. You need JDK 17, Android build-tools 34 and the API 24 `android.jar`.

```bash
keytool -genkeypair -keystore my.keystore -alias key -keyalg RSA -validity 10000
export BT=/path/to/build-tools/34.0.0 JAR=/path/to/platforms/android-24/android.jar KS="$PWD/my.keystore" KS_PASS=your-password
bash source/minimal-view/build.sh
bash source/spotify-speaker/build.sh
```

An APK you sign yourself cannot be installed over the APKs in this repository, because the signing keys differ. Uninstall the old app first.

## How it works

- Soloist is a Linux program, so it runs with a bundled set of glibc libraries. The app downloads Soloist directly from Spotify; this repository does not contain it.
- Audio goes from Soloist through a small stand-in for `libpulse` (`native/pulse_shim.c`) to Android's `AudioTrack`.
- AirPlay uses Shairport Sync with a custom audio backend. Only AirPlay 1 is supported, with about 2 seconds of delay.
- Bluetooth audio is received by Android itself. Pair from the speaker's Bluetooth settings page; new phones can only find the speaker while that page is open.
- Bluetooth has its own remembered volume (35% the first time), because the phone's volume and the speaker's volume are not linked. The normal level comes back when the phone disconnects or Spotify or AirPlay starts.
- Bluetooth sends no cover art here, so the home screen looks it up in Apple's iTunes Search by title and artist. Those two are sent to Apple for each new song. Lyrics lookups send track details to LRCLIB, whatever the source.
- Android 7 rejects many modern certificates, so the home screen uses Conscrypt for HTTPS.
- **Do not disable** `com.google.android.things.sparrow.oem` (audio processing) or `com.google.assistant.core` (volume buttons).

The Android package is named `local.loaspotify` for historical reasons. Renaming it would break updates on speakers that already have the app.

## License

The project's own code is MIT licensed. Bundled components keep their own licenses; see [THIRD-PARTY.md](THIRD-PARTY.md). This project is not affiliated with or endorsed by JBL/Harman, Google, Spotify or Apple.
