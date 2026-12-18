import AppKit
import Foundation

/// Profiles are selected explicitly. Files appearing in the folder never run automatically.
final class Connections: NSObject {
    private let base = FileManager.default.homeDirectoryForCurrentUser
        .appendingPathComponent("Library/Application Support/abluepoint/summer-client")
    private let binary = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/summer-client")
    private var running = [URL: Process]()

    private struct Profile: Decodable {
        let name: String
        let args: [String]
    }
    private struct Status: Decodable {
        let pid: Int32
        let state: String
    }
    private func read<T: Decodable>(_ file: URL) -> T? {
        var info = stat()
        guard lstat(file.path, &info) == 0, info.st_uid == getuid(),
              info.st_mode & S_IFMT == S_IFREG, info.st_mode & 0o077 == 0, info.st_size <= 1048576,
              let data = try? Data(contentsOf: file) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }

    private func state(_ profile: URL) -> String? {
        let prefix = profile.deletingPathExtension()
        guard let status: Status = read(prefix.appendingPathExtension("status")),
              status.pid > 1, kill(status.pid, 0) == 0 else { return nil }
        let fd = open(prefix.appendingPathExtension("lock").path, O_RDONLY | O_NOFOLLOW | O_NONBLOCK)
        guard fd >= 0 else { return nil }
        defer { close(fd) }
        return flock(fd, LOCK_SH | LOCK_NB) == -1 && errno == EWOULDBLOCK ? status.state : nil
    }

    func render(_ menu: NSMenu) {
        for (type, title) in [("runtime", "运行时连接"), ("network", "网络连接")] {
            let folder = base.appendingPathComponent(type)
            let parent = NSMenuItem(title: title, action: nil, keyEquivalent: "")
            let list = NSMenu()
            parent.submenu = list
            menu.addItem(parent)
            let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
            for url in files.filter({ $0.pathExtension == "json" }).sorted(by: { $0.path < $1.path }) {
                guard let profile: Profile = read(url), !profile.name.isEmpty else { continue }
                let external = state(url)
                let owned = running[url] != nil
                let label = external ?? (owned ? "正在启动" : "已停止")
                let item = NSMenuItem(title: "\(profile.name) · \(label)", action: #selector(toggle), keyEquivalent: "")
                item.target = self
                item.representedObject = url
                item.toolTip = external != nil && !owned ? "由后台服务管理" : (owned ? "停止连接" : "启动连接")
                if !owned && external != nil { item.action = nil }
                list.addItem(item)
            }
            if !list.items.isEmpty { list.addItem(.separator()) }
            let open = NSMenuItem(title: "管理连接配置…", action: #selector(manage), keyEquivalent: "")
            open.target = self
            open.representedObject = folder
            list.addItem(open)
        }
    }

    @objc private func manage(_ item: NSMenuItem) {
        guard let folder = item.representedObject as? URL else { return }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true,
                                                    attributes: [.posixPermissions: 0o700])
            NSWorkspace.shared.open(folder)
        } catch { NSAlert(error: error).runModal() }
    }

    @objc private func toggle(_ item: NSMenuItem) {
        guard let url = item.representedObject as? URL, let profile: Profile = read(url) else { return }
        let process = running[url]
        if process == nil && state(url) != nil { return }
        let alert = NSAlert()
        alert.messageText = (process == nil ? "启动连接 " : "停止连接 ") + profile.name
        alert.informativeText = process == nil ? "请核对本机配置中的程序、目录和权限。\n\(url.path)" : "正在进行的任务或转发可能中断。"
        alert.addButton(withTitle: process == nil ? "启动" : "停止")
        alert.addButton(withTitle: "取消")
        guard alert.runModal() == .alertFirstButtonReturn else { return }
        if let process { if process.isRunning { process.terminate() }; return }
        let child = Process()
        child.executableURL = binary
        child.arguments = url.deletingLastPathComponent().lastPathComponent == "runtime"
            ? ["runtime","start",url.path] : ["network","--profile",url.path]
        child.terminationHandler = { [weak self] task in
            DispatchQueue.main.async {
                self?.running.removeValue(forKey: url)
                if task.terminationReason == .exit && task.terminationStatus != 0 {
                    let error = NSAlert()
                    error.messageText = "连接启动失败或已断开"
                    error.informativeText = profile.name + " · 请核对配置、目录权限和端口占用。"
                    error.runModal()
                }
            }
        }
        do { try child.run(); running[url] = child }
        catch { NSAlert(error: error).runModal() }
    }

    func stop() {
        for process in running.values where process.isRunning { process.terminate() }
    }
}
