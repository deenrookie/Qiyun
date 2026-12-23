import Photos
import UIKit
import AVFoundation

struct CollectionRow: Identifiable {
    let id, name: String
    let count: Int
    let cover: Item
}

enum Library {
    static var authorized: Bool {
        [.authorized, .limited].contains(PHPhotoLibrary.authorizationStatus(for: .readWrite))
    }
    static func asset(_ id: String) throws -> PHAsset {
        guard let result = PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).firstObject else {
            throw Problem(L("原件不可用，请检查相册权限", "Original unavailable. Check Photos access."))
        }
        return result
    }
    static func item(_ photo: PHAsset) -> Item {
        let video = photo.mediaType == .video
        return Item(id: photo.localIdentifier, name: video ? L("视频", "Video") : L("照片", "Photo"),
                    kind: video ? "video" : "image", size: 0,
                    shot: Int64(photo.creationDate?.timeIntervalSince1970 ?? 0),
                    mine: true, hash: nil, star: photo.isFavorite, local: true,
                    version: Int64(photo.modificationDate?.timeIntervalSince1970 ?? 0),
                    live: photo.mediaSubtypes.contains(.photoLive), duration: photo.duration)
    }
    static func fetch(_ collection: PHAssetCollection?) -> PHFetchResult<PHAsset> {
        let options = PHFetchOptions()
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        options.predicate = NSPredicate(format: "mediaType == %d OR mediaType == %d",
                                        PHAssetMediaType.image.rawValue, PHAssetMediaType.video.rawValue)
        if let collection { return PHAsset.fetchAssets(in: collection, options: options) }
        return PHAsset.fetchAssets(with: options)
    }

    static func groupByDay(_ items: [Item]) -> [Date: [Item]] {
        let calendar = Calendar.current
        return Dictionary(grouping: items) { calendar.startOfDay(for: $0.date) }
    }

    static func list(_ album: String) async -> (rows: [Item], days: [Date: [Item]]) {
        let collection = album.isEmpty ? nil : PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: [album], options: nil).firstObject
        if !album.isEmpty && collection == nil { return ([], [:]) }
        let rows = fetch(collection)
        var items: [Item] = []
        rows.enumerateObjects { photo, _, _ in items.append(item(photo)) }
        return (items, groupByDay(items))
    }

    static func albums() async -> [CollectionRow] {
        var rows: [CollectionRow] = []
        for type in [PHAssetCollectionType.album, .smartAlbum] {
            let albums = PHAssetCollection.fetchAssetCollections(with: type, subtype: .any, options: nil)
            albums.enumerateObjects { album, _, _ in
                guard album.assetCollectionSubtype != .smartAlbumAllHidden else { return }
                let photos = fetch(album)
                if let cover = photos.firstObject {
                    rows.append(CollectionRow(id: album.localIdentifier, name: album.localizedTitle ?? "",
                                              count: photos.count, cover: item(cover)))
                }
            }
        }
        return rows
    }

    static func resources(_ asset: PHAsset) -> [PHAssetResource] {
        PHAssetResource.assetResources(for: asset).filter { [.photo, .video, .pairedVideo].contains($0.type) }
    }

    static func jobs(_ items: [Item], progress: @MainActor (Int) -> Void = { _ in }) async throws -> [Pending] {
        try await PhotoPlan.read(items, resolve: { page in
            try autoreleasepool {
                let assets = PHAsset.fetchAssets(withLocalIdentifiers: page.map(\.id), options: nil)
                var photos: [String: PHAsset] = [:]
                assets.enumerateObjects { photo, _, _ in photos[photo.localIdentifier] = photo }
                var files: [Pending] = []
                for item in page {
                    try Task.checkCancellation()
                    guard let photo = photos[item.id] else {
                        throw Problem(L("原件不可用，请检查相册权限", "Original unavailable. Check Photos access."))
                    }
                    let originals = resources(photo)
                    guard !originals.isEmpty else { throw Problem(L("照片原件不可用", "Photo original unavailable")) }
                    for resource in originals {
                        files.append(Pending(asset: item.id, name: resource.originalFilename, modified: item.shot,
                                             version: item.version, paired: resource.type == .pairedVideo))
                    }
                }
                return files
            }
        }, progress: progress)
    }

    static func digest(_ file: URL) async throws -> Fingerprint { try fingerprint(file) }

    static func export(_ item: Pending, to url: URL) async throws {
        try Task.checkCancellation()
        try? FileManager.default.removeItem(at: url)
        let writer = try OriginalExport(to: url)
        do {
            try await writer.run { sink in
                guard let id = item.asset, let resource = resources(try asset(id)).first(where: {
                    $0.originalFilename == item.name && ($0.type == .pairedVideo) == item.paired
                }) else { throw Problem(L("原件已变化，请重新选择", "Original changed. Select it again.")) }
                let options = PHAssetResourceRequestOptions()
                options.isNetworkAccessAllowed = true
                options.progressHandler = { sink.advanced(to: $0) }
                let request = PHAssetResourceManager.default().requestData(for: resource, options: options,
                    dataReceivedHandler: { sink.append($0) }, completionHandler: { sink.finish($0) })
                return { PHAssetResourceManager.default().cancelDataRequest(request) }
            }
            try Task.checkCancellation()
        } catch {
            try? FileManager.default.removeItem(at: url)
            if (error as? URLError)?.code == .timedOut {
                throw Problem(L("读取相册原件超时，队列已保留。请检查 iCloud 和网络后继续。",
                                "Photo read timed out. Queue saved. Check iCloud and your network, then resume."))
            }
            throw error
        }
    }

    static func copy(_ url: URL, into dir: URL) async throws -> Pending {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let metadata = try url.resourceValues(forKeys: [.contentModificationDateKey, .isRegularFileKey])
        guard metadata.isRegularFile == true else { throw Problem(L("请选择文件", "Choose files")) }
        let job = Pending(asset: nil, name: url.lastPathComponent,
                          modified: Int64(metadata.contentModificationDate?.timeIntervalSince1970 ?? 0))
        try FileManager.default.copyItem(at: url, to: job.file(in: dir))
        return job
    }

    static func save(_ url: URL, video: Bool) async throws {
        let auth = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard auth == .authorized || auth == .limited else { throw Problem(L("请允许保存照片", "Allow adding to Photos")) }
        try await PHPhotoLibrary.shared().performChanges {
            PHAssetCreationRequest.forAsset().addResource(with: video ? .video : .photo, fileURL: url, options: nil)
        }
    }
    static func edit(_ items: [Item], delete: Bool = false, star: Bool = false) async throws {
        let assets = try items.map { try asset($0.id) }
        try await PHPhotoLibrary.shared().performChanges {
            if delete { PHAssetChangeRequest.deleteAssets(assets as NSArray) }
            else { for photo in assets { PHAssetChangeRequest(for: photo).isFavorite = star } }
        }
    }

    static func image(_ id: String, width: CGFloat) async throws -> UIImage {
        let photo = try asset(id)
        let options = PHImageRequestOptions()
        options.deliveryMode = .highQualityFormat
        options.resizeMode = .fast
        options.isNetworkAccessAllowed = true
        return try await withCheckedThrowingContinuation { continuation in
            PHImageManager.default().requestImage(for: photo, targetSize: CGSize(width: width, height: width),
                                                  contentMode: .aspectFit, options: options) { image, _ in
                if let image { continuation.resume(returning: image) }
                else { continuation.resume(throwing: Problem.invalid) }
            }
        }
    }

    static func video(_ id: String) async throws -> AVPlayerItem {
        let photo = try asset(id)
        let options = PHVideoRequestOptions()
        options.isNetworkAccessAllowed = true
        return try await withCheckedThrowingContinuation { continuation in
            PHImageManager.default().requestPlayerItem(forVideo: photo, options: options) { item, _ in
                if let item { continuation.resume(returning: item) }
                else { continuation.resume(throwing: Problem.invalid) }
            }
        }
    }
}
