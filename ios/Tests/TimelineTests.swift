import SwiftUI
import XCTest
@testable import Qiyun

final class TimelineTests: XCTestCase {
    private func client() throws -> Cloud {
        let base = try XCTUnwrap(URL(string: "http://127.0.0.1:19482"))
        return Cloud(account: Account(base: base, name: UUID().uuidString, token: "fixture"))
    }

    private func page(_ range: Range<Int>, total: Int) -> Page {
        let rows = range.map { i in
            Item(id: String(i), name: "photo.jpg", kind: "image", size: 1,
                 shot: 1_750_000_000 - Int64(i) * 3600, mine: true, hash: nil, star: false)
        }
        return Page(items: rows, total: total)
    }

    @MainActor func testNineThousandRowsLoadOnDemand() async throws {
        let query = Query()
        var offsets = [Int]()
        let hub = Hub(try client()) { _, offset in
            offsets.append(offset)
            return self.page(offset..<(offset + 200), total: 9000)
        }
        await hub.fetch(query)
        hub.requestNext(query, near: "175")
        XCTAssertNil(hub.nextPage)
        hub.toggle(hub.items[0])
        for end in stride(from: 200, to: 9000, by: 200) {
            XCTAssertEqual(hub.items.count, end)
            for row in (end - 24)..<end { hub.requestNext(query, near: String(row)) }
            let task = try XCTUnwrap(hub.nextPage)
            await task.value
            XCTAssertNil(hub.nextPage)
        }
        hub.requestNext(query)
        XCTAssertNil(hub.nextPage)
        XCTAssertEqual(offsets, Array(stride(from: 0, to: 9000, by: 200)))
        XCTAssertFalse(hub.pages.hasMore)
        XCTAssertEqual(hub.selected, ["0"])
        let displayed = hub.pages.dates.flatMap { hub.pages.days[$0] ?? [] }
        XCTAssertEqual(displayed.map(\.id), (0..<9000).map { String($0) })
    }

    @MainActor func testTimeoutKeepsGridAndRetryUsesSameOffset() async throws {
        var offsets = [Int]()
        let hub = Hub(try client()) { _, offset in
            offsets.append(offset)
            if offsets.count == 2 {
                try await Task.sleep(for: .milliseconds(15))
                throw URLError(.timedOut)
            }
            return self.page(offset..<min(217, offset + 200), total: 217)
        }
        let query = Query()
        await hub.fetch(query)
        hub.requestNext(query, near: "199")
        let request = try XCTUnwrap(hub.nextPage)
        await request.value
        XCTAssertNil(hub.nextPage)
        XCTAssertNotNil(hub.pageError)
        XCTAssertNil(hub.loadError)
        XCTAssertEqual(hub.items.count, 200)
        hub.requestNext(query, near: "198")
        XCTAssertNil(hub.nextPage)
        hub.requestNext(query)
        await hub.nextPage?.value
        XCTAssertEqual(offsets, [0, 200, 200])
        XCTAssertNil(hub.pageError)
        XCTAssertEqual(hub.items.count, 217)
        XCTAssertFalse(hub.pages.hasMore)
    }

    @MainActor func testOverlappingBackupsAndEmptyTail() async throws {
        let query = Query(mode: "all")
        var offsets = [Int]()
        let hub = Hub(try client()) { _, offset in
            offsets.append(offset)
            switch offset {
            case 0: return self.page(0..<200, total: 410)
            case 200: return self.page(0..<200, total: 610)
            case 400: return self.page(190..<390, total: 620)
            default: return self.page(0..<0, total: 0)
            }
        }
        await hub.fetch(query)
        hub.requestNext(query, near: "199")
        await hub.nextPage?.value
        XCTAssertEqual(hub.items.map(\.id), (0..<390).map { String($0) })
        XCTAssertTrue(hub.pages.hasMore)
        hub.requestNext(query, near: "389")
        await hub.nextPage?.value
        XCTAssertFalse(hub.pages.hasMore)
        XCTAssertNil(hub.nextPage)
        XCTAssertEqual(offsets, [0, 200, 400, 600])
    }

    @MainActor func testFilterChangeDiscardsLateResponse() async throws {
        var pending: CheckedContinuation<Page, Never>?
        let hub = Hub(try client()) { q, offset in
            if q.mode == "star" { return self.page(550..<551, total: 1) }
            if offset == 0 { return self.page(0..<200, total: 400) }
            return await withCheckedContinuation { pending = $0 }
        }
        await hub.fetch(Query())
        hub.requestNext(Query(), near: "199")
        let request = try XCTUnwrap(hub.nextPage)
        for _ in 0..<100 where pending == nil { await Task.yield() }
        let reply = try XCTUnwrap(pending)
        await hub.fetch(Query(mode: "star"))
        reply.resume(returning: page(200..<400, total: 400))
        await request.value
        XCTAssertEqual(hub.items.map(\.id), ["550"])
        XCTAssertNil(hub.nextPage)
        XCTAssertNil(hub.pageError)
    }

    // Simulator test: exercise real lazy cell appearances, not just the page cursor.
    @MainActor func testScrollingGridLoadsNextPages() async throws {
        let cloud = try client()
        let backup = Backup(cloud)
        defer {
            backup.disconnect()
            try? FileManager.default.removeItem(at: backup.root)
        }
        var offsets = [Int]()
        let hub = Hub(cloud) { _, offset in
            offsets.append(offset)
            return self.page(offset..<min(413, offset + 200), total: 413)
        }
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let layout = LibraryLayout(width: window.bounds.width, tablet: UIDevice.current.userInterfaceIdiom == .pad)
        let view = Timeline(query: Query()).environmentObject(hub).environmentObject(backup)
            .environment(\.libraryLayout, layout)
        let host = UIHostingController(rootView: view)
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }

        func findScroll(_ view: UIView) -> UIScrollView? {
            if let scroll = view as? UIScrollView, scroll.contentSize.height > scroll.bounds.height {
                return scroll
            }
            for child in view.subviews {
                if let scroll = findScroll(child) { return scroll }
            }
            return nil
        }
        for _ in 0..<100 {
            if hub.items.count >= 200 && findScroll(host.view) != nil { break }
            try await Task.sleep(for: .milliseconds(50))
        }
        let scroll = try XCTUnwrap(findScroll(host.view))
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertEqual(offsets, [0], "Opening the timeline must not fetch the entire library")
        for target in [400, 413] {
            for _ in 0..<100 {
                if hub.items.count >= target { break }
                host.view.layoutIfNeeded()
                let bottom = scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom
                scroll.setContentOffset(CGPoint(x: 0, y: bottom), animated: false)
                try await Task.sleep(for: .milliseconds(50))
            }
            XCTAssertEqual(hub.items.count, target)
        }
        XCTAssertEqual(offsets, [0, 200, 400])
        XCTAssertNil(hub.nextPage)
        XCTAssertFalse(hub.pages.hasMore)
    }
}
