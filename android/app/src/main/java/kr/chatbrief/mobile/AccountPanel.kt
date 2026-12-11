package kr.chatbrief.mobile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun uiError(error: Throwable): String =
    when (error) {
        is NotionFailure -> error.message ?: "노션 권한을 확인하세요."
        is BrokerError ->
            when (error.status) {
                400,
                401,
                403 -> "인증 요청이 만료되었거나 허용되지 않았습니다. 다시 연결하세요."
                429 -> "잠시 후 다시 시도하세요."
                else -> "인증 서버가 응답하지 않았습니다 (HTTP ${error.status})."
            }
        is IOException -> "인터넷 연결과 인증 서버 주소를 확인하세요."
        is IllegalStateException,
        is IllegalArgumentException -> error.message ?: "연결 설정을 확인하세요."
        else -> "작업을 마치지 못했습니다. 연결 설정을 확인하세요."
    }

@Composable
internal fun AccountPanel(activity: MainActivity, owner: String, refresh: () -> Unit) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf(Connection.origin) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    var choosing by remember { mutableStateOf(false) }
    var pages by remember { mutableStateOf(emptyList<NotionPage>()) }
    var picked by remember { mutableStateOf<NotionPage?>(null) }
    val staged = Connection.staged()
    val active = Connection.session()
    val pending = Connection.oauthPending
    val unlinking = Connection.waitingToUnlink
    val canTap = !busy && !activity.connecting
    fun run(block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            message = ""
            activity.callbackStatus = ""
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = uiError(e)
            } finally {
                busy = false
                refresh()
            }
        }
    }
    fun begin() {
        run {
            if (Connection.origin.isBlank()) {
                editing = true
                message = "배포한 인증 서버 주소를 입력하세요."
            } else {
                val link = Connection.begin()
                activity.startActivity(Intent(Intent.ACTION_VIEW, link))
            }
        }
    }
    fun list() {
        val stage = staged ?: return
        run {
            pages =
                withContext(Dispatchers.IO) {
                    NotionClient(stage.access, activity.applicationContext).listPages()
                }
            choosing = true
        }
    }
    Panel {
        Text(
            when {
                active != null -> active.name.ifBlank { "연결한 노션" }
                staged != null -> "브리핑 페이지 선택"
                owner.isBlank() -> "대화 보관 시작"
                else -> "기기에만 보관 중"
            },
            style = MaterialTheme.typography.titleLarge,
        )
        if (owner.isBlank() && staged == null) {
            Button(
                enabled = canTap,
                onClick = { run { withContext(Dispatchers.IO) { Connection.startOffline() } } },
            ) {
                Text("기기에만 시작")
            }
        }
        if (active == null && staged == null) {
            Text("자동 공유를 켜면 기기에서 개인정보를 가린 대화 본문 전체를 비공개 노션에 저장합니다. 가림 결과를 미리 확인하세요.")
            OutlinedButton(enabled = canTap, onClick = { begin() }) {
                Text(if (pending) "노션 로그인 다시 열기" else "노션 로그인으로 연결")
            }
            if (pending)
                TextButton(
                    onClick = {
                        Connection.cancelBrowser()
                        refresh()
                    }
                ) {
                    Text("진행 중인 연결 취소")
                }
            if (!pending && (BuildConfig.DEBUG || BuildConfig.BROKER_ORIGIN.isBlank()))
                TextButton(onClick = { editing = !editing }) { Text("인증 서버 설정") }
            if (editing && !pending) {
                OutlinedTextField(
                    address,
                    { address = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("인증 서버 HTTPS 주소") },
                    singleLine = true,
                )
                TextButton(
                    onClick = {
                        run {
                            Connection.configure(address)
                            address = Connection.origin
                            editing = false
                            message = "저장했습니다."
                        }
                    }
                ) {
                    Text("주소 저장")
                }
            }
        }
        if (staged != null) {
            Text(staged.name + "에서 톡플러그인이 사용할 비공개 상위 페이지 하나를 선택하세요.")
            Button(enabled = canTap, onClick = { list() }) { Text("허용한 페이지 보기") }
            TextButton(
                enabled = canTap,
                onClick = { run { withContext(Dispatchers.IO) { Connection.dropStage() } } },
            ) {
                Text("연결 취소")
            }
        }
        if (active != null) {
            Text("브리핑 페이지 · " + active.pageTitle)
            TextButton(
                onClick = {
                    val pageUrl = "https://www.notion.so/" + active.parent.replace("-", "")
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl)))
                }
            ) {
                Text("노션 페이지 열기")
            }
            Text("피클에서 Notion을 연결한 뒤 이 페이지에서 내 할 일과 약속시간을 질문하세요. 피클의 이용 가능 연결은 계정에 따라 다릅니다.")
            Text(
                "휴대폰이 오프라인이면 노션의 만료 항목 정리와 공유 해제는 다음 동기화 때 반영됩니다.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                SyncState.stamp(activity, owner)
                    .takeIf { it > 0 }
                    ?.let { "마지막 동기화 " + displayTime(it) } ?: "동기화 대기 중"
            )
            SyncState.status(activity, owner).takeIf { it.isNotBlank() }?.let { Text(it) }
            if (unlinking) Text("연결 해제 대기 · 인터넷에 연결되면 공유된 브리핑을 정리하고 노션 연결을 해제합니다.")
            OutlinedButton(
                onClick = {
                    SyncWorker.enqueue(activity)
                    message = "동기화를 요청했습니다."
                }
            ) {
                Text("지금 동기화")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!unlinking)
                    TextButton(enabled = canTap, onClick = { confirm = "unlink" }) {
                        Text("노션 연결 해제")
                    }
                TextButton(enabled = canTap, onClick = { begin() }) { Text("노션 다시 인증") }
            }
            if (unlinking)
                TextButton(enabled = canTap, onClick = { confirm = "forget" }) {
                    Text("노션 접근을 잃었어요")
                }
        } else if (owner.startsWith("offline:") && staged == null) {
            TextButton(enabled = canTap, onClick = { confirm = "wipe" }) { Text("기기 자료 삭제") }
        }
        if (activity.callbackStatus.isNotBlank()) Text(activity.callbackStatus)
        if (message.isNotBlank()) Text(message)
        if (!canTap) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("브리핑을 둘 페이지") },
            text = {
                LazyColumn {
                    if (pages.isEmpty())
                        item { Text("사용 가능한 페이지가 없습니다. 비공개 페이지를 만든 뒤 노션 인증에서 그 페이지에 권한을 주세요.") }
                    items(pages, key = { it.id }) { page ->
                        TextButton(
                            onClick = {
                                picked = page
                                choosing = false
                                confirm = "activate"
                            }
                        ) {
                            Text(page.title.ifBlank { "제목 없음" })
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("닫기") } },
        )
    }
    if (confirm.isNotBlank()) {
        val action = confirm
        val (heading, detail) =
            when (action) {
                "activate" ->
                    "이 페이지에 연결" to
                        "‘${picked?.title.orEmpty()}’에 개인정보를 가린 대화 전체를 기록합니다. 대화방마다 자동 공유를 직접 켤 수 있습니다. 이 페이지를 볼 수 있는 사람과 연결된 비서도 내용을 볼 수 있습니다."
                "unlink" ->
                    "노션 연결 해제" to
                        "공유된 브리핑을 정리한 뒤 노션 권한을 철회합니다. 휴대폰의 대화는 보관 기간까지 남습니다. 피클이 이미 저장한 답변은 피클에서 관리하세요."
                "forget" ->
                    "기기의 연결 정보만 지우기" to
                        "노션과 연결할 수 없어 남은 브리핑을 지우거나 노션 권한을 철회하지 못합니다. 해당 노션 페이지와 연결된 앱 권한은 노션에서 직접 삭제하세요. 기기 원문은 보관합니다."
                else -> "기기 자료 삭제" to "이 휴대폰의 방 선택과 보관된 대화를 삭제합니다."
            }
        AlertDialog(
            onDismissRequest = { confirm = "" },
            title = { Text(heading) },
            text = { Text(detail) },
            dismissButton = { TextButton(onClick = { confirm = "" }) { Text("취소") } },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = ""
                        run {
                            withContext(Dispatchers.IO) {
                                when (action) {
                                    "activate" -> Connection.activate(checkNotNull(picked).id)
                                    "unlink" -> Connection.requestUnlink()
                                    "forget" ->
                                        Connection.completeUnlink(checkNotNull(active), false)
                                    else -> Connection.resetLocal()
                                }
                            }
                            picked = null
                            SyncWorker.enqueue(activity)
                        }
                    }
                ) {
                    Text(if (action == "activate") "연결" else heading)
                }
            },
        )
    }
}
