import SwiftUI
import Photos
import UniformTypeIdentifiers

enum Panel: String, Identifiable {
    case settings, queue, search, albums
    var id: Self { self }
}

@MainActor final class Hub: ObservableObject {
    let cloud: Cloud
    @Published var tab = 0
    @Published var local = false
    @Published var album = ""
    @Published var albumName = ""
    @Published var mode = "timeline"
    @Published var missing = false
    @Published var path = [Query]()
    @Published var panel: Panel?
    @Published var picker = false
    @Published var refresh = 0
    @Published var error: String?
    @Published var selected = Set<String>()
    @Published var choosing = false
    @Published var capacity: Capacity?
    @Published var albums: [Album] = []
    @Published var map = false
    @Published var items: [Item] = [] {
        didSet { missingRevision = nil; missingRows = []; missingDays = nil }
    }
    private(set) var localDays: [Date: [Item]] = [:]
    private var missingRevision: Int?
    private var missingRows: [Item] = []
    private var missingDays: [Date: [Item]]?

    // Meter updates, selection changes and opening a sheet don't change
    // which local originals are backed up. Keep those renders cheap.
    func unbacked(_ backup: Backup) -> [Item] {
        guard current.mode == "local" else { return [] }
        if missingRevision != backup.revision {
            missingRows = items.filter { !backup.known($0) }
            missingDays = nil
            missingRevision = backup.revision
        }
        return missingRows
    }

    func photoDays(_ backup: Backup) -> [Date: [Item]] {
        guard missing else { return localDays }
        let rows = unbacked(backup)
        if let missingDays { return missingDays }
        let ids = Set(rows.lazy.map(\.id))
        let days = localDays.compactMapValues { group -> [Item]? in
            let filtered = group.filter { ids.contains($0.id) }
            return filtered.isEmpty ? nil : filtered
        }
        missingDays = days
        return days
    }
    typealias ListPage = @MainActor (Query, Int) async throws -> Page
    private let listPage: ListPage
    private(set) var pages = TimelinePages()
    @Published private(set) var nextPage: Task<Void, Never>?
    @Published private(set) var pageError: String?
    @Published var fetching = false
    @Published var current = Query()
    @Published var loadError: String?
    private var generation = UUID()
    let cache = NSCache<NSString, UIImage>()
    let coverRepair = CoverRepair()
    weak var ledgerOwner: Backup?

    init(_ cloud: Cloud, startTab: Int = 0, listPage: ListPage? = nil) {
        self.listPage = listPage ?? { query, offset in try await cloud.list(query, skip: offset) }
        self.cloud = cloud
        tab = startTab
        cache.totalCostLimit = 56 * 1024 * 1024
    }

    func reload() { refresh += 1 }
    func reset() { choosing = false; selected.removeAll() }
    func toggle(_ row: Item) {
        choosing = true
        if !selected.insert(row.id).inserted { selected.remove(row.id) }
    }
    func info() async {
        do {
            capacity = try await cloud.call("me")
            let data: Albums = try await cloud.call("summary")
            albums = data.albums
        } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
    }

    func fetch(_ q: Query) async {
        let id = UUID()
        generation = id
        nextPage?.cancel()
        nextPage = nil
        pageError = nil
        if current != q {
            pages = TimelinePages()
            items = []
            localDays = [:]
            reset()
        }
        current = q
        loadError = nil
        fetching = true
        defer { if id == generation { fetching = false } }
        do {
            if q.mode == "local" {
                let data = await Library.list(q.parent)
                guard id == generation else { return }
                localDays = data.days
                items = data.rows
            } else {
                let page = try await listPage(q, 0)
                guard id == generation else { return }
                pages = TimelinePages()
                items = pages.append(page, for: q)
            }
            selected.formIntersection(items.map(\.id))
        } catch { if id == generation && !Task.isCancelled { loadError = error.localizedDescription } }
    }

    // Only visible lazy cells request a prefetch. Own the task outside the
    // cell so scrolling past it does not cancel a request in flight.
    func requestNext(_ q: Query, near row: String? = nil) {
        guard current == q, q.mode != "local", pages.hasMore,
              !fetching, loadError == nil, nextPage == nil else { return }
        if let row {
            guard pageError == nil, pages.nearEnd.contains(row) else { return }
        }
        pageError = nil
        let id = generation
        nextPage = Task {
            defer { if id == generation { nextPage = nil } }
            do {
                // Skip fully overlapping pages during uploads, but cap the
                // catch-up work per gesture if the library keeps changing.
                for _ in 0..<3 {
                    try Task.checkCancellation()
                    let page = try await listPage(q, pages.offset)
                    guard id == generation, !Task.isCancelled else { return }
                    let added = pages.append(page, for: q)
                    if !added.isEmpty {
                        items.append(contentsOf: added)
                        return
                    }
                    if !pages.hasMore { return }
                }
            } catch {
                guard id == generation, !Task.isCancelled else { return }
                pageError = error.localizedDescription
            }
        }
    }
}

struct Shell: View {
    @Environment(\.scenePhase) var phase
    @AppStorage("language") var language = Locale.preferredLanguages.first?.hasPrefix("zh") == true ? "zh" : "en"
    @StateObject var hub: Hub
    @StateObject var backup: Backup
    init(account: Account, startTab: Int = 0) {
        let client = Cloud(account: account)
        _hub = StateObject(wrappedValue: Hub(client, startTab: startTab))
        _backup = StateObject(wrappedValue: Backup(client))
    }

    var body: some View {
        LibraryWindow().id(language)
        .sheet(item: $hub.panel) { panel in
            NavigationStack {
                Group {
                    switch panel {
                    case .settings: Settings()
                    case .queue: QueuePanel()
                    case .search: SearchPanel()
                    case .albums: AlbumPanel()
                    }
                }.navigationBarTitleDisplayMode(.inline).toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button(L("关闭", "Close")) { hub.panel = nil } }
                }
            }.presentationDragIndicator(.visible)
        }
        .fileImporter(isPresented: $hub.picker, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            do {
                let files = try result.get()
                hub.panel = .queue
                Task { await backup.stage(files) }
            } catch { hub.error = error.localizedDescription }
        }
        .environmentObject(hub).environmentObject(backup)
        .problem($hub.error)
        .task { hub.ledgerOwner = backup; backup.resume(automatic: true); await hub.info() }
        .onChange(of: phase) {
            if phase == .active {
                backup.resume(automatic: true)
                if hub.local { hub.reload() }
            }
        }
        .onChange(of: backup.running) {
            if !backup.running { hub.reload(); Task { await hub.info() } }
        }
    }
}

struct LibraryWindow: View {
    @EnvironmentObject private var hub: Hub
    @EnvironmentObject private var backup: Backup
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Namespace private var indicator

    var body: some View {
        GeometryReader { window in
            let layout = LibraryLayout(width: window.size.width, tablet: UIDevice.current.userInterfaceIdiom == .pad)
            HStack(spacing: 0) {
                if layout.sidebar > 0 { LibrarySidebar() }
                content(layout)
            }
            .environment(\.libraryLayout, layout)
            .background(Color.paper.ignoresSafeArea())
        }
    }

    private func content(_ layout: LibraryLayout) -> some View {
        NavigationStack(path: $hub.path) {
            VStack(spacing: 0) {
                header(layout)
                Group {
                    switch hub.tab {
                    case 1: Explore()
                    case 2: Vault()
                    default: Timeline(query: Query(mode: hub.local ? "local" : hub.mode, parent: hub.local ? hub.album : ""))
                    }
                }.frame(maxWidth: .infinity, maxHeight: .infinity)
                    .transition(.opacity)
            }
            .background(Color.paper.ignoresSafeArea())
            .overlay(alignment: .bottom) { if layout.sidebar == 0 && !hub.choosing { navigation } }
            .navigationDestination(for: Query.self) { q in
                Timeline(query: q).background(Color.paper.ignoresSafeArea())
                    .navigationTitle(q.title).navigationBarTitleDisplayMode(.inline)
            }
            .toolbar(.hidden, for: .navigationBar)
        }
    }

    private func header(_ layout: LibraryLayout) -> some View {
        HStack {
            Menu {
                Button(L("本地相册", "Local photos"), systemImage: "photo.on.rectangle") {
                    hub.reset(); hub.tab = 0; hub.local = true
                }
                Button(L("选择本机文件", "Choose files"), systemImage: "folder") { hub.picker = true }
                Button(L("备份队列", "Backup queue"), systemImage: "icloud.and.arrow.up") { hub.panel = .queue }
            } label: {
                if layout.sidebar > 0 {
                    Image(systemName: "plus").bubble()
                } else {
                    Image("Mark").resizable().scaledToFit().frame(width: 39, height: 39).bubble()
                        .overlay(alignment: .bottomTrailing) {
                            Image(systemName: backup.running || backup.preparation != nil ? "arrow.up.circle.fill" : "plus.circle.fill")
                                .symbolRenderingMode(.palette).foregroundStyle(.white, Color.pine)
                        }
                }
            }.accessibilityLabel(L("上传与备份", "Upload and backup"))
            Spacer()
            if hub.choosing {
                Button(L("完成", "Done")) { hub.reset() }
            } else if hub.tab == 2 {
                Button { hub.panel = .queue } label: {
                    Label(backup.preparation != nil ? L("准备中", "Preparing") : backup.running ? "\(backup.pending.count)" : L("备份队列", "Backups"),
                          systemImage: backup.running ? "arrow.up.circle" : "icloud.and.arrow.up")
                        .font(.subheadline.weight(.medium)).padding(.horizontal, 17).frame(height: 42)
                        .background(.white.opacity(0.78), in: Capsule())
                }
            } else {
                HStack(spacing: 2) {
                    if hub.tab == 0 {
                        segment("cloud", L("云端", "Cloud"), !hub.local) { hub.local = false }
                        segment(layout.tablet ? "ipad" : "iphone", L("本地", "Local"), hub.local) { hub.local = true }
                    } else {
                        segment("photo.on.rectangle.angled", L("相册", "Albums"), !hub.map) { hub.map = false }
                        segment("safari", L("地点", "Places"), hub.map) { hub.map = true }
                    }
                }.padding(4).background(Color.ink.opacity(0.065), in: Capsule())
            }
            Spacer()
            switch hub.tab {
            case 1:
                Button { hub.reload() } label: { Image(systemName: "arrow.triangle.2.circlepath").bubble() }
                    .accessibilityLabel(L("刷新", "Refresh"))
            case 2:
                Button { hub.panel = .settings } label: { Image(systemName: "gearshape").bubble() }
                    .accessibilityLabel(L("设置", "Settings"))
            default: FilterMenu()
            }
        }.padding(.horizontal, layout.gutter).padding(.vertical, layout.sidebar > 0 ? 10 : 7).buttonStyle(Touch())
    }
    func segment(_ icon: String, _ title: String, _ active: Bool, _ action: @escaping () -> Void) -> some View {
        Button { withAnimation(reduced ? nil : .easeOut(duration: 0.19)) { action() } } label: {
            Image(systemName: icon).frame(width: 66, height: 37)
                .foregroundStyle(active ? .white : Color.ink)
                .background { if active { Capsule().fill(Color.pine).matchedGeometryEffect(id: "source", in: indicator) } }
                .contentShape(Capsule())
        }.accessibilityLabel(title).accessibilityAddTraits(active ? .isSelected : [])
    }
    var navigation: some View {
        HStack(spacing: 12) {
            HStack(spacing: 0) {
                ForEach(0..<3) { i in
                    Button {
                        hub.reset()
                        withAnimation(reduced ? nil : .easeOut(duration: 0.19)) { hub.tab = i }
                    } label: {
                        VStack(spacing: 3) {
                            Image(systemName: ["camera.aperture", "safari", "shield"][i]).font(.title3)
                            Text([L("时光", "Timeline"), L("探索", "Explore"), L("保险库", "Vault")][i])
                                .font(.caption2.weight(.medium)).lineLimit(1).minimumScaleFactor(0.72)
                        }.frame(maxWidth: .infinity).frame(height: 54)
                            .foregroundStyle(hub.tab == i ? .white : Color.ink)
                            .background {
                                if hub.tab == i { Capsule().fill(Color.pine).matchedGeometryEffect(id: "tab", in: indicator) }
                            }.contentShape(Capsule())
                    }.accessibilityAddTraits(hub.tab == i ? .isSelected : [])
                }
            }.padding(5).background(.regularMaterial, in: Capsule()).overlay(Capsule().stroke(.white.opacity(0.8)))
            Button { hub.panel = .search } label: {
                Image(systemName: "magnifyingglass").font(.title2).frame(width: 62, height: 62)
                    .background(.regularMaterial, in: Circle()).overlay(Circle().stroke(.white.opacity(0.8)))
            }.accessibilityLabel(L("搜索", "Search"))
        }.buttonStyle(Touch()).frame(maxWidth: 400).shadow(color: .black.opacity(0.12), radius: 12, y: 6)
            .padding(.horizontal, 22).padding(.bottom, 7)
    }
}
