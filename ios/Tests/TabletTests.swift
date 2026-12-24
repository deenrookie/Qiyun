import SwiftUI
import XCTest
@testable import Qiyun

final class TabletTests: XCTestCase {
    func testWindowSizes() {
        for width in 320...1600 {
            let layout = LibraryLayout(width: CGFloat(width), tablet: true)
            let counts = [2, 3, 5].map { layout.columns($0) }
            XCTAssertLessThan(counts[0], counts[1])
            XCTAssertLessThan(counts[1], counts[2])
            XCTAssertLessThanOrEqual(layout.poster, layout.content - 2 * layout.gutter)
            XCTAssertGreaterThanOrEqual(layout.content / CGFloat(layout.fileColumns), 320)
        }
        let phone = LibraryLayout(width: 932, tablet: false)
        XCTAssertEqual(phone.sidebar, 0)
        XCTAssertEqual(phone.columns(3), 3)
        XCTAssertEqual(LibraryLayout(width: 420, tablet: true).sidebar, 0)
        XCTAssertEqual(LibraryLayout(width: 834, tablet: true).sidebar, 78)
        XCTAssertEqual(LibraryLayout(width: 1194, tablet: true).sidebar, 224)
    }

    // The bundled night-sky photo has a dark foreground. An empty mint
    // placeholder grid must never pass just because the list has loaded.
    private func showsSamplePhotos(_ image: UIImage) -> Bool {
        guard let cg = image.cgImage else { return false }
        var samples = [UInt8](repeating: 255, count: 32 * 32)
        samples.withUnsafeMutableBytes { bytes in
            let bitmap = CGContext(data: bytes.baseAddress, width: 32, height: 32, bitsPerComponent: 8,
                                   bytesPerRow: 32, space: CGColorSpaceCreateDeviceGray(),
                                   bitmapInfo: CGImageAlphaInfo.none.rawValue)
            bitmap?.draw(cg, in: CGRect(x: 0, y: 0, width: 32, height: 32))
        }
        return samples.filter { $0 < 105 }.count > 100
    }

    @MainActor func testTabletWindow() async throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { return }
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let container = UIViewController()
        window.rootViewController = container
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        let base = try XCTUnwrap(URL(string: "http://127.0.0.1:19482"))
        let cloud = Cloud(account: Account(base: base, name: UUID().uuidString, token: "fixture"))
        let backup = Backup(cloud)
        defer {
            backup.disconnect()
            try? FileManager.default.removeItem(at: backup.root)
        }
        let defaults = UserDefaults.standard
        let original = defaults.string(forKey: "language")
        defaults.set("zh", forKey: "language")
        defer { defaults.set(original, forKey: "language") }
        let sample = try XCTUnwrap(Bundle(for: TabletTests.self).url(forResource: "cover", withExtension: "jpg"))
        let image = try XCTUnwrap(UIImage(contentsOfFile: sample.path))
        var samples = [Item]()
        for n in 0..<80 {
            let day: Int64 = Int64(n / 10)
            let timestamp: Int64 = 1_750_000_000 - day * 86_400
            let favorite = n.isMultiple(of: 9)
            let item = Item(id: "sample-\(n)", name: "sample.jpg", kind: "image", size: 1,
                            shot: timestamp, mine: true, hash: nil, star: favorite)
            samples.append(item)
        }
        let rows: [Item] = samples
        var requests = 0
        let hub = Hub(cloud) { _, _ in
            requests += 1
            return Page(items: rows, total: rows.count)
        }
        for row in rows { hub.cache.setObject(image, forKey: "false-false-\(row.id)-" as NSString) }
        let view = LibraryWindow().environmentObject(hub).environmentObject(backup)
            .environment(\.locale, Locale(identifier: "zh_CN"))
            .foregroundStyle(Color.ink).tint(.pine).preferredColorScheme(.light)
        let host = UIHostingController(rootView: AnyView(view))
        container.addChild(host)
        host.view.frame = CGRect(x: 0, y: 0, width: 834, height: 1100)
        container.view.addSubview(host.view)
        host.didMove(toParent: container)
        for (name, width, height) in [("Portrait", 834, 1100), ("Landscape", 1194, 834), ("Split", 420, 834)] {
            host.view.frame = CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height))
            host.view.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(700))
            let renderer = UIGraphicsImageRenderer(bounds: host.view.bounds)
            var frame: UIImage?
            for _ in 0..<16 {
                let candidate = renderer.image { _ in
                    host.view.drawHierarchy(in: host.view.bounds, afterScreenUpdates: true)
                }
                if showsSamplePhotos(candidate) {
                    frame = candidate
                    break
                }
                try await Task.sleep(for: .milliseconds(300))
            }
            let shot = try XCTUnwrap(frame, "The sample grid did not render in " + name)
            XCTAssertEqual(hub.items.count, rows.count)
            XCTAssertEqual(requests, 1, "Resizing must preserve the loaded grid")
            let attachment: XCTAttachment = XCTAttachment(image: shot, quality: .original)
            attachment.name = "iPad-" + name
            attachment.lifetime = .keepAlways
            add(attachment)
        }
    }
}
