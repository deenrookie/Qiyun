<p align="center">
  <img src="web/symbol.png" width="96" alt="Qiyun">
</p>
<h1 align="center">栖云 · Qiyun</h1>
<p align="center"><strong>手机里的照片，家里硬盘上的原件。</strong></p>
<p align="center">
  <strong>简体中文</strong> &nbsp;·&nbsp; <a href="README.md">English</a>
</p>
<p align="center">
  <a href="https://github.com/deenrookie/Qiyun/releases/latest"><img alt="Release" src="https://img.shields.io/github/v/release/deenrookie/Qiyun?style=flat-square&color=287572&label=Qiyun"></a>
  <img alt="Rust" src="https://img.shields.io/badge/Rust-2024-b96839?style=flat-square">
  <a href="https://github.com/deenrookie/Qiyun/releases/download/v4.2.4/qiyun-android.apk"><img alt="Android 8+" src="https://img.shields.io/badge/Android-8.0%2B-287572?style=flat-square"></a>
  <a href="LICENSE"><img alt="MIT" src="https://img.shields.io/badge/license-MIT-34525b?style=flat-square"></a>
</p>
<p align="center">
  <a href="#start">快速使用</a> &nbsp; / &nbsp;
  <a href="#tour">操作录屏</a> &nbsp; / &nbsp;
  <a href="#compare">产品对比</a> &nbsp; / &nbsp;
  <a href="#快速使用">全部下载</a>
</p>

栖云是一个可以在电脑、NAS 或 Linux 路由器上运行的家庭文件库。用安卓手机备份相册和文件夹，在浏览器里按日期翻照片、播放视频、和家人一起整理相册。服务端用 Rust 编写，内置网页和 SQLite，基础功能无需另装数据库或容器。

[![桌面时光，按拍摄日期排列旅行照片](docs/showcase/timeline-zh.jpg)](docs/showcase/timeline-zh.jpg)

## 为什么选择栖云

- **打开硬盘就能找原件。** 普通备份保留文件名与相对目录。同名冲突追加序号。把已有照片放进对应账号目录后，可在管理后台重新扫描索引。
- **自己选哪些照片离开手机。** 在本地相册筛选未备份项，长按多选，或按文件夹定时备份。上传中断后可续传，释放手机空间前可先校验云端原件。
- **与家人共享一本相册。** 成员各有独立空间，可共同添加照片和留言。临时访客可以使用限时链接，管理员可撤销链接或设备。
- **按主机性能选择功能。** 路由器模式保留原件备份、时间线、相册、地图和原画播放。完整版可编辑副本、生成年度回顾，另装扩展后可用转码、人脸分组、中文语义搜索和 OCR。

<a id="start"></a>

## 快速使用

选择一个 4.2.2 服务端。需要手机自动备份时，再安装 Android 应用。

| 设备 | 下载 | 启动方式 |
| --- | --- | --- |
| Windows 10 / 11 | [x64 · ZIP](https://github.com/deenrookie/Qiyun/releases/download/v4.2.2/qiyun-4.2.2-windows-x64.zip) | `Start.cmd` |
| Linux / NAS | [x86_64 + ARM64 · tar.gz](https://github.com/deenrookie/Qiyun/releases/download/v4.2.2/qiyun-4.2.2-linux.tar.gz) | `qiyun-amd64` / `qiyun-arm64` |
| Linux / OpenWrt | [ARM64](https://github.com/deenrookie/Qiyun/releases/download/v4.2.2/qiyun-4.2.2-router-arm64.tar.gz) · [x86_64](https://github.com/deenrookie/Qiyun/releases/download/v4.2.2/qiyun-4.2.2-router-amd64.tar.gz) | `run-router` |
| Android 8.0+ | [APK · 4.2.4](https://github.com/deenrookie/Qiyun/releases/download/v4.2.4/qiyun-android.apk) | 扫码或输入完整服务地址 |
| iPhone / iPad · iOS 17+ | [原生客户端预览版](ios/README.md#中文) · [自动构建](https://github.com/deenrookie/Qiyun/actions/workflows/ios.yml) | 真机需用 Xcode 签名，模拟器可用构建产物 |
| iOS / macOS / 其他设备 | 浏览器 | 打开服务端显示的网址 |

[Android SHA-256](https://github.com/deenrookie/Qiyun/releases/download/v4.2.4/SHA256SUMS.txt) · [安卓更新说明](https://github.com/deenrookie/Qiyun/releases/tag/v4.2.4) · [服务端校验和](https://github.com/deenrookie/Qiyun/releases/download/v4.2.2/SHA256SUMS.txt) · [服务端版本说明](https://github.com/deenrookie/Qiyun/releases/tag/v4.2.2)

**Android 4.2.4** 支持从「时光」一键备份整个本地相册或筛选结果。准备时可取消，上传时可继续浏览，也可通过进度卡暂停。建议等当前传输结束再更新。[查看 9,000 张照片实测](docs/安卓大批量备份测试.md)

### 在 Windows 上启动

1. 将 ZIP 解压到固定、可写的目录，双击 `Start.cmd`。选择电脑家庭网络的 IPv4 所对应的编号。输入 `0` 只允许本机试用。
2. 首次启动为 `admin` 设置至少 10 个字符的密码。输入时不回显。保持终端窗口打开。
3. 用浏览器打开终端显示的地址，例如 `http://192.168.1.10:8787`。请以实际地址为准。

<details>
<summary><b>Linux、NAS 和路由器的启动命令</b></summary>

解压后进入程序所在目录。用 `uname -m` 确认架构，先确认磁盘已挂载。替换示例路径和家庭网卡地址，以普通用户运行。

```sh
umask 077
export QIYUN_DATA=/mnt/storage/qiyun
export QIYUN_BIND=192.168.1.10:8787
export QIYUN_LANG=zh
mkdir -p "$QIYUN_DATA"

# 以下三条命令只运行一条
./qiyun-amd64     # x86_64
./qiyun-arm64     # aarch64
./run-router      # 独立路由器包
```

首次启动按提示设置管理员密码。轻量包不提供 32 位 ARM 或 MIPS 构建。请勿把图库放在路由器内置闪存。轻量模式关闭 AI、转码、服务端编辑与年度回顾，视频格式由播放设备支持。

</details>

### 把第一张照片备份到电脑

1. 手机与服务器连接同一家庭网络。打开栖云 APK，点击地址栏右侧的扫码图标，扫描首次启动的二维码。也可从网页「账号与设备 → 配对我的手机」生成新码。每个码仅限一次，5 分钟有效。
2. 在「时光」点手机图标，授权后选一张照片备份。浏览本地相册不会自动上传。需要持续备份时，在「保险库 → 备份文件夹」选择目录。
3. 在网页「时光」打开这张照片，下载原件核对。普通文件也可在主机数据目录的对应账号文件夹里找到。

> [!IMPORTANT]
> 默认 HTTP 只适用于可信家庭网络，请勿映射到公网。远程使用需配置 HTTPS。普通备份按原件落盘，不提供默认端到端加密。另做一份离线备份，停服后复制完整数据目录（含 `.qiyun`）及所有附加存储池。

<a id="tour"></a>

## 操作录屏与界面

<p align="center">
  <a href="https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/qiyun-zh.mp4"><img src="docs/showcase/preview-zh.webp" width="74%" alt="网页上传与编辑录屏预览"></a>
  <a href="https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/android-zh.mp4"><img src="docs/showcase/phone-zh.webp" width="23%" alt="手机双向翻图预览"></a>
</p>

| 下载完整录屏 | 操作内容 |
| --- | --- |
| [Web · MP4](https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/qiyun-zh.mp4) | 上传照片 → 裁剪调色 → 另存副本 → 年度回顾 → 文件管理 |
| [Android · MP4](https://raw.githubusercontent.com/deenrookie/Qiyun/main/docs/showcase/android-zh.mp4) | 时光 → 左右与上下翻图 → 探索回忆 → 保险库与备份设置 |

网页实录来自 Chrome，安卓实录来自 Android 14 模拟器。两端使用独立的演示图库。

| 时光 | 探索 | 保险库 |
| :---: | :---: | :---: |
| ![Timeline](docs/showcase/android-timeline-zh.png) | ![Explore](docs/showcase/android-explore-zh.png) | ![Vault](docs/showcase/android-vault-zh.png) |

<details>
<summary>展开查看桌面端照片编辑和回忆页面</summary>

![Editor](docs/showcase/edit-zh.jpg)

![Explore](docs/showcase/explore-zh.jpg)

</details>

<a id="compare"></a>

## 栖云、Immich 与 Google 相册

想把照片和普通文件放在同一块家庭硬盘上，或在路由器上运行，可以先试栖云。需要从 App Store 安装成熟的自托管相册客户端，可优先看 Immich。希望免维护服务器，可以选择 Google 相册。

| 使用场景 | 栖云 4.2.2 | Immich | Google Photos |
| --- | --- | --- | --- |
| 部署 | Rust 单程序，内嵌 SQLite | 自托管，推荐 Docker Compose，使用 PostgreSQL | Google 托管 |
| 原件与图库 | 普通文件保留目录，支持重新扫描 | 托管图库，也能索引外部目录 | 备份至 Google 账号，使用账号存储配额 |
| 原生手机端 | Android、iOS 原生预览版（需自行签名） | Android / iOS | Android / iOS |
| 常规备份内容 | 照片、视频、文档和所选目录 | 照片和视频 | 照片和视频 |
| 家庭协作 | 独立账号、共同投稿、限时访客链接 | 共享相册、伙伴共享、链接 | 共享相册、评论和链接 |

对比依据为各产品公开说明，未做跨产品性能测试。 [Immich](https://immich.app/) · [部署要求](https://docs.immich.app/install/requirements/) · [外部图库](https://docs.immich.app/features/libraries/) · [Google Photos · Android](https://support.google.com/photos/answer/6193313?hl=zh-Hans) · [iOS](https://support.google.com/photos/answer/6193313?co=GENIE.Platform%3DiOS&hl=zh-Hans) · [相册共享](https://support.google.com/photos/answer/6131416?hl=zh-Hans)

## 从源码运行

```sh
git clone https://github.com/deenrookie/Qiyun.git
cd Qiyun
cargo run --release --locked
```

使用支持 Rust 2024 的稳定工具链。服务默认仅监听本机，手机访问前请配置 `QIYUN_BIND`。网页资源已打包在仓库。Android 工程可用 Android Studio 打开 `android/`，需要 JDK 17、Gradle 8.4 和 SDK 34。

详细文档 · [部署](docs/部署与使用.md) · [配对](docs/扫码登录.md) · [路由器](docs/路由器轻量部署.md) · [存储与迁移](docs/原生存储.md) · [智能索引](docs/智能索引.md) · [开发](docs/开发说明.md) · [测试记录](docs/测试报告.md)

## 许可证

[MIT](LICENSE) © 2026 deenrookie · [第三方许可与演示照片来源](NOTICE.md)
