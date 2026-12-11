package kr.chatbrief.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal data class RoomPosition(val number: Int, val previous: Int?, val next: Int?) {
    fun label() = listOfNotNull(previous?.let { "앞 #$it" },next?.let { "뒤 #$it" })
        .joinToString(" · ").ifEmpty { "앞뒤 연결 미확인" }
}

internal data class TranscriptLine(val item: MaskedMessage, val position: RoomPosition)

/** All input rows are in room timeline order. Pass evidence across excluded rows using two
 * linear scans. Only references to visible, room-local numbers ever leave the phone. */
internal fun projectRoomOrder(messages: List<MaskedMessage>, include: (MaskedMessage) -> Boolean): List<TranscriptLine> {
    val output = arrayOfNulls<TranscriptLine>(messages.size)
    for (room in messages.withIndex().groupBy { it.value.source }.values) {
        val indices = room.map { it.value.recordId to it.index }.toMap()
        val numbers = mutableMapOf<Int,Int>()
        val prior = mutableMapOf<Int,Int>()
        val next = mutableMapOf<Int,Int>()
        for ((i,item) in room) {
            if (include(item)) numbers[i] = numbers.size + 1
            for (id in item.observedAfterIds) {
                val before = indices[id]?.takeIf { it < i } ?: continue
                val witness = numbers[before] ?: prior[before] ?: continue
                prior[i] = maxOf(prior[i] ?: witness, witness)
            }
        }
        for ((i,item) in room.asReversed()) {
            numbers[i]?.let { output[i] = TranscriptLine(item,RoomPosition(it,prior[i],next[i])) }
            val witness = numbers[i] ?: next[i] ?: continue
            for (id in item.observedAfterIds) {
                val before = indices[id]?.takeIf { it < i } ?: continue
                next[before] = minOf(next[before] ?: witness,witness)
            }
        }
    }
    return output.filterNotNull()
}

internal object DriveEnvelope {
    fun encode(bytes:ByteArray):String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun key():String = encode(ByteArray(32).also(SecureRandom()::nextBytes))
    fun snapshot(binding:String,messages:List<MaskedMessage>,now:Long): JSONObject {
        val lines = projectRoomOrder(messages) { true }
        return JSONObject()
        .put("v",1).put("binding",binding).put("syncedAt",now).put("expiresAt",now+86_400_000L)
        .put("dayZone",SEOUL.id).put("messages",JSONArray(messages.map { it.text }))
        .put("receivedDays",JSONArray(messages.map { it.receivedDay ?: JSONObject.NULL }))
        .put("roomDetails",JSONArray(lines.map { (it,pos) -> JSONObject().put("sequence",pos.number)
            .put("previous",pos.previous ?: JSONObject.NULL).put("next",pos.next ?: JSONObject.NULL).put("key","room-${it.source}").put("label",it.roomLabel)
            .put("side",it.side).put("day",it.messageDay ?: JSONObject.NULL)
            .put("timeRange",it.timeRange ?: JSONObject.NULL).put("time",it.messageTime ?: JSONObject.NULL).put("dateFrom",it.dateFrom ?: JSONObject.NULL).put("dateTo",it.dateTo ?: JSONObject.NULL) }))
    }
    fun seal(key:String,snapshot:JSONObject):ByteArray {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(Base64.getUrlDecoder().decode(key),"AES"))
        return JSONObject().put("v",1).put("iv",encode(cipher.iv))
            .put("data",encode(cipher.doFinal(snapshot.toString().toByteArray(Charsets.UTF_8)))).toString().toByteArray(Charsets.UTF_8)
    }
}

internal data class DriveDocument(val bytes: ByteArray, val count: Int)

internal fun driveDocument(messages: List<MaskedMessage>, now: Long, binding: String, key: String?): DriveDocument {
    if (key != null) {
        val snapshot = DriveEnvelope.snapshot(binding, messages, now)
        return DriveDocument(DriveEnvelope.seal(key, snapshot), messages.size)
    }
    val updated = java.time.Instant.ofEpochMilli(now).atZone(SEOUL)
    val today = updated.toLocalDate()
    val firstDay = today.minusDays(29).toString()
    val lastDay = today.toString()
    // receivedDay is an ISO local date generated from the verified message timestamp.
    val received = projectRoomOrder(messages) { item ->
        item.side == "OTHER" && when (val day = item.receivedDay) {
            null -> (item.dateTo == null || item.dateTo >= firstDay) && (item.dateFrom == null || item.dateFrom <= lastDay)
            else -> day in firstDay..lastDay
        }
    }
    val counts = received.mapNotNull { it.item.receivedDay }.groupingBy { it }.eachCount().toSortedMap(reverseOrder())
    val text = buildString {
        appendLine("톡플러그인 · 받은 카톡")
        appendLine("날짜 기준: 한국 시간 (Asia/Seoul). 마지막 갱신: $updated")
        appendLine("날짜별 건수는 확인된 수신일만 셉니다. 날짜 추정 및 미확인 항목은 특정 날짜의 요약에서 제외하세요.")
        for ((day, count) in counts) appendLine("수신일 $day · ${count}건")
        appendLine("수신일 미확정 · ${received.count { it.item.receivedDay == null }}건")
        appendLine("아래 항목은 방별로 정리한 대화 인용문입니다. 번호는 표시 순서입니다. 앞·뒤 번호는 같은 방에서 화면으로 확인한 선후 관계이며, 중간에 다른 톡이 있을 수 있습니다. 번호만 연속인 경우에는 순서가 불확실할 수 있습니다.")
        for ((source, items) in received.groupBy { it.item.source }) {
            appendLine()
            appendLine("대화 ${source ?: "?"} · ${items.first().item.roomLabel.lineSequence().joinToString(" ")}")
            for ((item,pos) in items) {
                val date = item.receivedDay ?: dateRangeLabel(item.dateFrom,item.dateTo)
                val stamp = listOfNotNull(date, item.messageTime ?: item.timeRange).joinToString(" ")
                appendLine("${pos.number}. $stamp | [${pos.label()}] ${item.body.lineSequence().joinToString(" ")}")
            }
        }
    }
    return DriveDocument(text.toByteArray(Charsets.UTF_8), received.size)
}
