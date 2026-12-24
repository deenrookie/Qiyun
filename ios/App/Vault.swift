import SwiftUI

func bytes(_ n: Int64) -> String { ByteCountFormatter.string(fromByteCount: n, countStyle: .file) }

struct Vault: View {
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var backup: Backup

    @Environment(\.libraryLayout) private var layout

    var body: some View {
        let columns = layout.splitVault ? AnyLayout(HStackLayout(alignment: .top, spacing: 18))
                                        : AnyLayout(VStackLayout(spacing: 14))
        ScrollView {
            columns {
                VStack(spacing: 14) {
                    capacity
                    files
                }.frame(maxWidth: .infinity)
                VStack(spacing: 14) {
                    photoBackup
                    Entry("clock", L("最近上传", "Recent uploads")) {
                        hub.path.append(Query(mode: "recent", title: L("最近上传", "Recent uploads")))
                    }.panel()
                }.frame(maxWidth: .infinity)
            }.frame(maxWidth: 1080).padding(.horizontal, layout.gutter).padding(.top, 5).padding(.bottom, layout.bottom)
        }.refreshable { await hub.info() }.task { await hub.info() }
    }

    private var files: some View {
        VStack(spacing: 0) {
            Entry("icloud.and.arrow.down", L("云端文件", "Cloud files"), L("浏览文件夹，下载原件到本机", "Browse folders and download originals")) {
                hub.path.append(Query(mode: "all", title: L("云端文件", "Cloud files")))
            }
            Entry("folder", L("本机文件", "On this device"), L("从「文件」选择并备份到云端", "Choose files to back up")) { hub.picker = true }
            Entry("trash", L("回收站", "Trash"), L("轻点已删除的项目即可恢复", "Tap a deleted item to restore it")) {
                hub.path.append(Query(mode: "trash", title: L("回收站", "Trash")))
            }
        }.panel()
    }

    private var photoBackup: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Label(L("相册备份", "Photo backup"), systemImage: "icloud.and.arrow.up").font(.headline)
                Spacer()
                Button(L("队列", "Queue")) { hub.panel = .queue }
            }
            if let meter = backup.preparation {
                PreparingPhotos(meter: meter, cancel: backup.cancelPreparation)
            } else if backup.pending.isEmpty {
                Text(L("选择本机的照片和视频", "Select photos and videos on your device")).font(.subheadline).foregroundStyle(.secondary)
            } else {
                Text(backup.running ? (backup.transferring ?? backup.transferLabel) : (backup.pending.first?.name ?? "")).lineLimit(1)
                ProgressView(value: backup.running ? backup.overallProgress : 0)
                Text(backup.failure ?? "\(backup.pending.count)" + L(" 项待处理", " pending")).font(.caption)
            }
            Button {
                hub.local = true; hub.tab = 0; hub.missing = true
            } label: { Text(L("选择未备份的照片", "Select unbacked photos")).primaryAction() }
        }.padding(18).panel()
    }

    var capacity: some View {
        VStack(alignment: .leading, spacing: 17) {
            HStack {
                Label(L("家庭存储", "Home storage"), systemImage: "internaldrive").font(.subheadline.bold())
                Spacer()
                Text(hub.cloud.account.name).font(.caption)
            }
            if let c = hub.capacity {
                Text(bytes(c.free) + L(" 可用", " free")).font(.title.bold()).monospacedDigit()
                ProgressView(value: max(0, 1 - Double(c.free) / Double(max(1,c.total))))
                Text(L("主盘已用 ", "Disk used ") + bytes(c.total - c.free) + " / " + bytes(c.total) + L("  ·  个人 ", "  ·  Mine ") + bytes(c.used))
                    .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            } else { ProgressView() }
        }.padding(19)
            .background(LinearGradient(colors: [.mist, .mist, Color.sun.opacity(0.28)], startPoint: .topLeading,
                                       endPoint: .bottomTrailing), in: RoundedRectangle(cornerRadius: 24))
    }
}

struct QueuePanel: View {
    @EnvironmentObject var backup: Backup
    @State private var page = 0
    var body: some View {
        List {
            Section {
                if let meter = backup.preparation {
                    PreparingPhotos(meter: meter, cancel: backup.cancelPreparation)
                }
                if let failure = backup.failure { Text(failure).foregroundStyle(.red) }
                if backup.checking {
                    Button(L("停止核对原件", "Stop verifying originals")) { backup.stopChecking() }
                }
                if !backup.pending.isEmpty {
                    if backup.pausing || backup.connecting {
                        ProgressView(backup.transferLabel)
                    } else if backup.running {
                        ProgressView(value: backup.overallProgress)
                        Text(backup.transferLabel).font(.caption.monospacedDigit())
                        if backup.progress > 0 && backup.progress < 1 {
                            ProgressView(backup.transferring ?? "", value: backup.progress).font(.caption)
                        }
                        Text("\(backup.processed) / \(backup.processed + backup.pending.count)")
                            .font(.caption.monospacedDigit())
                    }
                    if !backup.pausing {
                        if backup.running && !backup.rate.isEmpty { Text(backup.rate).font(.caption.monospacedDigit()) }
                        Button(backup.running ? L("暂停备份", "Pause") : L("继续备份", "Resume")) {
                            if backup.running { backup.pause() } else { backup.resume() }
                        }.buttonStyle(.borderless).accessibilityIdentifier("backupPauseResume")
                    }
                }
                Text(L("本次已处理 ", "Processed this session ") + "\(backup.completed)").monospacedDigit()
            } footer: {
                Text(L("系统可能暂缓后台传输。再次打开栖云会从已确认的分块继续。", "iOS may defer transfers. Reopen Qiyun to resume from the last confirmed chunk."))
            }
            Section("\(backup.pending.count)" + L(" 项待处理", " pending")) {
                if backup.book.pageCount > 1 {
                    HStack {
                        Button(L("上一页", "Previous")) { page -= 1 }.disabled(page == 0)
                        Spacer()
                        Text("\(min(page + 1, backup.book.pageCount)) / \(backup.book.pageCount)").monospacedDigit()
                        Spacer()
                        Button(L("下一页", "Next")) { page += 1 }.disabled(page + 1 >= backup.book.pageCount)
                    }.buttonStyle(.borderless).font(.subheadline)
                }
                ForEach(backup.book.page(page)) { item in
                    Label(item.name, systemImage: item.asset == nil ? "doc" : "photo")
                        .swipeActions {
                            if !backup.running && !backup.pausing {
                                Button(L("移出队列", "Remove"), role: .destructive) { backup.remove(item) }
                            }
                        }
                }
            }
        }.onChange(of: backup.book.pageCount) { page = min(page, backup.book.pageCount - 1) }
        .navigationTitle(L("备份队列", "Backup queue")).scrollContentBackground(.hidden).background(Color.paper)
    }
}

struct Settings: View {
    @EnvironmentObject var session: Session
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var backup: Backup
    @State private var devices = [Device]()
    @State private var confirm = false
    @State private var message: String?
    var body: some View {
        Form {
            Section {
                LabeledContent(L("账号", "Account"), value: hub.cloud.account.name)
                Text(hub.cloud.account.base.absoluteString).font(.footnote).textSelection(.enabled)
                HStack { Text(L("界面语言", "Language")); Spacer(); LanguageSwitch() }
            }
            Section(L("登录设备", "Signed-in devices")) {
                ForEach(devices) { device in
                    HStack {
                        Text(device.name)
                        Spacer()
                        if device.current { Text(L("本机", "Current")).foregroundStyle(.secondary) }
                        else {
                            Button(L("吊销", "Revoke"), role: .destructive) {
                                Task {
                                    do { try await hub.cloud.change("revoke", ["session": device.id]); await load() }
                                    catch { message = error.localizedDescription }
                                }
                            }
                        }
                    }
                }
            }
            Button(L("退出登录", "Sign out"), role: .destructive) { confirm = true }
        }.navigationTitle(L("账号与设备", "Account and devices"))
            .scrollContentBackground(.hidden).background(Color.paper).task { await load() }.problem($message)
            .confirmationDialog(L("退出后将停止当前账号的传输", "Signing out stops transfers for this account"),
                                isPresented: $confirm, titleVisibility: .visible) {
                Button(L("退出登录", "Sign out"), role: .destructive) {
                    let client = hub.cloud
                    backup.disconnect()
                    Account.clear()
                    hub.panel = nil
                    session.account = nil
                    Task { _ = try? await client.change("logout") }
                }
            }
    }
    func load() async {
        do { devices = try await hub.cloud.call("sessions") }
        catch { if !Task.isCancelled { message = error.localizedDescription } }
    }
}
