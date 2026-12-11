import SwiftUI
import UniformTypeIdentifiers

struct TextDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText] }
    let bytes: Data
    init(_ bytes: Data) { self.bytes = bytes }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CaptureError.unavailable }
        bytes = data
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: bytes)
    }
}

@main
struct TokPluginApp: App {
    var body: some Scene { WindowGroup { Setup() } }
}

private struct Setup: View {
    @Environment(\.scenePhase) private var phase
    @State private var status = ""
    @State private var document: TextDocument?
    @State private var exporting = false
    @State private var opening = false

    private func refresh() async {
        do { status = try await Storage.shared.retry() }
        catch { status = "기기 보관함을 열 수 없습니다. 잠금 해제 후 다시 시도하세요." }
    }

    var body: some View {
        NavigationStack {
            List {
                Section("내 Google Drive") {
                    Text("파일 앱의 둘러보기에서 Google Drive를 켜세요. 전용 파일을 내 드라이브에 저장하고, 같은 파일을 한 번 선택하면 연결됩니다.")
                    Button("1. 전용 문서 만들기") {
                        Task {
                            do {
                                document = try await TextDocument(Storage.shared.template())
                                exporting = true
                            } catch { status = "문서를 준비하지 못했어요." }
                        }
                    }
                    Button("2. 저장한 문서 연결") { opening = true }
                }
                Section("카톡 수집") {
                    Text("iOS 27 단축어에서 카카오톡 알림을 받을 때 ‘카톡 알림 저장’을 실행하세요. 본문과 날짜는 원래 알림의 속성을 선택하세요.")
                }
                Section("저장 상태") {
                    Text(status)
                    Button("다시 동기화") { Task { await refresh() } }
                }
            }
            .navigationTitle("톡플러그인")
            .task { await refresh() }
            .onChange(of: phase) { value in
                if value == .active { Task { await refresh() } }
            }
            .fileExporter(isPresented: $exporting, document: document, contentType: .plainText,
                          defaultFilename: "톡플러그인-iPhone") { response in
                if case .success = response { status = "만든 문서를 ‘2. 저장한 문서 연결’에서 선택하세요." }
            }
            .fileImporter(isPresented: $opening, allowedContentTypes: [.plainText]) { response in
                guard case .success(let url) = response else { return }
                Task {
                    do { status = try await Storage.shared.connect(url) }
                    catch { status = (error as? CaptureError)?.errorDescription ?? "파일 쓰기 권한을 확인하세요." }
                }
            }
        }
        .tint(Color(red: 0.08, green: 0.40, blue: 0.27))
    }
}
