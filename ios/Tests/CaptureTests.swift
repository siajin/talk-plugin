import XCTest
@testable import TokPlugin

final class CaptureTests: XCTestCase {
    func testReplayedNotificationAndIndependentRepeat() throws {
        var state = Archive()
        let date = Date()
        try state.insert(title: "가상 이름", subtitle: "", body: "메시지", date: date) { "[가림]" }
        try state.insert(title: "가상 이름", subtitle: "", body: "메시지", date: date) { XCTFail("replayed"); return "" }
        try state.insert(title: "가상 이름", subtitle: "", body: "메시지", date: date.addingTimeInterval(1)) { "[가림]" }
        XCTAssertEqual(state.entries.count, 2)
        let file = state.document()
        XCTAssertTrue(state.owns(file))
        XCTAssertFalse(Archive().owns(file))
        XCTAssertFalse(state.owns(file + Data("수정".utf8)))
        XCTAssertFalse(String(decoding: file, as: UTF8.self).contains("가상 이름"))
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(state), as: UTF8.self).contains("메시지"))
    }

    func testMaskFailureAndExpiry() throws {
        var state = Archive()
        XCTAssertThrowsError(try state.insert(title: "방", subtitle: "", body: "원문", date: Date()) { throw CaptureError.mask })
        XCTAssertTrue(state.entries.isEmpty)
        try state.insert(title: "방", subtitle: "", body: "표본", date: .distantPast) { "표본" }
        state.expire(now: Date())
        XCTAssertTrue(state.entries.isEmpty)
    }

    func testPendingSurvivesRestartWithRealModel() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = Storage(directory: dir)
        let date = Date()
        for _ in 0..<2 {
            _ = try await store.receive(title: "가상방", subtitle: "가상발신자", body: "가상발신자 test@example.com 회의", date: date)
        }
        let state = try JSONDecoder().decode(Archive.self, from: Data(contentsOf: dir.appendingPathComponent("archive.json")))
        XCTAssertTrue(state.pending)
        XCTAssertEqual(state.entries.count, 1)
        XCTAssertFalse(state.entries[0].body.contains("@"))
        XCTAssertFalse(state.entries[0].body.contains("가상발신자"))
        let status = try await Storage(directory: dir).retry()
        XCTAssertTrue(status.contains("1건"))
    }

    func testRetryUpdatesOnlyBoundDocument() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = Storage(directory: dir)
        let file = dir.appendingPathComponent("example.txt")
        var state = Archive()
        try state.document().write(to: file)
        let date = Date()
        for _ in 0..<2 {
            try state.insert(title: "연습방", subtitle: "", body: "회의 자료 확인", date: date) { "회의 자료 확인" }
            try await store.writeOwnedFile(file, state: state)
        }
        let content = try String(contentsOf: file, encoding: .utf8)
        XCTAssertEqual(content.components(separatedBy: "회의 자료 확인").count - 1, 1)
        let foreign = Archive().document()
        try foreign.write(to: file)
        do {
            try await store.writeOwnedFile(file, state: state)
            XCTFail("Another installation's document must be preserved")
        } catch CaptureError.foreignFile {}
        XCTAssertEqual(try Data(contentsOf: file), foreign)
    }
}
