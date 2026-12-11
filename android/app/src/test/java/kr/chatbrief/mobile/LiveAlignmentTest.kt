package kr.chatbrief.mobile

import org.junit.Assert.*
import org.junit.Test

class LiveAlignmentTest {
    @Test fun datedRowsStaySeparateAndUnknownRowsCanGainADate() {
        val yesterday = requireNotNull(kakaoSeparatorDay("2026년 12월 9일 수요일"))
        val today = requireNotNull(kakaoSeparatorDay("2026년 12월 10일 목요일"))
        assertEquals("2026-12-10", dayOf(today))
        assertNull(kakaoSeparatorDay("2026년 2월 30일"))
        assertNull(kakaoSeparatorDay("마감은 2026년 12월 10일"))
        val first = Bubble("same", "OTHER", null, yesterday)
        assertNull(alignWindow(listOf(first), listOf(first.copy(day=today))).single().prior)
        assertEquals(0, alignWindow(listOf(first.copy(day=null)), listOf(first)).single().prior)
    }
    @Test fun groupHeaderDescriptionMatchesRegisteredRoomRegardlessOfMemberCount() {
        assertEquals("테스트방", kakaoTitleLabel("", "테스트방5명", "5명"))
        assertEquals("테스트방", kakaoTitleLabel(null, "테스트방 12명", "12명"))
        assertEquals("팀5명", kakaoTitleLabel("팀5명", "팀5명5명", "5명"))
        assertEquals("팀5명", kakaoTitleLabel(null, "팀5명", null))
        assertEquals("테스트방", kakaoTitleLabel(null, "테스트방", "5명"))
        assertNull(kakaoTitleLabel(null, "5명", "5명"))
    }

    private fun row(s: String) = Bubble(s,"OTHER",null)
    private fun match(history: String, window: String) =
        alignWindow(history.map { row(it.toString()) },window.map { row(it.toString()) })

    @Test fun revisitsAndContainedScrollsReuseRows() {
        assertEquals(listOf(1,2,3),match("abcde","bcd").map { it.prior })
        assertEquals(listOf(0,1),match("aab","aa").map { it.prior })
    }

    @Test fun repeatedTextInSameViewportKeepsMultiplicity() {
        assertEquals(listOf(0,null,null),match("a","aaa").map { it.prior })
        assertEquals(listOf(null,null),match("","aa").map { it.prior })
    }

    @Test fun overlapCanExtendEitherEnd() {
        assertEquals(listOf(Placement(1,1),Placement(2,2),Placement(null,3)),match("abc","bcd"))
        assertEquals(listOf(Placement(null,0),Placement(0,0),Placement(1,1)),match("bcd","abc"))
        assertEquals(listOf(1,2,0),match("abc","bca").map { it.prior })
    }

    @Test fun competingAnchorsAndGapsDoNotCreateDuplicates() {
        assertEquals(listOf(0),match("aaa","a").map { it.prior })
        assertEquals(listOf(0,2),match("abc","ac").map { it.prior })
        assertEquals(listOf(0,null,1),match("ac","abc").map { it.prior })
    }

    @Test fun oldIdenticalTextCannotStealANewerNotificationAfterADatedRun() {
        val day = seoulStart(1_800_000_000_000L)
        val old = row("같은 문구").copy(day=day-86_400_000L)
        val a = row("요청").copy(day=day,instant=day+1000)
        val b = row("답장")
        val visible = listOf(row("요청"),b,row("같은 문구"))
        val history = listOf(old,a,b)
        val initial = alignWindow(history,visible)
        assertEquals(0,initial.last().prior)
        val last = windowContext(history,visible,initial).last()
        assertTrue(last.crosses(0))
        assertFalse(last.bounds.accepts(old.day,old.instant))
        assertFalse(last.bounds.accepts(null,day+999))
        assertTrue(last.bounds.accepts(null,day+1001))
        assertNull(alignWindow(history,visible) { p,i -> i!=2 || last.bounds.accepts(history[p].day,history[p].instant) }.last().prior)
        val backwards = windowContext(history.reversed(),visible.reversed(),
            alignWindow(history.reversed(),visible.reversed())).first()
        assertFalse(backwards.bounds.accepts(null,day+1001))
    }

    @Test fun outgoingRichBubbleUsesTheRoomWidthAtDifferentScales() {
        assertEquals("ME",kakaoBubbleSide(319,1054,0,1080,false))
        assertEquals("ME",kakaoBubbleSide(180+638,180+2108,180,180+2160,false))
        assertEquals("OTHER",kakaoBubbleSide(128,742,0,1080,false))
        assertEquals("OTHER",kakaoBubbleSide(319,1054,0,1080,true))
        assertEquals("UNKNOWN",kakaoBubbleSide(300,750,0,1080,false))
    }

    @Test fun mediaRowsCarryPositionsAcrossTextGapsAndSeparateIdenticalReplies() {
        val tracker = ViewportPositions()
        val newer = VisibleRow(12,44,2)
        val image = VisibleRow(11,null,0)
        val older = VisibleRow(10,44,2)
        val start = tracker.begin("room",listOf(image,newer))
        tracker.record(start+1,901)
        tracker.begin("room",listOf(image))
        val offset = tracker.begin("room",listOf(older,image))
        assertFalse(tracker.permits(901,offset))
        assertEquals(901L,tracker.neighbor(offset,false))
        tracker.record(offset,900)
        assertEquals(offset,tracker.begin("room",listOf(older,image)))
        assertTrue(tracker.matches(offset,900))
        tracker.begin("unrelated",listOf(older,image))
        assertNull(tracker.neighbor(offset,false))
    }

    @Test fun completeKnownRunSurvivesOneConflictingScreenLabel() {
        val rows = listOf(row("앞 기준"),row("긴 본문").copy(side="ME",day=86_400_000L),row("뒤 기준"))
        assertEquals(0,knownViewport(rows,listOf(rows.first(),rows[1].copy(side="OTHER",day=0L),rows.last())))
        assertNull(knownViewport(rows,listOf(rows.first(),rows.last(),rows[1])))
        assertNull(knownViewport(rows,listOf(rows[1])))
        assertNull(knownViewport(rows.map { it.copy(author="a") },rows.map { it.copy(author="b") }))
    }

    @Test fun authorsAndDirectionsRemainSeparateWhenKnown() {
        val rows = listOf(Bubble("네","OTHER","A"),Bubble("네","OTHER","B"),Bubble("네","ME",null))
        assertEquals(listOf(1,2),alignWindow(rows,rows.drop(1)).map { it.prior })
        assertNull(alignWindow(rows,listOf(Bubble("네","OTHER","C"))).single().prior)
        val reordered = listOf(Bubble("네","OTHER",null),rows[0])
        assertEquals(listOf(1,0),alignWindow(rows.take(2),reordered).map { it.prior })
        assertTrue(rows[0].matches(Bubble("네","OTHER",null)))
    }
}

