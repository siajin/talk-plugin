import Foundation

/// Veil tokenizer and BIOES model shared with the Android build.
final class Privacy {
    private let env: ORTEnv
    private let session: ORTSession
    private let vocab: [String: Int64]
    private let output: String
    private static let words = try! NSRegularExpression(pattern: #"\p{sc=Han}|[\p{L}\p{M}\p{N}&&[^\p{sc=Han}]]+|[^\s]"#)
    private static let sensitive = #"(?i)엄마|아빠|어머니|아버지|배우자|남편|아내|병력|병명|우울증|당뇨|장애|병원|수술|유산|난임|종교|성적\s*지향|성생활|정당|노조|전과|범죄|항암|암\s*진단|치료|진단|투병|입원|정신과|복용|임신|비밀번호|패스워드|인증\s*(번호|코드)|계좌|주민\s*(등록)?번호|\b(otp|password|pin)\b"#
    private static let identifiers = #"(?i)(?:https?://|www\.)\S+|[\w.+%-]+@[\w.-]+\.[a-z]{2,}|[@＠][\p{L}\p{N}_.-]+|(?:\+?\d[\s()./-]*){6,}\d|[a-z]{1,4}\d{6,}"#

    init() throws {
        guard let model = Bundle.main.url(forResource: "model.int8", withExtension: "onnx", subdirectory: "veil"),
              let list = Bundle.main.url(forResource: "vocab", withExtension: "txt", subdirectory: "veil")
        else { throw CaptureError.mask }
        var dictionary: [String: Int64] = [:]
        for (index, word) in try String(contentsOf: list, encoding: .utf8).components(separatedBy: "\n").enumerated() {
            dictionary[word.trimmingCharacters(in: .newlines)] = Int64(index)
        }
        vocab = dictionary
        env = try ORTEnv(loggingLevel: .error)
        let options = try ORTSessionOptions()
        try options.setIntraOpNumThreads(2)
        session = try ORTSession(env: env, modelPath: model.path, sessionOptions: options)
        guard let name = try session.outputNames().first else { throw CaptureError.mask }
        output = name
    }

    private func tensor(_ data: [Int64]) throws -> ORTValue {
        let bytes = data.withUnsafeBytes { NSMutableData(bytes: $0.baseAddress!, length: $0.count) }
        return try ORTValue(tensorData: bytes, elementType: .int64, shape: [1, NSNumber(value: data.count)])
    }

    func mask(_ body: String, names: [String]) throws -> String {
        var text = body.precomposedStringWithCompatibilityMapping
        if text.range(of: Self.sensitive, options: .regularExpression) != nil { return "[민감 내용]" }
        for name in names where !name.isEmpty {
            text = text.replacingOccurrences(of: name.precomposedStringWithCompatibilityMapping, with: "[가림]", options: .caseInsensitive)
        }
        text = text.replacingOccurrences(of: Self.identifiers, with: "[식별정보]", options: .regularExpression)
        text = text.replacingOccurrences(of: #"[\p{Cc}\p{Cf}]"#, with: " ", options: .regularExpression)
        let source = text as NSString
        let spans = Self.words.matches(in: text, range: NSRange(location: 0, length: source.length)).map(\.range)
        var tokens: [(id: Int64, word: Int)] = []
        var hidden = Set<Int>()
        for (word, span) in spans.enumerated() {
            let letters = Array(source.substring(with: span).unicodeScalars)
            var start = 0
            var pieces: [Int64] = []
            while start < letters.count && letters.count <= 100 {
                var end = letters.count
                while end > start {
                    let candidate = (start == 0 ? "" : "##") + String(String.UnicodeScalarView(letters[start..<end]))
                    if let id = vocab[candidate] { pieces.append(id); break }
                    end -= 1
                }
                if end == start { break }
                start = end
            }
            if start != letters.count { pieces = [1]; hidden.insert(word) }
            tokens.append(contentsOf: pieces.map { ($0, word) })
        }
        var offset = 0
        while offset < tokens.count {
            let part = Array(tokens[offset..<min(offset + 510, tokens.count)])
            let ids: [Int64] = [2] + part.map(\.id) + [3]
            let inputs = try ["input_ids": tensor(ids), "attention_mask": tensor(Array(repeating: 1, count: ids.count)),
                              "token_type_ids": tensor(Array(repeating: 0, count: ids.count))]
            guard let prediction = try session.run(withInputs: inputs, outputNames: [output], runOptions: nil)[output]
            else { throw CaptureError.mask }
            let bytes = try prediction.tensorData()
            guard bytes.length == ids.count * 129 * MemoryLayout<Float>.stride else { throw CaptureError.mask }
            let scores = bytes.bytes.assumingMemoryBound(to: Float.self)
            for (i, token) in part.enumerated() {
                let row = scores.advanced(by: (i + 1) * 129)
                var best = 0
                for j in 0..<129 {
                    guard row[j].isFinite else { throw CaptureError.mask }
                    if row[j] > row[best] { best = j }
                }
                if best != 0 { hidden.insert(token.word) }
            }
            if offset + part.count == tokens.count { break }
            offset += 382
        }
        let result = NSMutableString(string: text)
        for word in hidden.sorted(by: >) { result.replaceCharacters(in: spans[word], with: "[가림]") }
        return result as String
    }
}
