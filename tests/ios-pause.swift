// swiftc -swift-version 5 ios/App/{BackupQueue,OriginalExport}.swift tests/ios-pause.swift -o /tmp/qy-pause
import Foundation

@main struct PauseChecks {
    static func main() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let queue = ReceiptBook(pending: (0..<18000).map {
            Pending(asset: "test-\($0)", name: "\($0).jpg", modified: 1)
        }, paused: true)
        let path = try await queue.stage(in: root)
        let saved = try JSONDecoder().decode(ReceiptBook.self, from: Data(contentsOf: path))
        precondition(saved.paused && saved.pageCount == 180 && saved.page(0).count == 100)
        precondition(saved.page(190).last?.id == queue.pending.last?.id)
        let ids = (0..<saved.pageCount).flatMap { saved.page($0).map(\.id) }
        precondition(ids == queue.pending.map(\.id))
        let output = root.appendingPathComponent("original")
        let writer = try OriginalExport(to: output)
        try await writer.run { sink in
            sink.append(Data([1, 2]))
            sink.advanced(to: 0.75)
            sink.append(Data([3]))
            sink.finish(nil)
            sink.append(Data([4]))
            sink.finish(CancellationError())
            return {}
        }
        let bytes = try Data(contentsOf: output)
        precondition(bytes == Data([1, 2, 3]))
        let stalled = try OriginalExport(to: root.appendingPathComponent("stalled"))
        do {
            try await stalled.run(timeout: 0.05) { _ in return {} }
            fatalError("stalled read should time out")
        } catch let error as URLError { precondition(error.code == .timedOut) }
        for i in 0..<25 {
            let file = root.appendingPathComponent("cancel-\(i)")
            let stream = try OriginalExport(to: file)
            let ready = DispatchSemaphore(value: 0)
            let stopped = DispatchSemaphore(value: 0)
            let task = Task.detached {
                try await stream.run(timeout: 5) { sink in
                    sink.append(Data([42]))
                    ready.signal()
                    if i.isMultiple(of: 2) { Thread.sleep(forTimeInterval: 0.01) }
                    return { stopped.signal() }
                }
            }
            precondition(ready.wait(timeout: .now() + 2) == .success)
            task.cancel()
            do { try await task.value; fatalError("cancel ignored") } catch is CancellationError {}
            precondition(stopped.wait(timeout: .now() + 2) == .success)
            stream.append(Data([99]))
            stream.finish(nil)
            let received = try Data(contentsOf: file)
            precondition(received == Data([42]))
        }
        print("PASS: 18000 pending, pause persisted, bounded pages, timeout, 25 cancellation races, late callbacks")
    }
}
