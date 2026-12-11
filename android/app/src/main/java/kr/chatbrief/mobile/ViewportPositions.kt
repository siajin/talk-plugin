package kr.chatbrief.mobile

/** Relative recycler positions exist only while successive views share actual Android rows.
 * Include media and dividers so they bridge two screens even when no text overlaps. */
internal data class VisibleRow(val nodeId: Int, val bodyHash: Int?, val bodyLength: Int)

internal class ViewportPositions {
    private var roomKey = ""
    private var previous = emptyList<VisibleRow>()
    private var start = 0
    private val bySlot = java.util.TreeMap<Int,Long>()
    private val byMessage = mutableMapOf<Long,Int>()

    private var lastSignature: String? = null
    private var lastSlots = emptyList<Int?>()

    fun unchanged(signature: String, slots: List<Int?>) = lastSignature == signature && slots == lastSlots
    fun remember(signature: String, slots: List<Int?>) { lastSignature = signature; lastSlots = slots }

    fun begin(room: String, rows: List<VisibleRow>): Int {
        val offsets = mutableMapOf<Int,Int>()
        if (roomKey == room && bySlot.size < 20_000) {
            for ((i,old) in previous.withIndex()) for ((j,row) in rows.withIndex()) {
                if (old == row) {
                    val offset = i-j
                    offsets[offset] = (offsets[offset] ?: 0) + 1
                }
            }
        }
        val valid = offsets.filter { (delta,score) ->
            val from = maxOf(0,-delta)
            val until = minOf(rows.size,previous.size-delta)
            // A partially clipped text child can disappear while its containing row stays.
            (from until until).all { j ->
                val a = previous[j+delta]
                val b = rows[j]
                a.nodeId == b.nodeId && (a == b || a.bodyHash == null || b.bodyHash == null)
            } && (score >= 2 || until-from == 1)
        }
        val best = valid.maxOfOrNull { it.value }
        val delta = valid.filterValues { it == best }.keys.singleOrNull()
        if (delta == null) {
            forget()
            start = 0
        } else start += delta
        roomKey = room
        previous = rows
        return start
    }

    fun forget() {
        previous = emptyList()
        bySlot.clear()
        byMessage.clear()
        lastSignature = null
        lastSlots = emptyList()
    }
    fun permits(id: Long, slot: Int): Boolean =
        (bySlot[slot] == null || bySlot[slot] == id) && (byMessage[id] == null || byMessage[id] == slot)
    fun matches(slot: Int, id: Long) = bySlot[slot] == id
    fun neighbor(slot: Int, earlier: Boolean): Long? =
        (if (earlier) bySlot.lowerEntry(slot) else bySlot.higherEntry(slot))?.value
    fun record(slot: Int, id: Long) {
        bySlot.put(slot,id)?.let(byMessage::remove)
        byMessage.put(id,slot)?.takeIf { it != slot }?.let(bySlot::remove)
    }
}
