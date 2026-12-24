import SwiftUI
import Photos

struct FilterMenu: View {
    @Environment(\.libraryLayout) private var layout
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var backup: Backup
    @AppStorage("columns") var columns = 2
    var body: some View {
        Menu {
            Button(L("选择", "Select"), systemImage: "checkmark.circle") { hub.choosing = true }
            Picker(L("布局", "Layout"), selection: $columns) {
                ForEach([2,3,5], id: \.self) { Text("\(layout.columns($0))" + L(" 列", " columns")).tag($0) }
            }
            if hub.local {
                Button(L("切换相册", "Choose album"), systemImage: "rectangle.stack") { hub.panel = .albums }
                Toggle(L("仅未备份", "Not backed up"), isOn: $hub.missing)
                Button(L("核对云端原件", "Check against cloud"), systemImage: "checkmark.icloud") {
                    Task {
                        do { backup.verify(try await Library.jobs(hub.items.filter(\.local))) }
                        catch { hub.error = error.localizedDescription }
                    }
                }.disabled(backup.checking || backup.running || backup.preparation != nil)
            } else {
                Picker(L("类型", "Type"), selection: $hub.mode) {
                    Text(L("全部", "All")).tag("timeline")
                    Text(L("照片", "Photos")).tag("image")
                    Text(L("视频", "Videos")).tag("video")
                    Text(L("收藏", "Favorites")).tag("star")
                }
            }
            Button(L("刷新", "Refresh"), systemImage: "arrow.clockwise") { hub.reload() }
        } label: { Image(systemName: "slider.horizontal.3").bubble() }
        .accessibilityLabel(L("筛选与刷新", "Filter and refresh"))
    }
}

struct PreviewSet: Identifiable {
    let id = UUID()
    let rows: [Item]
    let index: Int
}
struct ShareSet: Identifiable {
    let id = UUID()
    let urls: [URL]
}

struct Timeline: View {
    @Environment(\.libraryLayout) private var layout
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var backup: Backup
    @AppStorage("columns") private var density = 2
    private var columns: Int { layout.columns(density) }
    let query: Query
    @State private var preview: PreviewSet?
    @State private var confirm = false
    @State private var share: ShareSet?
    @State private var operation = ""
    @State private var folder = ""
    @State private var create = false
    @State private var authorized = Library.authorized
    private var local: Bool { query.mode == "local" }
    private var files: Bool { query.fileList }
    private var visible: [Item] {
        guard hub.current == query else { return [] }
        return local && hub.missing ? hub.unbacked(backup) : hub.items
    }

    var body: some View {
        let rows = visible
        let statusVisible = local && !hub.choosing && backup.showsStatus
        ScrollView {
            VStack(spacing: 12) {
                if local { localBar() }
                if local && !authorized { permission }
                else if let error = hub.loadError {
                    ContentUnavailableView(error, systemImage: "wifi.exclamationmark")
                    Button(L("重试", "Retry")) { hub.reload() }
                } else if rows.isEmpty {
                    if hub.fetching || hub.current != query { ProgressView().padding(.top, 90) }
                    else {
                        ContentUnavailableView(local && hub.missing ? L("已全部备份", "All backed up") :
                            L("这里还没有内容", "Nothing here yet"), systemImage: files ? "folder" : "photo.on.rectangle")
                            .padding(.top, 80)
                    }
                } else if files {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 12),
                                             count: layout.fileColumns), spacing: 8) {
                        ForEach(rows) { row in
                            fileRow(row, rows).onAppear { hub.requestNext(query, near: row.id) }
                        }
                    }.padding(.horizontal, layout.gutter)
                } else {
                    grid(rows)
                }
                if !local && !rows.isEmpty && hub.pages.hasMore && hub.loadError == nil && !hub.fetching {
                    pageFooter
                }
            }.padding(.bottom, hub.choosing ? 108 : layout.bottom + (statusVisible ? 110 : 0))
        }.refreshable { await load() }
        .task(id: "\(query)-\(hub.refresh)") { await load() }
        .overlay(alignment: .bottom) {
            if hub.choosing { actions(rows.filter { hub.selected.contains($0.id) }).frame(maxWidth: 520) }
            else if !operation.isEmpty { Text(operation).padding().background(.regularMaterial, in: Capsule()).padding(.bottom, layout.bottom - 16) }
            else if statusVisible {
                PhotoBackupStatus(backup: backup) { hub.panel = .queue }
                    .padding(.bottom, layout.bottom - 16)
                    .transition(.opacity)
            }
        }
        .fullScreenCover(item: $preview) { set in Viewer(rows: set.rows, index: set.index) }
        .sheet(item: $share) { Activity(urls: $0.urls) }
        .confirmationDialog(local ? L("从设备删除所选原件？", "Delete selected originals from device?") :
                            L("将所选文件移到回收站？", "Move selection to trash?"), isPresented: $confirm, titleVisibility: .visible) {
            Button(L("删除", "Delete"), role: .destructive) {
                perform(rows.filter { hub.selected.contains($0.id) }, .trash)
            }
        }
        .toolbar {
            if !query.title.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    if query.mode == "all" && !hub.choosing {
                        Button { create = true } label: { Image(systemName: "folder.badge.plus") }
                    } else if hub.choosing { Button(L("完成", "Done")) { hub.reset() } }
                }
            }
        }
        .alert(L("新建文件夹", "New folder"), isPresented: $create) {
            TextField(L("名称", "Name"), text: $folder)
            Button(L("创建", "Create")) {
                Task {
                    do { try await hub.cloud.change("mkdir", ["parent": query.parent, "name": folder]); folder = ""; hub.reload() }
                    catch { hub.error = error.localizedDescription }
                }
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        }
        .onDisappear { if preview == nil { hub.reset() } }
    }

    private var pageFooter: some View {
        VStack(spacing: 6) {
            if hub.nextPage != nil {
                ProgressView(L("正在加载更多…", "Loading more…"))
            } else {
                if let message = hub.pageError {
                    Text(message).font(.caption).foregroundStyle(.secondary)
                        .multilineTextAlignment(.center).padding(.horizontal)
                }
                Button {
                    hub.requestNext(query)
                } label: {
                    Label(hub.pageError == nil ? L("加载更多", "Load more") : L("重试", "Retry"),
                          systemImage: hub.pageError == nil ? "chevron.down" : "arrow.clockwise")
                        .frame(minHeight: 44)
                }
                .accessibilityIdentifier("timelineLoadMore")
            }
        }.font(.subheadline).foregroundStyle(Color.pine).frame(minHeight: 48)
    }

    func load() async {
        authorized = Library.authorized
        if local && !authorized { return }
        await hub.fetch(query)
    }

    var permission: some View {
        VStack(spacing: 14) {
            Image(systemName: "photo.stack").font(.system(size: 42)).foregroundStyle(Color.pine)
            Text(L("浏览本地相册", "Browse your photos")).font(.title3.bold())
            Text(L("只展示你授权的照片，浏览不会上传", "Only permitted photos are shown. Browsing never uploads them."))
                .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            Button {
                Task {
                    if PHPhotoLibrary.authorizationStatus(for: .readWrite) == .notDetermined {
                        _ = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
                        await load()
                    } else { openSettings() }
                }
            } label: { Text(L("允许访问照片", "Allow photo access")).primaryAction() }
        }.padding(26).panel().frame(maxWidth: 460).padding(20).padding(.top, 55)
    }
    func openSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }

    @ViewBuilder func localBar() -> some View {
        if authorized {
            HStack {
                Button { hub.panel = .albums } label: {
                    Text(hub.albumName.isEmpty ? L("所有照片", "All photos") : hub.albumName).lineLimit(1)
                    Image(systemName: "chevron.down")
                }
                Spacer()
                if backup.preparation != nil || backup.running {
                    Button { hub.panel = .queue } label: {
                        HStack(spacing: 6) {
                            if backup.preparation != nil { ProgressView().controlSize(.small) }
                            else { Image(systemName: "icloud.and.arrow.up") }
                            Text(backup.preparation != nil ? L("准备中", "Preparing") : L("备份中", "Backing up"))
                        }.foregroundStyle(Color.pine)
                    }.accessibilityLabel(L("查看备份队列", "View backup queue"))
                } else if !backup.pending.isEmpty && (backup.book.paused || backup.failure != nil) {
                    Button { hub.panel = .queue } label: {
                        Label(L("查看队列", "View queue"), systemImage: "list.bullet")
                    }
                } else if backup.checking {
                    Button(L("停止核对", "Stop checking")) { backup.stopChecking() }
                } else {
                    let remaining = hub.current == query ? hub.unbacked(backup) : []
                    Button { perform(remaining, .backup) } label: {
                        Label(L("备份", "Back up") + " \(remaining.count)", systemImage: "icloud.and.arrow.up")
                    }.disabled(remaining.isEmpty || !operation.isEmpty || hub.fetching)
                        .accessibilityIdentifier("backUpLocalPhotos")
                }
            }.font(.subheadline.weight(.medium)).padding(.horizontal, 16)
            if PHPhotoLibrary.authorizationStatus(for: .readWrite) == .limited {
                Button(L("仅显示部分照片 · 管理授权", "Limited access · Manage photos")) { openSettings() }.font(.caption)
            }
            if hub.missing {
                Button(L("仅未备份 · 显示全部", "Not backed up · Show all")) { hub.missing = false }.font(.caption)
            }
        }
    }

    func grid(_ rows: [Item]) -> some View {
        let groups = local ? hub.photoDays(backup) : hub.pages.days
        let dates = local ? groups.keys.sorted(by: >) : hub.pages.dates
        let gap: CGFloat = layout.sidebar > 0 ? 6 : 4
        return LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: gap), count: columns), spacing: gap) {
            ForEach(dates, id: \.self) { day in
                let group = groups[day] ?? []
                Section {
                    ForEach(group) { row in
                        tile(row).contentShape(Rectangle())
                            .onAppear { if !local { hub.requestNext(query, near: row.id) } }
                            .onTapGesture { open(row, rows) }
                            .onLongPressGesture(minimumDuration: 0.36) { hub.toggle(row) }
                            .accessibilityAddTraits(.isButton).accessibilityLabel(row.name)
                    }
                } header: {
                    HStack(spacing: 8) {
                        Text(day, format: .dateTime.year().month().day()).font(.headline)
                        Text("\(group.count)" + L(" 项", " items")).font(.caption).foregroundStyle(.secondary)
                        Spacer()
                        let ids = Set(group.map(\.id))
                        let all = ids.isSubset(of: hub.selected)
                        Button {
                            hub.choosing = true
                            if all { hub.selected.subtract(ids) } else { hub.selected.formUnion(ids) }
                        } label: { Image(systemName: all ? "checkmark.circle.fill" : "checkmark.circle").frame(width: 44, height: 44) }
                        .accessibilityLabel(L("选择当天", "Select day"))
                    }.padding(.leading, 12).padding(.trailing, 4)
                }
            }
        }.padding(.horizontal, layout.sidebar > 0 ? 18 : 5)
    }

    func tile(_ row: Item) -> some View {
        let selected = hub.selected.contains(row.id)
        return Color.mist.aspectRatio(columns == 2 && !layout.tablet ? 1.28 : 1, contentMode: .fit)
            .overlay { Thumbnail(id: row.id, local: row.local, video: row.kind == "video", hash: row.mine ? row.hash : nil) }
            .overlay { if selected { Color.pine.opacity(0.28) } }
            .clipShape(RoundedRectangle(cornerRadius: columns >= 5 ? 6 : 10))
            .overlay(alignment: .topTrailing) {
                if hub.choosing { Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                        .symbolRenderingMode(.palette).foregroundStyle(.white, Color.pine).shadow(radius: 2).padding(6) }
                else if local && !backup.known(row) { badge("icloud.slash") }
            }
            .overlay(alignment: .bottomLeading) { if row.star { badge("heart.fill") } }
            .overlay(alignment: .bottomTrailing) {
                if row.kind == "video" {
                    if row.duration > 0 {
                        Text(String(format: "%d:%02d", Int(row.duration)/60, Int(row.duration)%60)).font(.caption.monospacedDigit())
                            .foregroundStyle(.white).padding(4).background(.black.opacity(0.56), in: Capsule()).padding(5)
                    } else { badge("video.fill") }
                } else if row.live { badge("livephoto") }
            }
    }
    func badge(_ name: String) -> some View {
        Image(systemName: name).font(.caption2).foregroundStyle(.white).padding(5)
            .background(.black.opacity(0.45), in: Capsule()).padding(5)
    }

    func fileRow(_ row: Item, _ rows: [Item]) -> some View {
        HStack(spacing: 14) {
            if row.media && query.mode != "trash" {
                Color.mist.frame(width: 46, height: 46).overlay { Thumbnail(id: row.id, hash: row.mine ? row.hash : nil) }.clipShape(RoundedRectangle(cornerRadius: 10))
            } else { Image(systemName: row.kind == "folder" ? "folder" : "doc").frame(width: 46) }
            VStack(alignment: .leading, spacing: 4) {
                Text(row.name).lineLimit(1).truncationMode(.middle)
                if row.kind != "folder" { Text(bytes(row.size)).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if query.mode == "trash" { Image(systemName: "arrow.uturn.backward") }
            else if hub.choosing { Image(systemName: hub.selected.contains(row.id) ? "checkmark.circle.fill" : "circle") }
            else { Image(systemName: row.kind == "folder" ? "chevron.right" : "arrow.down.circle") }
        }.padding(12).panel().contentShape(Rectangle()).onTapGesture { open(row, rows) }
            .onLongPressGesture { if query.mode != "trash" && row.kind != "folder" { hub.toggle(row) } }
    }

    func open(_ row: Item, _ rows: [Item]) {
        if query.mode == "trash" { perform([row], .restore); return }
        if row.kind == "folder" { hub.path.append(Query(mode: "all", parent: row.id, title: row.name)); return }
        if hub.choosing { hub.toggle(row); return }
        if !row.media { perform([row], .share); return }
        let media = rows.filter(\.media)
        if let index = media.firstIndex(of: row) { preview = PreviewSet(rows: media, index: index) }
    }

    func actions(_ rows: [Item]) -> some View {
        HStack {
            Button { hub.reset() } label: { Image(systemName: "xmark").bubble() }
            Text("\(rows.count)").monospacedDigit()
            Spacer()
            if !operation.isEmpty { ProgressView() }
            else {
                Group {
                    Button { perform(rows, local ? .backup : .share) } label: {
                        Image(systemName: local ? "icloud.and.arrow.up" : "square.and.arrow.up").bubble()
                    }.disabled(local && (backup.preparation != nil || backup.checking))
                    if !local && rows.allSatisfy(\.media) {
                        Button { perform(rows, .save) } label: { Image(systemName: "arrow.down.to.line").bubble() }
                    }
                    if rows.allSatisfy(\.mine) {
                        Menu {
                            Button(L("收藏", "Favorite")) { perform(rows, .star(true)) }
                            Button(L("取消收藏", "Unfavorite")) { perform(rows, .star(false)) }
                            if !local {
                                ForEach(hub.albums.filter { $0.role != "viewer" }) { album in
                                    Button(album.name, systemImage: "rectangle.stack.badge.plus") { perform(rows, .collect(album.id)) }
                                }
                            }
                            Button(L("删除", "Delete"), role: .destructive) { confirm = true }
                        } label: { Image(systemName: "ellipsis").bubble() }
                    }
                }.disabled(rows.isEmpty)
            }
        }.padding(9).background(.regularMaterial, in: Capsule()).padding(16)
    }
    func perform(_ rows: [Item], _ action: MediaAction) {
        guard operation.isEmpty, !rows.isEmpty else { return }
        if case .backup = action {
            guard backup.preparation == nil, !backup.checking else { return }
            backup.preparePhotos(rows)
            if hub.choosing { hub.reset() }
            return
        }
        operation = L("处理中…", "Working…")
        Task {
            defer { operation = "" }
            do {
                share = try await hub.handle(rows, action, backup)
                hub.reset()
            } catch { hub.error = error.localizedDescription }
        }
    }
}
