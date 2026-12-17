<div align="center">

<img src="logo.svg" width="160" alt="Luvio">

# Luvio

**Aesthetic YouTube Music client for Android, with optional Monochrome lossless source.**

![Platform](https://img.shields.io/badge/platform-Android-3DDC84?style=for-the-badge&labelColor=0d1117)
![License](https://img.shields.io/badge/license-GPLv3-blue?style=for-the-badge&labelColor=0d1117)

[![Official Website](https://img.shields.io/badge/Official_Website-luvio--official.vercel.app-fa243c?style=for-the-badge&logo=vercel&logoColor=white&labelColor=0d1117)](https://luvio-official.vercel.app/)

[**Features**](#features) · [**Build**](#build) · [**Credits**](#credits) · [**Disclaimer**](#disclaimer) · [**License**](#license)

</div>

---

## About

Luvio is an Android music player forked from [BitChord](https://github.com/kushagrasinghx/BitChord), a modern YouTube Music client with clean aesthetics inspired by Apple Music. Luvio keeps BitChord's codebase and adds its own changes on top.

- **Package name:** `com.argon.luvio`
- **Base:** BitChord by [kushagrasinghx](https://github.com/kushagrasinghx)
- **Lossless source:** Monochrome, taken from BitChord X (a BitChord fork) by angorgoc
- **Monochrome connection (Conductor v2):** adapted from [Mochy Music](https://github.com/realidkroo/Mochy-Music) by [realidkroo](https://github.com/realidkroo)

## Features

Inherited from BitChord:

- Search, browse and play music from YouTube Music
- Gapless playback with crossfade, background playback via a media session
- Offline downloads and local library support
- Word-synced lyrics from multiple providers
- Dynamic artwork-based Material theming
- Pluggable sources, scrobbling (Last.fm, ListenBrainz) and more

Added in Luvio:

- **Monochrome lossless source.** Off by default, enable it under **Sources**.
- Rebranded identity: new package name, logo and icon.

> The feature list of the upstream project can change over time. See the [BitChord README](https://github.com/kushagrasinghx/BitChord#features) for its current features.

## Build

### Requirements

- JDK 17 or newer
- Android SDK (install through Android Studio, or set `ANDROID_HOME`)
- Git

### Option 1: GitHub Actions (no local setup)

1. Fork or push this repository to your own GitHub account.
2. Open the **Actions** tab and select the **Build APK** workflow.
3. Click **Run workflow**.
4. When it finishes, download the APK from the **Artifacts** section of the run.

### Option 2: Local build

```bash
git clone https://github.com/<your-username>/Luvio.git
cd Luvio

# Debug build (prod flavor)
./gradlew :app:assembleProdDebug
```

On Windows use `gradlew.bat` instead of `./gradlew`.

The APK is written to:

```
app/build/outputs/apk/prod/debug/
```

### Release build (optional)

To sign a release APK, copy `keystore.properties.example` to `keystore.properties`, fill in your own keystore details, then run:

```bash
./gradlew :app:assembleProdRelease
```

Never commit `keystore.properties` or your keystore file.

### Troubleshooting

- **SDK not found:** create `local.properties` with `sdk.dir=/path/to/Android/Sdk`.
- **Out of memory:** raise `org.gradle.jvmargs` in `gradle.properties`.
- **Stale build:** run `./gradlew clean` and build again.

## Credits

Luvio would not exist without the work of others:

- **[BitChord](https://github.com/kushagrasinghx/BitChord)** by kushagrasinghx: the base codebase (GPLv3).
- **BitChord X** by **angorgoc**: the BitChord fork that provides the Monochrome lossless source.
- **[Mochy Music](https://github.com/realidkroo/Mochy-Music)** by realidkroo: reference for the current Monochrome connection, Conductor v2 (GPLv3).
- **Laya**: logo and icon artwork.
- **Monochrome**: the third-party lossless source.

Third-party projects credited by upstream BitChord and inherited here:

- [am-lyrics](https://github.com/binimum/am-lyrics) by binimum: Apple-like lyrics animation.
- [Mornye](https://github.com/mornyeapp/Mornye): reference for bit-perfect USB exclusive output.
- Lyrics providers: lrc.red, BiniLyrics, BetterLyrics, LyricsPlus, SimpMusic, Unison, Megalobiz, KuGou, LRCLIB and Genius.

Thanks to everyone who contributed to these projects.

## Disclaimer

Luvio is an independent, community-driven, unofficial project.

- **No affiliation.** Luvio is not affiliated with, endorsed by, or connected to YouTube, Google, BitChord's author, angorgoc (BitChord X), realidkroo (Mochy Music), Laya, Monochrome, or any of their owners.
- **No media hosting.** Luvio does not host, upload or store copyrighted music. It only acts as a client for local files and third-party services.
- **Monochrome source.** The Monochrome lossless source relies on an unofficial third-party server that can change or stop working at any time, without notice. It is disabled by default and you enable it at your own risk.
- **Your responsibility.** You are responsible for making sure your use of Luvio and of any third-party service complies with your local copyright laws and the terms of service of those services.
- **No warranty.** This software is provided "as is", without warranty of any kind. The author is not liable for any damage, data loss, or account issues resulting from its use.
- **Educational use.** Luvio is provided for personal, research and educational purposes.

## License

Luvio is free software released under the **GNU General Public License v3.0 (GPLv3)**, the same license as its upstream, [BitChord](https://github.com/kushagrasinghx/BitChord). See [LICENSE](LICENSE) for the full text.

In short, under the GPLv3:

- You may use, study, modify and redistribute Luvio.
- Any distribution, including modified versions and built APKs, must provide the corresponding source code under the same license.
- Original copyright and license notices must be kept.
- Modified files should carry a notice stating that they were changed.

Copyright of the original code remains with BitChord's author and contributors. Modifications made in Luvio are copyright of their respective authors.
