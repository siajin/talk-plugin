package kr.chatbrief.mobile

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clockPattern = Regex("""(?i)(오전|오후|AM|PM)?\s*(\d{1,2}):(\d{2})\s*(오전|오후|AM|PM)?""")
private val minuteFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

internal fun parseMessageClock(label: String, use24Hour: Boolean, zone: ZoneId): String? {
    val parts = clockPattern.matchEntire(label.trim())?.groupValues ?: return null
    val hour = parts[2].toInt()
    val minute = parts[3].toInt()
    if (minute > 59 || (parts[1].isNotEmpty() && parts[4].isNotEmpty())) return null
    val mark = (parts[1] + parts[4]).uppercase(Locale.ROOT)
    val h = when {
        mark.isEmpty() && hour in 0..23 && (use24Hour || hour == 0 || hour > 12) -> hour
        hour !in 1..12 -> return null
        mark == "오전" || mark == "AM" -> hour % 12
        mark == "오후" || mark == "PM" -> hour % 12 + 12
        else -> return null
    }
    val text = String.format(Locale.ROOT, "%02d:%02d", h, minute)
    return if (zone.rules == SEOUL.rules) text else "$text ${zone.id}"
}

internal fun clockAt(time: Long, zone: ZoneId = SEOUL): String =
    minuteFormat.format(Instant.ofEpochMilli(time).atZone(zone))

private fun clockZone(clock: String): ZoneId = ZoneId.of(clock.substringAfter(' ', SEOUL.id))

internal fun clocksAgree(a: String?, aInstant: Long?, b: String?, bInstant: Long?): Boolean = when {
    a != null && bInstant != null -> a.substringBefore(' ') == clockAt(bInstant, clockZone(a))
    b != null && aInstant != null -> b.substringBefore(' ') == clockAt(aInstant, clockZone(b))
    a != null && b != null && clockZone(a) == clockZone(b) -> a == b
    else -> true
}

internal fun LocalMessage.messageClock() = occurredAt?.let { clockAt(it) } ?: screenClock

internal fun LocalMessage.clockRange(): String? {
    val first = timeFrom ?: return null
    val last = timeTo ?: return null
    val left = dayOf(first) + " " + clockAt(first)
    val right = if (dayOf(first) == dayOf(last)) clockAt(last) else dayOf(last) + " " + clockAt(last)
    return "시각 추정 · $left ~ $right"
}

internal fun LocalMessage.orderTime(): Long? {
    occurredAt?.let { return it }
    val date = screenDayStart ?: return null
    val clock = screenClock ?: return date
    if (' ' in clock) return date
    return date + (clock.take(2).toLong() * 60 + clock.takeLast(2).toLong()) * 60_000
}
