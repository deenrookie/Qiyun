import SwiftUI
import MapKit

struct Entry: View {
    let symbol: String
    let title: String
    let subtitle: String
    let action: () -> Void
    init(_ symbol: String, _ title: String, _ subtitle: String = "", action: @escaping () -> Void) {
        self.symbol = symbol; self.title = title; self.subtitle = subtitle; self.action = action
    }
    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: symbol).font(.title3).foregroundStyle(Color.pine).frame(width: 25)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.body.weight(.medium))
                    if !subtitle.isEmpty { Text(subtitle).font(.caption).foregroundStyle(.secondary) }
                }
                Spacer()
                Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
            }.padding(.horizontal, 14).frame(minHeight: 64).contentShape(Rectangle())
        }.buttonStyle(Touch())
    }
}

struct Explore: View {
    @Environment(\.libraryLayout) private var layout
    @EnvironmentObject var hub: Hub
    @State private var months = [Month]()
    @State private var today: Month?
    @State private var stories = [StoryCard]()
    @State private var create = false
    @State private var title = ""

    var body: some View {
        Group {
            if hub.map { Places() }
            else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 15) {
                        VStack(spacing: 0) {
                            Entry("magnifyingglass", L("搜索照片与文件", "Search photos and files"),
                                  L("查找名称、日期和备注", "Find names, dates and notes")) { hub.panel = .search }
                            if hub.capacity?.profile == "full" {
                                Entry("photo.stack", L("每日优选", "Daily highlights"), L("按天回顾精选照片", "A highlight from each day")) {
                                    hub.path.append(Query(mode: "best", title: L("每日优选", "Daily highlights")))
                                }
                            }
                        }
                        if !stories.isEmpty || today != nil {
                            Text(L("回忆与年度回顾", "Memories and recaps")).font(.title3.bold())
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(spacing: 12) {
                                    if let day = today {
                                        poster(day.id, L("往年今日", "On this day"), count(day.count), "clock.arrow.circlepath") {
                                            hub.path.append(Query(mode: "image", period: "today", title: L("往年今日", "On this day")))
                                        }
                                    }
                                    ForEach(stories) { story in
                                        let name = L(story.name, String(story.id.prefix(7)).replacingOccurrences(of: "-ye", with: "") + " memories")
                                        poster(story.cover, name, count(story.photos), "photo.stack") {
                                            hub.path.append(Query(mode: "story", parent: story.id, title: name))
                                        }
                                    }
                                }
                            }
                        }
                        if !months.isEmpty {
                            Text(L("按月浏览", "By month")).font(.title3.bold())
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(spacing: 12) {
                                    ForEach(months) { month in
                                        poster(month.id, month.key, count(month.count), "arrow.up.right") {
                                            hub.path.append(Query(period: month.key, title: month.key))
                                        }
                                    }
                                }
                            }
                        }
                        HStack {
                            Text(L("相册", "Albums")).font(.title3.bold())
                            Spacer()
                            Button { create = true } label: { Image(systemName: "plus").bubble() }
                                .accessibilityLabel(L("新建相册", "New album"))
                        }
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 12),
                                                 count: layout.albumColumns), spacing: 0) {
                            Entry("heart", L("我的收藏", "Favorites")) { hub.path.append(Query(mode: "star", title: L("收藏", "Favorites"))) }
                            Entry("person.2", L("家庭共享", "Family sharing")) { hub.path.append(Query(mode: "family", title: L("家庭共享", "Family sharing"))) }
                            ForEach(hub.albums) { album in
                                Button {
                                    hub.path.append(Query(mode: "album", parent: album.id, title: album.name))
                                } label: {
                                    HStack(spacing: 12) {
                                        Color.mist.frame(width: 52, height: 52).overlay {
                                            if let id = album.cover { Thumbnail(id: id) } else { Image(systemName: "photo.stack") }
                                        }.clipShape(RoundedRectangle(cornerRadius: 12))
                                        Text(album.name).lineLimit(2)
                                        Spacer(minLength: 4)
                                        Text(count(album.total)).foregroundStyle(.secondary)
                                    }.padding(12)
                                }.buttonStyle(Touch())
                            }
                        }.panel()
                    }.padding(.horizontal, layout.gutter).padding(.bottom, layout.bottom)
                }.refreshable { await load() }.task(id: hub.refresh) { await load() }
            }
        }.alert(L("新建相册", "New album"), isPresented: $create) {
            TextField(L("相册名称", "Album name"), text: $title)
            Button(L("创建", "Create")) {
                Task {
                    do { try await hub.cloud.change("newAlbum", ["name": title]); title = ""; await hub.info() }
                    catch { hub.error = error.localizedDescription }
                }
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        }
    }
    func count(_ n: Int) -> String { "\(n)" + L(" 项", " items") }
    func poster(_ id: String, _ title: String, _ subtitle: String, _ symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Color.ink.frame(width: layout.poster, height: layout.poster * 0.58)
                .overlay { Thumbnail(id: id) }
                .overlay(LinearGradient(colors: [.clear, .black.opacity(0.72)], startPoint: .center, endPoint: .bottom))
                .overlay(alignment: .bottomLeading) {
                    HStack(alignment: .bottom) {
                        VStack(alignment: .leading, spacing: 5) {
                            Text(subtitle).font(.caption)
                            Text(title).font(.title2.bold()).lineLimit(2)
                        }
                        Spacer()
                        Image(systemName: symbol)
                    }.padding(18).foregroundStyle(.white)
                }.clipShape(RoundedRectangle(cornerRadius: 23))
        }.buttonStyle(Touch())
    }
    func load() async {
        await hub.info()
        do {
            let index: CalendarIndex = try await hub.cloud.call("calendar", ["mode": "timeline"])
            months = index.months; today = index.today
            let result: Memories = try await hub.cloud.call("stories")
            stories = result.stories
        } catch { if !Task.isCancelled { hub.error = error.localizedDescription } }
    }
}

struct Places: View {
    @EnvironmentObject var hub: Hub
    @State private var rows = [Item]()
    @State private var preview: PreviewSet?
    @State private var loading = true
    var body: some View {
        Group {
            if loading { ProgressView() }
            else if rows.isEmpty { ContentUnavailableView(L("暂无位置照片", "No geotagged photos"), systemImage: "map") }
            else {
                Map {
                    ForEach(rows) { item in
                        if let lat = item.meta?.lat, let lon = item.meta?.lon {
                            Annotation("", coordinate: CLLocationCoordinate2D(latitude: lat, longitude: lon)) {
                                Button {
                                    preview = PreviewSet(rows: rows, index: rows.firstIndex(of: item) ?? 0)
                                } label: {
                                    Thumbnail(id: item.id).frame(width: 54, height: 54).clipShape(RoundedRectangle(cornerRadius: 12))
                                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(.white, lineWidth: 3)).shadow(radius: 4)
                                }
                            }
                        }
                    }
                }
            }
        }.task(id: hub.refresh) {
            defer { loading = false }
            do { rows = try await hub.cloud.list(Query(mode: "located")).items }
            catch { if !Task.isCancelled { hub.error = error.localizedDescription } }
        }.fullScreenCover(item: $preview) { Viewer(rows: $0.rows, index: $0.index) }
    }
}

struct SearchPanel: View {
    @EnvironmentObject var hub: Hub
    @State private var query = ""
    @State private var mode = "search"
    var body: some View {
        Form {
            TextField(L("搜索照片与文件", "Search photos and files"), text: $query).submitLabel(.search).onSubmit { search() }
            if hub.capacity?.profile == "full" {
                Picker(L("搜索范围", "Search in"), selection: $mode) {
                    Text(L("名称与备注", "Names and notes")).tag("search")
                    Text(L("图片文字", "Text in photos")).tag("ocr")
                    Text(L("画面内容", "Scene")).tag("semantic")
                }
            }
            Button(L("搜索", "Search")) { search() }.disabled(query.isEmpty)
            Section {
                shortcut("image", L("照片", "Photos"), "photo")
                shortcut("video", L("视频", "Videos"), "video")
                shortcut("doc", L("文档", "Documents"), "doc")
                shortcut("star", L("收藏", "Favorites"), "heart")
            }
        }.navigationTitle(L("搜索", "Search")).scrollContentBackground(.hidden).background(Color.paper)
    }
    func shortcut(_ type: String, _ title: String, _ icon: String) -> some View {
        Button(title, systemImage: icon) { hub.panel = nil; hub.path.append(Query(mode: type, title: title)) }
    }
    func search() {
        guard !query.isEmpty else { return }
        hub.panel = nil
        hub.path.append(Query(mode: mode, parent: mode == "search" ? "" : query,
                              search: mode == "search" ? query : "", title: query))
    }
}

struct AlbumPanel: View {
    @EnvironmentObject var hub: Hub
    @State private var albums: [CollectionRow] = []
    @State private var query = ""
    var body: some View {
        List {
            Button(L("所有照片", "All photos")) { choose("", "") }
            ForEach(albums.filter { query.isEmpty || $0.name.localizedCaseInsensitiveContains(query) }) { row in
                Button {
                    choose(row.id, row.name)
                } label: {
                    HStack {
                        Thumbnail(id: row.cover.id, local: true).frame(width: 50, height: 50).clipShape(RoundedRectangle(cornerRadius: 9))
                        Text(row.name)
                        Spacer()
                        Text("\(row.count)").monospacedDigit()
                    }
                }
            }
        }.navigationTitle(L("本地相册", "Local albums"))
            .searchable(text: $query, prompt: L("搜索相册名称", "Search album names"))
            .scrollContentBackground(.hidden).background(Color.paper)
            .task { albums = await Library.albums() }.refreshable { albums = await Library.albums() }
    }
    func choose(_ id: String, _ title: String) {
        hub.album = id; hub.albumName = title; hub.panel = nil
    }
}
