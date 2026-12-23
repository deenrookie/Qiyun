# iOS 实况照片批量备份

本轮仅在电脑上验证。服务进程监听回环地址，使用临时账号和独立存储目录。没有连接家庭路由器、改动手机队列或发布版本。

## 哪些文件会合并

- 每次开始或继续备份时重新读取服务端能力。双方支持 `batchV1` 和 `batchLiveV1` 时，iOS 根据 Photos 资源标识、版本和配对视频类型，将一张静态照片与对应的 MOV 排在一起。顺序颠倒的旧队列同样可以识别。新服务端兼容旧格式。
- 每份原件最多 4 MiB，每批文件内容最多 16 MiB。目标文件数从 16 开始，依据服务响应和传输时间在 2 到 32 之间调整。相邻一组放不下时，最多暂留两份导出文件，供下批直接复用。普通视频、超限原件和缺少对应照片的 MOV 保留单文件续传路径。
- 组批时可以越过普通视频。队首优先处理，避免视频长期等待。一次最多查看 65 条记录。若服务器仅支持旧批量接口，仍可合并普通图片，MOV 单独续传。无批量接口时逐文件上传。
- 时光和备份队列显示当前批次的文件数、处理速度和估算剩余时间。速度按本轮已处理文件数的平均值计算，包括查重跳过的文件。实况照片通常占两份文件。

## 确认与恢复

批量清单中只有配对 MOV 带 `paired: true`。上一项必须是同目录的非空图片。服务端校验原件大小和摘要，在 SQLite 事务中同时记录两个文件 ID 和配对关系。时间线优先读取关联，避免重名自动编号导致错配。旧文件继续使用同名匹配。单独续传的超限组合不会额外建立显式关联。

客户端以整对为查重单位，仅一份已知时仍提交两份，以便服务端复用相同来源的原件并确认配对。两份摘要都已存在时跳过，不追溯修改已有文件。遇到 HTTP 409 并带 `resume` 和零基 `index` 时，先按旧偏移续传该文件，再重发批次。位置无效或同一断点反复出现会停止并保留队列。

服务端完成原件同步后再提交，最多四份文件并行执行同步。客户端核对回执后按队列 UUID 移除对应项，原子更新本地记录。跳过的视频和新追加的任务继续保留。

## 本机验证

| 场景 | 结果 |
| --- | --- |
| Swift 队列模拟，9,000 组，每份模拟 1 MiB | 18,000 条文件记录，1,125 批，每批 16 份，最终待处理 0 |
| 旧队列、倒序配对、混排、容量边界、取消、查重和断点 | 通过。覆盖重复断点、越界位置和无位置的旧响应 |
| Swift 写包 → Windows Rust 服务 | HEIC 和 MOV 样本使用不同文件名。重启后重发 ID 不变，下载内容逐字节一致 |
| ARM64 Linux 路由器模式，QEMU | Swift 上传包配对及重发、强制退出、旧断点、EXIF 恢复通过。34 份原件校验无异常 |
| 其他回归 | Node 38 项通过，Rust 单元测试 1 项通过，原有 Swift 9,000 张混合队列测试通过 |

### 传输对照

将同一份 HEIC 和 MOV 样本各复制 64 次，每份追加一个序号以区分摘要。每轮共 128 份文件，约 50.8 MiB。使用本机 Windows 发布构建的路由器模式，单发送方串行请求，每轮新建空库。从开始上传到接收最后一份回执计时，排除准备样本、登录和后台索引完成的等待时间。

| 传输方式 | 上传请求 | 三轮耗时（秒） | 中位数（秒） |
| --- | ---: | --- | ---: |
| 每份依次 begin、chunk、finish | 384 | 4.442、4.532、4.191 | 4.442 |
| 每批 8 组，16 份文件 | 8 | 0.730、0.675、0.621 | 0.675 |

9,000 组测试使用模拟文件大小和回执，没有传输 18,000 份真实文件。对照实验使用回环网络和合成样本，不能预测 iPhone 从 Photos 或 iCloud 导出、家庭 Wi-Fi 和 USB 硬盘的实际耗时。Windows 上使用 Linux Swift 编译并执行平台无关代码，已解析全部 iOS Swift 源码。Xcode 构建、设备后台切换及真实 Photos 实况照片仍待在 Mac 和 iPhone 验证。

## 本地复测

在仓库根目录执行，使用已安装媒体测试依赖的 Python、Swift 6、Node 和本地服务端构建。示例使用 Bash。

```bash
export SERVER="$PWD/target/release/qiyun"
export QY_IOS_FIXTURE="$PWD/target/ios-live-fixtures"
python3 tests/media-fixtures.py "$QY_IOS_FIXTURE"
swiftc -O -swift-version 5 ios/App/BackupQueue.swift ios/App/BackupBatch.swift tests/ios-live.swift -o /tmp/qy-live-test
p="$QY_IOS_FIXTURE/cloud.heic"
v="$QY_IOS_FIXTURE/pair.mov"
/tmp/qy-live-test "$p" "$(shasum -a 256 "$p" | cut -d' ' -f1)" "$v" "$(shasum -a 256 "$v" | cut -d' ' -f1)" "$QY_IOS_FIXTURE/ios.batch"
QY_LIVE_BENCH=1 node --test tests/ios-live.mjs
node --test tests/batch.test.mjs
```

Linux 下设置同一 `QY_IOS_FIXTURE` 后，运行 `python3 tests/batch-linux.py <ARM64 服务端路径> <qemu-aarch64-static 路径>` 可额外验证相同上传包。
