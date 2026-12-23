import Foundation

// The system may be waiting for iCloud. Resolve the caller even if Photos
// never supplies a final callback, and ignore callbacks after cancellation.
final class OriginalExport: @unchecked Sendable {
    typealias Stop = @Sendable () -> Void
    typealias Start = @Sendable (OriginalExport) throws -> Stop

    private let lock = NSLock()
    private let file: FileHandle
    private var continuation: CheckedContinuation<Void, Error>?
    private var stop: Stop?
    private var finished = false
    private var progress = 0.0
    private var lastActivity = ProcessInfo.processInfo.systemUptime

    init(to url: URL) throws {
        try Data().write(to: url, options: .withoutOverwriting)
        file = try FileHandle(forWritingTo: url)
    }

    private func begin(_ waiter: CheckedContinuation<Void, Error>) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard !finished else { return false }
        continuation = waiter
        return true
    }

    private func register(_ cancel: @escaping Stop) {
        lock.lock()
        if finished {
            lock.unlock()
            cancel()
        } else {
            stop = cancel
            lock.unlock()
        }
    }

    func run(timeout: TimeInterval = 120, start: @escaping Start) async throws {
        try Task.checkCancellation()
        let timer = DispatchSource.makeTimerSource(queue: .global(qos: .utility))
        timer.schedule(deadline: .now() + timeout, repeating: min(5, timeout))
        timer.setEventHandler { [weak self] in
            self?.finish(URLError(.timedOut), ifIdle: timeout)
        }
        timer.resume()
        defer { timer.cancel() }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (waiter: CheckedContinuation<Void, Error>) in
                guard begin(waiter) else { waiter.resume(throwing: CancellationError()); return }
                // PHAsset lookup itself can stall before a request ID is returned.
                DispatchQueue.global(qos: .utility).async {
                    do { self.register(try start(self)) }
                    catch { self.finish(error) }
                }
            }
        } onCancel: {
            // A Photos callback may be writing to disk. Never make a UI tap wait for its lock.
            DispatchQueue.global(qos: .userInitiated).async { self.finish(CancellationError()) }
        }
    }

    func advanced(to value: Double) {
        lock.lock()
        defer { lock.unlock() }
        if !finished && value > progress {
            progress = value
            lastActivity = ProcessInfo.processInfo.systemUptime
        }
    }

    func append(_ data: Data) {
        lock.lock()
        guard !finished else { lock.unlock(); return }
        do {
            try file.write(contentsOf: data)
            if !data.isEmpty { lastActivity = ProcessInfo.processInfo.systemUptime }
            lock.unlock()
        } catch {
            lock.unlock()
            finish(error)
        }
    }

    func finish(_ error: Error?, ifIdle timeout: TimeInterval = 0) {
        lock.lock()
        guard !finished, timeout == 0 || ProcessInfo.processInfo.systemUptime - lastActivity >= timeout
        else { lock.unlock(); return }
        finished = true
        let waiter = continuation
        let cancel = stop
        continuation = nil
        stop = nil
        lock.unlock()
        var failure = error
        do { try file.close() } catch { failure = failure ?? error }
        if let failure {
            waiter?.resume(throwing: failure)
            cancel?()
        } else {
            waiter?.resume()
        }
    }
}
