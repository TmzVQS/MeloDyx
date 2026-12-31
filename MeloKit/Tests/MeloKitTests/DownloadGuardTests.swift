import XCTest
@testable import MeloKit

final class DownloadGuardTests: XCTestCase {
    func testCoupeCircuit() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let g = DownloadGuard(folder: dir)
        XCTAssertEqual(g.runaways(now: 1000), [])
        g.noteDone("a", now: 1000)
        XCTAssertEqual(g.runaways(now: 2000), [])
        g.noteDone("a", now: 2000)
        XCTAssertEqual(DownloadGuard(folder: dir).runaways(now: 3000), ["a"], "gardé après relance")
        XCTAssertEqual(g.runaways(now: 86_402_500), [], "le lendemain, de nouveau possible")
    }
}
