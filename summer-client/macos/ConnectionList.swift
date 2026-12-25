import SwiftUI

struct ConnectionList: View {
    @ObservedObject var model: Connections
    private var shown: [ConnectionRow] {
        model.rows.filter { row in
            row.config.kind == model.kind
                && (model.search.isEmpty
                    || ([row.name, row.config.name, row.detail, row.state] + (row.notes ?? [])).joined(
                        separator: " "
                    ).localizedCaseInsensitiveContains(model.search))
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Image(systemName: "person.crop.circle").font(.title2).foregroundStyle(.secondary)
                if let user = model.account?.snapshot?.username {
                    Text(user).font(.headline)
                } else {
                    Text("未登录").foregroundStyle(.secondary)
                }
                if let server = model.account?.server {
                    Text(server + "/api/v1").lineLimit(1).truncationMode(.middle).foregroundStyle(.secondary)
                }
                Spacer()
                if let progress = model.account?.progress {
                    Text(progress)
                    Button("取消登录") { model.account?.cancel() }
                } else {
                    if model.account?.snapshot?.username != nil {
                        Menu("账号") {
                            Button("切换账号…") { model.account?.switchAccount() }
                            Button("更换服务…") { model.account?.signIn() }
                            Button("退出登录") { model.account?.signOut() }
                        }.fixedSize().disabled(model.account?.busy == true)
                    } else {
                        Button("登录 Summer…") { model.account?.signIn() }.disabled(model.account?.busy == true)
                    }
                    if model.account?.snapshot?.username != nil && model.setupIdentity == nil {
                        Button("授权自动配置…") { model.account?.signIn() }
                    }
                }
            }.padding(.horizontal, 18).padding(.vertical, 11)
            Divider()
            HStack(spacing: 12) {
                Picker(
                    "连接类型",
                    selection: Binding(
                        get: { model.kind },
                        set: {
                            model.kind = $0
                            model.search = ""
                            model.result = ""
                        })
                ) {
                    Text("运行时连接").tag("runtime")
                    Text("网络连接").tag("network")
                }.labelsHidden().pickerStyle(.segmented).frame(width: 234)
                Spacer()
                HStack {
                    Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                    TextField("搜索名称、端口或状态", text: $model.search).textFieldStyle(.plain)
                    if !model.search.isEmpty {
                        Button {
                            model.search = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                        }.buttonStyle(.plain)
                    }
                }.padding(6).frame(width: 202).background(.quaternary, in: RoundedRectangle(cornerRadius: 7))
                Button {
                    model.refresh()
                } label: {
                    Image(systemName: "arrow.clockwise")
                }.help("刷新状态")
                if model.kind == "network" {
                    Button("P2P 访问…") { model.addVisitor() }
                }
                Button {
                    model.add()
                } label: {
                    Label("添加", systemImage: "plus")
                }.buttonStyle(.borderedProminent)
            }.padding(18)
            Divider()
            if model.kind == "network" && model.search.isEmpty {
                ForEach(model.externalForwards) { row in
                    HStack {
                        Image(systemName: "network")
                        Text("外部 rathole · 进程 " + String(row.forwardPid ?? 0))
                        Text("→ " + row.name + " · " + (row.livePort ?? ""))
                        Spacer()
                        Text("由外部启动项管理").foregroundStyle(.secondary)
                    }.padding(18)
                    Divider()
                }
            }
            if shown.isEmpty {
                Spacer()
                Text(model.search.isEmpty ? "暂无本机托管配置" : "未找到匹配的连接").foregroundStyle(.secondary)
                Spacer()
            } else {
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(shown) { row in
                            ConnectionLine(model: model, row: row)
                            Divider()
                        }
                    }.padding(.horizontal, 20)
                }.background(Color(nsColor: .controlBackgroundColor))
            }
            Divider()
            HStack {
                if model.busy { ProgressView().controlSize(.small) }
                Text(model.busy ? "正在处理…" : model.result).textSelection(.enabled)
                Spacer()
                Text("\(shown.count) 条配置").foregroundStyle(.secondary)
            }.font(.callout).padding(.horizontal, 18).padding(.vertical, 10)
        }
        .background(Color(nsColor: .windowBackgroundColor))
        .disabled(model.busy)
        .frame(minWidth: 740, minHeight: 490)
        .sheet(item: $model.editing) { config in
            ConnectionEditor(model: model, original: config, initialPage: model.editingRules ? 1 : 0)
        }
        .onReceive(Timer.publish(every: 10, on: .main, in: .common).autoconnect()) { _ in
            if model.editing == nil && NSApp.isActive { model.refresh(force: false) }
        }
    }
}

private struct ConnectionLine: View {
    @ObservedObject var model: Connections
    let row: ConnectionRow
    @State private var expanded = false

    private var color: Color {
        if !row.error.isEmpty || ["运行异常", "已拒绝", "已撤销"].contains(row.state) { return .red }
        if ["在线", "转发运行中", "已报到"].contains(row.state) { return .green }
        return row.active && row.state != "已停用" ? .orange : .secondary
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                Image(systemName: row.config.runtime ? "terminal" : "network")
                    .font(.system(size: 18)).foregroundStyle(Color.accentColor).frame(width: 30)
                VStack(alignment: .leading, spacing: 5) {
                    HStack {
                        Text(row.name).font(.headline).lineLimit(1)
                        if row.pending == true { Text("待应用").font(.caption).foregroundStyle(.orange) }
                        if row.busy == true { Text("执行中").font(.caption) }
                    }
                    Text(row.detail).font(.callout).foregroundStyle(.secondary)
                }.frame(minWidth: 180, alignment: .leading)
                Spacer()
                HStack(spacing: 6) {
                    Circle().fill(color).frame(width: 7, height: 7)
                    Text(row.state)
                }.frame(width: 106, alignment: .leading)
                if let file = row.file {
                    Button("定位原件") { NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: file)]) }
                    Button("新建替代配置") { model.add() }
                } else {
                    if row.pending == true {
                        Button("应用") { model.perform("apply", row) }.disabled(
                            row.busy == true || !row.error.isEmpty)
                    }
                    if row.config.runtime { Button("健康检测") { model.perform("diagnose", row) } }
                    if row.canManageRules {
                        Button("管理规则") { model.edit(row.config, rules: true) }.disabled(!row.error.isEmpty)
                    }
                    Button("编辑") { model.edit(row.config) }.disabled(!row.error.isEmpty)
                    Button(row.active ? "停止" : "启动") { model.perform(row.active ? "stop" : "start", row) }
                        .disabled(row.busy == true || (!row.active && row.pending == true))
                    Menu {
                        if !row.config.runtime { Button("诊断连接") { model.perform("diagnose", row) } }
                        Button("重新连接") { model.perform("restart", row) }.disabled(!row.active || row.busy == true)
                        if row.config.peer == nil && row.config.p2p == nil {
                            Button(row.config.runtime ? "更新本机凭据…" : "自动配置管理密码…") {
                                model.edit(row.config, automatic: !row.config.runtime)
                            }
                        }
                        Button(row.auto == true ? "取消登录启动" : "登录时自动启动") { model.perform("autostart", row) }
                            .disabled(row.active)
                        Button("查看日志") {
                            if let log = row.log, FileManager.default.fileExists(atPath: log) {
                                NSWorkspace.shared.open(URL(fileURLWithPath: log))
                            } else {
                                model.result = "尚无此连接的日志"
                            }
                        }
                        if row.pending == true { Button("放弃待应用版本") { model.perform("discard", row) } }
                        Divider()
                        Button("移除本机配置…", role: .destructive) { model.perform("delete", row) }.disabled(row.active)
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }.menuStyle(.borderlessButton).frame(width: 36).help("更多操作")
                }
            }
            if !row.error.isEmpty { Text(row.error).foregroundStyle(.red).textSelection(.enabled) }
            if row.file == nil {
                DisclosureGroup(isExpanded: $expanded) {
                    VStack(alignment: .leading, spacing: 5) {
                        if row.config.runtime {
                            if row.liveCodexProjects == true {
                                Text("使用当前 Codex 账号的项目目录")
                            } else {
                                Text("执行目录 \(row.liveRootCount ?? row.config.roots.count) 个")
                            }
                            if let listening = row.listening { Text(listening ? "本机端口已监听" : "本机端口未监听") }
                            if (row.liveGrantCount ?? row.config.grants.count) > 0 {
                                Text("单独项目 \(row.liveGrantCount ?? row.config.grants.count) 个")
                            }
                            if let first = row.liveDefault ?? row.config.roots.first { Text("默认目录  " + first) }
                        } else {
                            ForEach(row.notes ?? [], id: \.self) { Text($0) }
                            if let stamp = row.cacheTime {
                                Text("最近缓存更新  " + Date(timeIntervalSince1970: stamp).formatted())
                            }
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.top, 4).textSelection(.enabled)
                } label: {
                    HStack(spacing: 14) {
                        Text(row.auto == true ? "系统托管" : "手动启动")
                        Text(row.pid.map { "后台进程 " + String($0) } ?? "无后台进程")
                        if row.config.runtime {
                            if row.liveFullAccess == true {
                                Text("允许完全访问").foregroundStyle(.orange)
                            }
                            Text("文件 · " + (row.filesState ?? "未启用"))
                            if row.liveFiles ?? row.config.files,
                                let access = row.liveAccess ?? row.config.policy?.access
                            {
                                Text(access == "WRITE" ? "动态项目可读写" : "动态项目只读")
                            }
                        } else {
                            Text("转发详情")
                        }
                    }
                }.font(.callout).foregroundStyle(.secondary).padding(.leading, 40)
            }
        }.padding(.vertical, 16)
    }
}
