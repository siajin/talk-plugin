package kr.chatbrief.mobile

import java.time.Instant
import java.time.ZoneId
import kotlin.math.min

data class LocalRoom(
    val id: String,
    val title: String,
    val alias: String,
    val enabled: Boolean,
    val shared: Boolean,
    val epoch: Long,
    val live: Boolean = false,
    val conflict: Boolean = false,
    val number: Int = 0,
    val hasAlias: Boolean = alias != title,
)

data class ImportProfile(val selfName: String?, val group: Boolean)

data class LocalMessage(
    val id: Long,
    val roomId: String,
    val text: String,
    val speaker: String,
    val occurredAt: Long?,
    val capturedAt: Long,
    val senderName: String? = null,
    val screenDayStart: Long? = null,
    val screenOrder: Long? = null,
    val estimatedStart: Long? = null,
    val estimatedEnd: Long? = null,
    val screenClock: String? = null,
    val timeFrom: Long? = null,
    val timeTo: Long? = null,
    val observedAfterIds: List<Long> = emptyList(),
)

internal val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")

internal fun seoulStart(time: Long): Long =
    Instant.ofEpochMilli(time).atZone(SEOUL).toLocalDate().atStartOfDay(SEOUL).toInstant().toEpochMilli()

internal fun dayOf(time: Long): String =
    Instant.ofEpochMilli(time).atZone(SEOUL).toLocalDate().toString()

internal fun String.points() = codePointCount(0, length)

internal fun String.limited(limit: Int): String =
    substring(0, offsetByCodePoints(0, min(limit, points())))

internal object StoragePrivacy {
    private val sensitive =
        Regex(
            """(?:인증\s*(?:번호|코드)|일회용\s*(?:번호|비밀)|비밀번호|주민등록번호|계좌번호|OTP\b|\b\d{6}[- ]?[1-4]\d{6}\b)""",
            RegexOption.IGNORE_CASE,
        )
    fun safeToStore(value: String) = value.isNotBlank() && !sensitive.containsMatchIn(value)
}
