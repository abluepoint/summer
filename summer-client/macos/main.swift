import AppKit
import ServiceManagement

// The menu only owns processes it started. A stand-alone bridge keeps its own lifecycle.
final class SummerMenu: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private let connections = Connections()
    private var connectionsOnly = CommandLine.arguments.contains("--connections-only")

    private let binary = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/summer-client")
    private lazy var account = Account(binary: binary)
    private var status: NSStatusItem!
    func applicationDidFinishLaunching(_ notification: Notification) {
        if let identifier = Bundle.main.bundleIdentifier {
            let others = NSRunningApplication.runningApplications(withBundleIdentifier: identifier)
            connectionsOnly = connectionsOnly || others.contains {
                !$0.isTerminated && $0.processIdentifier != ProcessInfo.processInfo.processIdentifier
            }
        }
        do { try retireDuplicates() } catch { connections.result = "清理旧客户端失败，" + error.localizedDescription }
        status = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        status.button?.image = NSImage(systemSymbolName: "arrow.triangle.2.circlepath", accessibilityDescription: "Summer 客户端")
        let menu = NSMenu()
        menu.delegate = self
        status.menu = menu
        connections.account = account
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
        let idle = !account.busy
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
        menu.addItem(.separator())
        connections.render(menu)
        menu.addItem(.separator())
        if connectionsOnly {
            add("退出连接管理", #selector(quit))
            return
        }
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
    precondition(!menu.items.contains { $0.title.contains("同步") || $0.title.contains("文件代理") })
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
