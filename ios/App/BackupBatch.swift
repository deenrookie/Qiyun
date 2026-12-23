import Foundation

struct Fingerprint { let hash: String; let size: Int64 }

struct SmallOriginal {
    let job: Pending
    let file: URL
    let info: Fingerprint

    func discardExport() {
        // A Files import is the only local copy in our queue. Keep it until ACK and ledger rename.
        if job.asset != nil { try? FileManager.default.removeItem(at: file) }
    }
}

struct ResumeBatch: Error, Decodable {
    let resume: Bool
    let index: Int?
}

extension Pending {
    var suffix: String { (name as NSString).pathExtension.lowercased() }
    var canBatchAlone: Bool {
        !paired && !["avi", "mts", "m2ts", "mov", "mp4", "m4v", "mkv", "webm"].contains(suffix)
    }
    func isMotion(of still: Pending) -> Bool {
        paired && suffix == "mov" && asset != nil && asset == still.asset &&
            version == still.version && !still.paired &&
            ["jpg", "jpeg", "heic", "heif", "hif", "png", "dng"].contains(still.suffix)
    }
}

final class BackupBatch {
    static let itemLimit: Int64 = 4 << 20
    static let byteLimit: Int64 = 16 << 20
    static let maxCount = 32

    // One serial runner owns the lookahead. Reuse exports at the byte
    // boundary instead of fetching both resources from Photos/iCloud again.
    private var carry = [UUID: SmallOriginal]()
    deinit { carry.values.forEach { $0.discardExport() } }

    private func keep(_ entries: inout [SmallOriginal]) {
        while carry.count < 2, let entry = entries.popLast() {
            carry[entry.job.id] = entry
        }
    }

    // Look ahead within a bounded window. Always service the head, including a
    // skipped video when it reaches the front. Keep each Live Photo together.
    func prepare(_ window: [Pending], width: Int, live: Bool,
                        resolve: (Pending) async throws -> SmallOriginal) async throws -> [SmallOriginal] {
        func load(_ job: Pending) async throws -> SmallOriginal {
            if let file = carry.removeValue(forKey: job.id) { return file }
            return try await resolve(job)
        }
        let itemLimit = Self.itemLimit, byteLimit = Self.byteLimit
        let limit = max(1, min(Self.maxCount, width))
        var group = [SmallOriginal]()
        var bytes: Int64 = 0
        var selected = Set<UUID>()
        var returning = false
        defer { if !returning { group.forEach { $0.discardExport() } } }
        for item in window.prefix(limit * 2) {
            try Task.checkCancellation()
            if group.count == limit || bytes == byteLimit { break }
            if selected.contains(item.id) { continue }
            let mate = live && item.asset != nil ? window.first(where: {
                !selected.contains($0.id) && $0.paired != item.paired && ($0.isMotion(of: item) || item.isMotion(of: $0))
            }) : nil
            if limit == 1 || (!item.canBatchAlone && mate == nil) {
                if group.isEmpty { group.append(try await load(item)); break }
                continue
            }
            if mate != nil && limit - group.count < 2 { break }
            let unit = mate.map { item.paired ? [$0, item] : [item, $0] } ?? [item]
            var parts = [SmallOriginal]()
            defer { parts.forEach { $0.discardExport() } }
            do {
                for job in unit {
                    try Task.checkCancellation()
                    let entry = try await load(job)
                    parts.append(entry)
                    if entry.info.size > itemLimit { break }
                }
            } catch {
                if group.isEmpty || Task.isCancelled || error is CancellationError { throw error }
                break
            }
            if parts.contains(where: { $0.info.size > itemLimit || (unit.count == 2 && $0.info.size == 0) }) {
                // Use the resumable path for the head if the pair cannot fit.
                if group.isEmpty {
                    if let i = parts.firstIndex(where: { $0.job.id == item.id }) {
                        group.append(parts.remove(at: i))
                    } else {
                        group.append(try await load(item))
                    }
                }
                keep(&parts)
                break
            }
            let size = parts.reduce(Int64(0)) { $0 + $1.info.size }
            if bytes + size > byteLimit { keep(&parts); break }
            bytes += size
            selected.formUnion(parts.map { $0.job.id })
            group += parts
            parts.removeAll()
        }
        try Task.checkCancellation()
        returning = true
        return group
    }

    // A pair is one deduplication unit. Never send an orphan MOV when the
    // still already exists. The server reconciles its existing source on replay.
    static func missing(_ group: [SmallOriginal], known: Set<String>) -> [SmallOriginal] {
        var seen = Set<String>()
        var result = [SmallOriginal]()
        var i = 0
        while i < group.count {
            let file = group[i]
            if i + 1 < group.count && group[i+1].job.isMotion(of: file.job) {
                let movie = group[i+1]
                if !known.contains(file.info.hash) || !known.contains(movie.info.hash) {
                    result += [file, movie]
                }
                seen.insert(movie.info.hash)
                i += 2
            } else {
                if file.job.asset == nil || (!known.contains(file.info.hash) && !seen.contains(file.info.hash)) {
                    result.append(file)
                }
                i += 1
            }
            seen.insert(file.info.hash)
        }
        return result
    }

    // Queue publication stays with the caller. Neither a failed retried batch
    // nor a partial resume can acknowledge the other files.
    @MainActor static func transmit(_ entries: [SmallOriginal],
                                    batch: ([SmallOriginal]) async throws -> Int,
                                    single: (SmallOriginal) async throws -> Void) async throws -> Int? {
        guard entries.count > 1 else {
            if let entry = entries.first { try await single(entry) }
            return nil
        }
        var resumed = Set<UUID>()
        while true {
            try Task.checkCancellation()
            do {
                return try await batch(entries)
            } catch let conflict as ResumeBatch where conflict.resume {
                guard let index = conflict.index else {
                    // Older servers only reported a conflict, without a position.
                    for file in entries { try await single(file) }
                    return nil
                }
                guard entries.indices.contains(index), resumed.insert(entries[index].job.id).inserted
                else { throw CocoaError(.fileReadCorruptFile) }
                try await single(entries[index])
                // Replay reconciles the completed file and links both halves.
            }
        }
    }

    static func valid(_ entries: [SmallOriginal]) -> Bool {
        guard (1...maxCount).contains(entries.count) else { return false }
        var bytes: Int64 = 0
        for (i, file) in entries.enumerated() {
            guard (0...itemLimit).contains(file.info.size) else { return false }
            if file.job.paired {
                guard i > 0, file.job.isMotion(of: entries[i-1].job),
                      file.info.size > 0, entries[i-1].info.size > 0 else { return false }
            } else if !file.job.canBatchAlone { return false }
            bytes += file.info.size
        }
        return bytes <= byteLimit
    }
}

extension ReceiptBook {
    // Noncontiguous acknowledgements must leave skipped and newly enqueued jobs intact.
    func confirming(_ entries: [SmallOriginal]) async throws -> ReceiptBook {
        try Task.checkCancellation()
        let ids = Set(entries.map { $0.job.id })
        var next = self
        next.pending.removeAll { ids.contains($0.id) }
        guard !ids.isEmpty, ids.count == entries.count, pending.count - next.pending.count == ids.count
        else { throw CocoaError(.fileReadCorruptFile) }
        for file in entries where file.job.asset != nil {
            next.uploaded[Self.key(file.job)] = file.info.hash
        }
        return next
    }
}

extension BackupBatch {
    static func writeFrame(_ entries: [SmallOriginal], to frame: URL) throws {
        struct Descriptor: Encodable {
            let folders: [String]
            let name: String
            let modified, size: Int64
            let sha256: String
            let paired: Bool?
        }
        guard BackupBatch.valid(entries) else { throw CocoaError(.fileReadCorruptFile) }
        let manifest = try JSONEncoder().encode(entries.map {
            Descriptor(folders: $0.job.folders, name: $0.job.name, modified: $0.job.modified,
                       size: $0.info.size, sha256: $0.info.hash, paired: $0.job.paired ? true : nil)
        })
        guard manifest.count <= 65536 else { throw CocoaError(.fileReadCorruptFile) }
        var size = UInt32(manifest.count).bigEndian
        let prefix = withUnsafeBytes(of: &size) { Data($0) }
        #if os(iOS)
        try prefix.write(to: frame, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try prefix.write(to: frame, options: .atomic)
        #endif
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
                    else { throw CocoaError(.fileReadCorruptFile) }
                    try out.write(contentsOf: block)
                    left -= Int64(block.count)
                }
                guard (try input.read(upToCount: 1) ?? Data()).isEmpty else { throw CocoaError(.fileReadCorruptFile) }
            }
        }
    }
}
