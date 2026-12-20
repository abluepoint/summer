import AppKit
import AuthenticationServices

// Keep all credentials in the CLI's Keychain store. Only the service address
// is a preference. The account name is read from the CLI when needed.
final class Account: NSObject, ASWebAuthenticationPresentationContextProviding {
    struct Snapshot: Decodable {
        let server: String
        let username: String?
        let refreshPending: Bool
        let connections: Bool
    }

    private let binary: URL
    private let preferences = UserDefaults.standard
    private var session: ASWebAuthenticationSession?
    private var child: Process?
    private var query: Process?
    private var lastRead = Date.distantPast
    private var cancelled = false
    private var anchor: NSWindow?
    private(set) var snapshot: Snapshot?
    private(set) var progress: String?
    private(set) var failed = false
    var server: String? { preferences.string(forKey: "accountServer") }
    var busy: Bool { child != nil }
    var didChange: (() -> Void)?

    init(binary: URL) {
        self.binary = binary
    }

    // Read only an address to prefill the first login, never the runtime key.
    private func suggestedServer() -> String {
        if let server { return server }
        for key in ["syncConfig", "filesConfig"] {
            if let file = preferences.string(forKey: key),
               let data = try? Data(contentsOf: URL(fileURLWithPath: file)),
               let profile = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let address = profile["server"] as? String, let valid = Self.origin(address) {
                return valid
            }
        }
        return ""
    }

    static func origin(_ input: String) -> String? {
        let clean = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parts = URLComponents(string: clean), let host = parts.host, !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil,
              ["", "/", "/api/v1", "/api/v1/"].contains(parts.path),
              parts.scheme?.lowercased() == "https" ||
                (parts.scheme == "http" && ["127.0.0.1", "[::1]"].contains(host)) else { return nil }
        var origin=parts
        origin.path=""
        return origin.string
    }

    func refresh(force: Bool = false) {
        guard let server, child == nil, query == nil,
              force || Date().timeIntervalSince(lastRead) > 3 else { return }
        let process = Process()
        process.executableURL = binary
        process.arguments = ["auth-status", server, "--json", "--refresh"]
        let output = Pipe()
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        process.terminationHandler = { [weak self] finished in
            let data = output.fileHandleForReading.readDataToEndOfFile()
            let value = try? JSONDecoder().decode(Snapshot.self, from: data)
            DispatchQueue.main.async {
                guard let self, self.query === finished else { return }
                self.query = nil
                self.lastRead = Date()
                let unavailable = value?.refreshPending ?? true
                let changed = self.failed != unavailable || self.snapshot?.username != value?.username
                    || self.snapshot?.server != value?.server || self.snapshot?.connections != value?.connections
                self.failed = unavailable
                if let value {
                    self.snapshot = value
                    if self.server != value.server { self.preferences.set(value.server, forKey: "accountServer") }
                }
                if changed || force { self.didChange?() }
            }
        }
        do {
            try process.run()
            query = process
        } catch { failed = true }
    }

    @objc func signIn() {
        let alert = NSAlert()
        alert.messageText = "登录 Summer"
        alert.informativeText = "允许 Summer Client 按当前账号权限配置运行时和网络客户端。请在系统浏览器中确认。"
        let suggested = suggestedServer()
        let field = NSTextField(string: suggested.isEmpty ? "" : suggested + "/api/v1")
        field.placeholderString = "http://127.0.0.1:8080/api/v1"
        let stack=NSStackView(views:[NSTextField(labelWithString:"服务地址"),field])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing=8
        stack.frame=NSRect(x:0,y:0,width:360,height:56)
        field.widthAnchor.constraint(equalToConstant:360).isActive=true
        alert.accessoryView = stack
        alert.window.initialFirstResponder = field
        alert.addButton(withTitle: "继续")
        alert.addButton(withTitle: "取消")
        NSApp.activate(ignoringOtherApps: true)
        while alert.runModal() == .alertFirstButtonReturn {
            if let address = Self.origin(field.stringValue) {
                start("login", address:address, setup:true)
                return
            }
            alert.informativeText = "请填写服务地址，例如 https://summer.example.com/api/v1。本机可用 http://127.0.0.1:8080/api/v1。"
        }
    }

    @objc func switchAccount() { start("switch-account",setup:true) }
    @objc func signOut() { start("logout") }

    @objc func cancel() {
        cancelled = true
        session?.cancel()
        session = nil
        if let process = child, process.isRunning { process.terminate() }
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        if let window = NSApp.keyWindow ?? NSApp.windows.first(where: { $0.isVisible }) { return window }
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 320, height: 74),
                              styleMask: [.titled], backing: .buffered, defer: false)
        window.title = "切换 Summer 账号"
        let label = NSTextField(labelWithString: "请在浏览器的隐私窗口中登录其他账号。")
        label.setFrameOrigin(NSPoint(x: 24, y: 28))
        window.contentView?.addSubview(label)
        window.center()
        window.makeKeyAndOrderFront(nil)
        anchor = window
        return window
    }

    // A switch must not silently reuse the default browser's active account.
    // The loopback callback still belongs to the CLI, including PKCE/state checks.
    private func privateBrowser(_ url: URL, for process: Process) {
        NSApp.activate(ignoringOtherApps: true)
        let browser = ASWebAuthenticationSession(url: url, callbackURLScheme: nil) { [weak self] _, error in
            DispatchQueue.main.async {
                guard let self, self.child === process, process.isRunning, !self.cancelled else { return }
                if (error as? ASWebAuthenticationSessionError)?.code == .canceledLogin {
                    self.cancel()
                } else {
                    self.manualSwitch(url)
                }
            }
        }
        browser.presentationContextProvider = self
        browser.prefersEphemeralWebBrowserSession = true
        session = browser
        if !browser.start() { manualSwitch(url) }
    }

    private func manualSwitch(_ url: URL) {
        let alert = NSAlert()
        alert.messageText = "在浏览器隐私窗口中登录"
        alert.informativeText = "系统未能打开独立登录窗口。复制一次性地址，在隐私窗口中打开，三分钟内完成登录。"
        alert.addButton(withTitle: "复制地址")
        alert.addButton(withTitle: "取消")
        if alert.runModal() == .alertFirstButtonReturn {
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(url.absoluteString, forType: .string)
        } else { cancel() }
    }

    private func start(_ action: String, address:String?=nil, setup:Bool=false) {
        guard let server=address ?? self.server, child == nil else { return }
        query = nil // discard a pending read for the previous service
        let process = Process()
        let switching = action == "switch-account"
        let signingOut = action == "logout"
        process.executableURL = binary
        process.arguments = [action, server] + (switching ? ["--manual"] : []) + (setup ? ["--connections"] : [])
        let errors = Pipe()
        process.standardError = errors
        process.standardOutput = FileHandle.nullDevice
        if switching {
            let output = Pipe()
            process.standardOutput = output
            output.fileHandleForReading.readabilityHandler = { [weak self, weak process] handle in
                let bytes = handle.availableData
                handle.readabilityHandler = nil
                guard let text = String(data: bytes, encoding: .utf8),
                      let url = URL(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
                      url.path == "/oauth2/authorize" else { return }
                DispatchQueue.main.async {
                    guard let self, let process, self.child === process, !self.cancelled else { return }
                    self.privateBrowser(url, for: process)
                }
            }
        }
        process.terminationHandler = { [weak self] finished in
            let data = errors.fileHandleForReading.readDataToEndOfFile()
            DispatchQueue.main.async {
                guard let self, self.child === finished else { return }
                self.child = nil
                self.session?.cancel()
                self.session = nil
                self.anchor?.orderOut(nil)
                self.anchor = nil
                self.progress = nil
                if finished.terminationStatus == 0 {
                    self.snapshot = nil
                    if !signingOut {self.preferences.set(server,forKey:"accountServer")}
                }
                self.didChange?()
                self.refresh(force: true)
                if !self.cancelled && (finished.terminationStatus != 0 || !data.isEmpty) {
                    let alert = NSAlert()
                    alert.messageText = finished.terminationStatus == 0 ? "已登录，旧授权撤销未确认" :
                        signingOut ? "未能退出登录" : switching ? "未切换账号" : "未完成登录"
                    alert.informativeText = String(decoding: data, as: UTF8.self)
                    NSApp.activate(ignoringOtherApps: true)
                    alert.runModal()
                }
            }
        }
        do {
            cancelled = false
            try process.run()
            child = process
            progress = signingOut ? "正在退出登录…" : "等待浏览器授权…"
            didChange?()
        } catch { NSAlert(error: error).runModal() }
    }
}
