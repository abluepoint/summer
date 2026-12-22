import AppKit

// Only the installed copy may retire older user installations. Never scan downloads or backups.
func retireDuplicates() throws {
    let fm = FileManager.default
    let apps = fm.homeDirectoryForCurrentUser.appendingPathComponent("Applications")
    guard Bundle.main.bundleURL.path == apps.appendingPathComponent("Summer Client.app").path,
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
        let id = Bundle.main.bundleIdentifier
    else { return }
    let active = NSRunningApplication.runningApplications(withBundleIdentifier: id)
    for item in try fm.contentsOfDirectory(at: apps, includingPropertiesForKeys: nil) {
        let candidate: URL
        if item.lastPathComponent.range(of: #"^summer-client-\d+\.\d+\.\d+-macos-(arm64|x86_64)( \d+)?$"#, options: .regularExpression) != nil {
            candidate = item.appendingPathComponent("Summer Client.app")
        } else if item.lastPathComponent.range(of: #"^Summer Client \d+\.app$"#, options: .regularExpression) != nil {
            candidate = item
        } else { continue }
        guard candidate.resolvingSymlinksInPath().path == candidate.path,
            let old = Bundle(url: candidate), old.bundleIdentifier == id,
            let number = old.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
            number.compare(version, options: .numeric) != .orderedDescending,
            !active.contains(where: { $0.bundleURL?.path == candidate.path })
        else { continue }
        let check = Process()
        check.executableURL = URL(fileURLWithPath: "/usr/sbin/lsof")
        check.arguments = ["-t", "+D", candidate.path]
        check.standardOutput = FileHandle.nullDevice
        try check.run()
        check.waitUntilExit()
        if check.terminationStatus == 1 {
            try fm.trashItem(at: candidate, resultingItemURL: nil)
        }
    }
}
