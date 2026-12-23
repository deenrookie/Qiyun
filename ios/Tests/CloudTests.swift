import SwiftUI
import XCTest
@testable import Qiyun

final class ProtocolTests: XCTestCase {
    func testOriginPolicy() throws {
        XCTAssertEqual(try Account.address("192.168.1.3").absoluteString, "http://192.168.1.3:8787")
        XCTAssertEqual(try Account.address("home.local:18787").port, 18787)
        XCTAssertEqual(try Account.address("https://cloud.example.org/").scheme, "https")
        for invalid in ["http://example.org", "https://a@b", "10.0.0.1:0", "192.168.1.1/#x",
                        "http://172.32.0.1", "http://10.0.0.1.example.org", "https://a/other", "://"] {
            XCTAssertThrowsError(try Account.address(invalid))
        }
    }
    func testPairing() throws {
        let code = String(repeating: "a", count: 64)
        let good = "QY1|http://192.168.1.2:8787|" + code
        XCTAssertEqual(try Account.pairing(good).1, code)
        XCTAssertThrowsError(try Account.pairing(good + "|"))
        XCTAssertThrowsError(try Account.pairing("QY1|http://public.example.org|" + code))
        XCTAssertThrowsError(try Account.pairing("QY1|https://home.example.org|short"))
    }
    @MainActor func testPhotoPreparationStartsImmediatelyAndCancels() async throws {
        let base = try XCTUnwrap(URL(string: "http://127.0.0.1:19482"))
        let cloud = Cloud(account: Account(base: base, name: UUID().uuidString, token: "test"))
        let backup = Backup(cloud)
        defer {
            backup.disconnect()
            try? FileManager.default.removeItem(at: backup.root)
        }
        let photos = (0..<9000).map {
            Item(id: "mock-\($0)", name: "camera.jpg", kind: "image", size: 1, shot: 0,
                 mine: true, hash: nil, star: false, local: true)
        }
        backup.preparePhotos(photos)
        let meter = try XCTUnwrap(backup.preparation)
        XCTAssertTrue(backup.showsStatus)
        XCTAssertEqual(meter.total, 9000)
        XCTAssertEqual(meter.read, 0)
        backup.preparePhotos(photos)
        XCTAssertTrue(meter === backup.preparation)
        backup.cancelPreparation()
        for _ in 0..<200 {
            if backup.preparation == nil { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertNil(backup.preparation)
        XCTAssertNil(backup.failure)
        XCTAssertTrue(backup.pending.isEmpty)
        XCTAssertFalse(backup.running)
        XCTAssertFalse(backup.showsStatus)
    }

    func testQueueIsolation() throws {
        let base = try Account.address("10.0.0.1")
        let a = Account(base: base, name: "a", token: "test")
        XCTAssertNotEqual(a.scope, Account(base: base, name: "b", token: "test").scope)
        let file = Pending(asset: "photo", name: "test.jpg", modified: 1)
        var book = ReceiptBook()
        book.pending = [file]
        book.paused = true
        let restored = try JSONDecoder().decode(ReceiptBook.self, from: JSONEncoder().encode(book))
        XCTAssertTrue(restored.paused)
        XCTAssertEqual(restored.pending.first?.id, file.id)
    }
}

// The runner supplies a temporary test subclass and a disposable password.
// Local Xcode builds never assume a service exists on the developer's machine.
class CloudTests: XCTestCase {
    @MainActor func roundTrip(_ password: String) async throws {
        let origin = try XCTUnwrap(URL(string: "http://127.0.0.1:19482"))
        let account = try await Cloud.login(base: origin, name: "ios_test", password: password)
        let cloud = Cloud(account: account)
        let capacity: Capacity = try await cloud.call("me")
        XCTAssertEqual(capacity.profile, "router")
        let job = Pending(asset: nil, name: "栖云.jpg", modified: 1710806400)
        let file = job.file(in: URL.temporaryDirectory)
        let fixture = try XCTUnwrap(Bundle(for: CloudTests.self).url(forResource: "cover", withExtension: "jpg"))
        let data = try Data(contentsOf: fixture)
        try data.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let info = try fingerprint(file)
        let start = try await cloud.begin(job, info)
        var req = cloud.request("chunk/" + start.id)
        req.httpMethod = "PUT"
        req.url = req.url?.appending(queryItems: [URLQueryItem(name: "offset", value: "0")])
        let (_, response) = try await Cloud.session.upload(for: req, from: Data(data.prefix(127)))
        try Cloud.validate(response)
        let resume = try await cloud.begin(job, info)
        XCTAssertEqual(resume.offset, 127)
        try await cloud.upload(job, file: file, info: info) { _ in }
        let duplicate = try await cloud.begin(job, info)
        XCTAssertTrue(duplicate.done)
        let page = try await cloud.list(Query())
        XCTAssertEqual(page.total, 1)
        let item = try XCTUnwrap(page.items.first)
        XCTAssertEqual(item.name, job.name)
        let original = try await cloud.download(item)
        XCTAssertEqual(try Data(contentsOf: original), data)
        let hashes = try await cloud.hashes()
        XCTAssertTrue(hashes.contains(info.hash))
        try await cloud.change("favorite", ["ids": [item.id], "on": true])
        let starred = try await cloud.list(Query(mode: "star"))
        XCTAssertEqual(starred.total, 1)
        let index: CalendarIndex = try await cloud.call("calendar")
        XCTAssertEqual(index.months.first?.count, 1)
        let album = try await cloud.change("newAlbum", ["name": "Summer"])
        try await cloud.change("collect", ["ids": [item.id], "id": try XCTUnwrap(album.id)])
        let summary: Albums = try await cloud.call("summary")
        XCTAssertEqual(summary.albums.first?.total, 1)
        let devices: [Device] = try await cloud.call("sessions")
        XCTAssertTrue(devices.contains(where: \.current))
        try await previews(account)
        try await cloud.change("discard", ["ids": [item.id]])
        let trash = try await cloud.list(Query(mode: "trash"))
        XCTAssertEqual(trash.total, 1)
        try await cloud.change("restore", ["id": item.id])
        XCTAssertEqual(capacity.batchV1, true)
        let second = Pending(asset: nil, name: "第二张.jpg", modified: job.modified)
        let batch = [job, second].map { SmallOriginal(job: $0, file: file, info: info) }
        _ = try await cloud.uploadBatch(batch, in: URL.temporaryDirectory)
        _ = try await cloud.uploadBatch(batch, in: URL.temporaryDirectory)
        let after = try await cloud.list(Query())
        XCTAssertEqual(after.total, 2)
        let legacy = try await cloud.hashes(compact: false)
        let compact = try await cloud.hashes(compact: true)
        XCTAssertEqual(legacy, compact)

        XCTAssertEqual(capacity.batchLiveV1, true)
        let still = Pending(asset: "live", name: "live.jpg", modified: job.modified)
        let motion = Pending(asset: "live", name: "clip.MOV", modified: job.modified, paired: true)
        let video = motion.file(in: URL.temporaryDirectory)
        try Data("paired video fixture".utf8).write(to: video)
        defer { try? FileManager.default.removeItem(at: video) }
        let pair = [SmallOriginal(job: still, file: file, info: info),
                    SmallOriginal(job: motion, file: video, info: try fingerprint(video))]
        _ = try await cloud.uploadBatch(pair, in: URL.temporaryDirectory)
        let timeline = try await cloud.list(Query())
        let photo = try XCTUnwrap(timeline.items.first { $0.name == still.name })
        let clip = try XCTUnwrap(timeline.items.first { $0.name == motion.name })
        XCTAssertEqual(photo.motionId, clip.id)
        try await cloud.change("logout")
    }

    @MainActor func previews(_ account: Account) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let session = Session()
        session.account = nil
        let original = UserDefaults.standard.string(forKey: "language")
        UserDefaults.standard.set("zh", forKey: "language")
        defer { UserDefaults.standard.set(original, forKey: "language") }
        let host = UIHostingController(rootView: AnyView(Root().environmentObject(session)))
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        func capture(_ name: String) {
            let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
                window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
            }
            let attachment = XCTAttachment(image: image, quality: .original)
            attachment.name = name
            attachment.lifetime = .keepAlways
            add(attachment)
        }
        try await Task.sleep(for: .seconds(1))
        capture("Login")
        session.account = account
        try await Task.sleep(for: .seconds(2))
        capture("Timeline")
        for (tab, page) in [(1, "Explore"), (2, "Vault")] {
            let view = Shell(account: account, startTab: tab).environmentObject(session)
                .foregroundStyle(Color.ink).tint(.pine).preferredColorScheme(.light)
            host.rootView = AnyView(view.id(tab))
            try await Task.sleep(for: .seconds(1))
            capture(page)
        }
    }
}
