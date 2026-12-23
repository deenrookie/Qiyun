// swiftc -swift-version 5 ios/App/CoverProtocol.swift tests/ios-covers.swift -o /tmp/cover
import Foundation

@main struct CoverTests {
    static func main() throws {
        let lite = CoverPolicy(v: 1, side: 320, client: true, video: true, special: true, preview: false)
        let fast = CoverPolicy(v: 1, side: 420, client: false, video: false, special: false, preview: true)
        for ext in ["jpg","HEIC","MOV","png","avif","MP4"] {
            precondition(lite.wants(ext) && !fast.wants(ext))
        }
        precondition(!lite.wants("doc"))
        let a = String(repeating: "a", count: 64)
        let b = String(repeating: "b", count: 64)
        var batch = CoverFrame()
        precondition(!batch.append(id: "../", hash: b, jpeg: Data([1])))
        precondition(!batch.append(id: a, hash: b, jpeg: Data(count: 98305)))
        for _ in 0..<32 { precondition(batch.append(id: a, hash: b, jpeg: Data(count: 513))) }
        precondition(batch.data.count == 32 * 645 && batch.data[128..<132] == Data([0,0,2,1]))
        precondition(!batch.append(id: a, hash: b, jpeg: Data([1])))
        if CommandLine.arguments.count == 3 {
            let bytes = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
            var frame = CoverFrame()
            precondition(frame.append(id: a, hash: b, jpeg: bytes))
            try frame.data.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
        }
        print("PASS Swift thumbnail policy, limits and network byte order")
    }
}
