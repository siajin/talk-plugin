package kr.chatbrief.mobile

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*

internal const val KAKAO = "com.kakao.talk"

private fun visibleBody(raw: CharSequence?): String? = raw?.toString()?.trim()?.takeIf {
    it.isNotEmpty() && it.length <= 32_000 && !it.endsWith('…') && !it.endsWith("...") &&
        it !in setOf("새 메시지가 있습니다.", "새로운 메시지가 있습니다.", "메시지가 도착했습니다.", "내용이 숨겨졌습니다.")
}

// Both callbacks deliver immutable observations to one writer, never a plaintext broadcast.
@OptIn(ExperimentalCoroutinesApi::class)
private val captureDispatcher = Dispatchers.IO.limitedParallelism(1)
private fun serviceScope() = CoroutineScope(SupervisorJob() + captureDispatcher +
    CoroutineExceptionHandler { _, _ -> android.util.Log.w("TalkPlugin","대화 저장 실패") })

class KakaoNotices : NotificationListenerService() {
    private val scope = serviceScope()

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeNotifications?.forEach(::onNotificationPosted)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != KAKAO || sbn.user != android.os.Process.myUserHandle()) return
        val owner = CaptureCore.currentOwner() ?: return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        scope.launch {
            val data = decodeKakaoNotice(n,sbn.key,sbn.postTime) ?: return@launch
            val chatNotice = n.category == Notification.CATEGORY_MESSAGE || !n.shortcutId.isNullOrBlank() ||
                !n.extras?.getCharSequence(Notification.EXTRA_SUB_TEXT).isNullOrBlank() ||
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) != null
            CaptureCore.observeLive(owner,data.first,n.shortcutId,data.second,discover=chatNotice)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName != KAKAO || sbn.user != android.os.Process.myUserHandle()) return
        val owner = CaptureCore.currentOwner() ?: return
        scope.launch { CaptureCore.endPlainNotice(owner,Vault.tag("notice-slot",sbn.key)) }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}

/** Plain Kakao extras mapping adapted from deunlee/Read-KakaoTalk-Message (MIT).
 * MessagingStyle may replay its entire history whenever a single new message arrives. */
internal fun decodeKakaoNotice(n: Notification, key: String, posted: Long): Pair<String,List<NoticeText>>? {
    val e = n.extras ?: return null
    val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
    val sub = e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()?.takeIf(String::isNotEmpty)
    val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.takeIf(String::isNotEmpty)
    val structured = style?.messages.orEmpty()
    val conversation = style?.conversationTitle?.toString()?.trim()?.takeIf(String::isNotEmpty)
    val room = conversation ?: sub ?: if (structured.isNotEmpty()) {
        if (style?.isGroupConversation == true) return null
        structured.mapNotNull { it.person?.name?.toString() }.distinct().singleOrNull()
    } else title
    if (room.isNullOrBlank() || room == "카카오톡") return null
    val occurrences = mutableMapOf<String,Int>()
    fun item(body: String, name: String, sent: Long, identity: String): NoticeText {
        val hash = Vault.tag("notice",normalizedLive(name),normalizedLive(body),identity)
        val count = occurrences.getOrDefault(hash,0)
        occurrences[hash] = count + 1
        return NoticeText(LiveText(body,"OTHER",name),sent,"$hash.$count")
    }
    val messages = if (structured.isNotEmpty()) structured.mapNotNull { msg ->
        val body = visibleBody(msg.text) ?: return@mapNotNull null
        val author = msg.person?.name?.toString()?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        if (msg.timestamp <= 0L) return@mapNotNull null
        item(body,author,msg.timestamp,msg.timestamp.toString())
    } else {
        if (n.category != null && n.category != Notification.CATEGORY_MESSAGE) return null
        val body = visibleBody(e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT)) ?: return null
        val author = title ?: return null
        val sent = n.`when`.takeIf { it > 0 }
        listOf(item(body,author,sent ?: posted,(sent ?: posted).toString()).copy(
            slot=Vault.tag("notice-slot",key), occurredAt=sent))
    }
    return room to messages
}

class KakaoScreen : AccessibilityService() {
    private val scope = serviceScope()
    private val changes = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (reader?.isActive == true) return
        reader = scope.launch {
            for (event in changes) {
                delay(80)
                captureWindow()
            }
        }
    }

    private var reader: Job? = null
    // Android may rebind accessibility without closing the current Kakao activity.
    // Only relative row identities survive a rebind; no view or plaintext is retained.
    private companion object { val positions = ViewportPositions() }

    private suspend fun captureWindow() {
        val owner = CaptureCore.currentOwner() ?: return
        fun frame(): Pair<Int,KakaoFrame>? {
            val root = rootInActiveWindow ?: return null
            if (root.packageName?.toString() != KAKAO) return null
            return readKakaoWindow(root, resources.displayMetrics.widthPixels, System.currentTimeMillis(),
                android.text.format.DateFormat.is24HourFormat(this))?.let { root.windowId to it }
        }
        val observedAt = System.currentTimeMillis()
        val first = frame()
        if (first == null) { positions.forget(); return }
        // Recycling and activity transitions can temporarily pair an old bubble with a
        // different date header or profile. Only an independently stable layout is evidence.
        delay(210)
        val confirmed = frame()
        if (confirmed != first || owner != CaptureCore.currentOwner()) {
            changes.trySend(Unit)
            return
        }
        val (_, view) = first
        val start = positions.begin("$owner/${view.title}",view.rows)
        if (view.texts.isEmpty()) return
        val texts = view.texts.map { it.copy(slot=it.slot?.plus(start)) }
        val room = CaptureCore.liveRoomId(owner,view.title)
        if (room != null || CaptureCore.allRooms())
            CaptureCore.observeLive(owner,view.title,null,emptyList(),texts,room,observedAt,discover=true,positions=positions)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() == KAKAO) changes.trySend(Unit)
    }

    override fun onInterrupt() { changes.tryReceive() }
    override fun onDestroy() { changes.close(); scope.cancel(); super.onDestroy() }
}
