import Photos
import UIKit
import AVFoundation
import ImageIO

// Prefer the exact, already exported resource. No iCloud request for cache work.
enum CoverImage {
    static func jpeg(_ image: UIImage, side: Int) -> Data? {
        let size = image.size
        guard size.width > 0, size.height > 0 else { return nil }
        let ratio = min(1, CGFloat(side) / max(size.width, size.height))
        let bounds = CGRect(x: 0, y: 0, width: max(1, floor(size.width * ratio)), height: max(1, floor(size.height * ratio)))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: bounds.size, format: format)
            .jpegData(withCompressionQuality: 0.78) { _ in image.draw(in: bounds) }
    }

    static func read(_ entry: SmallOriginal, side: Int) async -> Data? {
        let edge = CGFloat(side)
        if !entry.job.canBatchAlone {
            let generator = AVAssetImageGenerator(asset: AVURLAsset(url: entry.file))
            generator.appliesPreferredTrackTransform = true
            generator.maximumSize = CGSize(width: edge, height: edge)
            if let result = try? await generator.image(at: .zero) {
                return jpeg(UIImage(cgImage: result.image), side: side)
            }
        } else if let source = CGImageSourceCreateWithURL(entry.file as CFURL, nil),
                  let bitmap = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                    kCGImageSourceCreateThumbnailFromImageIfAbsent: true,
                    kCGImageSourceCreateThumbnailWithTransform: true,
                    kCGImageSourceThumbnailMaxPixelSize: side
                  ] as CFDictionary) {
            return jpeg(UIImage(cgImage: bitmap), side: side)
        }
        guard let asset = entry.job.asset else { return nil }
        return local(asset, version: entry.job.version, side: side)
    }

    // Called on a background executor. Respect limited access and edits since backup.
    static func local(_ id: String, version: Int64, side: Int) -> Data? {
        guard Library.authorized, let asset = try? Library.asset(id),
              Library.item(asset).version == version else { return nil }
        let opts = PHImageRequestOptions()
        opts.isSynchronous = true
        opts.isNetworkAccessAllowed = false
        opts.version = .original
        opts.resizeMode = .fast
        opts.deliveryMode = .highQualityFormat
        var result: UIImage?
        let size = CGSize(width: CGFloat(side), height: CGFloat(side))
        PHImageManager.default().requestImage(for: asset, targetSize: size, contentMode: .aspectFit, options: opts) { image, _ in
            result = image
        }
        return result.flatMap { jpeg($0, side: side) }
    }
}

extension Cloud {
    func postCovers(_ frame: CoverFrame) async -> Bool {
        guard !frame.data.isEmpty, !Task.isCancelled else { return false }
        var req = request("thumb-batch")
        req.httpMethod = "PUT"
        req.timeoutInterval = 5
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        do {
            let (_, response) = try await Self.session.upload(for: req, from: frame.data)
            try Self.validate(response)
            return true
        } catch { return false }
    }

    func submitCovers(_ entries: [SmallOriginal], ids: [UUID: String], policy: CoverPolicy) async -> Bool {
        var frame = CoverFrame()
        for entry in entries {
            guard !Task.isCancelled else { return false }
            guard let id = ids[entry.job.id], policy.wants(entry.job.suffix),
                  let jpeg = await CoverImage.read(entry, side: policy.side), jpeg.count <= 98304 else { continue }
            if !frame.append(id: id, hash: entry.info.hash, jpeg: jpeg) {
                guard await postCovers(frame) else { return false }
                frame = CoverFrame()
                _ = frame.append(id: id, hash: entry.info.hash, jpeg: jpeg)
            }
        }
        if frame.data.isEmpty { return true }
        return await postCovers(frame)
    }
}

// Invert the backup ledger once off the UI thread. A missing cloud thumbnail
// can be repaired only from a receipt for this account and this exact hash.
actor CoverRepair {
    private var index = [String: (String, Int64)]()
    private var revision: Int?
    private var pending = CoverFrame()
    private var scheduled = false

    func recover(cloud: Cloud, id: String, hash: String, receipts: [String: String], version: Int) async -> Data? {
        if revision != version {
            index.removeAll(keepingCapacity: true)
            for (key, digest) in receipts {
                let parts = key.split(separator: "|")
                if parts.count == 3, let stamp = Int64(parts[1]) {
                    index[digest] = (String(parts[0]), stamp)
                }
            }
            revision = version
        }
        guard !Task.isCancelled, let (asset, stamp) = index[hash],
              let jpeg = CoverImage.local(asset, version: stamp, side: 320) else { return nil }
        if !pending.append(id: id, hash: hash, jpeg: jpeg) {
            let frame = pending
            pending = CoverFrame()
            _ = pending.append(id: id, hash: hash, jpeg: jpeg)
            _ = await cloud.postCovers(frame)
        }
        if !scheduled {
            scheduled = true
            Task {
                try? await Task.sleep(for: .milliseconds(350))
                let frame = pending
                pending = CoverFrame()
                scheduled = false
                _ = await cloud.postCovers(frame)
            }
        }
        return jpeg
    }
}
