import Foundation

struct Pending: Identifiable, Codable {
    var id = UUID()
    let asset: String?
    let name: String
    let modified: Int64
    var version: Int64 = 0
    var paired = false
    var folders: [String] { ["iOS", asset == nil ? "Files" : "Photos"] }
    func file(in dir: URL) -> URL { dir.appendingPathComponent(id.uuidString) }
}

struct ReceiptBook: Codable {
    var pending: [Pending] = []
    var uploaded: [String: String] = [:]
    var paused = false

    // Bound SwiftUI List identity work even when thousands of jobs change at once.
    static let pageSize = 100
    var pageCount: Int { max(1, (pending.count + Self.pageSize - 1) / Self.pageSize) }
    func page(_ number: Int) -> ArraySlice<Pending> {
        let offset = min(max(0, number), pageCount - 1) * Self.pageSize
        return pending.dropFirst(offset).prefix(Self.pageSize)
    }
    static func key(_ item: Pending) -> String { "\(item.asset ?? "")|\(item.version)|\(item.paired)" }
}

// Keep the photo count distinct from the file count. A Live Photo may
// produce two files. Build everything before publishing the queue once.
enum PhotoPlan {
    static let pageSize = 128

    static func read<Row>(_ rows: [Row], resolve: (ArraySlice<Row>) throws -> [Pending],
                          progress: @MainActor (Int) -> Void) async throws -> [Pending] {
        var files: [Pending] = []
        files.reserveCapacity(rows.count)
        for start in stride(from: 0, to: rows.count, by: pageSize) {
            try Task.checkCancellation()
            let end = min(rows.count, start + pageSize)
            files += try resolve(rows[start..<end])
            try Task.checkCancellation()
            await progress(end)
        }
        try Task.checkCancellation()
        return files
    }
}

extension ReceiptBook {
    func adding(_ items: [Pending]) async throws -> ReceiptBook {
        var next = self
        var keys = Set(pending.lazy.map(Self.key))
        next.pending.reserveCapacity(pending.count + items.count)
        for item in items {
            try Task.checkCancellation()
            if item.asset == nil || keys.insert(Self.key(item)).inserted {
                next.pending.append(item)
            }
        }
        return next
    }

    // Encode and write off the UI executor. The owner checks its revision
    // before renaming, so a concurrent pause or enqueue cannot be overwritten.
    func stage(in directory: URL) async throws -> URL {
        try Task.checkCancellation()
        let file = directory.appendingPathComponent(UUID().uuidString + ".queue-tmp")
        let data = try JSONEncoder().encode(self)
        try Task.checkCancellation()
        #if os(iOS)
        try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: file, options: .atomic)
        #endif
        return file
    }
}
