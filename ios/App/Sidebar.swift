import SwiftUI

private struct LayoutKey: EnvironmentKey {
    static let defaultValue = LibraryLayout(width: 390, tablet: false)
}

extension EnvironmentValues {
    var libraryLayout: LibraryLayout {
        get { self[LayoutKey.self] }
        set { self[LayoutKey.self] = newValue }
    }
}

struct LibrarySidebar: View {
    @Environment(\.libraryLayout) private var layout
    @EnvironmentObject private var hub: Hub
    @EnvironmentObject private var backup: Backup

    var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 9) {
                Image("Mark").resizable().scaledToFit().frame(width: 48, height: 48)
                if layout.expanded {
                    Text(L("栖云", "Qiyun")).font(.title2.bold())
                    Spacer()
                }
            }.padding(.horizontal, 8).padding(.top, 10).accessibilityElement(children: .combine)
            ScrollView(showsIndicators: false) {
                VStack(spacing: 5) {
                    link("magnifyingglass", L("搜索", "Search")) { hub.panel = .search }
                        .keyboardShortcut("f", modifiers: .command)
                    Divider().padding(.vertical, 9)
                    tab(0, "camera.aperture", L("时光", "Timeline")).keyboardShortcut("1", modifiers: .command)
                    tab(1, "photo.on.rectangle.angled", L("探索", "Explore")).keyboardShortcut("2", modifiers: .command)
                    tab(2, "shield", L("保险库", "Vault")).keyboardShortcut("3", modifiers: .command)
                    Divider().padding(.vertical, 9)
                    shortcut("heart", L("收藏", "Favorites"), "star")
                    shortcut("person.2", L("家庭共享", "Shared"), "family")
                    shortcut("folder", L("云端文件", "Files"), "all")
                    shortcut("clock", L("最近上传", "Recent"), "recent")
                }
            }
            if layout.expanded, let capacity = hub.capacity, capacity.total > 0 {
                VStack(alignment: .leading, spacing: 8) {
                    Text(hub.cloud.account.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                    ProgressView(value: min(1, max(0, 1 - Double(capacity.free) / Double(capacity.total))))
                    Text(bytes(capacity.free) + L(" 可用", " free"))
                        .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }.padding(12).panel()
            }
            VStack(spacing: 4) {
                link("icloud.and.arrow.up", L("备份队列", "Backups"), count: backup.pending.count) {
                    hub.panel = .queue
                }
                link("gearshape", L("设置", "Settings")) { hub.panel = .settings }
                    .keyboardShortcut(",", modifiers: .command)
            }
        }
        .padding(.horizontal, layout.expanded ? 14 : 8).padding(.bottom, 12)
        .frame(width: layout.sidebar)
        .background(LinearGradient(colors: [Color.mist.opacity(0.68), .paper, Color.sun.opacity(0.09)],
                                   startPoint: .topLeading, endPoint: .bottomTrailing).ignoresSafeArea())
        .overlay(alignment: .trailing) { Divider() }
        .accessibilityIdentifier("librarySidebar")
    }

    private func tab(_ index: Int, _ icon: String, _ title: String) -> some View {
        link(icon, title, selected: hub.tab == index && hub.path.isEmpty) {
            hub.reset()
            hub.path.removeAll()
            hub.tab = index
        }
    }

    private func shortcut(_ icon: String, _ title: String, _ mode: String) -> some View {
        link(icon, title, selected: hub.path.first?.mode == mode) {
            hub.reset()
            hub.path = [Query(mode: mode, title: title)]
        }
    }

    private func link(_ icon: String, _ title: String, selected: Bool = false, count: Int = 0,
                      action: @escaping () -> Void) -> some View {
        let row = layout.expanded ? AnyLayout(HStackLayout(spacing: 12)) : AnyLayout(VStackLayout(spacing: 5))
        return Button(action: action) {
            row {
                Image(systemName: icon).font(.system(size: 19, weight: .medium)).frame(width: 24)
                    .overlay(alignment: .topTrailing) {
                        if count > 0 && !layout.expanded {
                            Circle().fill(Color.sun).frame(width: 9, height: 9).offset(x: 3, y: -2)
                        }
                    }
                Text(title).font(layout.expanded ? .body.weight(.medium) : .caption2.weight(.medium))
                    .lineLimit(1).minimumScaleFactor(0.75)
                if layout.expanded {
                    Spacer(minLength: 0)
                    if count > 0 { Text("\(count)").font(.caption.monospacedDigit()) }
                }
            }
            .padding(.horizontal, layout.expanded ? 12 : 2)
            .frame(maxWidth: .infinity, minHeight: layout.expanded ? 46 : 56)
            .foregroundStyle(selected ? Color.white : Color.ink)
            .background(selected ? Color.pine : .clear, in: RoundedRectangle(cornerRadius: 15))
            .contentShape(Rectangle())
        }
        .buttonStyle(Touch()).hoverEffect(.highlight).help(title)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
