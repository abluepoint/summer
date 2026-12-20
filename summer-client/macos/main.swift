import AppKit
import CryptoKit
import ServiceManagement
import UniformTypeIdentifiers

// The menu only owns processes it started. A stand-alone bridge keeps its own lifecycle.
final class SummerMenu: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private let connections = Connections()
    private var connectionsOnly = CommandLine.arguments.contains("--connections-only")

    private let preferences = UserDefaults.standard
    private let binary = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/summer-client")
    private lazy var account = Account(binary: binary)
    private let logFolder = FileManager.default.homeDirectoryForCurrentUser
        .appendingPathComponent("Library/Logs/abluepoint/summer-client", isDirectory: true)
    private var status: NSStatusItem!
    private var tasks = [String: Process]()
    private var result = "尚未同步"

    func applicationDidFinishLaunching(_ notification: Notification) {
        if let identifier = Bundle.main.bundleIdentifier {
            let others = NSRunningApplication.runningApplications(withBundleIdentifier: identifier)
            connectionsOnly = connectionsOnly || others.contains {
                !$0.isTerminated && $0.processIdentifier != ProcessInfo.processInfo.processIdentifier
            }
        }
        status = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        status.button?.image = NSImage(systemSymbolName: "arrow.triangle.2.circlepath", accessibilityDescription: "Summer 客户端")
        let menu = NSMenu()
        menu.delegate = self
        status.menu = menu
        connections.account = account
        connections.canManageAccount = { [weak self] in
            guard let self else {return false}
            return self.tasks["watch"] == nil && self.tasks["sync"] == nil && self.tasks["plan"] == nil
        }
        account.didChange = { [weak self, weak menu] in
            guard let self, let menu else { return }
            self.connections.accountChanged()
            self.status.button?.toolTip = self.account.snapshot?.username.map { "Summer · " + $0 } ?? "Summer Client"
            self.menuNeedsUpdate(menu)
        }
        account.refresh()
        if connectionsOnly {
            status.button?.image = NSImage(systemSymbolName: "network", accessibilityDescription: "Summer 连接管理")
            connections.show("runtime")
            return
        }
        connections.refresh()
        if preferences.bool(forKey: "watchEnabled") { start("watch") }
        if preferences.bool(forKey: "filesEnabled") { start("files") }
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        connections.show(connections.kind)
        return true
    }

    func menuWillOpen(_ menu: NSMenu) {
        connections.refresh(force:false)
        account.refresh()
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        render(menu, user: account.snapshot?.username, server: account.snapshot?.server ?? account.server)
    }

    func render(_ menu: NSMenu, user: String?, server: String?) {
        menu.removeAllItems()
        func add(_ title: String, _ action: Selector? = nil, enabled: Bool = true, checked: Bool = false, target: AnyObject? = nil) {
            let item = NSMenuItem(title: title, action: enabled ? action : nil, keyEquivalent: "")
            item.target = target ?? self
            if checked { item.state = .on }
            menu.addItem(item)
        }
        let busy = account.busy || tasks["sync"] != nil || tasks["plan"] != nil
        let idle = !busy && tasks["watch"] == nil
        let selected = preferences.string(forKey: "syncConfig")
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
        add("Summer Client  \(version)")
        if let user { add(account.failed ? "上次登录：\(user)" : "当前用户：\(user)") }
        if let server { add("服务地址：\(server)/api/v1") }
        if account.failed { add("登录状态暂时无法刷新") }
        if let progress = account.progress {
            add(progress)
            if progress == "等待浏览器授权…" { add("取消登录", #selector(Account.cancel), target: account) }
        } else if user != nil {
            add("切换账号…", #selector(Account.switchAccount), enabled: idle, target: account)
            add("退出登录", #selector(Account.signOut), enabled: idle, target: account)
        } else {
            add("登录 Summer…", #selector(Account.signIn), enabled: idle, target: account)
        }
        if user != nil && account.snapshot?.connections != true {
            add("授权自动配置…", #selector(Account.signIn), enabled:idle, target:account)
        }
        if tasks["watch"] != nil { add("切换或退出前请先停止持续同步") }
        menu.addItem(.separator())
        connections.render(menu)
        menu.addItem(.separator())
        if connectionsOnly {
            add("退出连接管理", #selector(quit))
            return
        }
        add(selected == nil ? "选择同步配置…" : "更换同步配置…", #selector(selectSync), enabled: idle)
        if let selected {
            add(preferences.string(forKey: "syncLabel") ?? URL(fileURLWithPath: selected).lastPathComponent)
        }
        if selected != nil { add(busy && !account.busy ? "正在处理…" : result) }
        add("预览变更", #selector(plan), enabled: selected != nil && idle)
        add("立即同步", #selector(sync), enabled: selected != nil && idle)
        add("持续同步", #selector(watch), enabled: selected != nil && !busy, checked: tasks["watch"] != nil)
        menu.addItem(.separator())
        if preferences.string(forKey: "filesConfig") != nil {
            add("更换独立文件代理配置…", #selector(selectFiles), enabled: tasks["files"] == nil)
            add("启动独立文件代理", #selector(files), checked: tasks["files"] != nil)
            menu.addItem(.separator())
        }
        add("打开日志", #selector(logs))
        add("登录 Mac 时打开", #selector(startAtLogin), checked: SMAppService.mainApp.status == .enabled)
        add("退出 Summer Client", #selector(quit))
    }

    private func message(_ title: String, _ detail: String) {
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = detail
        NSApp.activate(ignoringOtherApps: true)
        alert.runModal()
    }

    // Import only credentials-free templates from Downloads. External token files
    // and manually prepared private profiles remain at the user's chosen path.
    private func importSync(_ url: URL) throws -> URL {
        let data = try Data(contentsOf: url)
        guard data.count <= 1_048_576, let values = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let server = values["server"] as? String, let project = values["projectId"] as? String,
              let folder = values["repositoryDirectory"] as? String, let local = values["localDirectory"] as? String,
              let mode = values["mode"] as? String else { throw CocoaError(.fileReadCorruptFile) }
        let alert = NSAlert()
        alert.messageText = "确认同步配置"
        alert.informativeText = "\(server)\n\(local)\n→ /\(folder)\n模式 · \(mode)"
        alert.addButton(withTitle: "选择")
        alert.addButton(withTitle: "取消")
        guard alert.runModal() == .alertFirstButtonReturn else { throw CocoaError(.userCancelled) }
        let fm = FileManager.default
        let sourceMode = try fm.attributesOfItem(atPath: url.path)[.posixPermissions] as? Int
        let parentMode = try fm.attributesOfItem(atPath: url.deletingLastPathComponent().path)[.posixPermissions] as? Int
        if (values["tokenFile"] == nil || values["tokenFile"] as? String == "/path/to/private/access-token")
                && (sourceMode != 0o600 || parentMode != 0o700) {
            let destination = fm.homeDirectoryForCurrentUser
                .appendingPathComponent("Library/Application Support/abluepoint/summer-client/profiles")
                .appendingPathComponent(SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined())
            try fm.createDirectory(at: destination, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            let target = destination.appendingPathComponent("sync.json")
            if !fm.fileExists(atPath: target.path) {
                try data.write(to: target, options: .withoutOverwriting)
                try fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: target.path)
            }
            guard try Data(contentsOf: target) == data else { throw CocoaError(.fileWriteFileExists) }
            preferences.set("\(server) · /\(folder)", forKey: "syncLabel")
            return target
        }
        preferences.set("\(server) · \(folder.isEmpty ? project : folder)", forKey: "syncLabel")
        return url
    }

    @discardableResult private func choose(_ key: String) -> Bool {
        let picker = NSOpenPanel()
        picker.allowedContentTypes = [.json]
        picker.message = key == "syncConfig" ? "选择项目文件面板下载的同步配置" : "选择已有的项目文件授权配置"
        NSApp.activate(ignoringOtherApps: true)
        guard picker.runModal() == .OK, let selection = picker.url else { return false }
        do {
            let chosen = key == "syncConfig" ? try importSync(selection) : selection
            preferences.set(chosen.path, forKey: key)
            preferences.set(false, forKey: key == "filesConfig" ? "filesEnabled" : "watchEnabled")
            result = "配置已选择"
            return true
        } catch CocoaError.userCancelled { return false }
        catch { message("配置无效", error.localizedDescription); return false }
    }

    private func start(_ action: String) {
        let key = action == "files" ? "filesConfig" : "syncConfig"
        guard tasks[action] == nil, let config = preferences.string(forKey: key) else { return }
        let process = Process()
        process.executableURL = binary
        process.arguments = [action, config]
        if action != "files" {
            var environment = ProcessInfo.processInfo.environment
            environment["SUMMER_CLIENT_ACCOUNT_SERVER"] = account.snapshot?.server ?? account.server ?? ""
            process.environment = environment
        }
        let log = logFolder.appendingPathComponent(action + ".log")
        do {
            try FileManager.default.createDirectory(at: logFolder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            let fd = open(log.path, O_WRONLY | O_CREAT | O_NOFOLLOW | O_TRUNC, 0o600)
            guard fd >= 0 else { throw CocoaError(.fileWriteNoPermission) }
            let output = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
            process.standardOutput = output
            process.standardError = output
            process.terminationHandler = { [weak self] completed in
                DispatchQueue.main.async {
                    guard let self, self.tasks[action] === completed else { return }
                    self.tasks.removeValue(forKey: action)
                    self.preferences.set(false, forKey: action + "Enabled")
                    let ok = completed.terminationStatus == 0
                    self.result = ok ? "处理完成" : "已停止，请查看日志"
                    if action != "files" { self.account.refresh(force: true) }
                    if action == "plan" || action == "sync" || !ok {
                        let lines = (try? String(contentsOf: log, encoding: .utf8)) ?? ""
                        self.message(self.result, String(lines.suffix(1400)))
                    }
                }
            }
            try process.run()
            tasks[action] = process
            if action == "watch" || action == "files" {
                preferences.set(true, forKey: action + "Enabled")
                result = action == "watch" ? "正在监听文件变化" : "文件代理已启动"
            }
        } catch { message("启动失败", error.localizedDescription) }
    }

    private func toggle(_ action: String) {
        guard let running = tasks.removeValue(forKey: action) else { start(action); return }
        preferences.set(false, forKey: action + "Enabled")
        if running.isRunning { running.terminate() }
        result = "已停止"
    }

    @objc func selectSync() { choose("syncConfig") }
    @objc func selectFiles() { choose("filesConfig") }
    @objc func plan() { start("plan") }
    @objc func sync() { start("sync") }
    @objc func watch() { toggle("watch") }
    @objc func files() { toggle("files") }
    @objc func logs() { NSWorkspace.shared.open(logFolder) }
    @objc func startAtLogin() {
        do {
            if SMAppService.mainApp.status == .enabled { try SMAppService.mainApp.unregister() }
            else { try SMAppService.mainApp.register() }
            if SMAppService.mainApp.status == .requiresApproval { SMAppService.openSystemSettingsLoginItems() }
        } catch { message("无法更改登录设置", error.localizedDescription) }
    }
    @objc func quit() { NSApp.terminate(nil) }
    func applicationWillTerminate(_ notification: Notification) {
        account.cancel()
        connections.stop()
        for process in tasks.values where process.isRunning { process.terminate() }
    }
}

let app = NSApplication.shared
let delegate = SummerMenu()
app.setActivationPolicy(.accessory)
app.delegate = delegate
if CommandLine.arguments.contains("--check-connections") {
    if !Connections().checkConnections() { exit(1) }
} else if CommandLine.arguments.contains("--check-menu") {
    let menu = NSMenu()
    delegate.render(menu, user: nil, server: nil)
    precondition(menu.items.contains { $0.title == "预览变更" })
    let hasFileAgent = UserDefaults.standard.string(forKey: "filesConfig") != nil
    for title in ["更换独立文件代理配置…", "启动独立文件代理"] {
        precondition(menu.items.contains { $0.title == title && $0.action != nil } == hasFileAgent)
    }
    for title in ["运行时连接", "网络连接"] {
        precondition(menu.items.contains { $0.title == title && $0.submenu?.items.last?.title == "管理连接配置…" })
    }
    precondition(menu.items.contains { $0.title == "登录 Summer…" && $0.action != nil })
    precondition(!menu.items.contains { $0.title == "退出登录" })
    delegate.render(menu, user: "alice", server: "https://summer.example")
    for title in ["当前用户：alice", "服务地址：https://summer.example/api/v1", "切换账号…", "退出登录", "退出 Summer Client"] {
        precondition(menu.items.contains { $0.title == title })
    }
    precondition(!menu.items.contains { $0.title == "登录 Summer…" })
    print("Summer Client menu OK")
} else {
    app.run()
}
