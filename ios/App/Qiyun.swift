import SwiftUI
import PhotosUI
import VisionKit
import Vision
import AVFoundation

extension Color {
    static let paper = Color("Paper")
    static let pine = Color(red: 36/255, green: 105/255, blue: 113/255)
    static let ink = Color(red: 32/255, green: 62/255, blue: 66/255)
    static let mist = Color(red: 220/255, green: 236/255, blue: 234/255)
    static let sun = Color(red: 242/255, green: 170/255, blue: 118/255)
}

struct Touch: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduced
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(configuration.isPressed ? 0.72 : 1)
            .scaleEffect(configuration.isPressed && !reduced ? 0.97 : 1)
            .animation(reduced ? nil : .easeOut(duration: 0.14), value: configuration.isPressed)
    }
}
extension View {
    func panel() -> some View {
        background(.white.opacity(0.82), in: RoundedRectangle(cornerRadius: 22))
            .overlay(RoundedRectangle(cornerRadius: 22).stroke(.black.opacity(0.05)).allowsHitTesting(false))
    }
    func primaryAction() -> some View {
        font(.headline).foregroundStyle(.white).frame(maxWidth: .infinity).frame(minHeight: 50)
            .background(Color.pine, in: RoundedRectangle(cornerRadius: 15))
    }
    func bubble() -> some View {
        font(.system(size: 18, weight: .medium)).frame(width: 44, height: 44)
            .background(.ultraThinMaterial, in: Circle()).overlay(Circle().stroke(.white.opacity(0.8)))
    }
    func problem(_ message: Binding<String?>) -> some View {
        alert(L("栖云", "Qiyun"), isPresented: Binding(get: { message.wrappedValue != nil },
                set: { if !$0 { message.wrappedValue = nil } })) {
            Button(L("好", "OK"), role: .cancel) {}
        } message: { Text(message.wrappedValue ?? "") }
    }
}

@main struct QiyunApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate
    @StateObject private var session = Session()
    var body: some Scene {
        WindowGroup { Root().environmentObject(session) }
    }
}

@MainActor final class Session: ObservableObject {
    @Published var account = Account.load()
    func enter(_ user: Account) throws {
        try user.save()
        account = user
    }
}

struct Root: View {
    @EnvironmentObject var session: Session
    @AppStorage("language") var language = Locale.preferredLanguages.first?.hasPrefix("zh") == true ? "zh" : "en"
    var body: some View {
        Group {
            if let account = session.account { Shell(account: account).id(account.scope) }
            else { Login() }
        }
        .environment(\.locale, Locale(identifier: language == "zh" ? "zh_CN" : "en_US"))
        .tint(.pine).foregroundStyle(Color.ink).preferredColorScheme(.light)
    }
}

struct LanguageSwitch: View {
    @AppStorage("language") var language = Locale.preferredLanguages.first?.hasPrefix("zh") == true ? "zh" : "en"
    var body: some View {
        Button(language == "zh" ? "English" : "简体中文") { language = language == "zh" ? "en" : "zh" }
    }
}

struct Login: View {
    @EnvironmentObject var session: Session
    @AppStorage("address") var address = ""
    @State private var user = ""
    @State private var pass = ""
    @State private var visible = false
    @State private var busy = false
    @State private var error: String?
    @State private var scanner = false
    @State private var picked: PhotosPickerItem?
    @State private var showPicker = false
    @State private var online = false
    @State private var pendingCode: String?

    var body: some View {
        GeometryReader { size in
            let wide = UIDevice.current.userInterfaceIdiom == .pad && size.size.width >= 850
            let arrangement = wide ? AnyLayout(HStackLayout(spacing: 64)) : AnyLayout(VStackLayout(spacing: 20))
            ScrollView {
                arrangement {
                    Image("Mark").resizable().scaledToFit().frame(height: wide ? 246 : min(size.size.height * 0.26, 198))
                        .shadow(color: Color.pine.opacity(0.15), radius: 30, x: -18, y: 16)
                        .background(Circle().fill(Color.sun.opacity(0.2)).blur(radius: 35).offset(x: 35, y: -20))
                        .accessibilityLabel(L("栖云", "Qiyun"))
                    VStack(spacing: 20) {
                        serverBar
                        VStack(spacing: 0) {
                            TextField(L("账号", "Username"), text: $user).textContentType(.username).frame(height: 56)
                            Divider()
                            HStack {
                                Group {
                                    if visible { TextField(L("密码", "Password"), text: $pass) }
                                    else { SecureField(L("密码", "Password"), text: $pass) }
                                }.textContentType(.password)
                                Button { visible.toggle() } label: {
                                    Image(systemName: visible ? "eye.slash" : "eye").frame(width: 44, height: 44)
                                }.accessibilityLabel(L("显示或隐藏密码", "Toggle password visibility"))
                            }.frame(height: 56)
                        }.padding(.horizontal, 17).panel().shadow(color: .brown.opacity(0.08), radius: 8, y: 5)
                        Button { connect() } label: {
                            Group {
                                if busy { ProgressView().tint(.white) }
                                else { Text(L("登录", "Sign in")) }
                            }.primaryAction()
                        }.buttonStyle(Touch())
                        HStack {
                            Text(L("远程连接请使用 HTTPS", "Use HTTPS for remote access")).foregroundStyle(.secondary)
                            Spacer()
                            LanguageSwitch()
                        }.font(.footnote).padding(.top, wide ? 8 : 24)
                    }.frame(maxWidth: 410)
                }
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .padding(.horizontal, size.size.width < 370 ? 16 : 30).padding(.vertical, 32)
                .frame(maxWidth: .infinity, minHeight: size.size.height)
                .disabled(busy)
            }.scrollDismissesKeyboard(.interactively)
        }.background(Color.paper.ignoresSafeArea())
        .sheet(isPresented: $scanner, onDismiss: {
            if let pendingCode { self.pendingCode = nil; scan(pendingCode) }
        }) {
            Scanner { pendingCode = $0; scanner = false }
        }
        .photosPicker(isPresented: $showPicker, selection: $picked, matching: .images)
        .onChange(of: picked) { _, item in
            guard let item else { return }
            Task {
                defer { picked = nil }
                do { scan(try await Self.read(item)) } catch { self.error = error.localizedDescription }
            }
        }.problem($error)
    }
    var serverBar: some View {
        HStack(spacing: 4) {
            Button { connect(check: true) } label: {
                Circle().fill(online ? Color.green : Color.pine.opacity(0.45)).frame(width: 11, height: 11)
                    .frame(width: 38, height: 44)
            }.accessibilityLabel(L("测试连接", "Test connection"))
            TextField(L("服务器地址", "Server address"), text: $address)
                .keyboardType(.URL).font(.subheadline.monospacedDigit()).onChange(of: address) { online = false }
            Divider().frame(height: 20)
            Menu {
                Button(L("相机扫码", "Scan with camera"), systemImage: "camera") {
                    Task {
                        guard DataScannerViewController.isSupported,
                              await AVCaptureDevice.requestAccess(for: .video),
                              DataScannerViewController.isAvailable else {
                            error = L("相机不可用，请从照片中选择登录码", "Camera unavailable. Choose a QR image."); return
                        }
                        scanner = true
                    }
                }
                Button(L("从相册选择二维码", "Choose QR image"), systemImage: "photo") { showPicker = true }
            } label: { Image(systemName: "qrcode.viewfinder").font(.title2).frame(width: 44, height: 44) }
            .accessibilityLabel(L("扫码登录", "Scan to sign in"))
        }.frame(maxWidth: 295).padding(.horizontal, 6).background(.brown.opacity(0.08), in: Capsule())
    }

    nonisolated static func read(_ item: PhotosPickerItem) async throws -> String {
        if let data = try await item.loadTransferable(type: Data.self) {
            let qr = VNDetectBarcodesRequest()
            qr.symbologies = [.qr]
            try VNImageRequestHandler(data: data, options: [:]).perform([qr])
            if let value = qr.results?.first?.payloadStringValue { return value }
        }
        throw Problem(L("未找到二维码", "No QR code found"))
    }
    func scan(_ raw: String) {
        do {
            let (server, code) = try Account.pairing(raw)
            address = server.absoluteString
            user = ""; pass = ""
            connect(code: code)
        } catch { self.error = error.localizedDescription }
    }
    func connect(check: Bool = false, code: String? = nil) {
        guard !busy else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let url = try Account.address(address)
                if check {
                    let (_, response) = try await Cloud.session.data(from: url)
                    try Cloud.validate(response)
                    online = true
                    return
                }
                if code == nil && (user.isEmpty || pass.isEmpty) {
                    throw Problem(L("请输入账号和密码", "Enter your username and password"))
                }
                let account = try await Cloud.login(base: url, name: user, password: pass, code: code)
                try session.enter(account)
            } catch { online = false; self.error = error.localizedDescription }
        }
    }
}

struct Scanner: UIViewControllerRepresentable {
    let onCode: (String) -> Void
    func makeCoordinator() -> Reader { Reader(onCode) }
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])])
        scanner.delegate = context.coordinator
        try? scanner.startScanning()
        return scanner
    }
    func updateUIViewController(_ vc: DataScannerViewController, context: Context) {}
    final class Reader: NSObject, DataScannerViewControllerDelegate {
        var receive: ((String) -> Void)?
        init(_ receive: @escaping (String) -> Void) { self.receive = receive }
        func dataScanner(_ scanner: DataScannerViewController, didAdd addedItems: [RecognizedItem],
                         allItems: [RecognizedItem]) {
            for case let .barcode(code) in addedItems {
                if let text = code.payloadStringValue { receive?(text); receive = nil; scanner.stopScanning() }
            }
        }
    }
}
