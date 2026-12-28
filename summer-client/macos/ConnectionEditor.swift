import SwiftUI
import Security

private func choosePath(directory: Bool, multiple: Bool = false) -> [String] {
    let panel = NSOpenPanel()
    panel.canChooseDirectories = directory
    panel.canChooseFiles = !directory
    panel.allowsMultipleSelection = multiple
    panel.treatsFilePackagesAsDirectories = true
    panel.showsHiddenFiles = true
    return panel.runModal() == .OK ? panel.urls.map { $0.resolvingSymlinksInPath().path } : []
}

private struct PathField: View {
    let name: String
    @Binding var path: String
    var directory = false
    var optional = false
    var body: some View {
        HStack {
            Text(name).frame(width: 108, alignment: .leading)
            TextField("未选择", text: $path).labelsHidden().lineLimit(1).truncationMode(.middle).help(path)
            Button("选择…") { if let p = choosePath(directory: directory).first { path = p } }
            if optional && !path.isEmpty {
                Button {
                    path = ""
                } label: {
                    Image(systemName: "xmark.circle")
                }.buttonStyle(.plain).help("清除")
            }
        }
    }
}

private struct P2PFields: View {
    @Binding var options: P2POptions
    var provider: Bool
    @State private var error = ""

    private func generate() {
        let panel = NSSavePanel()
        panel.nameFieldStringValue = "Summer.p2p"
        panel.title = "生成专用配对文件"
        guard panel.runModal() == .OK, let url = panel.url else { return }
        error = "无法生成配对文件，请选择新的文件名和可写目录。"
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, 32, &bytes) == errSecSuccess else { return }
        let fd = Darwin.open(url.path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0o600)
        guard fd >= 0 else { return }
        let file = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        do {
            let secret = "p2p-v1:" + bytes.map { String(format: "%02x", $0) }.joined()
            try file.write(contentsOf: Data(secret.utf8))
            try file.synchronize()
            try file.close()
            options.keyFile = url.path
            error = ""
        } catch {
            try? FileManager.default.removeItem(at: url)
        }
    }

    var body: some View {
        Picker("连接策略", selection: $options.mode) {
            Text("优先直连").tag("auto")
            Text("仅直连").tag("direct")
            Text("仅加密中继").tag("relay")
        }.pickerStyle(.segmented)
        HStack {
            PathField(name: "配对文件", path: $options.keyFile)
            if provider { Button("生成…") { generate() } }
        }
        if !error.isEmpty { Text(error).foregroundStyle(.red) }
        if options.mode != "relay" {
            TextField("STUN 地址", text: $options.stunServer, prompt: Text("跨公网打洞填写 主机:端口，局域网可留空"))
        }
        Text(provider ? "每条规则单独生成密钥，安全交给访问端。启用后该端口只接受已配对的访问端。"
                      : "选择提供端交给你的专用配对文件。只在本机开放访问端口。")
            .font(.callout).foregroundStyle(.secondary)
    }
}

private struct RootList: View {
    @Binding var paths: [String]
    var ordered = false
    var body: some View {
        ForEach(paths.indices, id: \.self) { index in
            HStack {
                Image(systemName: "folder").foregroundStyle(.secondary)
                Text(paths[index]).lineLimit(1).truncationMode(.middle).help(paths[index]).textSelection(.enabled)
                Spacer()
                if ordered {
                    if index == 0 {
                        Text("默认").foregroundStyle(.secondary)
                    } else {
                        Button {
                            paths.swapAt(index, index - 1)
                        } label: {
                            Image(systemName: "arrow.up")
                        }.help("上移")
                        Button("设为默认") { paths.insert(paths.remove(at: index), at: 0) }
                    }
                }
                Button {
                    paths.remove(at: index)
                } label: {
                    Image(systemName: "minus.circle")
                }.help("移除目录")
            }.buttonStyle(.borderless)
        }
        Button("添加目录…") {
            for p in choosePath(directory: true, multiple: true) where !paths.contains(p) { paths.append(p) }
        }
    }
}

struct ConnectionEditor: View {
    @ObservedObject var model: Connections
    let original: ConnectionConfig
    @State private var draft: ConnectionConfig
    @State private var secret = ""
    @State private var setup: SetupRequest
    @State private var automatic: Bool
    @State private var tenants: [Choice] = []
    @State private var clients: [Choice] = []
    @State private var canRegister = false
    @State private var peerServers: [Choice]?
    @State private var peer: NetworkPeer
    private let offered: LocalRules?
    @State private var restorePushed = false
    @State private var forwards: [Choice] = []
    @State private var service: String
    @State private var runtimeId: String
    @State private var page = 0
    @State private var feedback = ""
    @State private var invalid = false
    init(model: Connections, original: ConnectionConfig, initialPage: Int = 0) {
        self.model = model
        self.original = original
        _draft = State(initialValue: original)
        let supplied = model.rows.first { $0.config.identity == original.identity }?.offeredRules
        offered = supplied
        var initial = original.peer ?? NetworkPeer()
        if let group = original.localRules ?? supplied { initial.rules = group.rules }
        _peer = State(initialValue: initial)
        _page = State(initialValue: initialPage)
        var identity = model.setupIdentity ?? SetupRequest()
        let forwarded = model.rows.first { $0.config.identity == original.identity }?.forwardPid != nil
        if original.runtime && (original.mode == "network" || forwarded) {
            identity.network = model.network(forPort: original.port)?.config.id ?? ""
            identity.via = true
        }
        _setup = State(initialValue: identity)
        _automatic = State(initialValue: model.automatic)
        _service = State(
            initialValue: original.address.isEmpty
                ? (model.account?.server.map { $0 + "/api/v1" } ?? "") : original.address)
        _runtimeId = State(initialValue: original.runtimeId)
    }

    private var networks: [ConnectionRow] {
        model.rows.filter { !$0.config.runtime && $0.config.p2p == nil && $0.config.role == "client" && $0.file == nil }
    }
    private var selectedNetwork: ConnectionRow? { networks.first { $0.config.id == setup.network } }

    private func loadOptions() {
        guard automatic else { return }
        feedback = ""
        if !draft.runtime {
            clients = []
            canRegister = false
            setup.client = ""
            peerServers = nil
        }
        model.request(ConnectionRequest(action: "options", config: draft, setup: setup)) { reply in
            invalid = !reply.ok
            if let error = reply.error {
                feedback = error
                return
            }
            feedback = reply.message ?? ""
            tenants = reply.tenants ?? []
            clients = reply.clients ?? []
            canRegister = reply.canRegister == true
            peerServers = reply.peerServers
            if let servers = peerServers {
                if !servers.contains(where: { $0.address == peer.remoteUrl }) {
                    peer.remoteUrl = servers.count == 1 ? (servers[0].address ?? "") : ""
                }
                return
            }
            forwards = reply.forwards ?? []
            if tenants.count == 1 { setup.tenant = tenants[0].id }
            if !draft.runtime,
                let client = clients.first(where: { $0.address == "http://" + draft.listen + ":" + draft.port })
            {
                setup.client = client.id
            }
        }
    }

    @ViewBuilder private var automaticOption: some View {
        if model.setupIdentity != nil && (draft.id.isEmpty || !draft.runtime) {
            Toggle("根据登录账号自动配置", isOn: $automatic)
                .onChange(of: automatic) { _ in
                    secret = ""
                    loadOptions()
                }
        } else if draft.id.isEmpty || !draft.runtime {
            Text("登录并授权自动配置后可免填凭据。").foregroundStyle(.secondary)
        }
        if automatic {
            LabeledContent("服务地址", value: setup.server)
            LabeledContent("登录账号", value: setup.user)
        }
    }

    @ViewBuilder private var runtime: some View {
        Section("运行时接入") {
            Picker("运行时类型", selection: $draft.provider) {
                Text("Codex App Server").tag("CODEX_APP_SERVER")
                Text("Claude Code").tag("CLAUDE_AGENT_SDK")
                Text("DeepSeek Harness").tag("DEEPSEEK_HARNESS")
            }
            .disabled(!original.id.isEmpty)
            .onChange(of: draft.provider) { provider in
                guard original.id.isEmpty else { return }
                draft.codexProjects = draft.isCodex
                draft.full = draft.isCodex
                draft.roots = []
                draft.files = false
                draft.home = draft.isCodex ? original.home : ""
                let home = FileManager.default.homeDirectoryForCurrentUser.path
                let paths = provider == "CLAUDE_AGENT_SDK"
                    ? [home + "/.local/bin/claude", "/opt/homebrew/bin/claude", "/usr/local/bin/claude"]
                    : ["/Applications/DeepSeek Harness.app/Contents/Resources/runtime/cli/bin/dsh", home + "/.local/bin/dsh", "/opt/homebrew/bin/dsh", "/usr/local/bin/dsh"]
                draft.codex = draft.isCodex ? original.codex : (paths.first { FileManager.default.isExecutableFile(atPath: $0) } ?? "")
            }
            automaticOption
            if automatic {
                Picker("租户", selection: $setup.tenant) {
                    Text("选择租户").tag("")
                    ForEach(tenants) { Text($0.name).tag($0.id) }
                }
                Text("保存时登记新运行时并领取凭据，已有凭据不会被重置。").foregroundStyle(.secondary)
            } else {
                if draft.id.isEmpty || draft.address.isEmpty {
                    TextField("服务地址", text: $service, prompt: Text("http://127.0.0.1:8080/api/v1"))
                    TextField("运行时 ID", text: $runtimeId)
                } else {
                    LabeledContent("服务地址", value: draft.address)
                    LabeledContent("运行时 ID", value: draft.runtimeId).textSelection(.enabled)
                }
                SecureField("运行时凭据", text: $secret, prompt: Text(draft.id.isEmpty ? "已有运行时的接入凭据" : "留空沿用已保存的凭据"))
            }
            Picker("连接方式", selection: $setup.via) {
                Text("TCP 直接连接").tag(false)
                Text("TCP 通过网络连接").tag(true)
            }.onChange(of: setup.via) { value in
                if value {
                    loadOptions()
                } else {
                    setup.network = ""
                    setup.forward = ""
                }
            }
            if setup.via {
                Picker("网络连接", selection: $setup.network) {
                    Text("选择客户端").tag("")
                    ForEach(networks) { Text($0.name).tag($0.config.id) }
                }
                if let selected = selectedNetwork {
                    let ports = (selected.targets ?? []).filter { $0.hasPrefix("127.0.0.1:") }.compactMap {
                        $0.split(separator: ":").last.map(String.init)
                    }
                    Picker("转发目标端口", selection: $draft.port) {
                        Text("请选择已下发的目标").tag("")
                        ForEach(ports, id: \.self) { Text($0).tag($0) }
                    }
                }
                if automatic {
                    Picker("服务端 TCP 规则", selection: $setup.forward) {
                        Text("选择已批准的对应规则").tag("")
                        ForEach(forwards) { Text($0.name + " · " + ($0.address ?? "")).tag($0.id) }
                    }
                }
            } else {
                TextField("本机环回端口", text: $draft.port)
            }
            if model.sharesPort(draft) {
                Text("与其他运行时共用端口，请使用独立的接入凭据。")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        DisclosureGroup(draft.isCodex ? "Codex 路径" : "Agent 路径") {
            PathField(name: "可执行程序", path: $draft.codex)
            if draft.isCodex {
                PathField(name: "Codex 主目录", path: $draft.home, directory: true, optional: true)
            }
        }
    }

    private var legacyFiles: Bool { original.policy != nil || !original.grants.isEmpty }

    @ViewBuilder private var workspace: some View {
        Section("项目范围") {
            if draft.isCodex && !legacyFiles {
                Toggle("使用全部 Codex 项目", isOn: $draft.codexProjects)
                    .onChange(of: draft.codexProjects) { all in
                        draft.roots = all ? [] : original.roots
                        if !original.id.isEmpty { draft.full = false }
                        if all { draft.upload = "" }
                    }
            }
            if draft.codexProjects {
                Text("跟随本机 Codex 项目清单，新增项目也会纳入。").foregroundStyle(.secondary)
            } else {
                RootList(paths: $draft.roots, ordered: true)
                if !draft.upload.isEmpty {
                    PathField(name: "原执行后上传", path: $draft.upload, optional: true)
                }
            }
            if draft.isCodex { Toggle("允许完全访问", isOn: $draft.full) }
            if draft.full {
                Text(ConnectionConfig.fullAccessWarning).foregroundStyle(.orange)
            }
        }
        Section("项目文件") {
            Toggle("提供项目文件访问", isOn: $draft.files)
            if legacyFiles {
                Text("独立文件代理沿用已有项目、目录和账号限制。").foregroundStyle(.secondary)
            } else if draft.files {
                Text("授权用户可以浏览和下载项目文件，有写入权限时还可以上传。").foregroundStyle(.secondary)
            }
        }
    }

    private var pairing: Bool { original.peer != nil || (automatic && peerServers != nil && setup.client.isEmpty) }
    private var hasRulesPage: Bool {
        !original.id.isEmpty && (original.peer != nil || original.localRules != nil || offered != nil)
    }
    private var submittedConfig: ConnectionConfig {
        if pairing { return draft.paired(with: peer) }
        var config = draft
        if let group = restorePushed ? offered : (original.localRules ?? offered) {
            if restorePushed && peer.rules == offered?.rules {
                config.localRules = nil
            } else if restorePushed || group.rules != peer.rules {
                config.localRules = LocalRules(server: group.server, scope: group.scope, rules: peer.rules)
            }
        }
        return config
    }
    private var missingSelection: Bool {
        if draft.runtime || !automatic { return false }
        return pairing ? peer.remoteUrl.isEmpty : !canRegister && setup.client.isEmpty
    }

    @ViewBuilder private var pairingFields: some View {
        if let servers = peerServers {
            if servers.isEmpty {
                Text("当前服务没有可用的配对地址。请在「网络连接 → 服务端」启用同一域名和端口的 WSS 服务。")
                    .foregroundStyle(.secondary)
            } else {
                Picker("配对服务端", selection: $peer.remoteUrl) {
                    Text("选择服务端").tag("")
                    ForEach(servers) { Text($0.name + " · " + ($0.address ?? "")).tag($0.address ?? "") }
                }
                TextField("配对用途", text: $peer.purpose, prompt: Text("供服务端管理员审核"))
            }
        } else {
            LabeledContent("配对服务端", value: peer.remoteUrl)
            LabeledContent("配对用途", value: peer.purpose)
        }
    }

    // A focused text field can finish editing after its row was removed.
    // Drop that late write instead of applying it to the next rule.
    private func binding(for rule: NetworkPeer.Rule) -> Binding<NetworkPeer.Rule> {
        Binding(
            get: { peer.rules.first { $0.id == rule.id } ?? rule },
            set: { updated in
                if let index = peer.rules.firstIndex(where: { $0.id == rule.id }) {
                    peer.rules[index] = updated
                }
            })
    }

    @ViewBuilder private var targetRules: some View {
        Section {
            if peer.rules.isEmpty {
                Text("暂无转发规则").foregroundStyle(.secondary)
            }
            ForEach(peer.rules) { rule in
                let fields = binding(for: rule)
                HStack {
                    TextField("规则名", text: fields.name, prompt: Text("规则名")).labelsHidden().frame(minWidth: 96)
                    Picker("协议", selection: fields.protocolName) {
                        Text("TCP").tag("tcp")
                        Text("UDP").tag("udp")
                    }.labelsHidden().frame(width: 88)
                        .disabled(rule.p2p != nil)
                    Text("→  127.0.0.1 :").foregroundStyle(.secondary).fixedSize()
                    TextField("目标端口", text: fields.port, prompt: Text("目标端口")).labelsHidden().frame(width: 90)
                    if rule.protocolName == "tcp" {
                        Toggle("P2P", isOn: Binding(
                            get: { fields.wrappedValue.p2p != nil },
                            set: { fields.wrappedValue.p2p = $0 ? P2POptions() : nil }
                        )).toggleStyle(.checkbox).fixedSize()
                    }
                    if let source = offered {
                        let scope = restorePushed ? source.scope : (original.localRules?.scope ?? source.scope)
                        let matches = scope == source.scope && source.rules.contains { $0.name == rule.name && $0.protocolName == rule.protocolName }
                        Text(matches ? "已匹配" : "待匹配").font(.callout)
                            .foregroundStyle(matches ? Color.secondary : Color.orange)
                    }
                    Button {
                        peer.rules.removeAll { $0.id == rule.id }
                    } label: {
                        Image(systemName: "minus.circle")
                    }.buttonStyle(.borderless).help("移除规则")
                }
                if let options = Binding(fields.p2p) {
                    P2PFields(options: options, provider: true)
                }
            }
        } header: {
            HStack {
                Text("转发规则（\(peer.rules.count)）")
                Spacer()
                if let source = offered {
                    Button("恢复下发规则") {
                        peer.rules = source.rules
                        restorePushed = true
                    }.buttonStyle(.borderless).disabled(original.localRules == nil && peer.rules == source.rules)
                }
                Button("添加规则") { peer.rules.append(.init()) }.buttonStyle(.borderless)
            }
        } footer: {
            Text(pairing ? "规则名和协议与服务端一致后启用转发。" : "仅启用与下发配置同名、同协议的规则。保存的本机端口优先。")
        }
    }

    @ViewBuilder private var network: some View {
        Section("网络客户端") {
            if original.peer == nil {
                automaticOption
                if !automatic {
                    SecureField("管理密码", text: $secret, prompt: Text(draft.id.isEmpty ? "请输入管理密码" : "留空沿用已保存的凭据"))
                } else if !clients.isEmpty || canRegister {
                    Picker("客户端", selection: $setup.client) {
                        if peerServers != nil {
                            Text("主动申请配对").tag("")
                        } else {
                            Text(canRegister ? "新建并生成管理密码" : "选择已登记的客户端").tag("")
                        }
                        ForEach(clients) { Text($0.name + " · " + ($0.address ?? "")).tag($0.id) }
                    }.onChange(of: setup.client) { id in
                        guard let item = clients.first(where: { $0.id == id }), let address = item.address,
                            let url = URL(string: address), let host = url.host
                        else { return }
                        if draft.id.isEmpty { draft.name = item.name }
                        draft.listen = host
                        draft.port = String(url.port ?? 80)
                    }
                } else if peerServers == nil {
                    if model.busy {
                        Text("正在读取连接选项…").foregroundStyle(.secondary)
                    } else {
                        if !invalid { Text("没有可用的已登记客户端。").foregroundStyle(.secondary) }
                        Button("重新加载") { loadOptions() }
                    }
                }
            }
            if pairing { pairingFields }
            if !pairing && draft.mode == "push" && (!automatic || !missingSelection) {
                TextField("管理监听地址", text: $draft.listen)
                TextField("管理监听端口", text: $draft.port, prompt: Text("供 Summer 下发配置，需使用空闲端口"))
            }
        }
        if pairing && !hasRulesPage && peerServers?.isEmpty != true { targetRules }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text((draft.id.isEmpty ? "添加" : "编辑") + draft.label).font(.title3.bold())
                Spacer()
                if draft.runtime || hasRulesPage {
                    Picker("编辑内容", selection: $page) {
                        Text("接入").tag(0)
                        Text(draft.runtime ? "项目与权限" : "转发规则").tag(1)
                    }.labelsHidden().pickerStyle(.segmented).frame(width: 340)
                }
            }.padding(18)
            Divider()
            Form {
                if page == 0 {
                    Section { TextField("连接名称", text: $draft.name).disabled(original.peer != nil) }
                    if draft.runtime { runtime }
                    else if let options = Binding($draft.p2p) {
                        Section("访问已授权的 TCP 服务") {
                            TextField("中继 TCP 入口", text: $draft.address, prompt: Text("主机:转发端口"))
                            TextField("本机访问端口", text: $draft.port, prompt: Text("127.0.0.1 上的空闲端口"))
                            P2PFields(options: options, provider: false)
                        }
                    } else { network }
                } else if draft.runtime {
                    workspace
                } else {
                    Section {
                        LabeledContent("服务端", value: (restorePushed ? offered : original.localRules)?.server ?? offered?.server ?? peer.remoteUrl)
                    }
                    targetRules
                }
            }.formStyle(.grouped).id(page)
            Divider()
            if !feedback.isEmpty {
                Text(feedback).foregroundStyle(invalid ? Color.red : Color.secondary).textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading).padding([.horizontal, .top], 14)
            }
            HStack {
                Button("检查配置") { submit(false) }.disabled(missingSelection)
                if model.busy { ProgressView().controlSize(.small) }
                Spacer()
                Button("取消") { model.editing = nil }.keyboardShortcut(.cancelAction)
                Button(automatic ? "自动配置并保存" : "保存") { submit(true) }.keyboardShortcut(.defaultAction)
                    .disabled(missingSelection)
            }.padding(16)
        }.onAppear { loadOptions() }.frame(width: 690, height: 575).background(
            Color(nsColor: .windowBackgroundColor)
        ).disabled(model.busy)
            .interactiveDismissDisabled()
    }

    private func submit(_ save: Bool) {
        invalid = true
        if automatic && (model.setupIdentity?.user != setup.user || model.setupIdentity?.server != setup.server) {
            feedback = "登录状态已变化，请重新打开表单"
            return
        }
        if draft.runtime {
            if setup.via {
                guard let selected = selectedNetwork, (selected.targets ?? []).contains("127.0.0.1:" + draft.port)
                else {
                    feedback = "请选择转发到本机端口的网络客户端"
                    return
                }
            }
            draft.mode = setup.via ? "network" : "direct"
            if !automatic && (draft.id.isEmpty || original.address.isEmpty && !runtimeId.isEmpty) {
                guard let origin = Account.origin(service), UUID(uuidString: runtimeId) != nil else {
                    feedback = "请填写服务地址和运行时 ID"
                    return
                }
                draft.address = origin + "/api/v1"
                draft.runtimeId = runtimeId.lowercased()
            }
        }
        let config = submittedConfig
        if save {
            var changes: [String] = []
            if pairing {
                if draft.id.isEmpty {
                    changes.append("启动后向 " + peer.remoteUrl + " 申请配对，等待服务端审批。")
                }
            } else if automatic {
                changes.append("服务 " + setup.server + " · 账号 " + setup.user)
                changes.append(
                    draft.runtime
                        ? "在所选租户新建运行时并保存接入凭据。"
                        : (setup.client.isEmpty ? "在当前服务登记网络客户端并生成管理密码。" : "按当前账号权限取得已登记的客户端管理密码。"))
            }
            if pairing || config.localRules != original.localRules {
                if !pairing && config.localRules == nil {
                    changes.append("恢复跟随服务端下发的规则和目标端口。")
                }
                changes.append(peer.rules.isEmpty ? "清空此连接的所有本机转发目标。" : "保存以下本机转发目标")
                changes += peer.rules.map { rule in
                    let prefix = rule.p2p == nil ? "" : "P2P · "
                    return prefix + rule.name + " · " + rule.protocolName.uppercased() + " → 127.0.0.1:" + rule.port
                }
            }
            if config.p2p != nil {
                changes.append("本机 127.0.0.1:" + config.port + " 通过 " + config.address + " 协商访问。")
            }
            if draft.codexProjects && (draft.id.isEmpty || !original.codexProjects) {
                changes.append("使用本机 Codex 的全部现有和新增项目。")
                if !original.upload.isEmpty { changes.append("关闭执行后上传。") }
            } else if draft.roots != original.roots {
                changes.append("执行目录 \(original.roots.count) → \(draft.roots.count) 个。")
            }
            if draft.full && (draft.id.isEmpty || !original.full || draft.roots != original.roots || draft.codexProjects != original.codexProjects) {
                changes.append(ConnectionConfig.fullAccessWarning)
            } else if !draft.id.isEmpty && !draft.full && original.full {
                changes.append("关闭完全访问。")
            }
            if draft.files && !legacyFiles && (!original.files || original.roots != draft.roots || original.codexProjects != draft.codexProjects) {
                changes.append(draft.codexProjects ? "授权用户可访问全部 Codex 项目的文件，包括新增项目。" : "以下执行目录内的项目文件可供授权用户访问")
                changes += draft.roots
            } else if draft.files != original.files {
                changes.append(draft.files ? "开启已有独立文件代理" : "关闭项目文件访问")
            }
            if !secret.isEmpty && !draft.id.isEmpty { changes.append("替换本机凭据。共用该凭据的文件代理需要同时重新加载，服务端凭据保持不变。") }
            if !draft.runtime && draft.mode == "push" && !draft.listen.hasPrefix("127.") {
                changes.append("管理端口可能被其他设备访问。")
            }
            if !changes.isEmpty
                && !confirmConnection("确认保存「\(draft.name)」", detail: changes.joined(separator: "\n"), button: "保存")
            {
                return
            }
        }
        feedback = ""
        model.request(
            ConnectionRequest(
                action: save ? "save" : "validate", config: config, secret: automatic ? "" : secret,
                confirmed: save, setup: automatic ? setup : nil)
        ) { reply in
            invalid = !reply.ok
            feedback = reply.error ?? reply.message ?? ""
            if save && reply.ok {
                secret = ""
                model.editing = nil
                model.search = ""
                model.result = feedback
                model.refresh()
            }
        }
    }
}
