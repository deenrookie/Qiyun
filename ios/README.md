# Qiyun for iPhone and iPad

[中文](#中文) · [Builds and tests](https://github.com/deenrookie/Qiyun/actions/workflows/ios.yml) · [Rust server](../README.md)

SwiftUI preview for iOS and iPadOS 17+. It connects to the same server as Android. No Apple account or signing assets are stored in this repository.

| Login | Timeline | Explore | Vault |
| --- | --- | --- | --- |
| ![Login](../docs/showcase/ios-login.png) | ![Timeline](../docs/showcase/ios-timeline.png) | ![Explore](../docs/showcase/ios-explore.png) | ![Vault](../docs/showcase/ios-vault.png) |

These simulator captures use the repository's sample image in an isolated test library.

## Run on a Mac

Install Xcode with an iOS simulator runtime and [XcodeGen](https://github.com/yonaskolb/XcodeGen). From the repository root run the following commands.

```sh
brew install xcodegen
cd ios
xcodegen generate
open Qiyun.xcodeproj
```

Select **Qiyun** and an iPhone or iPad simulator, then press **⌘R**. Use **⌘U** for protocol tests. For your own phone choose your team in **Signing & Capabilities** and a unique bundle identifier if needed. The project is generated from `project.yml`. Keep machine-specific signing settings out of source control.

## iPad

The layout follows the current window width. A wide sidebar includes shortcuts to shared photos, files, favorites and uploads. Narrow windows switch to a rail or bottom navigation. Grid density adapts when you resize the window. In wide windows the vault places storage and backup controls side by side.

With the sidebar visible, use **⌘1**, **⌘2** and **⌘3** for Timeline, Explore and Vault, **⌘F** for search and **⌘,** for settings. With viewer controls visible, the arrow keys change photos and **Esc** closes the viewer.

## Automated builds

GitHub Actions builds an unsigned device app and runs simulator tests against a disposable, loopback-only Rust server in router mode. The workflow runs on relevant pushes and pull requests, or manually with **Run workflow**. A parallel iPad simulator job captures portrait, landscape and split-width windows using sample content. Download the simulator artifact from a successful run and extract it. The simulator package needs a compatible Mac and simulator runtime.

```sh
ditto -x -k Qiyun-simulator.zip Simulator
xcrun simctl install booted Simulator/Qiyun.app
xcrun simctl launch booted cn.qiyun.home.ios
```

The unsigned Release package is a build verification artifact. Installing on hardware requires signing and provisioning. CI does not publish an IPA or upload to TestFlight.

## First backup

1. Join your home network. Scan a Qiyun pairing code or enter the server URL and your credentials. A bare private IPv4 address defaults to port 8787. Include the port if your router uses a different one. Use HTTPS outside a trusted LAN.
2. Open Timeline and select the device icon. Allow selected photos or your full library. Browsing alone never starts a backup.
3. Long-press to select media or select a date group. The cloud slash indicates no matching receipt on this device. Use **Check against cloud** to compare original content with the server, including files uploaded by other clients. This reads the selected library and can retrieve originals from iCloud.
4. Open **Vault → Backups** to pause or resume. Originals go to `iOS/Photos` or `iOS/Files`. Live Photos are exported as separate still and motion resources. Downloads to Photos and sharing original files use the system sheets.

### Preview limits

- Transfers start on request. The app persists the queue per account and hands file chunks to the background URL session. iOS controls scheduling. Reopen the app to resume interrupted work. This version does not continually monitor folders or schedule automatic nightly backups. Staged files use local disk space until completion or removal.
- The map shows up to 200 recent geotagged photos. Search and highlights depend on the server profile. In-app editing, face management and verified local cleanup are still Android/Web features.
- Test on hardware before relying on unattended uploads. Check limited Photos access, QR scanning, HEIC, Live Photos, large videos, lock screen, Wi-Fi loss, reconnection, session revocation and low disk space. Verify cloud originals before removing anything from the phone.

## 中文

栖云 iOS 原生预览版支持 iOS 和 iPadOS 17 起的设备，与安卓共用 Rust 接口。开发可在 Windows 上继续，编译交给 GitHub Actions。真机安装需要在 Mac 上用 Xcode 选择签名团队，必要时修改应用标识。先运行上方命令生成工程，再选择设备并按 **⌘R**。未签名真机包不能直接安装，模拟器包只适用于兼容的 Mac 模拟器。本工作流不发布到 App Store 或 TestFlight。

- **iPad**　随窗口宽度切换完整侧栏、窄侧栏或底部导航，网格列数随窗口调整。宽窗口下可同时查看存储空间和备份进度。侧栏可见时，用 **⌘1 / ⌘2 / ⌘3** 切换时光、探索和保险库，**⌘F** 搜索，**⌘,** 打开设置。大图工具栏可见时，左右方向键切换照片，**Esc** 退出浏览。
- **登录**　连上家里的 Wi-Fi，用相机扫码、从照片读取登录码或输入地址和账号密码。私网 IPv4 地址默认使用 8787 端口。路由器端口不同请显式填写。外网只接受 HTTPS。
- **时光**　顶部云朵和设备图标切换来源。长按多选，按日期勾选当天已加载的项目。云端支持下载、收藏、加入相册和移入回收站。全屏看图支持横竖滑动、双击放大和轻点隐藏工具栏。
- **核对备份**　云朵斜杠表示这台设备还没有匹配的备份记录。其他客户端上传过的照片可用筛选菜单里的「核对云端原件」比对内容。核对会读取授权范围内当前相册的原件，可能从 iCloud 下载。浏览不会上传。实况照片的图片和配对视频分别保存。
- **探索**　按月、相册、回忆和地图浏览。地图最多显示最近 200 个带坐标的项目。路由器轻量模式会隐藏依赖重型索引的功能。
- **保险库**　查看容量、浏览云端文件、从系统「文件」选择多个文件，或在队列里暂停和恢复。上传目录为 `iOS/Photos` 和 `iOS/Files`。队列按服务器及账号隔离。待上传的临时副本占用手机空间，完成或移出队列后释放。
- **后台限制**　需要用户主动发起备份。系统调度后台上传，必要时重新打开应用继续分块传输。尚未提供定时自动备份、持续文件夹监控、照片编辑、人脸管理或核验后自动清理本地空间。请在真机上验证锁屏、弱网、相机和相册授权，核对云端原件后再决定是否删除手机文件。
