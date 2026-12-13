import Foundation
import Darwin

// Only this app target accesses this namespace. Cleanup runs once, in Bridge.shared's
// initializer, before the bridge (and therefore any Move In operation) becomes visible.
enum MoveStages {
    private static let name = ".node-move-staging"

    private static func directory(_ url: URL) -> Bool {
        var info = stat()
        return lstat(url.path, &info) == 0 && (info.st_mode & S_IFMT) == S_IFDIR
    }

    private static func stageName(_ name: String) -> Bool {
        guard let id = UUID(uuidString: name) else { return false }
        return id.uuidString == name
    }

    static func create(in root: URL) -> URL? {
        guard directory(root) else { return nil }
        let area = root.appendingPathComponent(name)
        guard mkdir(area.path, 0o700) == 0 || errno == EEXIST, directory(area) else { return nil }
        let stage = area.appendingPathComponent(UUID().uuidString)
        guard mkdir(stage.path, 0o700) == 0 else { return nil }
        return stage
    }

    static func publish(_ stage: URL, to owner: String, in root: URL) -> Bool {
        let area = root.appendingPathComponent(name)
        guard directory(root), directory(area), directory(stage),
              stage.path == area.appendingPathComponent(stage.lastPathComponent).path,
              stageName(stage.lastPathComponent),
              !owner.isEmpty, !owner.hasPrefix("."), !owner.contains("/"), !owner.utf8.contains(0)
        else { return false }
        return renamex_np(stage.path, root.appendingPathComponent(owner).path, UInt32(RENAME_EXCL)) == 0
    }

    static func cleanAtLaunch(in root: URL) {
        let area = root.appendingPathComponent(name)
        guard directory(root), directory(area),
              let names = try? FileManager.default.contentsOfDirectory(atPath: area.path) else { return }
        for entry in names where stageName(entry) {
            let stage = area.appendingPathComponent(entry)
            // A symlink at the candidate itself is never eligible. Removing a directory
            // with FileManager unlinks any contained symlinks; it does not follow them.
            if directory(stage) { try? FileManager.default.removeItem(at: stage) }
        }
    }
}
