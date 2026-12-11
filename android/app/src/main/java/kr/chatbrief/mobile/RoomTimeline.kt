package kr.chatbrief.mobile

import java.util.PriorityQueue

internal fun dateRangeLabel(first: String?, last: String?): String = when {
    first != null && first == last -> "날짜 추정 · $first"
    first != null && last != null -> "날짜 추정 · $first ~ $last"
    first != null -> "날짜 추정 · $first 또는 이후"
    last != null -> "날짜 추정 · $last 또는 이전"
    else -> "날짜 미확인"
}

internal data class RoomOrderLink(val earlier: Long, val later: Long, val dateEvidence: Boolean = true)

/** In one room, use only observed before/after pairs for date bounds. A disconnected
 * viewport may have been collected much later while the user scrolled back in history. */
internal fun roomTimeline(rows: List<LocalMessage>, links: List<RoomOrderLink>): List<LocalMessage> {
    if (rows.isEmpty()) return emptyList()
    val byId = rows.associateBy { it.id }
    val screens = rows.filter { it.screenOrder != null }.sortedBy { it.screenOrder }
    val successors = mutableMapOf<Long, MutableList<Long>>()
    val predecessors = mutableMapOf<Long, MutableList<Long>>()
    val dateAfter = mutableMapOf<Long, MutableList<Long>>()
    val dateBefore = mutableMapOf<Long, MutableList<Long>>()
    fun reaches(from: Long, target: Long): Boolean {
        val seen = mutableSetOf<Long>()
        val stack = java.util.ArrayDeque<Long>()
        stack.add(from)
        while (stack.isNotEmpty()) {
            val id = stack.removeLast()
            if (id == target) return true
            if (seen.add(id)) successors[id]?.forEach(stack::add)
        }
        return false
    }
    // A later scroll can join two previously disjoint windows in reverse capture order.
    // Prefer non-conflicting links, then accept reverse links unless they close a cycle.
    val (forward, reverse) = links.filter {
        it.earlier != it.later && byId[it.earlier]?.screenOrder != null && byId[it.later]?.screenOrder != null
    }.partition { byId.getValue(it.earlier).screenOrder!! < byId.getValue(it.later).screenOrder!! }
    fun connect(link: RoomOrderLink) {
        val (before, after, dateEvidence) = link
        if (dateEvidence) {
            dateBefore.getOrPut(after) { mutableListOf() }.add(before)
            dateAfter.getOrPut(before) { mutableListOf() }.add(after)
        }
        successors.getOrPut(before) { mutableListOf() }.add(after)
        predecessors.getOrPut(after) { mutableListOf() }.add(before)
    }
    forward.forEach(::connect)
    reverse.sortedWith(compareBy<RoomOrderLink> { !it.dateEvidence }.thenBy { it.earlier }.thenBy { it.later })
        .forEach { if (it.dateEvidence && !reaches(it.later, it.earlier)) connect(it) }
    fun ordered(compare: Comparator<LocalMessage>): List<LocalMessage> {
        val pending = predecessors.mapValues { it.value.size }.toMutableMap()
        val ready = PriorityQueue(compare)
        rows.filterTo(ready) { it.id !in pending }
        return buildList {
            while (ready.isNotEmpty()) {
                val message = ready.remove()
                add(message)
                for (id in successors[message.id].orEmpty()) {
                    val remaining = pending.getValue(id) - 1
                    pending[id] = remaining
                    if (remaining == 0) ready.add(byId.getValue(id))
                }
            }
        }
    }
    val observed = if (reverse.isEmpty()) screens else ordered(compareBy { it.screenOrder ?: Long.MAX_VALUE })
    val lower = mutableMapOf<Long,Long>()
    val upper = mutableMapOf<Long,Long>()
    val earlierClock = mutableMapOf<Long,Long>()
    val laterClock = mutableMapOf<Long,Long>()
    for (m in observed) {
        val exact = m.orderTime()?.takeIf { m.occurredAt != null || m.screenClock?.contains(' ') == false }
        listOfNotNull(exact,dateBefore[m.id]?.mapNotNull { earlierClock[it] }?.maxOrNull()).maxOrNull()?.let { earlierClock[m.id] = it }
        val known = m.orderTime() ?: m.estimatedStart
        val limit = listOfNotNull(known, dateBefore[m.id]?.mapNotNull { lower[it] }?.maxOrNull()).maxOrNull()
        if (limit != null) lower[m.id] = limit
    }
    for (m in observed.asReversed()) {
        val exact = m.orderTime()?.takeIf { m.occurredAt != null || m.screenClock?.contains(' ') == false }
        listOfNotNull(exact,dateAfter[m.id]?.mapNotNull { laterClock[it] }?.minOrNull()).minOrNull()?.let { laterClock[m.id] = it }
        val known = m.orderTime() ?: m.estimatedEnd
        val limit = listOfNotNull(known, dateAfter[m.id]?.mapNotNull { upper[it] }?.minOrNull()).minOrNull()
        if (limit != null) upper[m.id] = limit
    }
    // Preserve legacy screen positions as a display hint only. Never turn them into dates.
    val displayHint = mutableMapOf<Long,Long>()
    var next: Long? = null
    for (m in screens.asReversed()) {
        (m.orderTime())?.let { next = it }
        next?.let { displayHint[m.id] = it }
    }
    val keys = rows.associate { m -> m.id to (m.orderTime() ?: upper[m.id]
        ?: lower[m.id] ?: displayHint[m.id] ?: m.capturedAt) }
    return ordered(compareBy<LocalMessage> { keys.getValue(it.id) }
        .thenBy { it.screenOrder ?: Long.MAX_VALUE }.thenBy { it.id }).map { m ->
        val earlier = dateBefore[m.id].orEmpty().sorted()
        if (m.occurredAt != null) return@map m.copy(observedAfterIds = earlier)
        val start = lower[m.id]?.let(::seoulStart)
        val end = upper[m.id]?.let(::seoulStart)
        val consistent = start == null || end == null || start <= end
        val from = earlierClock[m.id]
        val to = laterClock[m.id]
        val bounded = consistent && m.screenClock == null && from != null && to != null && from <= to &&
            (m.screenDayStart == null || m.screenDayStart in seoulStart(from)..seoulStart(to))
        m.copy(observedAfterIds = earlier, estimatedStart = start.takeIf { consistent && m.screenDayStart == null },
            estimatedEnd = end.takeIf { consistent && m.screenDayStart == null },
            timeFrom = from.takeIf { bounded }, timeTo = to.takeIf { bounded })
    }
}
