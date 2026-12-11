import AppIntents
import Foundation

struct SaveKakaoNotification: AppIntent {
    static var title: LocalizedStringResource = "카톡 알림 저장"
    static var description = IntentDescription("카카오톡 알림을 기기에서 가린 뒤 연결한 Drive 문서를 갱신합니다.")
    static var openAppWhenRun = false
    static var authenticationPolicy: IntentAuthenticationPolicy = .alwaysAllowed

    @Parameter(title: "알림 제목") var noticeTitle: String?
    @Parameter(title: "알림 부제목") var subtitle: String?
    @Parameter(title: "알림 본문") var body: String
    @Parameter(title: "알림 날짜") var receivedAt: Date

    func perform() async throws -> some IntentResult & ReturnsValue<String> {
        let status = try await Storage.shared.receive(title: noticeTitle ?? "", subtitle: subtitle ?? "",
                                                     body: body, date: receivedAt)
        return .result(value: status)
    }
}
