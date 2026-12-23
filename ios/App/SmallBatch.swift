import Foundation

struct SmallOriginal {
    let job: Pending
    let file: URL
    let info: Fingerprint

    static func eligible(_ item: Pending) -> Bool {
        let ext = (item.name as NSString).pathExtension.lowercased()
        return !item.paired && !["avi", "mts", "m2ts", "mov", "mp4", "m4v", "mkv", "webm"].contains(ext)
    }
}

extension Cloud {
    func compactHashes() async throws -> Set<String> {
        struct Row: Decodable { let hash: String }
        struct Page: Decodable { let items: [Row]; let cursor: Int64; let more: Bool }
        var result = Set<String>()
        var cursor: Int64 = 0
        while true {
            try Task.checkCancellation()
            let page: Page = try await call("backupIndex", ["cursor": cursor])
            for row in page.items {
                guard row.hash.isKey else { throw Problem.invalid }
                result.insert(row.hash)
            }
            if !page.more { return result }
            guard page.cursor > cursor, !page.items.isEmpty else { throw Problem.invalid }
            cursor = page.cursor
        }
    }

    // iOS background URLSession requires a file. Stream a bounded, disposable
    // frame into the protected queue directory and keep all inputs until ACK.
    func uploadBatch(_ entries: [SmallOriginal], in root: URL) async throws -> Int {
        struct Descriptor: Encodable {
            let folders: [String]
            let name: String
            let modified, size: Int64
            let sha256: String
        }
        struct Ack: Decodable { let id, sha256: String }
        struct Reply: Decodable { let items: [Ack]; let commitMs: Int }
        guard (1...32).contains(entries.count),
              entries.allSatisfy({ SmallOriginal.eligible($0.job) && (0...4194304).contains($0.info.size) }),
              entries.reduce(Int64(0), { $0 + $1.info.size }) <= 16777216 else { throw Problem.invalid }
        let manifest = try JSONEncoder().encode(entries.map {
            Descriptor(folders: $0.job.folders, name: $0.job.name, modified: $0.job.modified,
                       size: $0.info.size, sha256: $0.info.hash)
        })
        guard manifest.count <= 65536 else { throw Problem.invalid }
        let frame = root.appendingPathComponent(entries[0].job.id.uuidString + ".batch")
        defer { try? FileManager.default.removeItem(at: frame) }
        var size = UInt32(manifest.count).bigEndian
        let prefix = withUnsafeBytes(of: &size) { Data($0) }
        try prefix.write(to: frame, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        do {
            let out = try FileHandle(forWritingTo: frame)
            defer { try? out.close() }
            try out.seekToEnd()
            try out.write(contentsOf: manifest)
            for entry in entries {
                let input = try FileHandle(forReadingFrom: entry.file)
                defer { try? input.close() }
                var left = entry.info.size
                while left > 0 {
                    try Task.checkCancellation()
                    guard let block = try input.read(upToCount: min(Int(left), 262144)), !block.isEmpty
                    else { throw Problem.invalid }
                    try out.write(contentsOf: block)
                    left -= Int64(block.count)
                }
                guard (try input.read(upToCount: 1) ?? Data()).isEmpty else { throw Problem.invalid }
            }
        }
        var req = request("batch")
        req.httpMethod = "PUT"
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let data = try await UploadPipe.shared.send(req, file: frame)
        let reply = try JSONDecoder().decode(Reply.self, from: data)
        guard reply.items.count == entries.count else { throw Problem.invalid }
        for (ack, entry) in zip(reply.items, entries) {
            guard ack.id.isKey, ack.sha256 == entry.info.hash else {
                throw Problem(L("原件校验失败", "Checksum mismatch"))
            }
        }
        return reply.commitMs
    }
}
