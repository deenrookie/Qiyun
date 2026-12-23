// Run from the repo with Swift 6 in Swift 5 mode.
// swiftc -swift-version 5 ios/App/BackupQueue.swift tests/ios-queue.swift -o /tmp/qy-queue && /tmp/qy-queue
import Foundation

@main struct QueueChecks {
    @MainActor static func main() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let rows = Array(0..<9000)
        var counts: [Int] = []
        let files = try await PhotoPlan.read(rows, resolve: { page in
            precondition(page.count <= 128)
            return page.flatMap { n -> [Pending] in
                let photo = Pending(asset: "\(n)", name: "\(n).HEIC", modified: 1, version: 2)
                if n % 100 != 0 { return [photo] }
                return [photo, Pending(asset: "\(n)", name: "\(n).MOV", modified: 1, version: 2, paired: true)]
            }
        }, progress: { counts.append($0) })
        precondition(counts == Array(stride(from: 128, to: 9000, by: 128)) + [9000])
        precondition(files.count == 9090 && files.filter { !$0.paired }.compactMap(\.asset) == rows.map(String.init))

        var original = ReceiptBook()
        original.paused = true
        original.pending = [files[0], Pending(asset: nil, name: "file.pdf", modified: 0)]
        let queue = try await original.adding(files + files)
        precondition(original.pending.count == 2 && queue.pending.count == 9091 && queue.paused)
        let url = try await queue.stage(in: folder)
        let restored = try JSONDecoder().decode(ReceiptBook.self, from: Data(contentsOf: url))
        precondition(restored.pending.map(\.id) == queue.pending.map(\.id) && restored.paused)
        let version = try await queue.adding([Pending(asset: "0", name: "0.HEIC", modified: 2, version: 3)])
        precondition(version.pending.count == 9092)

        var pages = 0
        do {
            _ = try await PhotoPlan.read(rows, resolve: { page in
                if page.startIndex == 384 { throw CocoaError(.fileReadNoPermission) }
                return []
            }, progress: { _ in pages += 1 })
            fatalError("Failure was swallowed")
        } catch let error as CocoaError { precondition(error.code == .fileReadNoPermission) }
        precondition(pages == 3)
        let cancelled = Task { @MainActor in
            try await PhotoPlan.read(rows, resolve: { _ in [] }, progress: { _ in
                withUnsafeCurrentTask { $0?.cancel() }
            })
        }
        do {
            _ = try await cancelled.value
            fatalError("Cancellation was swallowed")
        } catch is CancellationError {}
        precondition(tryContents(folder) == [url.lastPathComponent])
        print("PASS: 9000 photos, 71 pages, 90 Live Photos, deduplication, queue round trip, permission failure, cancellation")
    }

    static func tryContents(_ url: URL) -> [String] {
        (try? FileManager.default.contentsOfDirectory(atPath: url.path)) ?? []
    }
}
