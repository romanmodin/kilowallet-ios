import Foundation
import Darwin

@main
struct StageTests {
    static func main() throws {
        let fm = FileManager.default
        let tmp = fm.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try fm.createDirectory(at: tmp, withIntermediateDirectories: false)
        defer { try? fm.removeItem(at: tmp) }
        let root = tmp.appendingPathComponent("lnd")
        func dir(_ url: URL) throws { try fm.createDirectory(at: url, withIntermediateDirectories: false) }
        func marker(_ url: URL) throws { try Data([42]).write(to: url.appendingPathComponent("proof")) }
        func intact(_ url: URL) -> Bool { (try? Data(contentsOf: url.appendingPathComponent("proof"))) == Data([42]) }
        func exists(_ url: URL) -> Bool { fm.fileExists(atPath: url.path) }
        MoveStages.cleanAtLaunch(in: root)
        precondition(!exists(root))
        try dir(root)
        let old = root.appendingPathComponent("existing-wallet")
        try dir(old); try marker(old)
        let legacy = root.appendingPathComponent(".move-" + UUID().uuidString)
        try dir(legacy); try marker(legacy)
        guard let interrupted = MoveStages.create(in: root), let ready = MoveStages.create(in: root) else { fatalError("no stages") }
        try marker(interrupted); try marker(ready)
        let area = ready.deletingLastPathComponent()
        let retained = area.appendingPathComponent("other-backup")
        try dir(retained); try marker(retained)
        let lowercase = area.appendingPathComponent("abcdefab-cdef-4fab-afab-abcdefabcdef")
        try dir(lowercase); try marker(lowercase)
        let file = area.appendingPathComponent(UUID().uuidString)
        try Data([99]).write(to: file)
        let link = area.appendingPathComponent(UUID().uuidString)
        try fm.createSymbolicLink(at: link, withDestinationURL: old)
        try fm.createSymbolicLink(at: interrupted.appendingPathComponent("nested-link"), withDestinationURL: old)
        precondition(!MoveStages.publish(link, to: "other", in: root))
        precondition(!MoveStages.publish(legacy, to: "other", in: root))
        precondition(!MoveStages.publish(ready, to: "../sibling", in: root))
        precondition(!MoveStages.publish(ready, to: "existing-wallet", in: root))
        precondition(intact(ready) && intact(old))
        precondition(MoveStages.publish(ready, to: "destination", in: root))
        let destination = root.appendingPathComponent("destination")
        for _ in 0..<2 {
            MoveStages.cleanAtLaunch(in: root)
            precondition(!exists(interrupted) && !exists(ready))
            precondition(intact(old) && intact(destination) && intact(legacy))
            precondition(intact(retained) && intact(lowercase))
            precondition((try? Data(contentsOf: file)) == Data([99]))
            precondition((try? fm.destinationOfSymbolicLink(atPath: link.path)) == old.path)
        }
        let orphan = area.appendingPathComponent(UUID().uuidString)
        try dir(orphan); try marker(orphan)
        let fakeRoot = tmp.appendingPathComponent("linked-root")
        try fm.createSymbolicLink(at: fakeRoot, withDestinationURL: root)
        MoveStages.cleanAtLaunch(in: fakeRoot)
        precondition(intact(orphan) && MoveStages.create(in: fakeRoot) == nil)
        let otherRoot = tmp.appendingPathComponent("other-lnd"); try dir(otherRoot)
        try fm.createSymbolicLink(at: otherRoot.appendingPathComponent(area.lastPathComponent), withDestinationURL: area)
        MoveStages.cleanAtLaunch(in: otherRoot)
        precondition(intact(orphan) && MoveStages.create(in: otherRoot) == nil)
        print("PASS: interrupted stage removed, published and unrelated data preserved, links not followed, and exclusive publish enforced")
    }
}
