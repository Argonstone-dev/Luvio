<div align="center">

<img src="assets/banner.png" alt="Luvio, a music player for audiophiles" width="100%" />

# Luvio

**YouTube Music client for Android, with lossless sources and bit-perfect USB DAC output.**

[![Download](https://img.shields.io/badge/Download-APK-fa2d48?style=for-the-badge&logo=android&logoColor=white)](https://github.com/Argonstone-dev/Luvio/releases/latest)
[![Website](https://img.shields.io/badge/Official-Website-111111?style=for-the-badge&logo=vercel&logoColor=white)](https://get-luviomusic.vercel.app/)
[![Releases](https://img.shields.io/badge/All-Releases-5865F2?style=for-the-badge&logo=github&logoColor=white)](https://github.com/Argonstone-dev/Luvio/releases)
[![Report Bug](https://img.shields.io/badge/Report-Bug-d73a49?style=for-the-badge&logo=github&logoColor=white)](https://github.com/Argonstone-dev/Luvio/issues)

[![Latest Release](https://img.shields.io/github/v/release/Argonstone-dev/Luvio?style=flat-square&label=release&color=fa2d48)](https://github.com/Argonstone-dev/Luvio/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Argonstone-dev/Luvio/total?style=flat-square&color=brightgreen)](https://github.com/Argonstone-dev/Luvio/releases)
[![Stars](https://img.shields.io/github/stars/Argonstone-dev/Luvio?style=flat-square&color=yellow)](https://github.com/Argonstone-dev/Luvio/stargazers)
[![Forks](https://img.shields.io/github/forks/Argonstone-dev/Luvio?style=flat-square)](https://github.com/Argonstone-dev/Luvio/network/members)
[![Issues](https://img.shields.io/github/issues/Argonstone-dev/Luvio?style=flat-square)](https://github.com/Argonstone-dev/Luvio/issues)
[![Last Commit](https://img.shields.io/github/last-commit/Argonstone-dev/Luvio?style=flat-square)](https://github.com/Argonstone-dev/Luvio/commits)
[![License](https://img.shields.io/badge/license-GPLv3-blue?style=flat-square)](LICENSE)

![Android](https://img.shields.io/badge/Android-3DDC84?style=flat-square&logo=android&logoColor=white)
![Android TV](https://img.shields.io/badge/Android%20TV-4285F4?style=flat-square&logo=androidtv&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-02303A?style=flat-square&logo=gradle&logoColor=white)

[Features](#features) | [Screenshots](#screenshots) | [Download](#download) | [Build](#build-from-source) | [Credits](#credits) | [Disclaimer](#disclaimer) | [License](#license)

</div>

---

## About

Luvio is an Android music player with an Apple Music–inspired interface, built for listeners who care about sound quality. It started as a fork of [BitChord](https://github.com/kushagrasinghx/BitChord) and is now independently developed and maintained by [Argonstone-dev](https://github.com/Argonstone-dev), with its own direction and features.

- **Package name:** `com.argon.luvio`
- **Base:** BitChord by [kushagrasinghx](https://github.com/kushagrasinghx)

## Features

### Audio

- **Lossless sources:** Tidal, Qobuz, Amazon Music, Apple Music (up to Hi-Res / ALAC) and Monochrome. Enable each one and set the priority order.
- **Bit-perfect output:** three modes:
  - USB DAC direct driver (libusb), on any Android version
  - Built-in DAC via AAudio exclusive, on supported devices
  - USB DAC through the system, on Android 14
- **Audio Pipeline:** inspect the live path from decoder to output, including format, bit depth and sample rate.
- **Dolby Atmos:** requires a compatible device and audio file.
- **DAC volume control:** optional support for DACs without hardware volume.
- **Lower-spec DAC conversion:** optionally converts tracks above your DAC's limit (not bit-perfect).

### Experience

- Search, browse and play from YouTube Music
- **Replay:** a listening recap built privately from the history on your device
- Word-synced lyrics from multiple providers
- Gapless playback, crossfade, Radio and Automix
- Background playback via a media session
- Offline downloads, local library and WebDAV folders
- Pluggable sources and addons
- Dynamic artwork-based theming
- Last.fm, ListenBrainz and Discord Rich Presence

## Screenshots

<div align="center">

| Home | Radio | Local Music |
|:---:|:---:|:---:|
| <img src="screenshots/home.jpg" width="240" alt="Home" /> | <img src="screenshots/radio.jpg" width="240" alt="Radio" /> | <img src="screenshots/localmusic.jpg" width="240" alt="Local Music" /> |

| Lossless | Dolby Atmos | Sources |
|:---:|:---:|:---:|
| <img src="screenshots/nowplayinglossless.jpg" width="240" alt="Lossless" /> | <img src="screenshots/nowplayingdolby.jpg" width="240" alt="Dolby Atmos" /> | <img src="screenshots/source.jpg" width="240" alt="Sources" /> |

| Playback | Bit-perfect Output | Audio Pipeline |
|:---:|:---:|:---:|
| <img src="screenshots/playback.jpg" width="240" alt="Playback" /> | <img src="screenshots/bitperfect.jpg" width="240" alt="Bit-perfect Output" /> | <img src="screenshots/pipeline.jpg" width="240" alt="Audio Pipeline" /> |

| Output Device | Replay | Top Artists |
|:---:|:---:|:---:|
| <img src="screenshots/pipeline-output.jpg" width="240" alt="Output Device" /> | <img src="screenshots/replay.jpg" width="240" alt="Replay" /> | <img src="screenshots/replay-artists.jpg" width="240" alt="Top Artists" /> |

</div>

## Download

Get the latest APK from [**Releases**](https://github.com/Argonstone-dev/Luvio/releases/latest).

| Build | Recommended for |
|---|---|
| `universal` | Works on all devices |
| `arm64-v8a` | Most modern phones |
| `armeabi-v7a` | Older 32-bit devices |
| `x86_64` | Emulators and x86 devices |

Android TV users should pick the `LuvioTV` APK.

## Build from Source

### Requirements

- JDK 17 or newer
- Android SDK (install through Android Studio, or set `ANDROID_HOME`)
- Git

### Option 1: GitHub Actions (no local setup)

1. Fork this repository to your GitHub account.
2. Open the **Actions** tab and select the **Build APK** workflow.
3. Click **Run workflow**.
4. When it finishes, download the APK from the **Artifacts** section.

### Option 2: Local build

```bash
git clone https://github.com/Argonstone-dev/Luvio.git
cd Luvio
./gradlew :app:assembleProdDebug
```

On Windows use `gradlew.bat`. The APK is written to `app/build/outputs/apk/prod/debug/`.

### Release build (optional)

Copy `keystore.properties.example` to `keystore.properties`, fill in your keystore details, then run:

```bash
./gradlew :app:assembleProdRelease
```

Never commit `keystore.properties` or your keystore file.

<details>
<summary><b>Troubleshooting</b></summary>

- **SDK not found:** create `local.properties` with `sdk.dir=/path/to/Android/Sdk`.
- **Out of memory:** raise `org.gradle.jvmargs` in `gradle.properties`.
- **Stale build:** run `./gradlew clean` and build again.

</details>

## Credits

| Project | Contribution |
|---|---|
| [BitChord](https://github.com/kushagrasinghx/BitChord) by kushagrasinghx | Original codebase |
| BitChord X by angorgoc | Monochrome lossless source |
| [Mochy Music](https://github.com/realidkroo/Mochy-Music) by realidkroo | Reference for the Monochrome connection (Conductor v2, GPLv3) |
| [Mornye Extension](https://github.com/mornyeapp/Mornye-Extension) by zarzet | Tidal, Qobuz, Amazon Music and Apple Music lossless addon |
| impin2rex | Tidal and Qobuz source |
| [Resonada](https://gitlab.com/resonada/resonada) | Bit-perfect USB DAC extension and libusb |
| [am-lyrics](https://github.com/binimum/am-lyrics) by binimum | Apple-style lyrics animation |
| Laya | Logo and icon artwork |
| Monochrome | Third-party lossless source |

**Lyrics providers:** lrc.red, BiniLyrics, BetterLyrics, LyricsPlus, SimpMusic, Unison, Megalobiz, KuGou, LRCLIB and Genius.

## Disclaimer

Luvio is an independent, community-driven, unofficial project.

- **No affiliation.** Luvio is not affiliated with or endorsed by Google, YouTube, Tidal, Qobuz, Dolby, Apple, Monochrome, or the authors of the projects credited above.
- **No media hosting.** Luvio does not host, upload or store copyrighted music. It only acts as a client for local files and third-party services.
- **Third-party sources.** Lossless sources rely on services that can change or stop working at any time. Monochrome uses an unofficial server and is disabled by default.
- **Your responsibility.** You are responsible for complying with your local copyright laws and the terms of the services you use.
- **No warranty.** The software is provided "as is". The author is not liable for any damage, data loss or account issues.
- **Educational use.** Provided for personal, research and educational purposes.

## License

Released under the [GNU General Public License v3.0](LICENSE), the same license as the upstream [BitChord](https://github.com/kushagrasinghx/BitChord).

- You may use, study, modify and redistribute Luvio.
- Any distribution, including modified versions and APKs, must provide the corresponding source code under the same license.
- Original copyright and license notices must be kept.
- Modified files should carry a notice stating that they were changed.

Copyright of the original code remains with BitChord's author and contributors. Modifications made in Luvio are copyright of their respective authors.

---

<div align="center">

If you enjoy Luvio, consider giving it a ⭐

Maintained by [Argonstone-dev](https://github.com/Argonstone-dev)

</div>
