package kr.chatbrief.mobile

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RoomTimelineTest {
    private fun day(n: Int) = LocalDate.of(2026,12,n).atStartOfDay(SEOUL).toInstant().toEpochMilli()
    private fun row(id: Long, order: Long?, known: Int? = null, captured: Int = 10) =
        LocalMessage(id,"room","메시지 $id","OTHER",known?.let(::day),day(captured),screenOrder=order)

    @Test fun aLateScrollKeepsTheMiddleMessageBetweenItsDatedNeighbors() {
        val rows = listOf(row(1,0,7), row(2,2,9), row(3,1))
        val view = roomTimeline(rows,listOf(RoomOrderLink(1,3),RoomOrderLink(3,2)))
        assertEquals(listOf(1L,3L,2L),view.map { it.id })
        assertEquals(day(7),view[1].estimatedStart)
        assertEquals(day(9),view[1].estimatedEnd)
        assertNull(view[1].occurredAt)
        assertNull(view[1].screenDayStart)
    }

    @Test fun aLaterOverlapCanJoinSeparateWindowsInReverseCaptureOrder() {
        val rows = listOf(row(1,0),row(2,1,9),row(3,2,7))
        val edges = listOf(RoomOrderLink(1,2),RoomOrderLink(3,1))
        val view = roomTimeline(rows,edges)
        assertEquals(listOf(3L,1L,2L),view.map { it.id })
        assertEquals(day(7),view[1].estimatedStart)
        assertEquals(day(9),view[1].estimatedEnd)
    }

    @Test fun clockPrecisionSurvivesReentryAndMidnight() {
        val utc = java.time.ZoneId.of("UTC")
        assertEquals("00:03",parseMessageClock("오전 12:03",false,SEOUL))
        assertEquals("15:12",parseMessageClock("3:12 PM",false,SEOUL))
        assertEquals("03:12 UTC",parseMessageClock("03:12",true,utc))
        for (value in listOf("만나자 오후 3:12","12:84","3:12","AM 03:12 PM"))
            assertNull(parseMessageClock(value,false,SEOUL))
        val sameBody = Bubble("안녕","OTHER",null,clock="15:12")
        assertFalse(sameBody.matches(sameBody.copy(clock="15:13")))
        assertTrue(sameBody.matches(sameBody.copy(clock=null,instant=day(8)+15*3600000+12*60000)))
        val prev = row(1,0).copy(screenDayStart=day(7),screenClock="23:58")
        val next = row(3,2).copy(screenDayStart=day(8),screenClock="00:02")
        val middle = roomTimeline(listOf(prev,row(2,1),next),listOf(RoomOrderLink(1,2),RoomOrderLink(2,3)))[1]
        assertEquals("시각 추정 · 2026-12-07 23:58 ~ 2026-12-08 00:02",middle.clockRange())
        assertNull(middle.messageClock())
        assertNull(row(9,0).copy(screenDayStart=day(8)).messageClock())
        assertNull(roomTimeline(listOf(next.copy(id=1,screenOrder=0),row(2,1),prev.copy(id=3,screenOrder=2)),
            listOf(RoomOrderLink(1,2),RoomOrderLink(2,3)))[1].clockRange())
    }

    @Test fun reentryChangesOnlyVisibleAnchorsAndKeepsOffscreenRecords() {
        val stored = listOf(1L,2L,3L,4L)
        assertEquals(listOf(1L,5L,2L,3L,4L),mergeObservedOrder(stored,listOf(1L,5L),true))
        fun permutations(xs: List<Long>): List<List<Long>> = if (xs.isEmpty()) listOf(emptyList())
            else xs.flatMap { x -> permutations(xs-x).map { listOf(x)+it } }
        for (order in permutations(listOf(1L,3L,5L,6L))) {
            val updated = mergeObservedOrder(stored,order,true)
            assertEquals(order,updated.filter { it in order })
            assertEquals(listOf(2L,4L),updated.filter { it !in order })
            assertEquals(updated.size,updated.toSet().size)
            assertEquals(updated,mergeObservedOrder(updated,order,true))
        }
        assertEquals(stored,mergeObservedOrder(stored,listOf(3L,1L),false))
    }

    @Test fun partialEvidenceDoesNotBorrowDatesFromOtherWindows() {
        val view = roomTimeline(listOf(row(1,0,7),row(2,1),row(3,2),row(4,3,9),row(5,null)),
            listOf(RoomOrderLink(1,2),RoomOrderLink(3,4))).associateBy { it.id }
        assertEquals(day(7),view.getValue(2).estimatedStart)
        assertNull(view.getValue(2).estimatedEnd)
        assertEquals(day(9),view.getValue(3).estimatedEnd)
        assertNull(view.getValue(3).estimatedStart)
        assertNull(view.getValue(5).estimatedStart)
        assertNull(view.getValue(5).estimatedEnd)
    }

    @Test fun repeatedOrContradictoryAnchorsCannotConfirmADate() {
        val rows=listOf(row(1,0,9),row(2,1),row(3,2,7))
        val edges=listOf(RoomOrderLink(1,2),RoomOrderLink(2,3))
        val conflicting=roomTimeline(rows,edges)[1]
        assertNull(conflicting.estimatedStart)
        assertNull(conflicting.estimatedEnd)
        val ambiguous=roomTimeline(rows,edges.map { it.copy(dateEvidence=false) })
        assertEquals(listOf(1L,2L,3L),ambiguous.map { it.id })
        assertNull(ambiguous[1].estimatedStart)
        assertNull(ambiguous[1].estimatedEnd)
    }

    @Test fun backfilledSameDayAndNotificationsStayInRoomOrder() {
        val rows=listOf(row(3,2,9),row(2,1),row(1,0,9),row(4,null,8))
        val view=roomTimeline(rows,listOf(RoomOrderLink(1,2),RoomOrderLink(2,3)))
        assertEquals(listOf(4L,1L,2L,3L),view.map { it.id })
        assertEquals(day(9),view[2].estimatedStart)
        assertEquals(day(9),view[2].estimatedEnd)
        assertNull(view[2].occurredAt)
    }
}
