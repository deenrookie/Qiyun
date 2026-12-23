import Foundation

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
    func uploadBatch(_ entries: [SmallOriginal], in root: URL) async throws -> (Int, [UUID: String]) {
        struct Ack: Decodable { let id, sha256: String }
        struct Reply: Decodable { let items: [Ack]; let commitMs: Int }
        guard let first = entries.first else { throw Problem.invalid }
        let frame = root.appendingPathComponent(first.job.id.uuidString + ".batch")
        defer { try? FileManager.default.removeItem(at: frame) }
        try BackupBatch.writeFrame(entries, to: frame)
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
        return (reply.commitMs, Dictionary(uniqueKeysWithValues: zip(entries, reply.items).map { ($0.job.id, $1.id) }))
    }
}
