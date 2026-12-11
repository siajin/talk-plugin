package kr.chatbrief.mobile

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

internal fun kakaoTitleLabel(text: CharSequence?, description: CharSequence?, count: CharSequence?): String? {
    text?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
    val label = description?.toString()?.trim().orEmpty()
    // Kakao's Korean group header appends the separately announced member count without a space.
    val suffix = count?.toString()?.trim().orEmpty()
    val name = if (suffix.matches(Regex("""[0-9,]+\s*명"""))) label.removeSuffix(suffix) else label
    return name.trim().takeIf(String::isNotEmpty)
}

internal fun AccessibilityNodeInfo.kakaoRoomTitle(): String? {
    val node = findAccessibilityNodeInfosByViewId("$KAKAO:id/toolbar_default_title_text").singleOrNull() ?: return null
    val count = findAccessibilityNodeInfosByViewId("$KAKAO:id/toolbar_default_title_count").singleOrNull()
    return kakaoTitleLabel(node.text, node.contentDescription, count?.contentDescription ?: count?.text)
}

// Only read clock metadata beside this bubble. A chat message may itself say "오후 3:12".
private val clockExcludedIds = setOf("message","nickname","profile","message_edit_text","time_line")

private fun rowClock(row: AccessibilityNodeInfo, use24Hour: Boolean, zone: java.time.ZoneId): String? {
    val found = mutableSetOf<String>()
    var bubbles = 0
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
        val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
        if (id == "bubble") { bubbles++; return }
        if (depth > 6 || id in clockExcludedIds) return
        if (node.isVisibleToUser && (id == "time" || id.startsWith("time_") || id.endsWith("_time") || id.contains("timestamp"))) {
            for (label in listOfNotNull(node.text, node.contentDescription))
                parseMessageClock(label.toString(), use24Hour, zone)?.let(found::add)
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it,depth+1) }
    }
    visit(row,0)
    return found.singleOrNull()?.takeIf { bubbles == 1 }
}

/** Coordinates use the conversation list's bounds, including in split-screen and on tablets. */
internal fun kakaoBubbleSide(left: Int, right: Int, listLeft: Int, listRight: Int, hasSender: Boolean): String {
    if (hasSender) return "OTHER"
    val width = listRight - listLeft
    if (width <= 0 || right <= left || left < listLeft || right > listRight) return "UNKNOWN"
    val start = (left-listLeft).toDouble()/width
    val end = (listRight-right).toDouble()/width
    return when {
        end <= 0.09 && start >= 0.21 -> "ME"
        start <= 0.18 && end >= 0.13 -> "OTHER"
        else -> "UNKNOWN"
    }
}

internal data class KakaoFrame(val title: String, val rows: List<VisibleRow>, val bounds: List<Rect>, val texts: List<LiveText>)

// Ported from Malang's KakaoTalkExtractor and inferKakaoSpeaker. A draft or chat-list
// preview never passes the conversation-list + editor + bubble checks.
internal fun readKakaoWindow(root: AccessibilityNodeInfo, width: Int, observedAt: Long = System.currentTimeMillis(), use24Hour: Boolean = false): KakaoFrame? {
    fun AccessibilityNodeInfo.nodes(id: String) = findAccessibilityNodeInfosByViewId("$KAKAO:id/$id")
    val title = root.kakaoRoomTitle()
    val list = root.nodes("chat_log_recycler_list").singleOrNull()
    if (title == null || list == null || root.nodes("message_edit_text").isEmpty()) {
        return null
    }
    val listBox = Rect().also(list::getBoundsInScreen)
    val markers = list.nodes("time_line").filter { it.isVisibleToUser }.map { marker ->
        val bounds = Rect().also(marker::getBoundsInScreen)
        bounds.bottom to listOfNotNull(marker.text,marker.contentDescription).firstNotNullOfOrNull { kakaoSeparatorDay(it.toString(),observedAt) }
    }.sortedBy { it.first }
    val zone = java.time.ZoneId.systemDefault()
    val seoulCalendar = zone.rules == SEOUL.rules
    val ordered = mutableListOf<Pair<Int,LiveText>>()
    val rows = (0 until list.childCount).mapNotNull(list::getChild).mapNotNull { row ->
        val bounds = Rect().also(row::getBoundsInScreen)
        if (!row.isVisibleToUser || !Rect.intersects(bounds,listBox)) null else bounds.top to row
    }.sortedBy { it.first }.map { it.second }
    val markersByRow = rows.map { row ->
        val body = row.nodes("message").singleOrNull()?.text?.toString()
        VisibleRow(row.hashCode(),body?.hashCode(),body?.length ?: 0)
    }
    for ((index, container) in rows.withIndex()) {
        val bubble = container.nodes("bubble").singleOrNull() ?: continue
        val node = bubble.nodes("message").singleOrNull()?.takeIf { it.isVisibleToUser && !it.isEditable } ?: continue
        val body = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 32_000 } ?: continue
        val box = Rect().also(bubble::getBoundsInScreen)
        if (box.isEmpty) continue
        val row = bubble.parent ?: continue
        val author = row.nodes("nickname").singleOrNull()?.text?.toString()?.trim()?.takeIf(String::isNotEmpty)
        val side = kakaoBubbleSide(box.left,box.right,if (listBox.isEmpty) 0 else listBox.left,
            if (listBox.isEmpty) width else listBox.right, author != null || row.nodes("profile").isNotEmpty())
        val section = if (seoulCalendar) markers.count { it.first <= box.top } else null
        val day = section?.let { markers.getOrNull(it - 1)?.second }
        ordered += box.top to LiveText(body,side,author,day,section,rowClock(row,use24Hour,zone),index)
    }
    return KakaoFrame(title,markersByRow,rows.map { Rect().also(it::getBoundsInScreen) },ordered.sortedBy { it.first }.map { it.second })
}

