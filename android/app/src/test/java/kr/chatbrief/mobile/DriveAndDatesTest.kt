package kr.chatbrief.mobile

import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.AEADBadTagException
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DriveAndDatesTest {
    @Test fun separatesSeoulMidnightAndRejectsImpossibleDates() {
        val midnight = Instant.parse("2026-12-31T15:00:00Z").toEpochMilli()
        assertEquals(kakaoSeparatorDay("2027년 1월 1일 금요일"),kakaoSeparatorDay("오늘",midnight))
        assertEquals(kakaoSeparatorDay("2026.12.31. (목)"),kakaoSeparatorDay("어제",midnight))
        assertEquals(kakaoSeparatorDay("어제",midnight),kakaoSeparatorDay("오늘",midnight-1))
        assertNull(kakaoSeparatorDay("2026.2.29"))
    }

    @Test fun overlappingObservationsNeedOneConsistentDay() {
        val edges = listOf(1L to 2L,2L to 3L,4L to 5L)
        assertEquals(mapOf(2L to 10L,3L to 10L),resolveRoomDays(mapOf(1L to 10L),edges))
        assertTrue(resolveRoomDays(mapOf(1L to 10L,3L to 11L),edges).isEmpty())
    }

    @Test fun driveFileUsesFreshIvAndAuthenticatesTheWholePayload() {
        val key = DriveEnvelope.key()
        val snap = DriveEnvelope.snapshot("fixture-owner",emptyList(),0)
        fun envelope() = JSONObject(DriveEnvelope.seal(key,snap).toString(Charsets.UTF_8))
        val sealed = envelope()
        assertNotEquals(sealed.getString("iv"),envelope().getString("iv"))
        assertFalse(sealed.toString().contains("fixture-owner"))
        val decoder = Base64.getUrlDecoder()
        fun decrypt(bytes: ByteArray): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(decoder.decode(key),"AES"),
                GCMParameterSpec(128,decoder.decode(sealed.getString("iv"))))
            return cipher.doFinal(bytes).toString(Charsets.UTF_8)
        }
        val data = decoder.decode(sealed.getString("data"))
        assertEquals("fixture-owner",JSONObject(decrypt(data)).getString("binding"))
        data[0] = (data[0].toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { decrypt(data) }
    }
}
