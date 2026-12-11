package kr.chatbrief.mobile

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.text.Normalizer

internal data class RoomTranscript(val room:LocalRoom,val messages:List<LocalMessage>,val names:Set<String>,
    val profile:String,val cached:Map<Long,ByteArray>)

internal fun LocalRoom.automaticLabel(): String {
    val roles=listOf("나와의 채팅","룸메이트","룸메","스터디","프로젝트","업무","동아리","독서","운동","테스트")
    return roles.firstOrNull { title.contains(it) } ?: "대화 $number"
}

internal fun LocalRoom.pickleLabel(showTitles: Boolean, model: () -> KoreanPiiModel): String {
    val label = when {
        hasAlias -> alias
        showTitles -> title
        else -> return automaticLabel()
    }
    return model().maskRoomTitle(MaskedMessage.prepareRoomTitle(label))
}

/** Text can enter the transcript writer only through a completed local redaction pass. */
internal class MaskedMessage private constructor(
    val body: String, val source: Int? = null, val side: String = "UNKNOWN", val receivedDay: String? = null,
    val roomLabel: String = "", val messageDay: String? = null,
    val dateFrom: String? = null, val dateTo: String? = null, val messageTime: String? = null, val timeRange: String? = null,
    val recordId: Long? = null, val observedAfterIds: List<Long> = emptyList()
) {
    val who: String
        get() = when (side) {
            "ME" -> "나"
            "OTHER" -> "참여자"
            else -> "발신자 미확인"
        }
    val text: String get() = if (source == null) body else "대화 $source · $who\n$body"
    internal fun withHeader(source: Int, message: LocalMessage,label: String="대화 $source"): MaskedMessage {
        val day = (message.occurredAt ?: message.screenDayStart)?.let(::dayOf)
        return MaskedMessage(body,source,message.speaker,day.takeIf { message.speaker=="OTHER" },label,day,
            message.estimatedStart?.let(::dayOf),message.estimatedEnd?.let(::dayOf),message.messageClock(),message.clockRange(),message.id,message.observedAfterIds)
    }
    companion object {
        internal fun prepareRoomTitle(raw: String): String {
            val title = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replace(Regex("[\\p{Cc}\\p{Cf}&&[^\\u200D]]"), "")
            return identifiers.replace(title,"[식별정보]")
        }
        internal fun fromCache(ciphertext: ByteArray) = MaskedMessage(Vault.open(ciphertext))
        internal fun beforeLocalStorage(raw: String): String =
            clauses.replace(raw) { if (StoragePrivacy.safeToStore(it.value)) it.value else "[보안 정보]" }
        fun from(raw: String, names: Set<String>, model: KoreanPiiModel): MaskedMessage {
            var value = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replace(Regex("[\\p{Cf}\\p{Cc}&&[^\\n\\t]]"), "")
            // A credential or health sentence may disclose information beyond the matched word.
            value = clauses.replace(value) { clause ->
                if (privateContext.containsMatchIn(clause.value)) "[민감 내용]" else clause.value
            }
            value = identifiers.replace(value, "[식별정보]")
            for (name in names.sortedByDescending { it.length }) {
                if (name.isNotBlank()) value = value.replace(Normalizer.normalize(name, Normalizer.Form.NFKC), "[이름]", ignoreCase = true)
            }
            return MaskedMessage(model.mask(value))
        }
        private val clauses = Regex("""(?s).+?(?:[.!?。](?=\s|$)|\n|$)""")
        private val privateContext = Regex("""엄마|아빠|어머니|아버지|배우자|남편|아내|우리\s*(?:딸|아들|아이)|병력|병명|우울증|당뇨|장애|병원|수술|유산|난임|종교|성적\s*지향|성생활|정당\s*가입|노조\s*가입|전과|범죄\s*경력|항암|암\s*진단|치료|진단|투병|입원|정신과|복용|임신|비밀번호|패스워드|인증\s*(?:번호|코드)|일회용\s*(?:번호|비밀)|계좌|주민\s*(?:등록)?번호|\b(?:otp|password|pin)\b""", RegexOption.IGNORE_CASE)
        private val identifiers = Regex("""(?:https?://|www\.)[^\s]+|[\w.+%-]+@[\w.-]+\.[A-Za-z]{2,}|[@＠][\p{L}\p{N}_.-]+|(?:\+?\d[\s()./-]*){6,}\d|[A-Za-z]{1,4}\d{6,}""", RegexOption.IGNORE_CASE)
    }
}

internal class KoreanPiiModel(model: java.io.File, private val vocab: Map<String, Int>) {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        env.createSession(model.absolutePath, options)
    }
    private data class Piece(val id: Int, val start: Int, val end: Int)
    // Use the script property supported by both Android ICU and the JVM.
    private val words = Regex("""\p{sc=Han}|[\p{L}\p{M}\p{N}&&[^\p{sc=Han}]]+|[^\s]""")

    private fun tokenize(text: String): List<Piece> = buildList {
        for (word in words.findAll(text)) {
            val s = word.value
            val base = word.range.first
            val pieces = mutableListOf<Piece>()
            var start = 0
            while (start < s.length && s.length <= 100) {
                var end = s.length
                var id: Int? = null
                while (end > start) {
                    id = vocab[(if (start == 0) "" else "##") + s.substring(start,end)]
                    if (id != null) break
                    end--
                }
                if (id == null) break
                pieces.add(Piece(id,base+start,base+end))
                start = end
            }
            if (start == s.length) addAll(pieces) else add(Piece(1,base,base+s.length))
        }
    }

    private fun classify(text: String, visit: (Piece, Int) -> Unit) {
        val tokens = tokenize(text)
        var offset = 0
        while (offset < tokens.size) {
            val part = tokens.subList(offset,minOf(offset+510,tokens.size))
            val ids = LongArray(part.size+2)
            ids[0] = 2
            ids[ids.lastIndex] = 3
            part.forEachIndexed { i,t -> ids[i+1] = t.id.toLong() }
            OnnxTensor.createTensor(env,arrayOf(ids)).use { input ->
                OnnxTensor.createTensor(env,arrayOf(LongArray(ids.size){1L})).use { attention ->
                    OnnxTensor.createTensor(env,arrayOf(LongArray(ids.size))).use { types ->
                    session.run(mapOf("input_ids" to input,"attention_mask" to attention,"token_type_ids" to types)).use { result ->
                        @Suppress("UNCHECKED_CAST")
                        val logits = (result[0].value as Array<Array<FloatArray>>).single()
                        require(logits.size == ids.size)
                        part.forEachIndexed { i,t ->
                            val row = logits[i+1]
                            require(row.size == 129 && row.all { it.isFinite() })
                            visit(t,row.indices.maxBy { row[it] })
                        }
                    }
                }
            }
            }
            if (offset + part.size == tokens.size) break
            offset += 382
        }
    }

    fun mask(text: String): String {
        val hidden = BooleanArray(text.length)
        classify(text) { token, tag ->
            if (token.id == 1 || tag != 0) hidden.fill(true,token.start,token.end)
        }
        // Cover an entire word even when just one piece of a name was detected.
        for (word in words.findAll(text)) {
            if (word.range.any { hidden[it] }) hidden.fill(true,word.range.first,word.range.last+1)
        }
        return buildString {
            text.forEachIndexed { i,ch ->
                if (!hidden[i]) append(ch)
                else if (i == 0 || !hidden[i-1]) append("[가림]")
            }
        }
    }

    fun maskRoomTitle(text: String): String {
        // BIOES IDs from the bundled Veil revision: PERSON 1..4, ORGANIZATION
        // 9..12 and DATE 13..16. Keep room/team names and calendar text readable.
        val kind = IntArray(text.length)
        val nameStart = BooleanArray(text.length)
        classify(text) { token, tag ->
            val category = when (tag) {
                in 1..4 -> 1
                0, in 9..16 -> 0
                else -> 2
            }
            if (category != 0) kind.fill(category,token.start,token.end)
            if (tag==1 || tag==4) nameStart[token.start]=true
        }
        return buildString {
            var i=0
            while(i<text.length) {
                val start=i++
                if(kind[start]==0) { append(text[start]); continue }
                while(i<text.length && kind[i]==kind[start] && !nameStart[i]) i++
                if(kind[start]==2) append("[가림]") else {
                    val name=text.substring(start,i).codePoints().toArray()
                    if(name.size>=2) appendCodePoint(name.first())
                    append("*".repeat((name.size-2).coerceAtLeast(1)))
                    if(name.size>=3) appendCodePoint(name.last())
                }
            }
        }
    }
}
