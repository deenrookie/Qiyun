// swiftc -O -swift-version 5 ios/App/{BackupQueue,BackupBatch}.swift tests/ios-live.swift -o /tmp/qy-live-test
import Foundation

@main struct LiveBackupTest {
    static func main() async throws {
        let fm = FileManager.default
        let root = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: root) }
        func job(_ n: Int, _ motion: Bool = false) -> Pending {
            Pending(asset: "asset-\(n)", name: motion ? "clip-\(n).MOV" : "IMG_\(n).HEIC",
                    modified: 1710806400, version: 2, paired: motion)
        }
        func mock(_ p: Pending, size: Int64 = 1 << 20) -> SmallOriginal {
            SmallOriginal(job: p, file: p.file(in: root), info: Fingerprint(hash: p.id.uuidString, size: size))
        }
        let planner = BackupBatch()
        func pack(_ jobs: [Pending], _ width: Int = 32, live: Bool = true) async throws -> [SmallOriginal] {
            try await planner.prepare(jobs, width: width, live: live) { mock($0) }
        }
        let a = job(1), am = job(1, true), b = job(2), bm = job(2, true)
        let video = Pending(asset: "video", name: "ordinary.mov", modified: 1)
        let imported = Pending(asset: nil, name: "keep.jpg", modified: 1)
        let input = [am, a, video, b, bm]
        let old = ReceiptBook(pending: input, paused: true)
        let path = try await old.stage(in: root)
        let loaded = try JSONDecoder().decode(ReceiptBook.self, from: Data(contentsOf: path))
        let group = try await pack(loaded.pending)
        precondition(group.map { $0.job.id } == [a.id, am.id, b.id, bm.id])
        precondition(BackupBatch.valid(group))
        let expanded = try await loaded.adding([imported])
        let ack = try await expanded.confirming(group)
        precondition(ack.pending.map(\.id) == [video.id, imported.id] && ack.paused && ack.uploaded.count == 4)
        do { _ = try await ack.confirming(group); fatalError("stale acknowledgement") } catch is CocoaError {}
        let head = try await pack(ack.pending)
        precondition(head.count == 1 && head[0].job.id == video.id)
        let legacy = try await pack([a, am, video, b, bm], live: false)
        precondition(legacy.map { $0.job.id } == [a.id, b.id])
        let isolated = try await pack([a, am], 1)
        precondition(isolated.count == 1)
        let edge = try await pack([a, video, video, video, video, b, bm], 3)
        precondition(edge.map { $0.job.id } == [a.id, b.id, bm.id])
        let oversized = try await BackupBatch().prepare([a, am], width: 4, live: true) {
            mock($0, size: $0.paired ? BackupBatch.itemLimit + 1 : 1024)
        }
        precondition(oversized.count == 1 && oversized.first?.job.id == a.id)
        precondition(!BackupBatch.valid([mock(am)]) && !BackupBatch.valid([mock(a), mock(bm)]))
        precondition(!BackupBatch.valid([mock(a), mock(video)]))
        precondition(!BackupBatch.valid([mock(a), mock(am, size: BackupBatch.itemLimit + 1)]))
        let partial = BackupBatch.missing(group, known: [group[0].info.hash, group[2].info.hash, group[3].info.hash])
        precondition(partial.map { $0.job.id } == [a.id, am.id])
        precondition(BackupBatch.missing(group, known: Set(group.map { $0.info.hash })).isEmpty)
        var attempts = 0
        var resumed = [UUID]()
        let ms = try await BackupBatch.transmit(group, batch: { files in
            attempts += 1
            precondition(files.count == 4)
            if attempts == 1 { throw ResumeBatch(resume: true, index: 1) }
            return 35
        }, single: { resumed.append($0.job.id) })
        precondition(ms == 35 && attempts == 2 && resumed == [am.id])
        resumed.removeAll()
        _ = try await BackupBatch.transmit(legacy, batch: { _ in throw ResumeBatch(resume: true, index: nil) },
                                           single: { resumed.append($0.job.id) })
        precondition(resumed == [a.id, b.id])
        for index in [1, -1, 4] {
            attempts = 0
            do {
                _ = try await BackupBatch.transmit(group, batch: { _ in
                    attempts += 1
                    precondition(attempts <= 2)
                    throw ResumeBatch(resume: true, index: index)
                }, single: { _ in })
                fatalError("invalid or repeated conflict")
            } catch is CocoaError {}
        }
        try Data([1]).write(to: imported.file(in: root))
        do {
            _ = try await BackupBatch().prepare([imported, a, am], width: 4, live: true) { p in
                if p.paired { throw CancellationError() }
                if p.asset != nil { try Data([1]).write(to: p.file(in: root)) }
                return mock(p)
            }
        } catch is CancellationError {}
        precondition(fm.fileExists(atPath: imported.file(in: root).path))
        precondition(!fm.fileExists(atPath: a.file(in: root).path))
        let frame = root.appendingPathComponent("check.batch")
        try BackupBatch.writeFrame([mock(imported, size: 1)], to: frame)
        let encoded = try Data(contentsOf: frame)
        let descriptors = try JSONSerialization.jsonObject(with: encoded.dropFirst(4).dropLast()) as! [[String: Any]]
        precondition(descriptors[0]["paired"] == nil)
        do { try BackupBatch.writeFrame([mock(imported)], to: frame); fatalError("truncated") } catch is CocoaError {}

        for movieSize in [BackupBatch.itemLimit, BackupBatch.itemLimit + 1] {
            let splitter = BackupBatch()
            var reads = Set<UUID>()
            var queue = ReceiptBook(pending: [a, am, b, bm, job(3), job(3, true)])
            while !queue.pending.isEmpty {
                let chunk = try await splitter.prepare(queue.pending, width: 16, live: true) { p in
                    precondition(reads.insert(p.id).inserted, "duplicate export")
                    return mock(p, size: p.paired ? movieSize : 3 << 20)
                }
                precondition(chunk.count == 1 || BackupBatch.valid(chunk))
                queue = try await queue.confirming(chunk)
            }
            precondition(reads.count == 6)
        }
        var book = ReceiptBook(pending: (0..<9000).flatMap { i in
            i.isMultiple(of: 2) ? [job(i), job(i, true)] : [job(i, true), job(i)]
        })
        var batches = 0
        while !book.pending.isEmpty {
            let files = try await pack(Array(book.pending.prefix(65)))
            precondition(BackupBatch.valid(files) && files.count == 16)
            book = try await book.confirming(files)
            batches += 1
        }
        precondition(batches == 1125 && book.uploaded.count == 18000)
        print("PASS 9000 simulated Live Photos, 18000 receipts, \(batches) batches of 16 originals")

        // Optional real codec fixtures for the local Rust integration test.
        let args = CommandLine.arguments
        if args.count > 1 {
            precondition(args.count == 6)
            let entries = try [a, am].enumerated().map { i, p -> SmallOriginal in
                let file = URL(fileURLWithPath: args[1 + i*2])
                let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize!
                return SmallOriginal(job: p, file: file, info: Fingerprint(hash: args[2 + i*2], size: Int64(size)))
            }
            try BackupBatch.writeFrame(entries, to: URL(fileURLWithPath: args[5]))
        }
    }
}
