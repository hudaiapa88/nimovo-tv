# Notices

Nimovo TV is free software under the GNU General Public License, version 3 or (at your option)
any later version (`GPL-3.0-or-later`). The full licence text is in [LICENSE](LICENSE).
Copyright (c) 2026 Apadev.

The iPhone screen-mirroring library `:mirror` (`mirror/`) is different: it contains code derived
from projects licensed GPL-3.0 without an "or later" grant (CastBay, jqssun's receiver,
moonlight-android, UxPlay's `lib/playfair`). The files derived from them carry
`SPDX-License-Identifier: GPL-3.0-only`, and the combined `:mirror` library, and any build of
the app that links it (the debug build), can be conveyed only under GPL-3.0 (`GPL-3.0-only`).
The release build does not contain `:mirror`.

The "Nimovo" name, logo, app icon, lockup and banner (`src/main/res/mipmap-*/ic_launcher.png`,
`src/main/res/drawable-*/banner.png`, `lockup.png`, `mark.png`) are trademarks of Apadev and are
**not** licensed under the GPL. See [Trademarks](README.md#trademarks).

iPhone and iPad are trademarks of Apple Inc. This project is not affiliated with, endorsed by or
sponsored by Apple.

## Third-party components

### Built from source (git submodules, `mirror/third_party/`)

| Component | Version / pin | Licence | Origin | Used for |
|---|---|---|---|---|
| UxPlay (`lib/` only) | `6bcf38ee941127c4985ca77e8c91f4a33a9efe62` (master, 2026-12-12, after v1.73.7) | GPL-3.0-or-later; some files LGPL-2.1-or-later; `lib/playfair` GPL-3.0-only (`lib/playfair/LICENSE.md`) | https://github.com/FDH2/UxPlay | iPhone screen-mirroring protocol. Copyright (C) 2011-2018 Juho Vaha-Herttua, (c) 2019 dsafa22, (c) 2024 fduncanh, (C) 2019 Florian Draschbacher, (C) 2020 Jaslo Ziska, (c) 2010 Tom Cocagne and the other authors named in each file. `lib/playfair`, `lib/fairplay_v2` and `lib/fairplay_playfair.c` are compiled exactly as upstream ships them, from the submodule; this repository contains no copy of them. Local changes are the patches in `mirror/patches/`, applied to build-directory copies (see `mirror/patches/README.md`). |
| llhttp (bundled in UxPlay `lib/llhttp`) | as in the UxPlay pin | MIT | https://github.com/nodejs/llhttp | HTTP parser. Copyright Fedor Indutny, 2018. |
| csrp (UxPlay `lib/srp.c`) | as in the UxPlay pin | MIT | https://github.com/cocagne/csrp | SRP pairing. Copyright (c) 2010, 2013 Tom Cocagne; modified 2023 by fduncanh. Licence text: `src/debug/assets/licences/mit_csrp.txt`. |
| time64.c (libplist `src/time64.c`) | as in the libplist pin | MIT | https://github.com/libimobiledevice/libplist | 64-bit time. Copyright (c) 2007-2010 Michael G Schwern. Licence text: `src/debug/assets/licences/mit_time64.txt`. |
| jsmn.c (libplist `src/jsmn.c`) | as in the libplist pin | MIT | https://github.com/libimobiledevice/libplist | JSON parser. Copyright (c) 2010 Serge A. Zaitsev. Licence text: `src/debug/assets/licences/mit_jsmn.txt`. |
| libplist | 2.6.0, `2117b8fdb6b4096455bd2041a63e59a028120136` | LGPL-2.1-or-later | https://github.com/libimobiledevice/libplist | Property lists. Copyright (c) 2009-2023 Nikias Bassen, (c) 2010-2015 Martin Szulecki, (c) 2008 Zach C. and the other authors named in each file. |
| OpenSSL (`libcrypto` only, static) | `openssl-3.5.10` (3.5 LTS), `938b2b47eb2a7c2d12fd0f23aa14b560249883ca` | Apache-2.0 | https://github.com/openssl/openssl | Cryptography for UxPlay's pairing and stream decryption. Built by `mirror/tools/build_openssl*.sh`; the build copies its licence to `mirror/prebuilt/<abi>/OPENSSL_LICENSE.txt`. |

### Ported or derived code (kept in this repository, upstream notices in each file header)

| Component | Pin | Licence | Origin | Derived files |
|---|---|---|---|---|
| CastBay | `b56aeed` | GPL-3.0-only | https://github.com/weenas/castbay | Every file whose header names CastBay as its source: the JNI glue (`mirror/src/main/cpp/mirror_jni.cpp`, `jni_env.*`), the NsdManager publisher (`dnssd_android.c`), the CMake build (`CMakeLists.txt`), the OpenSSL build options (`mirror/tools/build_openssl.sh`), and in `mirror/src/main/java/com/nimovo/tv/mirror/`: `HevcProbe`, `HevcSupport`, `MdnsResponder`, `MdnsService`, `MdnsZone`, `MirrorAdvertiser`, `MirrorAudio`, `MirrorNames`, `MirrorProfile`, `PairedSenders`; the HEVC self-test clip `mirror/src/main/assets/nimovo_mirror_hevc_selftest.h265`; patches `0001` and `0002`. (c) CastBay contributors. |
| jqssun Android receiver | `a46cca0` | GPL-3.0-only | https://github.com/jqssun/android-airplay-server | Decoder quirk tables (`mirror/src/main/java/com/nimovo/tv/mirror/DecoderQuirks.java`) and patch `0003`. |
| moonlight-android `MediaCodecHelper` (via jqssun) | - | GPL-3.0-only | https://github.com/moonlight-stream/moonlight-android | Origin of the decoder quirk tables. (c) Moonlight Game Streaming Project. |

### Libraries (Maven)

| Component | Version | Licence | Origin | Scope |
|---|---|---|---|---|
| ZXing core | 3.5.3 | Apache-2.0 | https://github.com/zxing/zxing | App (QR codes on the pairing and About screens) |
| Android Gradle Plugin, Android SDK | 8.6.1 / API 36 | Apache-2.0 | https://developer.android.com | Build only |
| Gradle Wrapper (`gradle/wrapper/gradle-wrapper.jar`, `gradlew`, `gradlew.bat`) | Gradle 8.11.1 | Apache-2.0 | https://github.com/gradle/gradle | Build only, vendored in this repository |
| JUnit | 4.13.2 | EPL-1.0 | https://junit.org/junit4/ | Tests only, not shipped |
| Robolectric | 4.14.1 | MIT | https://robolectric.org | Tests only, not shipped |
| AndroidX Test runner | 1.5.1 | Apache-2.0 | https://developer.android.com/jetpack/androidx/releases/test | Device tests only, not shipped |

### Fonts and images

| Component | Licence | Origin | Files |
|---|---|---|---|
| Baloo 2 (static subset, ExtraBold) | OFL-1.1 | https://github.com/EkType/Baloo2 | `src/main/assets/fonts/baloo2_extrabold.ttf`; licence `src/main/assets/licences/ofl_baloo2.txt` |
| Nunito (static subsets, Bold and ExtraBold) | OFL-1.1 | https://github.com/googlefonts/nunito | `src/main/assets/fonts/nunito_*.ttf`; licence `src/main/assets/licences/ofl_nunito.txt` |
| UI icons (`src/main/res/drawable/ic_*.xml`) | GPL-3.0-or-later | drawn for this project | - |
| Nimovo brand images (`src/main/res/mipmap-*/ic_launcher*.png`, `src/main/res/drawable-*/banner.png`, `lockup.png`, `mark.png`) | (c) Apadev; may be redistributed unmodified as part of Nimovo TV. Not licensed under the GPL; the Nimovo name and marks are reserved. Modified versions must replace them. | made for this project | - |

The fonts were subset with `tools/build_fonts.py` (fontTools). The app shows these notices and
the full licence texts under Menu → About (`src/main/assets/licences/`, and in builds with
mirroring also `src/debug/assets/licences/`).
