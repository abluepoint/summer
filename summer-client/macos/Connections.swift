import AppKit
import SwiftUI

struct ProjectGrant: Codable, Equatable {
    var enterprise = "", project = "", root = ""
    var readers: [String] = [], writers: [String] = []
}

struct DynamicGrant: Codable, Equatable {
    var enterprise = "", owner = "", access = "READ", executable = ""
    var home: String?
    var roots: [String] = []
}

struct P2POptions: Codable, Equatable {
    var mode = "auto", keyFile = "", stunServer = ""
}

struct NetworkPeer: Codable, Equatable {
    struct Rule: Codable, Equatable, Identifiable {
        let id = UUID()
        var name = "", protocolName = "tcp", port = ""
        var p2p: P2POptions?
        static func == (lhs: Rule, rhs: Rule) -> Bool {
            lhs.name == rhs.name && lhs.protocolName == rhs.protocolName && lhs.port == rhs.port && lhs.p2p == rhs.p2p
        }
        enum CodingKeys: String, CodingKey {
            case name, protocolName = "protocol", port, p2p
        }
    }
    var remoteUrl = "", purpose = ""
    var rules = [Rule()]
}

struct LocalRules: Codable, Equatable {
    let server, scope: String
    var rules: [NetworkPeer.Rule]
}

struct ConnectionConfig: Codable, Identifiable {
    static let fullAccessWarning = "服务端选择完全访问时，Codex 可使用本机账号的文件和网络权限，操作可超出项目目录，无需逐次批准。"
    var id = "", revision = "", kind = "", name = "", mode = "", port = "", address = ""
    var codex = "", home = "", roots: [String] = [], full = false, upload = "", runtimeId = ""
    var provider = "CODEX_APP_SERVER"
    var isCodex: Bool { provider == "CODEX_APP_SERVER" }
    var codexProjects = false
    var files = false, policy: DynamicGrant?, grants: [ProjectGrant] = []
    var role = "client", listen = "127.0.0.1", cache = true
    var p2p: P2POptions?
    var peer: NetworkPeer?
    var localRules: LocalRules?
    var runtime: Bool { kind == "runtime" }
    var label: String { runtime ? "运行时连接" : (p2p == nil ? "网络连接" : "P2P 访问端") }
    var identity: String { kind + "." + id }
    func paired(with peer: NetworkPeer) -> Self {
        var result = self
        result.mode = "peer"
        result.peer = peer
        result.listen = ""
        result.port = ""
        result.cache = false
        return result
    }
}

struct ConnectionRow: Decodable, Identifiable {
    let config: ConnectionConfig
    let state, error: String
    let running, auto, pending, busy: Bool?
    let log, file, liveName, livePort, liveMode, filesState: String?
    let notes: [String]?
    var targets: [String]? = nil
    var offeredRules: LocalRules? = nil
    var canManageRules: Bool { config.peer != nil || offeredRules != nil || config.localRules != nil }
    var forwardPid: Int? = nil
    var listening: Bool? = nil
    var liveCodexProjects: Bool? = nil
    var liveFullAccess: Bool? = nil
    var viaName: String? = nil
    let cacheTime: Double?
    let pid: Int?

    var liveFiles: Bool? = nil
    var liveAccess: String? = nil
    var liveDefault: String? = nil
    var liveRootCount: Int? = nil
    var liveGrantCount: Int? = nil
    var id: String { file ?? config.identity }
    var active: Bool { running == true }
    var name: String { liveName ?? config.name }
    var detail: String {
        if config.p2p != nil { return "P2P 访问 · 127.0.0.1:" + config.port + " → " + config.address }
        if let peer = config.peer {
            return "主动配对 · " + (URL(string: peer.remoteUrl)?.host ?? "") + " · \(peer.rules.count) 条规则"
        }
        if let group = config.localRules ?? offeredRules {
            return "\(group.server) · \(group.rules.count) 条规则"
        }
        let mode = liveMode ?? config.mode
        let forwarded = viaName != nil || mode == "network"
        let type = !config.runtime ? "网络客户端" : (forwarded ? "TCP 通过网络连接" : (forwardPid == nil ? "TCP 环回监听" : "外部 rathole 转发"))
        let port = livePort ?? config.port
        return type + (viaName.map { " · " + $0 } ?? "") + (port.isEmpty ? "" : " · " + port)
    }
}

struct SetupRequest: Encodable {
    var server = "", user = "", tenant = "", network = "", forward = "", client = ""
    var via = false
}
struct Choice: Decodable, Identifiable {
    let id: String
    let name: String
    let address: String?
}
struct ConnectionRequest: Encodable {
    let version = 1
    var action: String
    var config: ConnectionConfig?
    var secret = ""
    var menuFiles = UserDefaults.standard.string(forKey: "filesConfig")
    var enable = false, confirmed = false
    var setup: SetupRequest?
}
struct ConnectionReply: Decodable {
    let version: Int
    let ok: Bool
    let error, message, codex: String?
    let rows: [ConnectionRow]?
    var tenants: [Choice]?
    var clients: [Choice]?
    var peerServers: [Choice]?
    var canRegister: Bool?
    var forwards: [Choice]?
}

private func invoke(_ request: ConnectionRequest) -> ConnectionReply {
    do {
        let task = Process()
        let input = Pipe()
        let output = Pipe()
        task.executableURL = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/summer-client")
        task.arguments = ["manage"]
        task.standardInput = input
        task.standardOutput = output
        task.standardError = FileHandle.nullDevice
        let data = try JSONEncoder().encode(request)
        try task.run()
        try input.fileHandleForWriting.write(contentsOf: data)
        try input.fileHandleForWriting.close()
        let body = output.fileHandleForReading.readDataToEndOfFile()
        task.waitUntilExit()
        let reply = try JSONDecoder().decode(ConnectionReply.self, from: body)
        guard task.terminationStatus == 0, reply.version == 1 else { throw CocoaError(.fileReadCorruptFile) }
        return reply
    } catch {
        return ConnectionReply(
            version: 1, ok: false, error: "连接管理程序未正常响应，请检查应用包版本。", message: nil, codex: nil, rows: nil)
    }
}

func confirmConnection(_ title: String, detail: String, button: String) -> Bool {
    let alert = NSAlert()
    alert.messageText = title
    if detail.count > 460 || detail.components(separatedBy: "\n").count > 8 {
        let scroll = NSScrollView(frame: NSRect(x: 0, y: 0, width: 460, height: 180))
        scroll.hasVerticalScroller = true
        let text = NSTextView(frame: scroll.contentView.bounds)
        text.isEditable = false
        text.string = detail
        text.font = NSFont.systemFont(ofSize: 12)
        text.autoresizingMask = [.width]
        scroll.documentView = text
        alert.accessoryView = scroll
    } else {
        alert.informativeText = detail
    }
    alert.addButton(withTitle: button)
    alert.addButton(withTitle: "取消").keyEquivalent = "\u{1b}"
    return alert.runModal() == .alertFirstButtonReturn
}

final class Connections: NSObject, ObservableObject, NSWindowDelegate {
    @Published var kind = "runtime"
    @Published var search = ""
    @Published var result = ""
    @Published var rows: [ConnectionRow] = []
    @Published var editing: ConnectionConfig?
    @Published var busy = false
    weak var account: Account?
    var setupIdentity: SetupRequest? {
        guard let a = account, !a.busy, !a.failed, let snapshot = a.snapshot, let name = snapshot.username,
            snapshot.connections
        else { return nil }
        return SetupRequest(server: snapshot.server + "/api/v1", user: name)
    }
    func accountChanged() { objectWillChange.send() }
    func network(forPort port: String) -> ConnectionRow? {
        let matching = rows.filter { !$0.config.runtime && ($0.targets ?? []).contains("127.0.0.1:" + port) }
        return matching.count == 1 ? matching.first : nil
    }
    func sharesPort(_ config: ConnectionConfig) -> Bool {
        !config.port.isEmpty && rows.contains {
            $0.config.runtime && $0.config.id != config.id && $0.livePort == config.port
        }
    }
    var externalForwards: [ConnectionRow] {
        rows.filter { $0.config.runtime && $0.forwardPid != nil && $0.viaName == nil }
    }
    private var codex = ""
    private var window: NSWindow?
    private let queue = DispatchQueue(label: "summer.connections")
    private var manual: [String: Int] = [:]
    private var loading = false
    private var lastRefresh = Date.distantPast

    func request(_ input: ConnectionRequest, then: @escaping (ConnectionReply) -> Void) {
        guard !busy else { return }
        busy = true
        queue.async {
            let reply = invoke(input)
            DispatchQueue.main.async {
                self.busy = false
                then(reply)
            }
        }
    }

    func refresh(force: Bool = true, started: String? = nil) {
        guard !busy, force || (!loading && Date().timeIntervalSince(lastRefresh) > 4) else { return }
        loading = true
        queue.async {
            let reply = invoke(ConnectionRequest(action: "list"))
            DispatchQueue.main.async {
                self.loading = false
                self.lastRefresh = Date()
                if let rows = reply.rows {
                    self.rows = rows
                    for index in self.rows.indices where self.rows[index].config.runtime {
                        let row = self.rows[index]
                        if row.forwardPid != nil || row.liveMode == "network" {
                            self.rows[index].viaName = self.network(forPort: row.livePort ?? "")?.name
                        }
                    }
                    self.codex = reply.codex ?? ""
                    if let id = started, let row = rows.first(where: { $0.id == id }), row.auto == false {
                        self.manual[id] = row.pid
                    }
                } else {
                    self.result = reply.error ?? "读取失败"
                }
            }
        }
    }

    var automatic = false
    var editingRules = false
    func edit(_ config: ConnectionConfig, automatic: Bool = false, rules: Bool = false) {
        self.automatic = automatic && setupIdentity != nil
        editingRules = rules
        editing = config
    }
    func addVisitor() {
        var draft = ConnectionConfig()
        draft.kind = "network"
        draft.mode = "visitor"
        draft.cache = false
        draft.p2p = P2POptions()
        edit(draft)
    }

    func add(automatic: Bool = false) {
        var draft = ConnectionConfig()
        draft.kind = kind
        draft.mode = draft.runtime ? "direct" : "push"
        if draft.runtime {
            draft.codexProjects = true
            draft.full = true
            draft.codex = codex
            draft.home = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".codex").path
        }
        edit(draft, automatic: automatic || setupIdentity != nil)
    }

    func perform(_ action: String, _ row: ConnectionRow) {
        let enable = row.auto != true
        var warning: String
        switch action {
        case "stop", "restart", "apply":
            warning =
                (row.config.runtime ? "执行通道及关联的文件代理可能短暂断开。" : "此连接上的所有转发都会中断。请核对下列目标。")
                + "\n" + (row.notes ?? []).joined(separator: "\n")
        case "start": warning = "请确认程序、工作目录、文件授权和监听范围。\n" + row.detail
        case "discard": warning = "将放弃待应用的修改，保留当前配置。"
        case "delete": warning = "仅移除本机配置，保留备份、共享凭据和服务端登记。"
        case "autostart": warning = enable ? "下次登录 Mac 时由系统持续运行。系统可能要求批准后台项目。" : "以后由菜单手动启动。"
        default: warning = ""
        }
        if row.config.runtime && row.config.full && ["apply", "start"].contains(action) {
            warning += "\n" + ConnectionConfig.fullAccessWarning
        }
        if !warning.isEmpty {
            let verb =
                [
                    "stop": "停止", "restart": "重连", "apply": "应用修改", "start": "启动", "delete": "移除",
                    "discard": "放弃修改",
                    "autostart": enable ? "启用登录启动" : "取消登录启动",
                ][action] ?? "确认"
            guard confirmConnection(verb + " · " + row.name, detail: warning, button: verb) else { return }
        }
        result = ""
        request(ConnectionRequest(action: action, config: row.config, enable: enable, confirmed: true)) { reply in
            self.result = reply.error ?? reply.message ?? ""
            if reply.ok && ["stop", "delete"].contains(action) { self.manual[row.id] = nil }
            let started = reply.ok && (["start", "restart"].contains(action) || (action == "apply" && row.active))
            self.refresh(started: started ? row.id : nil)
        }
    }

    func render(_ menu: NSMenu) {
        for (type, title) in [("runtime", "运行时连接"), ("network", "网络连接")] {
            let parent = NSMenuItem(title: title, action: nil, keyEquivalent: "")
            let list = NSMenu()
            parent.submenu = list
            menu.addItem(parent)
            for row in rows where row.config.kind == type {
                let item = NSMenuItem(
                    title: "\(row.name) · \(row.state)", action: #selector(manage), keyEquivalent: "")
                item.target = self
                item.representedObject = [type, row.name]
                list.addItem(item)
            }
            if !list.items.isEmpty { list.addItem(.separator()) }
            let item = NSMenuItem(title: "管理连接配置…", action: #selector(manage), keyEquivalent: "")
            item.target = self
            item.representedObject = [type, ""]
            list.addItem(item)
        }
    }

    @objc private func manage(_ item: NSMenuItem) {
        guard let data = item.representedObject as? [String] else { return }
        show(data[0], filter: data[1])
    }

    func show(_ type: String, filter: String = "") {
        if editing == nil {
            kind = type
            search = filter
        }
        if NSApp.mainMenu == nil {
            let main = NSMenu()
            let appItem = NSMenuItem()
            main.addItem(appItem)
            appItem.submenu = NSMenu(title: "Summer Client")
            let edit = NSMenu(title: "编辑")
            for (title, action, key) in [
                ("撤销", "undo:", "z"), ("剪切", "cut:", "x"), ("拷贝", "copy:", "c"), ("粘贴", "paste:", "v"),
                ("全选", "selectAll:", "a"),
            ] {
                edit.addItem(withTitle: title, action: Selector(action), keyEquivalent: key)
            }
            let editItem = NSMenuItem()
            main.addItem(editItem)
            editItem.submenu = edit
            NSApp.mainMenu = main
        }
        if window == nil {
            let win = NSWindow(contentViewController: NSHostingController(rootView: ConnectionList(model: self)))
            win.title = "Summer Client · 连接管理"
            win.setContentSize(NSSize(width: 858, height: 560))
            win.contentMinSize = NSSize(width: 740, height: 490)
            win.styleMask = [.titled, .closable, .miniaturizable, .resizable]
            win.isReleasedWhenClosed = false
            win.delegate = self
            win.center()
            window = win
        }
        NSApp.activate(ignoringOtherApps: true)
        window?.makeKeyAndOrderFront(nil)
        refresh()
    }

    func windowShouldClose(_ sender: NSWindow) -> Bool { editing == nil && !busy }

    // Exercise the shipping Codable contract and menu against local profiles.
    // Diagnostics reuse online state. Never save, start or reload in this check.
    func checkConnections() -> Bool {
        let list = invoke(ConnectionRequest(action: "list"))
        guard let snapshot = list.rows, list.ok else { return false }
        rows = snapshot
        let menu = NSMenu()
        render(menu)
        for (i, type) in ["runtime", "network"].enumerated() {
            let subset = rows.filter { $0.config.kind == type }
            guard let submenu = menu.item(at: i)?.submenu,
                submenu.items.count == subset.count + (subset.isEmpty ? 1 : 2),
                submenu.items.last?.action == #selector(manage)
            else { return false }
            kind = type
            let view = NSHostingView(rootView: ConnectionList(model: self))
            view.frame.size = NSSize(width: 858, height: 560)
            view.layoutSubtreeIfNeeded()
            for row in subset {
                guard row.error.isEmpty else { return false }
                let result = invoke(ConnectionRequest(action: "validate", config: row.config))
                guard result.ok else { return false }
                let editor = NSHostingView(rootView: ConnectionEditor(model: self, original: row.config))
                editor.frame.size = NSSize(width: 690, height: 575)
                editor.layoutSubtreeIfNeeded()
            }
            print(type, "validated", subset.count)
        }
        return true
    }

    func stop() {
        guard !manual.isEmpty else { return }
        let current = invoke(ConnectionRequest(action: "list"))
        for row in current.rows ?? []
        where row.auto == false && row.pid != nil && manual[row.id] == row.pid && row.busy != true {
            _ = invoke(ConnectionRequest(action: "stop", config: row.config, confirmed: true))
        }
    }
}
