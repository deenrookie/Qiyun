import Foundation

extension String {
    var isKey: Bool { utf8.count == 64 && utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) } }
}

// Unknown capabilities and older servers never receive optional uploads.
struct CoverPolicy: Decodable {
    let v, side: Int
    let client, video, special, preview: Bool

    func wants(_ ext: String) -> Bool {
        guard v == 1, (128...420).contains(side) else { return false }
        switch ext.lowercased() {
        case "jpg", "jpeg", "png", "gif", "bmp", "webp": return client
        case "heic", "heif", "hif", "avif", "dng", "raw", "arw", "nef", "cr2", "cr3", "raf", "rw2", "orf", "pef", "srw": return special
        case "mp4", "mov", "m4v", "mkv", "avi", "webm", "mts", "m2ts": return video
        default: return false
        }
    }
}

struct CoverFrame {
    private(set) var data = Data()
    private var count = 0

    mutating func append(id: String, hash: String, jpeg: Data) -> Bool {
        guard id.isKey, hash.isKey, !jpeg.isEmpty, jpeg.count <= 98304, count < 32,
              data.count + 132 + jpeg.count <= 2097152 else { return false }
        data.append(contentsOf: id.utf8)
        data.append(contentsOf: hash.utf8)
        var length = UInt32(jpeg.count).bigEndian
        withUnsafeBytes(of: &length) { data.append(contentsOf: $0) }
        data.append(jpeg)
        count += 1
        return true
    }
}
