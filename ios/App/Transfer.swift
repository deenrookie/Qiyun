import CryptoKit
import UIKit
import Photos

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
                if (response as? HTTPURLResponse)?.statusCode == 409,
                   let continuation = try? JSONDecoder().decode(ResumeBatch.self, from: bytes),
                   continuation.resume { throw continuation }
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

    func hashes(compact: Bool? = nil) async throws -> Set<String> {
        let useCompact: Bool
        if let compact { useCompact = compact }
        else {
            let profile: Capacity = try await call("me")
            useCompact = profile.batchV1 == true
        }
        if useCompact { return try await compactHashes() }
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

@MainActor final class PhotoPreparation: ObservableObject {
    let total: Int
    @Published var read = 0
    @Published var cancelling = false
    init(total: Int) { self.total = total }
}

@MainActor final class Backup: ObservableObject {
    let cloud: Cloud
    let root: URL
    @Published private(set) var book: ReceiptBook {
        didSet { revision &+= 1 }
    }
    private(set) var revision = 0
    @Published private(set) var preparation: PhotoPreparation?
    @Published private(set) var connecting = false
    @Published private(set) var finishedCount = 0
    private var preparingTask: Task<Void, Never>?
    private var hideResult: Task<Void, Never>?
    private(set) var firstCompleted = 0
    var showsStatus: Bool {
        preparation != nil || running || !pending.isEmpty || failure != nil || finishedCount > 0
    }
    var processed: Int { completed - firstCompleted }
    var overallProgress: Double {
        Double(processed) / Double(max(1, processed + pending.count))
    }
    @Published var progress = 0.0
    @Published var failure: String?
    @Published var completed = 0
    @Published var rate = ""
    @Published private(set) var batchSize = 0
    @Published private(set) var transferring: String?
    var transferLabel: String {
        if batchSize > 1 { return L("本批 \(batchSize) 个文件", "Batch of \(batchSize) files") }
        return batchSize == 1 ? L("单文件上传", "Single file") : L("正在准备原件", "Preparing originals")
    }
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

    // The queue may have changed while the snapshot was being encoded.
    // Never publish stale receipts or remove an item added by another task.
    private func publish(_ next: ReceiptBook, replacing version: Int) async throws -> Bool {
        let staged = try await next.stage(in: root)
        defer { try? FileManager.default.removeItem(at: staged) }
        try Task.checkCancellation()
        guard active else { throw CancellationError() }
        guard version == revision else { return false }
        guard rename(staged.path, ledger.path) == 0 else {
            throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
        }
        book = next
        return true
    }

    func enqueue(_ items: [Pending]) async throws {
        guard active else { throw CancellationError() }
        scan?.cancel()
        while true {
            let version = revision
            let next = try await book.adding(items)
            if try await publish(next, replacing: version) { break }
        }
        if !book.paused { resume() }
    }

    func preparePhotos(_ rows: [Item]) {
        guard active, !rows.isEmpty, preparation == nil, !checking else { return }
        let meter = PhotoPreparation(total: rows.count)
        hideResult?.cancel()
        finishedCount = 0
        failure = nil
        preparation = meter
        preparingTask = Task {
            let window = ExecutionWindow()
            defer {
                window.end()
                preparation = nil
                preparingTask = nil
            }
            do {
                let jobs = try await Library.jobs(rows) { count in meter.read = count }
                try Task.checkCancellation()
                try await enqueue(jobs)
            } catch {
                if !Task.isCancelled && active { failure = error.localizedDescription }
            }
        }
    }

    func cancelPreparation() {
        preparation?.cancelling = true
        preparingTask?.cancel()
    }

    private func showCompletion() {
        guard processed > 0, pending.isEmpty, preparation == nil else { return }
        finishedCount = processed
        hideResult = Task {
            do { try await Task.sleep(for: .seconds(4)) } catch { return }
            finishedCount = 0
        }
    }

    func stage(_ urls: [URL]) async {
        for url in urls {
            do {
                let job = try await Library.copy(url, into: root)
                guard active else { try? FileManager.default.removeItem(at: job.file(in: root)); return }
                try await enqueue([job])
            } catch { failure = error.localizedDescription }
        }
    }

    func verify(_ items: [Pending]) {
        guard !checking, active, !running, preparation == nil else { return }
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
        preparingTask?.cancel()
        hideResult?.cancel()
        runner?.cancel()
        scan?.cancel()
    }

    func resume(automatic: Bool = false) {
        guard active, !running, !pending.isEmpty, !(automatic && book.paused) else { return }
        if book.paused {
            book.paused = false
            do { try save() } catch { book.paused = true; failure = error.localizedDescription; return }
        }
        hideResult?.cancel()
        finishedCount = 0
        firstCompleted = completed
        connecting = true
        progress = 0
        batchSize = 0
        rate = ""
        running = true
        failure = nil
        runner = Task {
            let allowance = ExecutionWindow()
            defer {
                allowance.end()
                running = false
                connecting = false
                runner = nil
                batchSize = 0
                transferring = nil
                if active && !Task.isCancelled && failure == nil { showCompletion() }
            }
            do {
                while !(await UploadPipe.shared.session.allTasks).isEmpty {
                    try await Task.sleep(for: .milliseconds(500))
                }
                let profile: Capacity = try await cloud.call("me")
                let batches = profile.batchV1 == true
                let live = batches && profile.batchLiveV1 == true
                var hashes = (try? await cloud.hashes(compact: batches)) ?? []
                hashes = hashes.filter { $0.isKey }
                try Task.checkCancellation()
                connecting = false
                let started = ProcessInfo.processInfo.systemUptime
                let initial = completed
                rate = ""
                let planner = BackupBatch()
                var width = 16
                while !pending.isEmpty {
                    try Task.checkCancellation()
                    progress = 0
                    batchSize = 0
                    transferring = nil
                    let window = Array(pending.prefix(batches ? width * 2 + 1 : 1))
                    let directory = root
                    let group = try await planner.prepare(window, width: batches ? width : 1, live: live) { job in
                        let file = job.file(in: directory)
                        do {
                            if job.asset != nil { try await Library.export(job, to: file) }
                            return SmallOriginal(job: job, file: file, info: try await Library.digest(file))
                        } catch {
                            if job.asset != nil { try? FileManager.default.removeItem(at: file) }
                            throw error
                        }
                    }
                    defer { group.forEach { $0.discardExport() } }
                    let send = BackupBatch.missing(group, known: hashes)
                    let before = ProcessInfo.processInfo.systemUptime
                    let commit = try await BackupBatch.transmit(send, batch: { files in
                        batchSize = files.count
                        transferring = nil
                        return try await cloud.uploadBatch(files, in: root)
                    }, single: { entry in
                        try await uploadSingle(entry)
                    })
                    if let ms = commit {
                        width = ms > 800 || ProcessInfo.processInfo.systemUptime - before > 8
                            ? max(2, width / 2) : min(BackupBatch.maxCount, width + 4)
                    }
                    try Task.checkCancellation()
                    while true {
                        guard active else { throw CancellationError() }
                        let version = revision
                        let next = try await book.confirming(group)
                        if try await publish(next, replacing: version) { break }
                    }
                    for entry in group {
                        hashes.insert(entry.info.hash)
                        if entry.job.asset == nil { try? FileManager.default.removeItem(at: entry.file) }
                    }
                    completed += group.count
                    progress = 1
                    let elapsed = ProcessInfo.processInfo.systemUptime - started
                    if elapsed >= 1 {
                        let speed = Double(completed - initial) / elapsed
                        let eta = Int(Double(pending.count) / speed)
                        rate = String(format: L("%.1f 文件/秒  ·  约 %d:%02d", "%.1f files/s  ·  ~%d:%02d"),
                                      speed, eta / 60, eta % 60)
                    }
                }
            } catch { if !Task.isCancelled { failure = error.localizedDescription } }
        }
    }

    private func uploadSingle(_ entry: SmallOriginal) async throws {
        try Task.checkCancellation()
        batchSize = 1
        transferring = entry.job.name
        progress = 0
        try await cloud.upload(entry.job, file: entry.file, info: entry.info) { self.progress = $0 }
    }

    func remove(_ item: Pending) {
        guard !running else { return }
        book.pending.removeAll { $0.id == item.id }
        do { try save(); try? FileManager.default.removeItem(at: item.file(in: root)) }
        catch { failure = error.localizedDescription }
    }
}
