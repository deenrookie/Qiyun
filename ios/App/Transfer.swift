import CryptoKit
import UIKit
import Photos

struct Fingerprint { let hash: String; let size: Int64 }

func fingerprint(_ file: URL) throws -> Fingerprint {
    let handle = try FileHandle(forReadingFrom: file)
    defer { try? handle.close() }
    var digest = SHA256()
    var size: Int64 = 0
    while let block = try handle.read(upToCount: 1024 * 1024), !block.isEmpty {
        try Task.checkCancellation()
        digest.update(data: block)
        size += Int64(block.count)
    }
    return Fingerprint(hash: digest.finalize().hex, size: size)
}

// Only a single chunk is in flight. After a process restart, wait for iOS to
// finish it, then use the server's authoritative offset in a fresh begin.
@MainActor final class UploadPipe: NSObject, URLSessionDataDelegate {
    static let shared = UploadPipe()
    var wake: (() -> Void)?
    private var replies = [Int: (Data, CheckedContinuation<Data, Error>)]()
    lazy var session: URLSession = {
        let config = URLSessionConfiguration.background(withIdentifier: "cn.qiyun.home.ios.chunks")
        config.isDiscretionary = false
        config.sessionSendsLaunchEvents = true
        config.httpShouldSetCookies = false
        config.timeoutIntervalForResource = 900
        return URLSession(configuration: config, delegate: self, delegateQueue: .main)
    }()

    func send(_ req: URLRequest, file: URL) async throws -> Data {
        try Task.checkCancellation()
        let job = session.uploadTask(with: req, fromFile: file)
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                replies[job.taskIdentifier] = (Data(), continuation)
                job.resume()
            }
        } onCancel: { job.cancel() }
    }

    nonisolated func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        DispatchQueue.main.async { self.replies[dataTask.taskIdentifier]?.0.append(data) }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        DispatchQueue.main.async {
            guard let (bytes, callback) = self.replies.removeValue(forKey: task.taskIdentifier) else { return }
            do {
                if let error { throw error }
                guard let response = task.response, response.url?.host == task.originalRequest?.url?.host else {
                    throw Problem.invalid
                }
                try Cloud.validate(response, bytes)
                callback.resume(returning: bytes)
            } catch { callback.resume(throwing: error) }
        }
    }

    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        DispatchQueue.main.async {
            self.wake?()
            self.wake = nil
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
                     completionHandler: @escaping () -> Void) {
        UploadPipe.shared.wake = completionHandler
        _ = UploadPipe.shared.session
    }
}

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

extension Cloud {
    struct Start: Decodable { let id: String; let offset: Int64; let done: Bool }
    func begin(_ item: Pending, _ info: Fingerprint) async throws -> Start {
        try await call("begin", ["folders": item.folders, "name": item.name, "modified": item.modified,
                                 "size": info.size, "sha256": info.hash])
    }

    func upload(_ item: Pending, file: URL, info: Fingerprint,
                progress: @escaping @MainActor (Double) -> Void) async throws {
        let start = try await begin(item, info)
        guard start.id.isKey, (0...info.size).contains(start.offset) else { throw Problem.invalid }
        if start.done { return }
        var offset = start.offset
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        try handle.seek(toOffset: UInt64(offset))
        let chunk = file.deletingLastPathComponent().appendingPathComponent(item.id.uuidString + ".chunk")
        defer { try? FileManager.default.removeItem(at: chunk) }
        while offset < info.size {
            try Task.checkCancellation()
            guard let data = try handle.read(upToCount: 4 * 1024 * 1024), !data.isEmpty else { throw Problem.invalid }
            try data.write(to: chunk, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            var req = request("chunk/" + start.id)
            req.url = req.url?.appending(queryItems: [URLQueryItem(name: "offset", value: String(offset))])
            req.httpMethod = "PUT"
            req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
            let reply = try await UploadPipe.shared.send(req, file: chunk)
            struct Ack: Decodable { let offset: Int64 }
            offset += Int64(data.count)
            guard try JSONDecoder().decode(Ack.self, from: reply).offset == offset else { throw Problem.invalid }
            await progress(Double(offset) / Double(info.size))
        }
        try Task.checkCancellation()
        struct Receipt: Decodable { let sha256: String }
        let receipt: Receipt = try await call("finish", ["id": start.id])
        guard receipt.sha256 == info.hash else { throw Problem(L("原件校验失败", "Checksum mismatch")) }
    }

    func hashes() async throws -> Set<String> {
        var result = Set<String>()
        var offset = 0
        var total: Int?
        repeat {
            try Task.checkCancellation()
            let page = try await list(Query(mode: "search"), skip: offset)
            guard total == nil || total == page.total, !page.items.isEmpty || page.total == 0 else {
                throw Problem(L("文件有变动，请重试", "Library changed. Please retry."))
            }
            total = page.total
            for item in page.items where item.mine && item.kind != "sealed" {
                if let hash = item.hash { result.insert(hash) }
            }
            offset += page.items.count
        } while offset < (total ?? 0)
        return result
    }
}

struct ReceiptBook: Codable {
    var pending: [Pending] = []
    var uploaded: [String: String] = [:]
    var paused = false
    static func key(_ item: Pending) -> String { "\(item.asset ?? "")|\(item.version)|\(item.paired)" }
}

@MainActor private final class ExecutionWindow {
    private var identifier = UIBackgroundTaskIdentifier.invalid
    init() {
        identifier = UIApplication.shared.beginBackgroundTask(withName: "Qiyun Backup") { [weak self] in
            // Release the extension promptly. The system-owned upload can still
            // finish while the app is suspended.
            self?.end()
        }
    }
    func end() {
        guard identifier != .invalid else { return }
        UIApplication.shared.endBackgroundTask(identifier)
        identifier = .invalid
    }
}

@MainActor final class Backup: ObservableObject {
    let cloud: Cloud
    let root: URL
    @Published private(set) var book: ReceiptBook
    @Published var progress = 0.0
    @Published var failure: String?
    @Published var completed = 0
    @Published var running = false
    @Published var checking = false
    private var runner: Task<Void, Never>?
    private var scan: Task<Void, Never>?
    private var active = true
    private var ledger: URL { root.appendingPathComponent("queue.json") }
    var pending: [Pending] { book.pending }

    init(_ cloud: Cloud) {
        self.cloud = cloud
        var dir = URL.applicationSupportDirectory.appendingPathComponent(cloud.account.scope, isDirectory: true)
        root = dir
        book = ReceiptBook()
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try dir.setResourceValues(values)
            if FileManager.default.fileExists(atPath: ledger.path) {
                book = try JSONDecoder().decode(ReceiptBook.self, from: Data(contentsOf: ledger))
            }
        } catch { failure = error.localizedDescription; active = false }
    }

    private func save() throws {
        try JSONEncoder().encode(book).write(to: ledger, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func known(_ item: Item) -> Bool {
        let prefix = "\(item.id)|\(item.version)|"
        return book.uploaded[prefix + "false"] != nil && (!item.live || book.uploaded[prefix + "true"] != nil)
    }

    func enqueue(_ items: [Pending]) {
        guard active else { return }
        scan?.cancel()
        var keys = Set(pending.map(ReceiptBook.key))
        for item in items {
            if item.asset == nil || keys.insert(ReceiptBook.key(item)).inserted { book.pending.append(item) }
        }
        do { try save() } catch { failure = error.localizedDescription; return }
        resume()
    }

    func stage(_ urls: [URL]) async {
        for url in urls {
            do {
                let job = try await Library.copy(url, into: root)
                guard active else { try? FileManager.default.removeItem(at: job.file(in: root)); return }
                enqueue([job])
            } catch { failure = error.localizedDescription }
        }
    }

    func verify(_ items: [Pending]) {
        guard !checking, active, !running else { return }
        failure = nil
        checking = true
        scan = Task {
            defer { checking = false }
            do {
                let cloudHashes = try await cloud.hashes()
                for item in items {
                    try Task.checkCancellation()
                    let temp = item.file(in: root)
                    defer { try? FileManager.default.removeItem(at: temp) }
                    try await Library.export(item, to: temp)
                    let info = try await Library.digest(temp)
                    try Task.checkCancellation()
                    book.uploaded[ReceiptBook.key(item)] = cloudHashes.contains(info.hash) ? info.hash : nil
                }
                try save()
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }
    func stopChecking() { scan?.cancel() }
    func pause() {
        book.paused = true
        runner?.cancel()
        do { try save() } catch { failure = error.localizedDescription }
    }

    func disconnect() {
        active = false
        runner?.cancel()
        scan?.cancel()
    }

    func resume(automatic: Bool = false) {
        guard active, !running, !pending.isEmpty, !(automatic && book.paused) else { return }
        book.paused = false
        do { try save() } catch { failure = error.localizedDescription; return }
        running = true
        failure = nil
        runner = Task {
            let allowance = ExecutionWindow()
            defer {
                allowance.end()
                running = false
                runner = nil
            }
            do {
                while !(await UploadPipe.shared.session.allTasks).isEmpty {
                    try await Task.sleep(for: .milliseconds(500))
                }
                var hashes = (try? await cloud.hashes()) ?? []
                hashes = hashes.filter { $0.isKey }
                while let item = pending.first {
                    try Task.checkCancellation()
                    progress = 0
                    let url = item.file(in: root)
                    if item.asset != nil { try await Library.export(item, to: url) }
                    let info = try await Library.digest(url)
                    try Task.checkCancellation()
                    if item.asset == nil || !hashes.contains(info.hash) {
                        try await cloud.upload(item, file: url, info: info) { self.progress = $0 }
                        hashes.insert(info.hash)
                    }
                    try Task.checkCancellation()
                    if item.asset != nil { book.uploaded[ReceiptBook.key(item)] = info.hash }
                    book.pending.removeFirst()
                    try save()
                    try? FileManager.default.removeItem(at: url)
                    completed += 1
                }
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }

    func remove(_ item: Pending) {
        guard !running else { return }
        book.pending.removeAll { $0.id == item.id }
        do { try save(); try? FileManager.default.removeItem(at: item.file(in: root)) }
        catch { failure = error.localizedDescription }
    }
}
