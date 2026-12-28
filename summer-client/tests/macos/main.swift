// Standalone view tests use synthetic inputs. No system events, login or jobs.
import AppKit
import SwiftUI

let app = NSApplication.shared
app.setActivationPolicy(.prohibited)
let model = Connections()
let output = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
func render<Content: View>(_ content: Content, _ name: String, width: CGFloat = 858, height: CGFloat = 560) throws
{
    let view = NSHostingView(rootView: content)
    let frame = NSRect(x: 0, y: 0, width: width, height: height)
    let window = NSWindow(contentRect: frame, styleMask: [.borderless], backing: .buffered, defer: false)
    window.contentView = view
    view.frame = frame
    window.layoutIfNeeded()
    RunLoop.current.run(until: Date().addingTimeInterval(0.2))
    view.layoutSubtreeIfNeeded()
    precondition(view.fittingSize.width <= width + 1)
    let bitmap = view.bitmapImageRepForCachingDisplay(in: frame)!
    view.cacheDisplay(in: frame, to: bitmap)
    try bitmap.representation(using: .png, properties: [:])!.write(
        to: output.appendingPathComponent(name + ".png"))
    print(name, Int(view.frame.width), Int(view.frame.height))
}
var runtime = ConnectionConfig()
runtime.kind = "runtime"
runtime.name = "本机 Codex"
runtime.mode = "direct"
runtime.address =
    "https://example.org/api/v1"
runtime.runtimeId = "00000000-0000-0000-0000-000000000001"
runtime.port = "18680"
runtime.codex = "/Applications/Example.app/Contents/Resources/codex-cli/CodexCLI.app/Contents/MacOS/codex"
runtime.home = "/Users/example/.codex"
runtime.roots = ["/Users/example/项目 一", "/Users/example/项目 二"]
runtime.files = true
runtime.policy = DynamicGrant(
    enterprise: "sample", owner: "reader", executable: runtime.codex, roots: [runtime.roots[0]])
runtime.grants = [
    ProjectGrant(enterprise: "demo", project: UUID().uuidString, root: runtime.roots[1], readers: ["test"])
]
var network = ConnectionConfig()
network.kind = "network"
network.name = "本机客户端"
network.mode = "push"
network.port = "18080"
for (i, state) in ["在线", "等待连接", "转发运行中", "已停用"].enumerated() {
    var c = i < 2 ? runtime : network
    c.id = "test\(i)"
    if i == 1 { c.name = "work" }

    if i == 3 { c.name = "ECS 客户端" }
    model.rows.append(
        ConnectionRow(
            config: c, state: state, error: "", running: true, auto: true, pending: i == 1, busy: false,
            log: nil, file: nil, liveName: c.name, livePort: c.port, liveMode: c.mode, filesState: "代理运行中",
            notes: [], cacheTime: nil, pid: i + 1234))
}
let menu = NSMenu()
model.render(menu)
precondition(
    menu.items.count == 2 && menu.items[0].submenu?.items.count == 4 && menu.items[1].submenu?.items.count == 4)
try render(ConnectionList(model: model), "runtime")
model.kind = "network"
try render(ConnectionList(model: model), "network")
model.kind = "runtime"
model.add()
let automatic = model.editing!
precondition(automatic.codexProjects && automatic.full && automatic.roots.isEmpty && !automatic.files)
model.add(automatic: true)
precondition(model.editing!.full)
model.edit(runtime)
precondition(!model.editing!.full)
model.editing = nil
model.rows[0].forwardPid = 9876
precondition(model.externalForwards.count == 1)
precondition(model.sharesPort(model.rows[0].config))
precondition(model.rows[0].detail.contains("外部 rathole 转发"))
precondition(model.rows[1].detail.contains("TCP 环回监听"))
precondition(!model.sharesPort(automatic))
model.kind = "network"
model.add()
precondition(!model.editing!.full)
model.editing = nil
try render(ConnectionList(model: model), "external")
for (i, c) in [runtime, network, runtime, automatic].enumerated() {
    try render(
        ConnectionEditor(model: model, original: c, initialPage: [0, 0, 1, 1][i]), "editor-\(i)", width: 690,
        height: 575)
}
for (provider, label) in [("CLAUDE_AGENT_SDK", "Claude Code"), ("DEEPSEEK_HARNESS", "DeepSeek Harness")] {
    var agent = automatic
    agent.provider = provider
    agent.name = label
    agent.full = false
    agent.codexProjects = false
    agent.roots = runtime.roots
    agent.home = ""
    agent.codex = provider == "CLAUDE_AGENT_SDK" ? "/usr/local/bin/claude" : "/usr/local/bin/dsh"
    let decoded = try JSONDecoder().decode(ConnectionConfig.self, from: JSONEncoder().encode(agent))
    precondition(!decoded.isCodex && decoded.provider == provider && !decoded.full)
    try render(ConnectionEditor(model: model, original: decoded), provider, width: 690, height: 575)
    try render(ConnectionEditor(model: model, original: decoded, initialPage: 1), provider + "-roots", width: 690, height: 575)
}
let peer = NetworkPeer(remoteUrl: "wss://summer.example.org/message", purpose: "预览开发页面",
    rules: [.init(name: "preview", port: "5174"), .init(name: "test", protocolName: "udp", port: "19080")])
var paired = network.paired(with: peer)
paired.id = "test-peer"
precondition(paired.listen.isEmpty && paired.port.isEmpty && !paired.cache && paired.mode == "peer")
precondition(network.mode == "push" && network.listen == "127.0.0.1" && network.port == "18080")
let roundtrip = try JSONDecoder().decode(ConnectionConfig.self, from: JSONEncoder().encode(paired))
precondition(roundtrip.peer == peer)
try render(ConnectionEditor(model: model, original: paired), "editor-peer", width: 690, height: 575)
model.addVisitor()
var visitor = model.editing!
precondition(visitor.mode == "visitor" && !visitor.cache && visitor.listen == "127.0.0.1" && !model.automatic)
visitor.address = "edge.example.org:5001"
visitor.port = "15001"
visitor.name = "访问开发环境"
visitor.p2p?.keyFile = "/Users/example/Private/Summer.p2p"
visitor.p2p?.stunServer = "stun.example.org:3478"
try render(ConnectionEditor(model: model, original: visitor), "visitor", width: 690, height: 575)
paired.peer?.rules[0].p2p = visitor.p2p
let saved = try JSONDecoder().decode(ConnectionConfig.self, from: JSONEncoder().encode(paired))
precondition(saved.peer?.rules[0].p2p == visitor.p2p && saved.peer?.rules[1].p2p == nil)
try render(ConnectionEditor(model: model, original: paired, initialPage: 1), "provider", width: 690, height: 575)
