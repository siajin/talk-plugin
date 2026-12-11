package kr.chatbrief.mobile

internal fun normalizedLive(value: String): String =
    java.text.Normalizer.normalize(value.replace("\r\n","\n").trim(),java.text.Normalizer.Form.NFC)

/** Fingerprints here are keyed hashes. Unknown sender/direction are common on grouped bubbles. */
internal data class Bubble(val body: String, val side: String, val author: String?, val day: Long? = null, val clock: String? = null, val instant: Long? = null) {
    fun matches(other: Bubble) = body == other.body &&
        (side == other.side || side == "UNKNOWN" || other.side == "UNKNOWN") &&
        (author == null || other.author == null || author == other.author) &&
        (day == null || other.day == null || day == other.day) && clocksAgree(clock, instant, other.clock, other.instant)
}

internal data class Placement(val prior: Int?, val before: Int)

/** Align the ordered visible window against the persisted room sequence, in either scroll
 * direction. For ambiguous or disjoint windows use each compatible occurrence at most once. */
internal fun alignWindow(history: List<Bubble>, window: List<Bubble>,
    eligible: (prior: Int, visible: Int) -> Boolean = { _, _ -> true }): List<Placement> {
    fun matches(i: Int,j: Int) = history[i].matches(window[j]) && eligible(i,j)
    if (history.isEmpty()) return window.map { Placement(null, 0) }
    val positions = history.indices.groupBy { history[it].body }
    val anchor = window.indices.filter { window[it].body in positions }
        .minByOrNull { positions.getValue(window[it].body).size }
    val offsets = mutableSetOf<Int>()
    if (anchor != null) {
        // An interior match contains this anchor. A partial match can omit it on either edge.
        positions.getValue(window[anchor].body).forEach { i ->
            if (matches(i,anchor)) offsets.add(i - anchor)
        }
        for (k in 1 until window.size) {
            offsets.add(-k)
            offsets.add(history.size - k)
        }
    }
    var best = 0
    var winner: Int? = null
    for (offset in offsets) {
        val start = maxOf(0, -offset)
        val end = minOf(window.size, history.size - offset)
        val overlap = end - start
        if (overlap <= 0 || overlap < best || !(start until end).all { matches(offset + it,it) }) continue
        if (overlap > best) {
            best = overlap
            winner = offset
        } else winner = null
    }
    // Reserve definite matches first. For a possible new edge, exhaust unused compatible
    // rows before creating a record. Two disjoint windows containing the same short reply
    // cannot prove that a second copy exists, even if their surrounding contexts differ.
    val matched = arrayOfNulls<Int>(window.size)
    val held = mutableMapOf<Int,Int>()
    winner?.let { offset ->
        for (j in window.indices) {
            val index = offset + j
            if (index in history.indices) {
                matched[j] = index
                held[index] = j
            }
        }
    }
    fun assign(j: Int, seen: MutableSet<Int>): Boolean {
        val candidates = positions[window[j].body].orEmpty()
        for (index in candidates) {
            if (index !in held && index !in seen && matches(index,j)) {
                held[index] = j
                matched[j] = index
                return true
            }
        }
        // A bubble without a nickname can match multiple authors. Move it to another
        // compatible row if reserving its current match satisfies a more specific bubble.
        for (index in candidates) {
            if (matches(index,j) && seen.add(index)) {
                val occupant = held[index] ?: continue
                if (assign(occupant,seen)) {
                    held[index] = j
                    matched[j] = index
                    return true
                }
            }
        }
        return false
    }
    for (j in window.indices.sortedByDescending { window[it].author != null }) {
        if (matched[j] == null) assign(j,mutableSetOf())
    }
    var next = history.size
    val result = arrayOfNulls<Placement>(window.size)
    for (j in window.indices.reversed()) {
        matched[j]?.let { next = it }
        result[j] = Placement(matched[j],next)
    }
    return result.map { requireNotNull(it) }
}

/** When a complete ordered run has two distinctive, compatible neighbors, an isolated
 * accessibility label cannot turn its existing screen row into a new occurrence. */
internal fun knownViewport(history: List<Bubble>, window: List<Bubble>): Int? {
    if (window.size < 3 || window.size > history.size) return null
    val counts = history.groupingBy { it.body }.eachCount()
    val anchor = window.indexOfFirst { counts[it.body] == 1 }
    if (anchor < 0) return null
    val start = history.indexOfFirst { it.body == window[anchor].body } - anchor
    if (start < 0 || start + window.size > history.size) return null
    var reliable = 0
    var conflicts = 0
    for (i in window.indices) {
        val existing = history[start+i]
        val observed = window[i]
        if (existing.body != observed.body ||
            existing.author != null && observed.author != null && existing.author != observed.author) return null
        if (existing.matches(observed)) {
            if (counts[existing.body] == 1) reliable++
        } else if (existing.instant != null || ++conflicts > 1) return null
    }
    return start.takeIf { reliable >= 2 }
}

internal data class WindowBounds(val after: Long? = null, val before: Long? = null) {
    fun accepts(day: Long?, instant: Long?): Boolean {
        val first = instant ?: day ?: return true
        val last = instant ?: (first + 86_400_000L - 1)
        return (after == null || last >= after) && (before == null || first <= before)
    }
}

internal data class VisibleContext(val bounds: WindowBounds, val left: Int?, val right: Int?) {
    fun crosses(prior: Int) = (left != null && prior <= left) || (right != null && prior >= right)
}

// A single repeated word cannot date its own match. Trust explicit visible dates and
// previously stored anchors only inside a contiguous run with a distinctive neighbor.
internal fun windowContext(history: List<Bubble>, window: List<Bubble>, layout: List<Placement>): List<VisibleContext> {
    val counts = history.groupingBy { it.body }.eachCount()
    val anchors = arrayOfNulls<Int>(window.size)
    for (i in 1 until layout.size) {
        val left = layout[i-1].prior ?: continue
        val right = layout[i].prior ?: continue
        if (left+1 == right && (counts[history[left].body] == 1 || counts[history[right].body] == 1)) {
            anchors[i-1] = left
            anchors[i] = right
        }
    }
    val upper = arrayOfNulls<Long>(window.size)
    val right = arrayOfNulls<Int>(window.size)
    var latest: Long? = null
    var next: Int? = null
    for (i in window.indices.reversed()) {
        upper[i] = latest
        right[i] = next
        val prior = anchors[i]?.let(history::get)
        val day = window[i].day ?: prior?.day
        val limit = prior?.instant ?: day?.let { it + 86_400_000L - 1 }
        if (limit != null) latest = minOf(latest ?: limit,limit)
        anchors[i]?.let { next = it }
    }
    var earliest: Long? = null
    var previous: Int? = null
    return window.indices.map { i ->
        val low = earliest
        val high = upper[i]
        val bounds = if (low != null && high != null && low > high) WindowBounds() else WindowBounds(low,high)
        val result = VisibleContext(bounds,previous,right[i])
        val prior = anchors[i]?.let(history::get)
        val limit = prior?.instant ?: window[i].day ?: prior?.day
        if (limit != null) earliest = maxOf(earliest ?: limit,limit)
        anchors[i]?.let { previous = it }
        result
    }
}

internal data class LiveText(val body: String, val side: String, val author: String? = null, val screenDay: Long? = null,
    val daySection:Int? = null, val clock: String? = null, val slot: Int? = null)
internal data class NoticeText(val text: LiveText, val sent: Long, val evidence: String, val slot: String? = null,
    val occurredAt: Long? = sent)


// Keep off-screen records in place. Change the relative order of matched rows only when
// the visible anchors are unambiguous. Novel rows go directly before their next anchor.
internal fun mergeObservedOrder(history: List<Long>, visible: List<Long>, allowReorder: Boolean): List<Long> {
    val known = history.toHashSet()
    val anchors = visible.filter { it in known }
    val anchorSet = anchors.toHashSet()
    val nextAnchor = anchors.iterator()
    val base = if (allowReorder) history.map { if (it in anchorSet) nextAnchor.next() else it } else history
    val blocks = mutableMapOf<Long, List<Long>>()
    var pending = mutableListOf<Long>()
    for (id in visible) {
        if (id in known) {
            if (pending.isNotEmpty()) blocks[id] = pending
            pending = mutableListOf()
        } else pending.add(id)
    }
    return buildList {
        val lastVisibleAnchor = anchors.lastOrNull()
        for (id in base) {
            blocks[id]?.let(::addAll)
            add(id)
            if (id == lastVisibleAnchor) addAll(pending)
        }
        if (lastVisibleAnchor == null) addAll(pending)
    }
}
