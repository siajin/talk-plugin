package kr.chatbrief.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID

class NotionClientTest {
    private val bot = UUID.randomUUID().toString()
    private val workspace = UUID.randomUUID().toString()
    private val parent = UUID.randomUUID().toString()
    private val legacyRoomId = UUID.randomUUID().toString()
    private val original = "민지야, 엄마 항암치료 때문에 내일 회의 못 가. 금요일 세 시까지 견적서 보내줘"

    private fun objectOf(vararg values: Pair<String, Any>) = JSONObject().apply { values.forEach { put(it.first, it.second) } }
    private val notes = mutableMapOf<String, String>()
    private val journal = object : NotionJournal {
        override fun get(key: String) = notes[key]
        override fun put(key: String, value: String) { notes[key] = value }
        override fun entries(prefix: String) = notes.filterKeys { it.startsWith(prefix) }
    }

    private inner class Fake : NotionTransport {
        val children = mutableMapOf(parent to mutableListOf<JSONObject>())
        val pages = mutableMapOf(parent to objectOf("object" to "page", "id" to parent))
        var loseCreateResponse = false
        var changes = 0
        val writes = mutableListOf<String>()
        val user = objectOf("id" to bot)
        fun listed(rows: Iterable<JSONObject>) = objectOf("results" to JSONArray(rows.toList()), "has_more" to false)
        fun append(page: String, values: JSONArray): List<JSONObject> {
            return (0 until values.length()).map { n ->
                val b = values.getJSONObject(n).put("id", UUID.randomUUID().toString()).put("created_by",user)
                    .put("parent",objectOf("type" to "page_id", "page_id" to page))
                children.getValue(page).add(b)
                b
            }
        }
        fun pageName(id: String) = pages.getValue(id).getJSONObject("properties").getJSONObject("title")
            .getJSONArray("title").getJSONObject(0).getJSONObject("text").getString("content")
        fun content(page: String) = children.getValue(page).filter { !it.optBoolean("in_trash") }.joinToString("\n") {
            val rich = it.optJSONObject("paragraph")?.optJSONArray("rich_text") ?: return@joinToString ""
            (0 until rich.length()).joinToString("") { k -> rich.getJSONObject(k).getJSONObject("text").getString("content") }
        }
        override fun call(method: String, path: String, body: JSONObject?): JSONObject {
            val parts = path.substringBefore('?').split('/')
            if (method == "GET" && path == "users/me") {
                return objectOf("id" to bot, "type" to "bot", "bot" to objectOf("workspace_id" to workspace))
            }
            if (method == "GET" && parts.first() == "pages") return pages.getValue(parts[1])
            if (method == "GET" && parts.last() == "children") return listed(children.getValue(parts[1]))
            if (method == "POST" && path == "search") return listed(pages.values)
            changes++
            val data = checkNotNull(body)
            writes += data.toString()
            when {
                method == "POST" && path == "pages" -> {
                    val id = UUID.randomUUID().toString()
                    val owner = data.getJSONObject("parent")
                    val page = objectOf("object" to "page","id" to id,"parent" to owner,"properties" to data.getJSONObject("properties"))
                    pages[id] = page
                    children[id] = mutableListOf()
                    children.getValue(owner.getString("page_id")).add(objectOf(
                        "type" to "child_page", "id" to id, "parent" to owner, "created_by" to user,
                        "child_page" to objectOf("title" to pageName(id))))
                    append(id, data.getJSONArray("children"))
                    if (loseCreateResponse) {
                        loseCreateResponse = false
                        throw IOException("simulated delayed response")
                    }
                    return page
                }
                method == "PATCH" && parts.last() == "children" -> return listed(append(parts[1], data.getJSONArray("children")))
                method == "PATCH" && parts.first() == "pages" -> {
                    val page = pages.getValue(parts[1])
                    val child = children.getValue(parent).single { it.getString("id") == parts[1] }
                    if (data.has("properties")) {
                        page.put("properties", data.getJSONObject("properties"))
                        child.getJSONObject("child_page").put("title", pageName(parts[1]))
                    } else child.put("in_trash",true)
                    return page
                }
                method == "PATCH" && parts.first() == "blocks" -> {
                    val block = children.values.flatten().single { it.getString("id") == parts[1] }
                    data.keys().forEach { key -> block.put(key, data.get(key)) }
                    return block
                }
                else -> error("Unexpected fake API request: $method $path")
            }
        }
    }

    @Test fun maskedTranscriptPreservesConversationAndReconcilesMoreThanOneBatch() {
        val assets = java.io.File("src/main/assets/veil")
        val vocab = assets.resolve("vocab.txt").readLines().mapIndexed { i,word -> word to i }.toMap()
        val model = KoreanPiiModel(assets.resolve("model.int8.onnx"),vocab)
        val rawTitle="김철수 (스터디)"
        val originalRoom=LocalRoom("sample",rawTitle,rawTitle,true,true,1,number=2)
        assertEquals("스터디",originalRoom.pickleLabel(false) { error("unneeded model") })
        assertEquals("김*수 (스터디)",originalRoom.pickleLabel(true) { model })
        assertEquals("스터디", originalRoom.copy(title="홍길동 (스터디)", alias="홍길동 (스터디)").pickleLabel(false) { error("실명 표시는 꺼져 있음") })
        val custom=originalRoom.copy(alias="독서 모임",hasAlias=true)
        for(option in listOf(false,true)) assertEquals("독서 모임",custom.pickleLabel(option) { model })
        assertEquals("김*수 (스터디)",originalRoom.copy(hasAlias=true).pickleLabel(false) { model })
        for ((input,expected) in mapOf("김민지" to "김*지","민지" to "민*","남궁민수" to "남**수",
            "김민지, 김철수" to "김*지, 김*수","연구실 공지" to "연구실 공지","디자인팀" to "디자인팀")) {
            assertEquals(expected,model.maskRoomTitle(input))
        }
        assertFalse(model.maskRoomTitle(MaskedMessage.prepareRoomTitle("연락처 010-1234-5678")).contains("5678"))
        fun redact(s:String) = MaskedMessage.from(s,setOf("민지"),model)
        val reply = redact("민지야, 엄마 항암치료 때문에 못 가. 견적서 좀 부탁할게. 아니, 안 보내도 돼.")
        val midnight = java.time.Instant.parse("2026-12-09T15:00:00Z").toEpochMilli()
        val room=LocalRoom("r","김예시 (룸메)","김예시 (룸메)",true,true,1,number=9)
        assertEquals("룸메",room.automaticLabel())
        assertEquals("대화 9",room.copy(title="김예시").automaticLabel())
        val fromScreen=reply.withHeader(9,LocalMessage(1,"r","","ME",null,midnight,screenDayStart=midnight),room.automaticLabel())
        assertEquals("룸메",fromScreen.roomLabel)
        assertEquals("2026-12-10",fromScreen.messageDay)
        assertEquals(null,fromScreen.receivedDay)
        assertEquals(null,reply.withHeader(9,LocalMessage(1,"r","","OTHER",null,midnight)).messageDay)
        fun projectedDay(side: String, occurred: Long?) =
            reply.withHeader(1, LocalMessage(1, "room", "", side, occurred, midnight + 1)).receivedDay
        assertEquals("2026-12-09", projectedDay("OTHER", midnight - 1))
        assertEquals("2026-12-10", projectedDay("OTHER", midnight))
        assertEquals(null, projectedDay("OTHER", null))
        assertEquals(null, projectedDay("ME", midnight))
        assertEquals(null, projectedDay("UNKNOWN", midnight))
        val fixture = listOf("OTHER" to midnight - 1, "OTHER" to midnight, "ME" to midnight, "OTHER" to null)
            .map { (side, occurred) -> reply.withHeader(1,LocalMessage(1,"room","",side,occurred,midnight+1)) }
        val document = driveDocument(fixture, midnight, "binding-secret", null)
        val text = document.bytes.toString(Charsets.UTF_8)
        assertEquals(3, document.count)
        assertTrue(text.contains("수신일 미확정 · 1건"))
        assertTrue(text.indexOf("수신일 2026-12-10 · 1건") in 0 until text.indexOf("수신일 2026-12-09 · 1건"))
        assertFalse(text.contains("항암"))
        assertFalse(text.contains("binding-secret"))
        assertTrue(text.contains(reply.body))
        val offsets = listOf(-30L, -29L, 0L, 1L)
        val boundary = offsets.map { days ->
            reply.withHeader(1, LocalMessage(1, "room", "", "OTHER", midnight + days * 86_400_000L, midnight))
        }
        val window = driveDocument(boundary, midnight, "fixture", null)
        assertEquals(2, window.count)
        assertTrue(window.bytes.toString(Charsets.UTF_8).contains("수신일 2026-11-11"))
        val middle = reply.withHeader(1, LocalMessage(3,"room","","OTHER",null,midnight,estimatedStart=midnight-86_400_000L,estimatedEnd=midnight))
        val ordered = listOf(fixture[0], middle, fixture[1])
        val plain = driveDocument(ordered, midnight, "fixture", null).bytes.toString(Charsets.UTF_8)
        assertTrue(plain.contains("2. 날짜 추정 · 2026-12-09 ~ 2026-12-10"))
        assertTrue(plain.contains("수신일 2026-12-10 · 1건"))
        val encryptedInput = DriveEnvelope.snapshot("fixture", ordered, midnight)
        assertTrue(encryptedInput.getJSONArray("receivedDays").isNull(1))
        assertEquals("2026-12-09", encryptedInput.getJSONArray("roomDetails").getJSONObject(1).getString("dateFrom"))
        val noDate = reply.withHeader(1,LocalMessage(7,"room","","OTHER",null,midnight,screenClock="14:35"))
        val clockDoc = driveDocument(listOf(noDate),midnight,"fixture",null).bytes.toString(Charsets.UTF_8)
        assertTrue(clockDoc.contains("날짜 미확인 14:35 |"))
        assertFalse(clockDoc.contains("수신일 2026-12-10 · 1건"))
        assertEquals("14:35",DriveEnvelope.snapshot("fixture",listOf(noDate),midnight)
            .getJSONArray("roomDetails").getJSONObject(0).getString("time"))
        fun linked(id: Long, side: String, vararg earlier: Long) = reply.withHeader(1,
            LocalMessage(id,"r","",side,null,midnight,observedAfterIds = earlier.toList()))
        val chain = listOf(linked(21,"OTHER"),linked(22,"ME",21),linked(24,"OTHER",22),linked(25,"OTHER"))
        assertEquals(listOf(RoomPosition(1,null,2),RoomPosition(2,1,null),RoomPosition(3,null,null)),
            projectRoomOrder(chain) { it.side=="OTHER" }.map { it.position })
        val metadata = DriveEnvelope.snapshot("fixture",chain,midnight).getJSONArray("roomDetails")
        assertEquals(2,metadata.getJSONObject(2).getInt("previous"))
        assertTrue(metadata.getJSONObject(3).isNull("previous"))
        assertTrue(driveDocument(chain,midnight,"fixture",null).bytes.toString(Charsets.UTF_8).contains("[앞 #1]"))
        val snap=DriveEnvelope.snapshot("fixture",fixture,midnight)
        assertEquals(4,snap.getJSONArray("messages").length())
        assertTrue(snap.getJSONArray("receivedDays").isNull(2))
        assertEquals("2026-12-10",snap.getJSONArray("roomDetails").getJSONObject(2).getString("day"))

        assertFalse(reply.text.contains("항암"))
        assertFalse(reply.text.contains("민지"))
        assertTrue(reply.text.contains("안 보내도 돼"))
        for ((sentence, sensitive) in listOf(
            "보낼 곳은 부산광역시 해운대구 센텀중앙로 79야." to "센텀중앙로",
            "담당자는 홍길동입니다." to "홍길동",
            "회신은 demo@example.com" to "example.com",
            "여권번호는 M12345678입니다." to "12345678",
            "차량번호는 12가3456입니다." to "12가3456",
            "접속한 IP는 192.0.2.27입니다." to "192.0.2.27",
            "계좌번호 123-456-789012로 부탁해." to "789012",
            "카드는 4111 1111 1111 1111이야." to "4111",
            "인증번호는 246810이야." to "246810",
            "오후에 보자. ".repeat(190) + "연락처는 010-1234-5678" to "1234"
        )) assertFalse("Failed synthetic example: $sensitive",redact(sentence).text.contains(sensitive))
        val long = redact("자료를 읽어 보자. ".repeat(170))
        val all = List(103) { long } + reply
        val api = Fake()
        val client = NotionClient(api,journal)
        api.loseCreateResponse = true
        try { client.syncTranscript(parent,all) { true }; fail() } catch (_: IOException) {}
        client.syncTranscript(parent,all) { true }
        val id = api.children.getValue(parent).single().getString("id")
        assertTrue(api.children.getValue(id).size > 100)
        assertTrue(api.content(id).contains("안 보내도 돼"))
        val count = api.changes
        client.syncTranscript(parent,all) { true }
        assertEquals(count,api.changes)
        client.syncTranscript(parent, emptyList()) { true }
        assertFalse(api.content(id).contains("견적서"))
    }

    @Test fun oldRoomContentIsScrubbedWithoutEchoingItsContentsInAnyWrite() {
        val api = Fake()
        val oldTitle = "민지 가족방 · [대화노트 $legacyRoomId]"
        fun rich(value: String) = JSONArray().put(objectOf("type" to "text", "text" to objectOf("content" to value)))
        val old = api.call("POST", "pages", objectOf("parent" to objectOf("type" to "page_id", "page_id" to parent),
            "properties" to objectOf("title" to objectOf("type" to "title", "title" to rich(oldTitle))),
            "children" to JSONArray().put(objectOf("type" to "paragraph", "paragraph" to objectOf("rich_text" to rich("$original\n[CB 01]"))))))
        val oldPage = old.getString("id")
        api.append(oldPage, JSONArray().put(objectOf("type" to "paragraph",
            "paragraph" to objectOf("rich_text" to rich("항암치료 · 표시가 지워진 예전 메모")))))
        val manual = api.append(oldPage, JSONArray().put(objectOf("type" to "paragraph",
            "paragraph" to objectOf("rich_text" to rich("사용자가 작성한 개인 메모"))))).single()
        manual.put("created_by", objectOf("id" to UUID.randomUUID().toString()))
        api.writes.clear()
        val client = NotionClient(api, journal)
        client.clearLegacyActions(parent)
        assertEquals(setOf(parent,oldPage), api.pages.keys)
        assertEquals("톡플러그인 이전 사본", api.pageName(oldPage))
        assertFalse(api.content(oldPage).contains("항암"))
        assertTrue(api.content(oldPage).contains("사용자가 작성한 개인 메모"))
        val sent = api.writes.joinToString()
        for (privateValue in listOf("민지", "가족방", "엄마", "항암", "치료", "내일 회의", "금요일", "보내줘",
                "사용자가 작성한 개인 메모", legacyRoomId, original)) {
            assertFalse("Found a private value in a Notion request", sent.contains(privateValue))
        }
    }

    @Test fun publishedDestinationsBlockNewDataAndStillAllowRemoval() {
        val api = Fake()
        val client = NotionClient(api, journal)
        assertEquals(listOf(parent), client.listPages().map { it.id })
        assertEquals(NotionIdentity(bot, workspace), client.identity())
        api.pages.getValue(parent).put("public_url", "https://example.test/published")
        assertTrue(client.listPages().isEmpty())
        try { client.verifyParent(parent); fail() }
        catch (failure: NotionFailure) { assertEquals(403, failure.status) }
        client.clearLegacyActions(parent)
        assertEquals(0,api.changes)
    }
}
