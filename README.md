<p align="center">
  <img src="web/symbol.png" width="96" alt="Qiyun">
</p>
<h1 align="center">Qiyun · 栖云</h1>
<p align="center"><strong>Back up photos from your phone. Keep the originals on your own disk.</strong></p>
<p align="center">
  <a href="README.zh-CN.md">简体中文</a> &nbsp;·&nbsp; <strong>English</strong>
</p>
<p align="center">
  <a href="https://github.com/deenrookie/Qiyun/releases/latest"><img alt="Release" src="https://img.shields.io/github/v/release/deenrookie/Qiyun?style=flat-square&color=287572&label=Qiyun"></a>
  <img alt="Rust" src="https://img.shields.io/badge/Rust-2024-b96839?style=flat-square">
  <a href="https://github.com/deenrookie/Qiyun/releases/download/v4.2.5/qiyun-android.apk"><img alt="Android 8+" src="https://img.shields.io/badge/Android-8.0%2B-287572?style=flat-square"></a>
  <a href="LICENSE"><img alt="MIT" src="https://img.shields.io/badge/license-MIT-34525b?style=flat-square"></a>
</p>
<p align="center">
  <a href="#start">Quick start</a> &nbsp; / &nbsp;
  <a href="#tour">Watch the demos</a> &nbsp; / &nbsp;
  <a href="#compare">Compare</a> &nbsp; / &nbsp;
  <a href="#quick-start">Downloads</a>
</p>

Qiyun is a self-hosted family library for a PC, NAS or Linux router. Back up albums and folders from Android, then browse by date, play videos and build shared albums in a browser. The Rust server bundles the web app and SQLite. You can start with a single executable.

[![Desktop timeline grouped by capture date](docs/showcase/timeline-en.jpg)](docs/showcase/timeline-en.jpg)

## What makes Qiyun useful

- **Readable files on disk.** Regular backups retain filenames and relative paths. Conflicting names get a suffix. Copy existing photos into the account directory and rescan from Admin.
- **Choose what leaves your phone.** Filter unbacked items, select individual photos or schedule folder backups. Resume interrupted uploads and verify the server copy before freeing phone storage.
- **Share an album with family.** Each member has a separate library. Contribute photos, leave comments and issue expiring guest links. Revoke links or device sessions later.
- **Fit the server to your hardware.** Router mode keeps backups, timeline, albums, maps and original-quality playback. The full server adds non-destructive edits and yearly recaps. Optional local tools enable transcoding, face grouping, Chinese semantic search and OCR.

<a id="start"></a>

## Quick start

Choose one 4.2.5 server package. Add the Android app for scheduled phone backups.

| Device | Download | Entry point |
| --- | --- | --- |
| Windows 10 / 11 | [x64 · ZIP](https://github.com/deenrookie/Qiyun/releases/download/v4.2.5/qiyun-4.2.5-windows-x64.zip) | `Start.cmd en` |
| Linux / NAS | [x86_64 + ARM64 · tar.gz](https://github.com/deenrookie/Qiyun/releases/download/v4.2.5/qiyun-4.2.5-linux.tar.gz) | `qiyun-amd64` / `qiyun-arm64` |
| Linux / OpenWrt | [ARM64](https://github.com/deenrookie/Qiyun/releases/download/v4.2.5/qiyun-4.2.5-router-arm64.tar.gz) · [x86_64](https://github.com/deenrookie/Qiyun/releases/download/v4.2.5/qiyun-4.2.5-router-amd64.tar.gz) | `run-router` |
| Android 8.0+ | [APK · 4.2.5](https://github.com/deenrookie/Qiyun/releases/download/v4.2.5/qiyun-android.apk) | Scan the QR code or enter the full server URL |
| iPhone / iPad · iOS 17+ | [Native client preview](ios/README.md) · [Builds](https://github.com/deenrookie/Qiyun/actions/workflows/ios.yml) | Use Xcode to sign for your device, or install the simulator build |
| iOS / macOS / other devices | Browser | Open the URL printed by the server |

[Checksums](https://github.com/deenrookie/Qiyun/releases/download/v4.2.5/SHA256SUMS.txt) · [Release notes](https://github.com/deenrookie/Qiyun/releases/tag/v4.2.5) · [Native iPhone client and test installation](ios/README.md)

**4.2.5** fixes Timeline failures in large libraries on read-only containers. The server uses a private temporary directory on the data disk and pages through IDs before loading photo details. Phones and browsers can supply thumbnails and video posters to low-power servers. Let transfers finish, stop the service and back up your library including hidden directories before upgrading. [Adaptive media settings and tests (Chinese)](docs/自适应媒体处理.md)

### Start on Windows

1. Extract the ZIP into a writable directory. Run `Start.cmd en` in Command Prompt. Select the number for your home LAN address. Option `0` limits access to this computer.
2. Set a password of at least 10 characters for `admin` on first launch. Input stays hidden. Keep the terminal open.
3. Open the printed address in a browser, for example `http://192.168.1.10:8787`. Select **English** on the sign-in page. Language preferences are stored per device and browser origin.

<details>
<summary><b>Linux, NAS and router commands</b></summary>

Extract the archive, enter its directory and run `uname -m`. Check the data disk is mounted. Replace the example path and LAN address, then run as an unprivileged user.

```sh
umask 077
export QIYUN_DATA=/mnt/storage/qiyun
export QIYUN_BIND=192.168.1.10:8787
export QIYUN_LANG=en
mkdir -p "$QIYUN_DATA"

# Run exactly one of these
./qiyun-amd64     # x86_64
./qiyun-arm64     # aarch64
./run-router      # router archive
```

Set the admin password at the prompt. The router builds target 64-bit Linux only. Use external storage, not router flash. Router mode disables AI, transcoding, server-side editing and recaps. Video compatibility depends on the playback device.

</details>

### Back up your first photo

1. Connect the phone to the same network. Open the APK, choose **English** and tap the scanner beside the address field to scan the QR code displayed by the server. To get another code, open **Account & devices** on the web and choose the phone pairing action. Codes expire after five minutes and work once.
2. In **Timeline**, tap the phone icon and grant access. Select a photo to back up. Browsing local photos alone uploads nothing. For recurring backups, choose folders in **Vault**.
3. Open the photo in the web timeline and download the original to verify it. Regular files are also visible in the account folder on the host.

> [!IMPORTANT]
> Use plain HTTP only on a trusted LAN. Do not forward the port to the internet. Configure HTTPS for remote access. Regular backups store readable originals and are not end-to-end encrypted. Keep an independent offline copy. Stop the server before copying the entire data directory, including `.qiyun`, and all additional storage pools.

<a id="tour"></a>

## Screen recordings and gallery

<p align="center">
  <a href="https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/qiyun-en.mp4"><img src="docs/showcase/preview-en.webp" width="74%" alt="Web upload and edit preview"></a>
  <a href="https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/android-en.mp4"><img src="docs/showcase/phone-en.webp" width="23%" alt="Android photo gestures preview"></a>
</p>

| Download recording | What you will see |
| --- | --- |
| [Web · MP4](https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/qiyun-en.mp4) | Upload a photo → crop and adjust → save a copy → yearly recap → browse files |
| [Android · MP4](https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/android-en.mp4) | Timeline → swipe in both directions → explore memories → vault and backup settings |

Recorded in Chrome and the Android 14 emulator using isolated demo libraries.

| Timeline | Explore | Vault |
| :---: | :---: | :---: |
| ![Timeline](docs/showcase/android-timeline-en.png) | ![Explore](docs/showcase/android-explore-en.png) | ![Vault](docs/showcase/android-vault-en.png) |

<details>
<summary>More desktop screenshots · Photo editor and memories</summary>

![Editor](docs/showcase/edit-en.jpg)

![Explore](docs/showcase/explore-en.jpg)

</details>

<a id="compare"></a>

## Qiyun, Immich and Google Photos

Try Qiyun for a shared home disk that holds photos and ordinary files, including on a supported router. For an established iOS app distributed through the App Store, consider Immich. For a managed library without a home server, consider Google Photos.

| Decision | Qiyun 4.2.5 | Immich | Google Photos |
| --- | --- | --- | --- |
| Deployment | Rust executable with SQLite | Self-hosted, Docker Compose recommended, PostgreSQL | Managed by Google |
| Storage | Readable folders with rescans | Managed library and external folder indexing | Backups use Google Account storage |
| Native mobile apps | Android, iOS preview (build from source) | Android / iOS | Android / iOS |
| Backup focus | Photos, videos, documents and selected folders | Photos and videos | Photos and videos |
| Sharing | Separate accounts, contributions, expiring guest links | Shared albums, partner sharing and links | Shared albums, comments and links |

Feature comparison based on published documentation, without cross-product benchmarks. [Immich](https://immich.app/) · [Requirements](https://docs.immich.app/install/requirements/) · [External libraries](https://docs.immich.app/features/libraries/) · [Google Photos · Android](https://support.google.com/photos/answer/6193313?hl=en) · [iOS](https://support.google.com/photos/answer/6193313?co=GENIE.Platform%3DiOS&hl=en) · [Sharing](https://support.google.com/photos/answer/6131416?hl=en)

## Build from source

```sh
git clone https://github.com/deenrookie/Qiyun.git
cd Qiyun
cargo run --release --locked
```

Use a current stable Rust toolchain with edition 2024 support. The default binding is loopback. Set `QIYUN_BIND` for LAN access. Web assets are prebuilt. Open `android/` in Android Studio with JDK 17, Gradle 8.4 and SDK 34.

Detailed guides in Chinese · [Deployment](docs/部署与使用.md) · [Pairing](docs/扫码登录.md) · [Router mode](docs/路由器轻量部署.md) · [Migration](docs/原生存储.md) · [Local AI](docs/智能索引.md) · [Development](docs/开发说明.md) · [Tests](docs/测试报告.md)

## License

[MIT](LICENSE) © 2026 deenrookie · [Third-party notices and photo credits](NOTICE.md)
