import CryptoKit
import Foundation

enum CaptureError: LocalizedError {
    case mask, foreignFile, unavailable, empty, missingDate
    var errorDescription: String? {
        switch self {
        case .mask: return "기기에서 개인정보를 가리지 못했습니다. 저장을 중단했습니다."
        case .foreignFile: return "이 설치에서 만든 전용 문서를 선택하세요. 외부에서 편집한 파일은 덮어쓰지 않습니다."
        case .unavailable: return "파일을 열 수 없습니다. Drive 연결을 확인하세요."
        case .empty: return "알림 본문이 비어 있습니다."
        case .missingDate: return "단축어에서 원래 알림의 날짜를 전달하세요."
        }
    }
}

struct Entry: Codable {
    let id: String
    let room: String
    let date: Date
    let body: String
}

struct Archive: Codable {
    private var secret = Data(SymmetricKey(size: .bits256).withUnsafeBytes { Array($0) })
    var bookmark: Data?
    var pending = false
    var entries: [Entry] = []

    // Length prefixes keep separate notification fields unambiguous.
    func signature(_ fields: [String]) -> String {
        var data = Data()
        for field in fields {
            let bytes = Data(field.utf8)
            data.append(contentsOf: "\(bytes.count):".utf8)
            data.append(bytes)
        }
        return HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: secret))
            .map { String(format: "%02x", $0) }.joined()
    }

    mutating func insert(title: String, subtitle: String, body: String, date: Date,
                         mask: () throws -> String) throws {
        guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw CaptureError.empty }
        let milliseconds = String(Int64((date.timeIntervalSince1970 * 1000).rounded()))
        let id = signature(["event", milliseconds, title, subtitle, body])
        guard !entries.contains(where: { $0.id == id }) else { return }
        let alias = title.isEmpty ? "미확인" : String(signature(["room", title]).prefix(10))
        entries.append(Entry(id: id, room: alias, date: date, body: try mask()))
        pending = true
    }

    mutating func expire(now: Date) {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(identifier: "Asia/Seoul")!
        let start = cal.date(byAdding: .day, value: -29, to: cal.startOfDay(for: now))!
        let count = entries.count
        entries.removeAll { $0.date < start }
        if count != entries.count { pending = true }
    }

    private static let heading = "톡플러그인 · 받은 카톡 (iPhone)\n"
    func document() -> Data {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = TimeZone(identifier: "Asia/Seoul")
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
        var lines = ["시각 기준: 카카오톡 알림 도착 시각 · 한국 시간 (Asia/Seoul)",
                     "대화 표시는 알림 제목 기준입니다. 아래 본문은 수신 알림의 인용문입니다."]
        let groups = Dictionary(grouping: entries, by: \.room)
        for room in groups.keys.sorted() {
            lines.append("\n대화 \(room)")
            let sorted = groups[room]!.sorted { $0.date < $1.date }
            for entry in sorted {
                let line = entry.body.components(separatedBy: .newlines).joined(separator: " ")
                lines.append("\(formatter.string(from: entry.date)) | \(line)")
            }
        }
        let payload = lines.joined(separator: "\n") + "\n"
        return Data((Self.heading + signature(["file", payload]) + "\n" + payload).utf8)
    }

    func owns(_ file: Data) -> Bool {
        guard let text = String(data: file, encoding: .utf8), text.hasPrefix(Self.heading) else { return false }
        let rest = text.dropFirst(Self.heading.count)
        guard let newline = rest.firstIndex(of: "\n") else { return false }
        let payload = String(rest[rest.index(after: newline)...])
        return rest[..<newline] == signature(["file", payload])
    }
}

actor Storage {
    static let shared = Storage()
    private var privacy: Privacy?
    private let stateFile: URL

    init(directory: URL? = nil) {
        let library = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        stateFile = (directory ?? library.appendingPathComponent("TokPlugin", isDirectory: true)).appendingPathComponent("archive.json")
    }

    private func save(_ state: Archive) throws {
        var dir = stateFile.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try dir.setResourceValues(values)
        try JSONEncoder().encode(state).write(to: stateFile, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    private func load() throws -> Archive {
        do { return try JSONDecoder().decode(Archive.self, from: Data(contentsOf: stateFile)) }
        catch let error as NSError where error.domain == NSCocoaErrorDomain && error.code == NSFileReadNoSuchFileError {
            let new = Archive()
            try save(new)
            return new
        }
    }

    func template() throws -> Data {
        var copy = try load()
        copy.entries = []
        return copy.document()
    }

    func receive(title: String, subtitle: String, body: String, date: Date) throws -> String {
        var state = try load()
        try state.insert(title: title, subtitle: subtitle, body: body, date: date) {
            if privacy == nil { privacy = try Privacy() }
            return try privacy!.mask(body, names: [title, subtitle])
        }
        state.expire(now: Date())
        if state.pending { try save(state) } // Durable before asking a third-party file provider to write.
        return try flush(&state)
    }

    func connect(_ url: URL) throws -> String {
        guard url.startAccessingSecurityScopedResource() else { throw CaptureError.unavailable }
        defer { url.stopAccessingSecurityScopedResource() }
        var state = try load()
        state.bookmark = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
        state.pending = true
        state.expire(now: Date())
        try writeOwnedFile(url, state: state)
        state.pending = false
        try save(state)
        return "연결됨 · 알림 \(state.entries.count)건"
    }

    func retry() throws -> String {
        var state = try load()
        state.expire(now: Date())
        if state.pending { try save(state) }
        return try flush(&state)
    }

    private func flush(_ state: inout Archive) throws -> String {
        guard let bookmark = state.bookmark else { return "Drive 파일 연결 필요 · 기기 보관 \(state.entries.count)건" }
        if state.pending {
            do {
                var stale = false
                let url = try URL(resolvingBookmarkData: bookmark, options: [.withoutUI], relativeTo: nil, bookmarkDataIsStale: &stale)
                guard url.startAccessingSecurityScopedResource() else { throw CaptureError.unavailable }
                defer { url.stopAccessingSecurityScopedResource() }
                try writeOwnedFile(url, state: state)
                if stale { state.bookmark = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil) }
            } catch {
                return "기기에 보관됨 · Drive 저장 대기. Drive 로그인을 확인하고 파일을 다시 연결하세요."
            }
            state.pending = false
            try save(state)
        }
        return "연결됨 · 알림 \(state.entries.count)건"
    }

    // Coordinate ownership check and atomic replacement together. A retry regenerates the same snapshot.
    private func writeOwnedFile(_ url: URL, state: Archive) throws {
        var error: NSError?
        var result: Result<Void, Error>?
        NSFileCoordinator().coordinate(writingItemAt: url, options: .forReplacing, error: &error) { coordinated in
            result = Result {
                guard try state.owns(Data(contentsOf: coordinated)) else { throw CaptureError.foreignFile }
                try state.document().write(to: coordinated, options: .atomic)
            }
        }
        if let error { throw error }
        guard let result else { throw CaptureError.unavailable }
        try result.get()
    }
}
