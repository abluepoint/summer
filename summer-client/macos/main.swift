import AppKit
import ServiceManagement
import UniformTypeIdentifiers

// The menu only owns processes it started. A stand-alone bridge keeps its own lifecycle.
final class SummerMenu: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private let preferences = UserDefaults.standard
    private let binary = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/summer-client")
    private let logFolder = FileManager.default.homeDirectoryForCurrentUser
        .appendingPathComponent("Library/Logs/abluepoint/summer-client", isDirectory: true)
    private var status: NSStatusItem!
    private var tasks = [String: Process]()
    private var result = "尚未同步"

    func applicationDidFinishLaunching(_ notification: Notification) {
        status = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        status.button?.image = NSImage(systemSymbolName: "arrow.triangle.2.circlepath", accessibilityDescription: "Summer 客户端")
        let menu = NSMenu()
        menu.delegate = self
        status.menu = menu
        if preferences.bool(forKey: "watchEnabled") { start("watch") }
        if preferences.bool(forKey: "filesEnabled") { start("files") }
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        menu.removeAllItems()
        func add(_ title: String, _ action: Selector? = nil, enabled: Bool = true, checked: Bool = false) {
            let item = NSMenuItem(title: title, action: enabled ? action : nil, keyEquivalent: "")
            item.target = self
            if checked { item.state = .on }
            menu.addItem(item)
        }
        let busy = tasks["sync"] != nil || tasks["plan"] != nil
        let idle = !busy && tasks["watch"] == nil
        let selected = preferences.string(forKey: "syncConfig")
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
        add("Summer Client  \(version)")
        add(busy ? "正在处理…" : result)
        menu.addItem(.separator())
        add(selected == nil ? "选择同步配置…" : "更换同步配置…", #selector(selectSync), enabled: idle)
        if let selected { add(URL(fileURLWithPath: selected).lastPathComponent) }
        add("预览变更", #selector(plan), enabled: selected != nil && idle)
        add("立即同步", #selector(sync), enabled: selected != nil && idle)
        add("持续同步", #selector(watch), enabled: selected != nil && !busy, checked: tasks["watch"] != nil)
        menu.addItem(.separator())
        add("选择项目文件授权配置…", #selector(selectFiles), enabled: tasks["files"] == nil)
        add("提供项目文件访问", #selector(files), enabled: preferences.string(forKey: "filesConfig") != nil, checked: tasks["files"] != nil)
        menu.addItem(.separator())
        add("打开日志", #selector(logs))
        add("登录时打开", #selector(login), checked: SMAppService.mainApp.status == .enabled)
        add("退出 Summer Client", #selector(quit))
    }

    private func message(_ title: String, _ detail: String) {
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = detail
        NSApp.activate(ignoringOtherApps: true)
        alert.runModal()
    }

    private func choose(_ key: String) {
        let picker = NSOpenPanel()
        picker.allowedContentTypes = [.json]
        picker.message = "选择已填写的私有配置。密钥文件和配置文件应保存在项目目录之外。"
        NSApp.activate(ignoringOtherApps: true)
        if picker.runModal() == .OK, let path = picker.url?.path {
            preferences.set(path, forKey: key)
            preferences.set(false, forKey: key == "filesConfig" ? "filesEnabled" : "watchEnabled")
            result = "配置已选择"
        }
    }

    private func start(_ action: String) {
        let key = action == "files" ? "filesConfig" : "syncConfig"
        guard tasks[action] == nil, let config = preferences.string(forKey: key) else { return }
        let process = Process()
        process.executableURL = binary
        process.arguments = [action, config]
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
    @objc func login() {
        do {
            if SMAppService.mainApp.status == .enabled { try SMAppService.mainApp.unregister() }
            else { try SMAppService.mainApp.register() }
            if SMAppService.mainApp.status == .requiresApproval { SMAppService.openSystemSettingsLoginItems() }
        } catch { message("无法更改登录设置", error.localizedDescription) }
    }
    @objc func quit() { NSApp.terminate(nil) }
    func applicationWillTerminate(_ notification: Notification) {
        for process in tasks.values where process.isRunning { process.terminate() }
    }
}

let app = NSApplication.shared
let delegate = SummerMenu()
app.setActivationPolicy(.accessory)
app.delegate = delegate
if CommandLine.arguments.contains("--check-menu") {
    let menu = NSMenu()
    delegate.menuNeedsUpdate(menu)
    precondition(menu.items.contains { $0.title == "预览变更" } && menu.items.contains { $0.title == "提供项目文件访问" })
    print("Summer Client menu OK")
} else {
    app.run()
}
