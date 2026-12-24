import Foundation
import Security
import CryptoKit

func L(_ zh: String, _ en: String) -> String {
    let language = UserDefaults.standard.string(forKey: "language") ?? Locale.preferredLanguages.first ?? "zh"
    return language.hasPrefix("zh") ? zh : en
}

struct Problem: LocalizedError {
    let errorDescription: String?
    init(_ message: String) { errorDescription = message }
    static var invalid: Problem { Problem(L("服务响应无效", "Invalid server response")) }
}

struct Account: Codable {
    let base: URL
    let name: String
    let token: String
    var scope: String { SHA256.hash(data: Data((base.absoluteString + "|" + name).utf8)).hex }

    static func address(_ text: String) throws -> URL {
        let raw = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let bare = !raw.contains("://")
        let invalid = Problem(L("请输入家庭网络地址或完整 HTTPS 地址", "Enter a LAN address or a full HTTPS URL"))
        guard !raw.isEmpty, raw.count <= 240, !raw.hasSuffix(":"),
              !raw.contains(where: { "\\%|@?#".contains($0) || $0.isWhitespace }),
              var u = URLComponents(string: bare ? "http://" + raw : raw),
              let host = u.host?.lowercased(), !host.isEmpty, u.user == nil, u.password == nil,
              u.path == "" || u.path == "/", (1...65535).contains(u.port ?? 1) else { throw invalid }
        if u.scheme == "http" {
            let octets = host.components(separatedBy: ".").compactMap { UInt8($0) }
            let lan = octets.count == 4 && octets.map { String($0) }.joined(separator: ".") == host &&
                (octets[0] == 10 || (octets[0] == 172 && (16...31).contains(octets[1])) ||
                 (octets[0] == 192 && octets[1] == 168))
            guard lan || host.hasSuffix(".local") else { throw invalid }
            if bare && u.port == nil { u.port = 8787 }
        } else if u.scheme != "https" { throw invalid }
        u.path = ""
        guard let url = u.url else { throw invalid }
        return url
    }

    static func pairing(_ text: String) throws -> (URL, String) {
        let parts = text.components(separatedBy: "|")
        guard parts.count == 3, parts[0] == "QY1", parts[2].isKey,
              let base = try? address(parts[1]), base.absoluteString == parts[1] else {
            throw Problem(L("请扫描有效的栖云登录码", "Scan a valid Qiyun login code"))
        }
        return (base, parts[2])
    }

    private static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "cn.qiyun.home.ios",
        kSecAttrAccount as String: "active"
    ]
    static func load() -> Account? {
        var q = query
        q[kSecReturnData as String] = true
        var result: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &result) == errSecSuccess,
              let bytes = result as? Data else { return nil }
        return try? JSONDecoder().decode(Account.self, from: bytes)
    }
    static func clear() { SecItemDelete(query as CFDictionary) }
    func save() throws {
        var q = Self.query
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        q[kSecValueData as String] = try JSONEncoder().encode(self)
        Self.clear()
        guard SecItemAdd(q as CFDictionary, nil) == errSecSuccess else {
            throw Problem(L("无法写入钥匙串", "Could not save login to Keychain"))
        }
    }
}

extension Digest {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
}

struct PhotoMeta: Decodable, Hashable { let lat, lon: Double? }
struct Item: Identifiable, Decodable, Hashable {
    let id, name, kind: String
    let size, shot: Int64
    let mine: Bool
    let hash: String?
    var motionId: String? = nil
    var star: Bool
    var meta: PhotoMeta? = nil
    var local = false
    var version: Int64 = 0
    var live = false
    var duration: Double = 0
    var date: Date { Date(timeIntervalSince1970: Double(shot)) }
    var media: Bool { kind == "image" || kind == "video" }
    enum CodingKeys: String, CodingKey { case id, name, kind, size, shot, mine, hash, star, meta, motionId }
}
struct Page: Decodable { let items: [Item]; let total: Int }
struct Capacity: Decodable { let free, used, total: Int64; let profile: String; let batchV1, batchLiveV1: Bool?; let thumbnails: CoverPolicy? }
struct Album: Identifiable, Decodable { let id, name, role: String; let cover: String?; let total: Int }
struct Albums: Decodable { let albums: [Album] }
struct Month: Identifiable, Decodable { let id, key: String; let count: Int }
struct CalendarIndex: Decodable { let months: [Month]; let today: Month? }
struct StoryCard: Identifiable, Decodable { let id, name, cover: String; let photos, days: Int }
struct Memories: Decodable { let stories: [StoryCard] }
struct Reply: Decodable { let id: String? }
struct Device: Identifiable, Decodable { let id: Int; let current: Bool; let name: String }
struct Query: Hashable, Identifiable {
    var mode = "timeline"
    var parent = ""
    var search = ""
    var period = ""
    var title = ""
    var id: Self { self }
}

final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

struct Cloud {
    let account: Account
    static let session = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)
    // A burst of thumbnail downloads must not occupy all the list connections.
    private static let lists: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpMaximumConnectionsPerHost = 2
        config.timeoutIntervalForRequest = 12
        config.timeoutIntervalForResource = 20
        config.urlCache = nil
        return URLSession(configuration: config, delegate: NoRedirect(), delegateQueue: nil)
    }()

    static func login(base: URL, name: String = "", password: String = "", code: String? = nil) async throws -> Account {
        struct Grant: Decodable { let token: String; let name: String? }
        let client = Cloud(account: Account(base: base, name: name, token: ""))
        var args = ["device": "Qiyun iOS"]
        if let code { args["code"] = code }
        else { args["name"] = name; args["password"] = password }
        let grant: Grant = try await client.call(code == nil ? "login" : "pairLogin", args)
        guard grant.token.isKey else { throw Problem.invalid }
        return Account(base: base, name: grant.name ?? name, token: grant.token)
    }

    func request(_ path: String) -> URLRequest {
        var req = URLRequest(url: account.base.appendingPathComponent(path))
        req.setValue("1", forHTTPHeaderField: "X-Qiyun")
        req.setValue(L("zh-CN", "en"), forHTTPHeaderField: "Accept-Language")
        if !account.token.isEmpty { req.setValue("Bearer " + account.token, forHTTPHeaderField: "Authorization") }
        req.httpShouldHandleCookies = false
        req.cachePolicy = .reloadIgnoringLocalCacheData
        return req
    }

    static func validate(_ response: URLResponse, _ data: Data = Data()) throws {
        guard let r = response as? HTTPURLResponse else { throw Problem.invalid }
        if r.statusCode == 401 { throw Problem(L("登录已过期，请退出后重新登录", "Session expired. Sign out and log in again.")) }
        guard (200..<300).contains(r.statusCode) else {
            let body = try? JSONSerialization.jsonObject(with: data) as? [String: String]
            throw Problem(body?["error"] ?? "HTTP \(r.statusCode)")
        }
    }

    func call<T: Decodable>(_ action: String, _ fields: [String: Any] = [:]) async throws -> T {
        var req = request("api")
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        var body = fields
        body["action"] = action
        body["utcMinutes"] = TimeZone.current.secondsFromGMT() / 60
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        body["today"] = formatter.string(from: Date())
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let transport = action == "list" ? Self.lists : Self.session
        let (data, response) = try await transport.data(for: req)
        try Self.validate(response, data)
        return try JSONDecoder().decode(T.self, from: data)
    }

    @discardableResult func change(_ action: String, _ fields: [String: Any] = [:]) async throws -> Reply {
        try await call(action, fields)
    }
    func list(_ q: Query, skip: Int = 0) async throws -> Page {
        try await call("list", ["mode": q.mode, "parent": q.parent, "search": q.search, "period": q.period,
                                "sort": q.mode == "all" ? "name" : "shot", "skip": skip])
    }
    func download(_ item: Item) async throws -> URL {
        guard item.id.isKey else { throw Problem.invalid }
        let (temp, response) = try await Self.session.download(for: request("file/" + item.id))
        try Self.validate(response)
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let name = (item.name as NSString).lastPathComponent
        guard ![".", "..", ""].contains(name) else { throw Problem.invalid }
        let url = folder.appendingPathComponent(name)
        try FileManager.default.moveItem(at: temp, to: url)
        if let hash = item.hash, hash.isKey, try fingerprint(url).hash != hash {
            try? FileManager.default.removeItem(at: url)
            throw Problem(L("下载校验失败", "Download verification failed"))
        }
        return url
    }
}
