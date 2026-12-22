import SwiftUI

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
        _peer = State(initialValue: original.peer ?? NetworkPeer())
        _page = State(initialValue: initialPage)
        var identity = model.setupIdentity ?? SetupRequest()
        if original.runtime, let match = model.network(forPort: original.port) {
            identity.network = match.config.id
            identity.via = true
        } else if original.mode == "network" {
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
        model.rows.filter { !$0.config.runtime && $0.config.role == "client" && $0.file == nil }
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
        }
        DisclosureGroup("Codex 路径") {
            PathField(name: "可执行程序", path: $draft.codex)
            PathField(name: "Codex 主目录", path: $draft.home, directory: true, optional: true)
        }
    }

    private var legacyFiles: Bool { original.policy != nil || !original.grants.isEmpty }

    @ViewBuilder private var workspace: some View {
        Section("项目范围") {
            if !legacyFiles {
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
            Toggle("允许完全访问", isOn: $draft.full)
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

    @ViewBuilder private var targetRules: some View {
        Section {
            ForEach(peer.rules.indices, id: \.self) { i in
                HStack {
                    TextField("规则名", text: $peer.rules[i].name, prompt: Text("规则名")).labelsHidden()
                    Picker("协议", selection: $peer.rules[i].protocolName) {
                        Text("TCP").tag("tcp")
                        Text("UDP").tag("udp")
                    }.labelsHidden().frame(width: 96)
                    Text("→  127.0.0.1 :").foregroundStyle(.secondary)
                    TextField("目标端口", text: $peer.rules[i].port, prompt: Text("目标端口")).labelsHidden().frame(width: 90)
                    Button { peer.rules.remove(at: i) } label: {
                        Image(systemName: "minus.circle")
                    }.buttonStyle(.borderless).disabled(peer.rules.count == 1).help("移除规则")
                }
            }
        } header: {
            HStack {
                Text("本机转发目标")
                Spacer()
                Button("添加规则") { peer.rules.append(.init()) }.buttonStyle(.borderless)
            }
        } footer: {
            Text("填写本机业务端口。审批通过后，规则名和协议与服务端一致的目标才会转发。")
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
        if pairing && peerServers?.isEmpty != true { targetRules }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text((draft.id.isEmpty ? "添加" : "编辑") + draft.label).font(.title3.bold())
                Spacer()
                if draft.runtime {
                    Picker("编辑内容", selection: $page) {
                        Text("接入").tag(0)
                        Text("项目与权限").tag(1)
                    }.labelsHidden().pickerStyle(.segmented).frame(width: 340)
                }
            }.padding(18)
            Divider()
            Form {
                if page == 0 {
                    Section { TextField("连接名称", text: $draft.name).disabled(original.peer != nil) }
                    if draft.runtime { runtime } else { network }
                } else {
                    workspace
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
            } else if model.network(forPort: draft.port) != nil {
                feedback = "该端口由网络转发使用，请选择通过网络连接或更换端口"
                return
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
        if save {
            var changes: [String] = []
            if pairing {
                if draft.id.isEmpty {
                    changes.append("启动后向 " + peer.remoteUrl + " 申请配对，等待服务端审批。")
                }
                changes.append("允许通过以下规则访问本机服务")
                changes += peer.rules.map { $0.name + " · " + $0.protocolName.uppercased() + " → 127.0.0.1:" + $0.port }
            } else if automatic {
                changes.append("服务 " + setup.server + " · 账号 " + setup.user)
                changes.append(
                    draft.runtime
                        ? "在所选租户新建运行时并保存接入凭据。"
                        : (setup.client.isEmpty ? "在当前服务登记网络客户端并生成管理密码。" : "按当前账号权限取得已登记的客户端管理密码。"))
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
                action: save ? "save" : "validate", config: pairing ? draft.paired(with: peer) : draft, secret: automatic ? "" : secret,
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
