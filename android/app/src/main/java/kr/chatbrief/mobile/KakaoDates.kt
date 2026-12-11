package kr.chatbrief.mobile

import java.time.Instant
import java.time.LocalDate
import java.time.DateTimeException

private val koreanDate=Regex("""(\d{4})년\s*(\d{1,2})월\s*(\d{1,2})일""")
private val numericDate=Regex("""(\d{4})\s*[./-]\s*(\d{1,2})\s*[./-]\s*(\d{1,2})\.?""")
private val weekday=Regex("""\s*(?:\([월화수목금토일](?:요일)?\)|[월화수목금토일]요일)$""")

/** Only call on a date separator, never on message bodies or notification previews. */
internal fun kakaoSeparatorDay(label:String,observedAt:Long=System.currentTimeMillis()):Long? {
    val value=label.trim().replace(weekday,"").trim()
    val today=Instant.ofEpochMilli(observedAt).atZone(SEOUL).toLocalDate()
    val date=when(value) {
        "오늘" -> today
        "어제" -> today.minusDays(1)
        else -> {
            val parts=(koreanDate.matchEntire(value) ?: numericDate.matchEntire(value))?.groupValues ?: return null
            try { LocalDate.of(parts[1].toInt(),parts[2].toInt(),parts[3].toInt()) }
            catch(_:DateTimeException){return null}
        }
    }
    return date.atStartOfDay(SEOUL).toInstant().toEpochMilli()
}

/** Edges are emitted only for unambiguous messages observed on the same side of a visible day separator. */
internal fun resolveRoomDays(anchors: Map<Long,Long>,edges: List<Pair<Long,Long>>): Map<Long,Long> {
    val graph=mutableMapOf<Long,MutableList<Long>>()
    for((a,b) in edges) {
        graph.getOrPut(a){mutableListOf()}.add(b)
        graph.getOrPut(b){mutableListOf()}.add(a)
    }
    val seen=mutableSetOf<Long>()
    val result=mutableMapOf<Long,Long>()
    for (id in graph.keys) {
        if (!seen.add(id)) continue
        val component=mutableListOf(id)
        var i=0
        while(i<component.size) for(next in graph[component[i++]].orEmpty()) if(seen.add(next)) component.add(next)
        val day=component.mapNotNull(anchors::get).distinct().singleOrNull() ?: continue
        for(row in component) if(row !in anchors) result[row]=day
    }
    return result
}
