# Nimovo TV

The receiver app for [Nimovo Games](https://nimovo.store) on Google TV and Android TV.

Nimovo games run on a phone or in a web browser; the TV shows the picture. This app receives the
game's picture and sound over the home network and plays it full screen with as little lag as
possible. The game itself never runs on the TV.

- **Phone games:** the Nimovo game on an Android phone streams H.264 video and Opus audio to the
  TV over the local network (control 47800/tcp, video 47801/udp).
- **Web games:** a game played in a browser at nimovo.store streams to the TV over a WebSocket
  (47802/tcp). The TV is paired once with a QR code or a 6-digit code.
- **iPhone screen mirroring** (open-source build): an iPhone or iPad can mirror its screen to the
  TV from Control Center → Screen Mirroring, built on [UxPlay](https://github.com/FDH2/UxPlay).

Plain Android (Java), minSdk 24, targetSdk 36. The `:mirror` module adds a native library (C/C++
via the NDK) for iPhone screen mirroring.

## Builds

| Build | Contains |
|---|---|
| `assembleDebug` (this repository) | Everything, including iPhone screen mirroring (`:mirror`, armeabi-v7a and arm64-v8a). |
| `assembleRelease` / `bundleRelease` | Phone and web games only. **The build published on the Play Store carries no mirroring code**: `:mirror` is a debug-only dependency, and the `checkReleaseHasNoMirror` task fails the release if any mirroring class or the module reaches it. |

## Building

Requirements: JDK 17 to 23 (JDK 21, or the JBR bundled with Android Studio, is a good choice;
the pinned Gradle 8.11.1 does not run on JDK 24 or newer), the Android SDK with
platform 36, NDK `27.0.12077973` and CMake `3.22.1`, Git, and Docker (or a Linux/macOS host)
for the one OpenSSL step.

1. Clone with the third-party sources (git submodules at their pinned commits, see
   `mirror/third_party/VERSIONS`):

   ```sh
   git clone https://github.com/hudaiapa88/nimovo-tv.git
   cd nimovo-tv
   git -c core.autocrlf=false submodule update --init --depth 1
   ```

   (`-c core.autocrlf=false` keeps the sources' LF line endings on Windows. The build also
   normalises the files it patches, so a CRLF checkout still builds.)

   Without git metadata (a source archive), `mirror/tools/fetch_third_party.sh` fetches the same
   commits.

   On Windows, prefer a short clone path such as `C:\src\nimovo-tv`. The native build keeps
   its object paths relative to the checkout, but the NDK toolchain still has the 260-character
   Windows path limit; a very deep folder can fail with `ninja: error: mkdir`. Enabling long
   paths in Windows (`LongPathsEnabled`) also avoids it.

2. Build OpenSSL's `libcrypto.a` for each ABI into `mirror/prebuilt/` (not committed):

   ```sh
   mirror/tools/build_openssl_docker.sh      # Windows (Git Bash) or any host with Docker
   # or, on Linux/macOS with perl and make:
   ANDROID_NDK_ROOT=<ndk 27.0.12077973> mirror/tools/build_openssl.sh
   ```

   The Docker image is Ubuntu 24.04 (pinned by digest) with NDK r27 (checked by SHA-256).

3. Build and test:

   ```sh
   export ANDROID_HOME=<Android SDK>          # or write sdk.dir into local.properties
   ./gradlew assembleDebug assembleRelease testDebugUnitTest checkReleaseHasNoMirror
   ```

   The debug APK is in `build/outputs/apk/debug/`. `./gradlew copyApk` also copies it to
   `build/dist/nimovo_tv_debug.apk`.

4. Install on the TV (developer options and network debugging on):

   ```sh
   adb connect <tv-ip>:5555
   adb -s <tv-ip>:5555 install -r build/outputs/apk/debug/nimovo_tv-debug.apk
   ```

The on-device tests of the mirroring module run with
`./gradlew :mirror:connectedDebugAndroidTest` on a TV or an emulator.

### Release signing

No key is needed to build. Without one, `assembleRelease` produces an unsigned APK. To sign,
create `keystore.properties` in the repository root (ignored by git):

```properties
storeFile=/path/to/your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

or set `NIMOVO_TV_STORE_FILE`, `NIMOVO_TV_STORE_PASSWORD`, `NIMOVO_TV_KEY_ALIAS` and
`NIMOVO_TV_KEY_PASSWORD`. A build you sign with your own key cannot update the Play Store app.

## Layout

| Path | What |
|---|---|
| `src/main/` | The app: stream receiver, decoder, audio, pairing, menus, About screen. |
| `src/debug/` | Wires iPhone screen mirroring into the app (`UxIphoneMirror`) and the GPL notices shown with it. |
| `src/release/` | Stand-in that reports mirroring as unavailable. |
| `mirror/` | The `:mirror` library: Java receiver layer, JNI glue, UxPlay patches, OpenSSL build scripts. |
| `mirror/third_party/` | UxPlay, libplist and OpenSSL as git submodules at pinned commits; `CMakeLists.txt` compiles the unmodified UxPlay and libplist sources. |
| `tools/build_fonts.py` | Rebuilds the bundled font subsets. |

Comments in the code cite design records as `ADR-0xx`; those are the project's internal
architecture decisions and are summarised where they matter.

## Using it

Open Nimovo TV on the TV, then choose "Play on the TV" in the Nimovo game on the phone (same
Wi-Fi), or scan the QR code shown on the TV from nimovo.store. On the remote, **OK** pauses and
resumes the game while the picture is on, and **Back** or **Menu** opens the settings panel
(disconnect or pause during a game, iPhone screen mirroring and access, About, remove from the
family). Low latency and technical details are under About → Advanced.

## Licence

Nimovo TV is free software: you can redistribute it and/or modify it under the terms of the GNU
General Public License as published by the Free Software Foundation, either version 3 of the
License, or (at your option) any later version (`GPL-3.0-or-later`). See [LICENSE](LICENSE).
The `:mirror` module contains code derived from GPL-3.0-only projects (CastBay, jqssun's
receiver, moonlight-android, UxPlay's playfair), so `:mirror`, and any build of the app that
links it (the debug build), can be conveyed only under GPL-3.0. Third-party components and
their licences are listed in [NOTICE.md](NOTICE.md).

## Trademarks

"Nimovo", the Nimovo logo, app icon, lockup and banner are trademarks of Apadev. The GPL covers
the code and the other files in this repository except the brand images, which may be
redistributed unmodified as part of Nimovo TV but are not licensed under the GPL, and it grants
no right to use these marks. If you distribute a modified version, give it a different name and
icon so nobody mistakes it for the official app.

iPhone and iPad are trademarks of Apple Inc. This project is not affiliated with, endorsed by or
sponsored by Apple.
