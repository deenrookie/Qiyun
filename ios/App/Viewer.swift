import SwiftUI
import AVKit
import ImageIO
import Photos

enum MediaAction { case backup, save, share, restore, star(Bool), trash, collect(String) }

extension Hub {
    func handle(_ rows: [Item], _ action: MediaAction, _ backup: Backup) async throws -> ShareSet? {
        guard let first = rows.first else { return nil }
        switch action {
        case .backup:
            let files = try await Library.jobs(rows)
            try await backup.enqueue(files)
        case .restore:
            try await cloud.change("restore", ["id": first.id]); reload()
        case .save:
            for item in rows {
                let url = try await cloud.download(item)
                defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
                try await Library.save(url, video: item.kind == "video")
            }
        case .share:
            var urls = [URL]()
            for row in rows {
                if row.local {
                    guard let job = try await Library.jobs([row]).first else { continue }
                    let dir = URL.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                    let url = dir.appendingPathComponent((job.name as NSString).lastPathComponent)
                    try await Library.export(job, to: url)
                    urls.append(url)
                } else { urls.append(try await cloud.download(row)) }
            }
            return ShareSet(urls: urls)
        case .star(let on):
            if first.local { try await Library.edit(rows, star: on) }
            else { try await batch("favorite", rows, ["on": on]) }
            reload()
        case .trash:
            if first.local { try await Library.edit(rows, delete: true) }
            else { try await batch("discard", rows) }
            reload()
        case .collect(let album):
            try await batch("collect", rows, ["id": album])
            await info()
        }
        return nil
    }

    private func batch(_ action: String, _ rows: [Item], _ args: [String: Any] = [:]) async throws {
        var fields = args
        for i in stride(from: 0, to: rows.count, by: 200) {
            fields["ids"] = rows[i..<min(rows.count, i+200)].map(\.id)
            try await cloud.change(action, fields)
        }
    }
}

struct Activity: UIViewControllerRepresentable {
    let urls: [URL]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        let view = UIActivityViewController(activityItems: urls, applicationActivities: nil)
        view.completionWithItemsHandler = { _, _, _, _ in
            for url in urls { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        }
        return view
    }
    func updateUIViewController(_ vc: UIActivityViewController, context: Context) {}
}

private struct MissingCover: Error {}

extension Cloud {
    func image(_ id: String, original: Bool, preview: Bool = false) async throws -> UIImage {
        guard id.isKey else { throw Problem.invalid }
        let req = request((preview ? "preview/" : original ? "file/" : "thumb/") + id)
        let (file, response) = try await Self.session.download(for: req)
        if !original, (response as? HTTPURLResponse)?.statusCode == 415 { throw MissingCover() }
        try Self.validate(response)
        guard let source = CGImageSourceCreateWithURL(file as CFURL, nil),
              let bitmap = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: original ? 4096 : 640
              ] as CFDictionary) else { throw Problem.invalid }
        return UIImage(cgImage: bitmap)
    }

    func movie(_ id: String) throws -> AVPlayerItem {
        guard id.isKey, let url = request("file/" + id).url, let host = url.host else { throw Problem.invalid }
        // AVFoundation handles byte ranges. Keep credentials out of URLs and shared cookie storage.
        var fields: [HTTPCookiePropertyKey: Any] = [.name: "qy", .value: account.token, .domain: host, .path: url.path]
        if url.scheme == "https" { fields[.secure] = "TRUE" }
        guard let cookie = HTTPCookie(properties: fields) else { throw Problem.invalid }
        let asset = AVURLAsset(url: url, options: [AVURLAssetHTTPCookiesKey: [cookie]])
        return AVPlayerItem(asset: asset)
    }
}

struct Thumbnail: View {
    @EnvironmentObject var hub: Hub
    let id: String
    var local = false
    var video = false
    var full = false
    var hash: String? = nil
    var preferPreview = false
    @State private var image: UIImage?
    @State private var failed = false
    private var key: String { "\(local)-\(full)-\(id)-\(hash ?? "")" }
    var body: some View {
        GeometryReader { geo in
            ZStack {
                if let image {
                    Image(uiImage: image).resizable().aspectRatio(contentMode: full ? .fit : .fill)
                } else if failed || (!full && video) {
                    Image(systemName: video ? "video" : "photo").foregroundStyle(.secondary)
                } else if full { ProgressView().tint(.white) }
            }.frame(width: geo.size.width, height: geo.size.height).clipped()
        }
        .task(id: key + "-\(hub.refresh)-\(hub.capacity?.thumbnails?.v ?? 0)-\(preferPreview)") {
            let cacheKey = key as NSString
            failed = false
            if !full {
                image = hub.cache.object(forKey: cacheKey)
                if image != nil { return }
            }
            do {
                let result: UIImage
                if local { result = try await Library.image(id, width: full ? 4096 : 540) }
                else if full && preferPreview && hub.capacity?.thumbnails?.preview == true,
                        let preview = try? await hub.cloud.image(id, original: true, preview: true) {
                    result = preview
                } else {
                    try Task.checkCancellation()
                    do { result = try await hub.cloud.image(id, original: full) }
                    catch is MissingCover {
                        guard hub.capacity?.thumbnails?.v == 1, let hash, hash.isKey,
                              let backup = hub.ledgerOwner,
                              let data = await hub.coverRepair.recover(cloud: hub.cloud, id: id, hash: hash,
                                                                       receipts: backup.book.uploaded, version: backup.revision),
                              let bitmap = UIImage(data: data) else { throw Problem.invalid }
                        result = bitmap
                    }
                }
                try Task.checkCancellation()
                if !full { hub.cache.setObject(result, forKey: cacheKey, cost: Int(result.size.width * result.size.height * 4)) }
                image = result
            } catch { if !Task.isCancelled { failed = true } }
        }
    }
}

struct MovieView: UIViewControllerRepresentable {
    let player: AVPlayer
    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let vc = AVPlayerViewController()
        vc.player = player
        vc.allowsPictureInPicturePlayback = true
        return vc
    }
    func updateUIViewController(_ vc: AVPlayerViewController, context: Context) { vc.player = player }
}

struct Viewer: View {
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var backup: Backup
    @Environment(\.dismiss) var dismiss
    @Environment(\.accessibilityReduceMotion) var reduce
    @State var rows: [Item]
    @State var index: Int
    @State private var chrome = true
    @State private var player: AVPlayer?
    @State private var confirm = false
    @State private var share: ShareSet?
    @State private var message: String?
    @State private var busy = false
    @State private var zoom: CGFloat = 1
    @State private var translation = CGSize.zero
    @State private var pan = CGSize.zero
    @GestureState private var pinch: CGFloat = 1
    private var row: Item { rows[index] }
    private var still: Bool { row.kind == "image" }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if still {
                Thumbnail(id: row.id, local: row.local, full: true,
                          preferPreview: zoom == 1 && row.size > 524288 &&
                            ["jpg","jpeg","webp","png","bmp"].contains((row.name as NSString).pathExtension.lowercased()))
                    .id(row.id).scaleEffect(max(1, zoom * pinch))
                    .offset(zoom > 1 ? pan : translation)
                    .contentShape(Rectangle())
                    .gesture(swipe)
                    .simultaneousGesture(MagnificationGesture().updating($pinch) { value, scale, _ in scale = value }
                        .onEnded { value in zoom = min(5, max(1, zoom * value)); if zoom == 1 { pan = .zero; translation = .zero } })
                    .onTapGesture(count: 2) { zoom = zoom > 1 ? 1 : 2.4; pan = .zero; translation = .zero }
                    .onTapGesture { withAnimation(reduce ? nil : .easeOut(duration: 0.16)) { chrome.toggle() } }
            } else if let player { MovieView(player: player).padding(.vertical, 74) }
            else { ProgressView().tint(.white) }
            if chrome || !still {
                controls
                if UIDevice.current.userInterfaceIdiom == .pad && rows.count > 1 {
                    HStack {
                        arrow(-1)
                        Spacer()
                        arrow(1)
                    }.padding(.horizontal, 14)
                }
            }
        }.preferredColorScheme(.dark).foregroundStyle(.white).tint(.white)
        .statusBarHidden(!chrome).persistentSystemOverlays(chrome ? .automatic : .hidden)
        .task(id: row.id) {
            player?.pause(); player = nil
            guard !still else { return }
            do {
                let item: AVPlayerItem
                if row.local { item = try await Library.video(row.id) }
                else { item = try hub.cloud.movie(row.id) }
                try Task.checkCancellation()
                player = AVPlayer(playerItem: item)
                player?.play()
            } catch { if !Task.isCancelled { message = error.localizedDescription } }
        }
        .onDisappear { player?.pause() }
        .confirmationDialog(row.local ? L("删除设备原件？", "Delete device original?") : L("移到回收站？", "Move to trash?"),
                            isPresented: $confirm, titleVisibility: .visible) {
            Button(L("删除", "Delete"), role: .destructive) { run(.trash) }
        }
        .sheet(item: $share) { Activity(urls: $0.urls) }
        .problem($message)
    }
    private func arrow(_ direction: Int) -> some View {
        let available = rows.indices.contains(index + direction)
        return Button { step(direction) } label: {
            Image(systemName: direction < 0 ? "chevron.left" : "chevron.right")
                .font(.headline).frame(width: 46, height: 46)
                .background(.ultraThinMaterial, in: Circle())
        }
        .buttonStyle(Touch()).hoverEffect(.highlight)
        .accessibilityLabel(direction < 0 ? L("上一项", "Previous") : L("下一项", "Next"))
        .keyboardShortcut(direction < 0 ? .leftArrow : .rightArrow, modifiers: [])
        .disabled(!available || busy).opacity(available ? 1 : 0)
    }

    var controls: some View {
        VStack {
            HStack {
                Button { dismiss() } label: { Image(systemName: "xmark").bubble() }
                    .keyboardShortcut(.cancelAction).accessibilityLabel(L("关闭", "Close"))
                Spacer()
                VStack(spacing: 4) {
                    Text(row.date, format: .dateTime.year().month().day()).font(.headline)
                    Text("\(index+1) / \(rows.count)").font(.caption.monospacedDigit()).opacity(0.8)
                }
                Spacer()
                if busy { ProgressView().frame(width: 44) }
                else {
                    Menu {
                        Button(L("上一项", "Previous")) { step(-1) }.disabled(index == 0)
                        Button(L("下一项", "Next")) { step(1) }.disabled(index == rows.count - 1)
                        if !row.local { Text(row.name); Text(bytes(row.size)) }
                    } label: { Image(systemName: "ellipsis").bubble() }
                }
            }.padding()
            Spacer()
            HStack(spacing: 18) {
                Button { run(.share) } label: { Image(systemName: "square.and.arrow.up") }
                if row.mine {
                    Button { run(.star(!row.star)) } label: {
                        Image(systemName: row.star ? "heart.fill" : "heart").foregroundStyle(row.star ? Color.sun : .white)
                    }
                }
                Button { run(row.local ? .backup : .save) } label: {
                    Image(systemName: row.local ? (backup.known(row) ? "checkmark.icloud" : "icloud.and.arrow.up") : "arrow.down.to.line")
                }
                if row.mine { Button { confirm = true } label: { Image(systemName: "trash") } }
            }.font(.title3).buttonStyle(ViewerButton()).disabled(busy)
                .padding(.horizontal, 15).padding(.vertical, 6).background(.regularMaterial, in: Capsule()).padding(.bottom, 10)
        }
    }
    var swipe: some Gesture {
        DragGesture(minimumDistance: 14).onChanged { value in
            if zoom > 1 {
                pan = CGSize(width: value.translation.width + translation.width, height: value.translation.height + translation.height)
            } else if !reduce { translation = value.translation }
        }.onEnded { value in
            if zoom > 1 { translation = pan; return }
            let d = value.predictedEndTranslation
            let delta = abs(d.width) > abs(d.height) ? d.width : d.height
            if abs(delta) > 70 { step(delta < 0 ? 1 : -1) }
            withAnimation(reduce ? nil : .easeOut(duration: 0.18)) { translation = .zero }
        }
    }
    func step(_ direction: Int) {
        guard !busy && rows.indices.contains(index + direction) else { return }
        zoom = 1; pan = .zero; translation = .zero
        withAnimation(reduce ? nil : .easeOut(duration: 0.16)) { index += direction }
        if !still { chrome = true }
    }
    func run(_ action: MediaAction) {
        busy = true
        Task {
            defer { busy = false }
            do {
                share = try await hub.handle([row], action, backup)
                switch action {
                case .star(let value): rows[index].star = value
                case .trash:
                    if rows.count == 1 { dismiss() }
                    else { let old = index; index = min(index, rows.count - 2); rows.remove(at: old) }
                case .save: message = L("已保存到照片", "Saved to Photos")
                case .backup: message = L("已加入备份队列", "Added to backup queue")
                default: break
                }
            } catch { message = error.localizedDescription }
        }
    }
}
struct ViewerButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.frame(width: 44, height: 44).opacity(configuration.isPressed ? 0.6 : 1)
    }
}
