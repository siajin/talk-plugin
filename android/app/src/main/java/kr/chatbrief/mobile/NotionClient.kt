package kr.chatbrief.mobile

import android.content.Context
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class NotionIdentity(val botId: String, val workspaceId: String)
data class NotionPage(val id: String, val title: String)

class NotionFailure(val status: Int, val retryAfterSeconds: Int, message: String) : IOException(message)

internal fun interface NotionTransport {
    fun call(method: String, path: String, body: JSONObject?): JSONObject
}

/** The token is sent exclusively to api.notion.com. Never log request or response bodies. */
private class NotionHttp(private val accessToken: String) : NotionTransport {
    override fun call(method: String, path: String, body: JSONObject?): JSONObject {
        val request = Request.Builder().url("https://api.notion.com/v1/$path")
            .header("Authorization", "Bearer $accessToken")
            .header("Notion-Version", "2026-12-01")
            .method(method, body?.toString()?.toRequestBody(json))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val blocked = if (response.code == 403) runCatching {
                    JSONObject(response.peekBody(4096).string()).optJSONObject("additional_data")
                        ?.optString("block_limit") == "block_creation"
                }.getOrDefault(false) else false
                val message = when {
                    blocked -> "이 Notion 공간의 새 블록 한도에 도달했습니다."
                    response.code == 401 -> "Notion 연결이 만료되었습니다."
                    response.code == 403 -> "선택한 페이지의 읽기·삽입·수정 권한을 확인하세요."
                    response.code == 404 -> "페이지가 이동되었거나 Notion 연결의 접근 권한이 변경되었습니다."
                    response.code == 429 -> "Notion 사용량 한도에 도달했습니다. 잠시 후 다시 시도합니다."
                    else -> "Notion 요청을 완료하지 못했습니다 (HTTP ${response.code})."
                }
                throw NotionFailure(response.code, response.header("Retry-After")?.toIntOrNull() ?: 0, message)
            }
            val text = response.body?.string().orEmpty()
            return try { JSONObject(text) } catch (_: org.json.JSONException) {
                throw IOException("Notion 응답을 읽을 수 없습니다.")
            }
        }
    }

    companion object {
        private val json = "application/json; charset=utf-8".toMediaType()
        private val client = OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS).build()
    }
}

internal interface NotionJournal {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun entries(prefix: String): Map<String, String> = emptyMap()
}

private class LocalJournal(context: Context?) : NotionJournal {
    private val prefs = context?.applicationContext?.getSharedPreferences("notion.managed.ids", Context.MODE_PRIVATE)
    private val memory = mutableMapOf<String, String>()
    override fun get(key: String): String? = prefs?.getString(key, null) ?: memory[key]
    override fun put(key: String, value: String) {
        if (prefs == null) memory[key] = value else prefs.edit().putString(key, value).apply()
    }
    override fun entries(prefix: String): Map<String, String> =
        (prefs?.all ?: memory).entries.filter { it.key.startsWith(prefix) && it.value is String }
            .associate { it.key to it.value as String }
}

private fun obj(vararg fields: Pair<String, Any>): JSONObject = JSONObject().apply {
    fields.forEach { (key, value) -> put(key, value) }
}
private fun JSONObject.active() = !optBoolean("in_trash") && !optBoolean("archived") && !optBoolean("is_archived")
private fun JSONObject.published() = !isNull("public_url") && optString("public_url").isNotBlank()
private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)
private fun JSONArray.plain() = objects().joinToString("") {
    it.optString("plain_text", it.optJSONObject("text")?.optString("content").orEmpty())
}

private val uuidPattern = Regex("[a-f0-9]{32}")
private fun uuid(value: String): String {
    val digits = value.lowercase(Locale.ROOT).replace("-", "")
    if (!uuidPattern.matches(digits)) throw IOException("Notion 식별자를 확인할 수 없습니다.")
    return digits.substring(0, 8) + "-" + digits.substring(8, 12) + "-" + digits.substring(12, 16) +
        "-" + digits.substring(16, 20) + "-" + digits.substring(20)
}
private fun rich(value: String) = JSONArray().put(obj("type" to "text", "text" to obj("content" to value)))
private fun titleProperty(title: String) = obj("title" to obj("type" to "title", "title" to rich(title)))
private fun titleOf(page: JSONObject): String {
    val props = page.optJSONObject("properties") ?: return ""
    return props.keys().asSequence().mapNotNull(props::optJSONObject).firstOrNull { it.optString("type") == "title" }
        ?.optJSONArray("title")?.plain().orEmpty()
}
private fun keyFor(slot: Int) = "[CB " + (slot + 1).toString().padStart(2, '0') + "]"
private class TranscriptSlot private constructor(val text: String) {
    companion object {
        val EMPTY = TranscriptSlot("")

        fun transcript(messages: List<MaskedMessage>): Array<TranscriptSlot> {
            val blocks = mutableListOf<TranscriptSlot>()
            val buffer = StringBuilder()
            fun flush() {
                if (buffer.isNotEmpty()) blocks += TranscriptSlot(buffer.toString())
                buffer.setLength(0)
            }
            for (message in messages) {
                if (buffer.isNotEmpty()) {
                    if (buffer.length + message.text.length + 2 > 1600) flush() else buffer.append("\n\n")
                }
                var start = 0
                while (start < message.text.length) {
                    var end = minOf(message.text.length,start + 1600 - buffer.length)
                    if (end < message.text.length && message.text[end].isLowSurrogate()) end--
                    buffer.append(message.text,start,end)
                    start = end
                    if (end < message.text.length) flush()
                }
            }
            flush()
            return blocks.toTypedArray()
        }
    }
}

private fun paragraph(slot: Int, value: TranscriptSlot): JSONObject {
    val segments = JSONArray()
    if (value.text.isNotEmpty()) segments.put(obj("type" to "text", "text" to obj("content" to value.text)))
    val marker = (if (value.text.isEmpty()) "" else "\n") + keyFor(slot)
    segments.put(obj("type" to "text", "text" to obj("content" to marker), "annotations" to obj("color" to "gray")))
    return obj("rich_text" to segments)
}
private fun paragraphBlock(slot: Int, value: TranscriptSlot) = obj(
    "object" to "block", "type" to "paragraph", "paragraph" to paragraph(slot, value))

class NotionClient internal constructor(
    private val transport: NotionTransport,
    private val journal: NotionJournal
) {
    constructor(accessToken: String, context: Context? = null) :
        this(NotionHttp(accessToken), LocalJournal(context))

    private var identityCache: NotionIdentity? = null

    fun identity(): NotionIdentity {
        identityCache?.let { return it }
        val data = transport.call("GET", "users/me", null)
        val workspace = data.optJSONObject("bot")?.optString("workspace_id").orEmpty()
        if (data.optString("type") != "bot" || workspace.isEmpty()) {
            throw IOException("Notion 워크스페이스를 확인할 수 없습니다.")
        }
        return NotionIdentity(uuid(data.getString("id")), uuid(workspace)).also { identityCache = it }
    }

    fun listPages(): List<NotionPage> = paginated { cursor ->
        val query = obj("filter" to obj("property" to "object", "value" to "page"), "page_size" to 100)
        cursor?.let { query.put("start_cursor", it) }
        transport.call("POST", "search", query)
    }.filter { it.optString("object") == "page" && it.active() && !it.published() }.mapNotNull {
        val title = titleOf(it)
        if (isManagedTitle(title)) null else NotionPage(uuid(it.getString("id")), title.ifBlank { "제목 없음" })
    }.distinctBy { it.id }.sortedBy { it.title }

    fun verifyParent(pageId: String): NotionPage = readParent(pageId, allowPublished = false)

    private fun readParent(pageId: String, allowPublished: Boolean): NotionPage {
        val id = uuid(pageId)
        val page = transport.call("GET", "pages/$id", null)
        val title = titleOf(page)
        if (!allowPublished && page.published()) throw NotionFailure(403, 0, "웹에 게시되지 않은 전용 Notion 페이지를 선택하세요.")
        if (page.optString("object") != "page" || !page.active() || uuid(page.getString("id")) != id ||
            isManagedTitle(title)) throw NotionFailure(409, 0, "공유 대상으로 사용할 전용 Notion 페이지를 선택하세요.")
        return NotionPage(id, title.ifBlank { "제목 없음" })
    }

    private fun paginated(fetch: (String?) -> JSONObject): List<JSONObject> {
        val rows = mutableListOf<JSONObject>()
        var cursor: String? = null
        val visited = hashSetOf<String>()
        do {
            val page = fetch(cursor)
            val values = page.optJSONArray("results") ?: throw IOException("Notion 목록을 읽을 수 없습니다.")
            rows += values.objects()
            if (!page.optBoolean("has_more")) break
            cursor = page.optString("next_cursor")
            if (cursor.isNullOrBlank() || cursor == "null" || !visited.add(cursor)) {
                throw IOException("Notion 목록의 다음 페이지를 읽을 수 없습니다.")
            }
        } while (true)
        return rows
    }

    private fun children(id: String) = paginated { cursor ->
        val suffix = cursor?.let { "&start_cursor=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
        transport.call("GET", "blocks/$id/children?page_size=100$suffix", null)
    }.filter { it.active() }

    private fun author(block: JSONObject): String? =
        block.optJSONObject("created_by")?.optString("id")?.takeIf(String::isNotEmpty)?.let(::uuid)

    private fun inParent(block: JSONObject, parent: String): Boolean {
        val ref = block.optJSONObject("parent") ?: return false
        return when (ref.optString("type")) {
            "page_id" -> uuid(ref.getString("page_id")) == parent
            "block_id" -> uuid(ref.getString("block_id")) == parent
            else -> false
        }
    }

    /** Old installations can clear their previously managed action pages. */
    internal fun clearLegacyActions(parentId: String, stillCurrent: () -> Boolean = { true }) {
        syncPage(parentId, emptyArray(), ACTION_TITLE, "actions-v2", stillCurrent)
    }

    internal fun syncTranscript(parentId: String, messages: List<MaskedMessage>, stillCurrent: () -> Boolean) {
        syncPage(parentId, TranscriptSlot.transcript(messages), TRANSCRIPT_TITLE, "transcript-v1", stillCurrent)
    }

    private fun syncPage(parentId: String, desired: Array<TranscriptSlot>, pageTitle: String, journalKey: String, stillCurrent: () -> Boolean) {
        val hasItems = desired.any { it.text.isNotEmpty() }
        val parent = readParent(parentId, allowPublished = !hasItems).id
        val identity = identity()
        val scope = "${identity.botId}/${identity.workspaceId}/$parent/"
        val key = scope + journalKey
        val remembered = journal.get(key)
        val legacy = if (pageTitle != ACTION_TITLE) emptySet() else journal.entries(scope).filterKeys { LEGACY_ROOM.matches(it.removePrefix(scope)) }.values.toSet()
        fun mutate(method: String, path: String, body: JSONObject): JSONObject {
            if (!stillCurrent()) throw CancellationException("공유 설정이 변경되었습니다.")
            return transport.call(method, path, body)
        }
        val candidates = mutableListOf<JSONObject>()
        for (block in children(parent)) {
            if (block.optString("type") != "child_page" || !inParent(block, parent)) continue
            val id = uuid(block.getString("id"))
            val title = block.optJSONObject("child_page")?.optString("title").orEmpty()
            val oldRoom = if (pageTitle == ACTION_TITLE) LEGACY_PAGE.find(title)?.groupValues?.get(1) else null
            if (id != remembered && title != pageTitle && oldRoom == null && id !in legacy) continue
            val creator = author(block) ?: throw NotionFailure(403, 0, "Notion 페이지의 작성 권한을 확인할 수 없습니다.")
            if (creator != identity.botId) continue
            if (oldRoom != null || id in legacy) {
                // V1 stored room aliases and quotations. Clear the managed content before
                // retiring the old page, without transmitting its old title or room ID.
                retirePage(id, parent, identity.botId, ::mutate)
            } else candidates.add(block)
        }
        if (candidates.isEmpty()) {
            if (remembered != null) {
                throw NotionFailure(409, 0, "관리 중인 페이지가 이동되었거나 보이지 않습니다. 원래 위치로 복원해 주세요.")
            }
            if (!hasItems) return
            val seed = JSONArray().apply { desired.take(100).forEachIndexed { i, value -> put(paragraphBlock(i, value)) } }
            val created = mutate("POST", "pages", obj("parent" to obj("type" to "page_id", "page_id" to parent),
                "properties" to titleProperty(pageTitle), "children" to seed))
            if (!inParent(created, parent)) throw IOException("생성된 Notion 페이지의 위치를 확인할 수 없습니다.")
            val id = uuid(created.getString("id"))
            journal.put(key, id)
            reconcile(id, key, identity.botId, desired, true, ::mutate)
            return
        }
        val ordered = candidates.sortedWith(compareBy<JSONObject> { uuid(it.getString("id")) != remembered }.thenBy { it.getString("id") })
        val primary = ordered.first()
        val id = uuid(primary.getString("id"))
        checkPageLocation(id, parent, allowPublished = !hasItems)
        journal.put(key, id)
        reconcile(id, key, identity.botId, desired, hasItems, ::mutate)
        if (primary.getJSONObject("child_page").optString("title") != pageTitle) {
            mutate("PATCH", "pages/$id", obj("properties" to titleProperty(pageTitle)))
        }
        for (extra in ordered.drop(1)) {
            val extraId = uuid(extra.getString("id"))
            retirePage(extraId, parent, identity.botId, ::mutate)
        }
    }

    private fun checkPageLocation(id: String, parent: String, allowPublished: Boolean) {
        val page = transport.call("GET", "pages/$id", null)
        if (!inParent(page, parent) || !page.active() || (!allowPublished && page.published())) {
            throw NotionFailure(409, 0, "페이지의 위치와 웹 공개 설정을 확인하세요.")
        }
    }

    private fun retirePage(id: String, parent: String, bot: String,
                           mutate: (String, String, JSONObject) -> JSONObject) {
        checkPageLocation(id, parent, allowPublished = true)
        var hasOther = false
        for (block in children(id)) {
            if (block.optString("type") != "paragraph" || !inParent(block, id) || author(block) != bot) {
                hasOther = true
                continue
            }
            // V1 created paragraphs only. Erase unmarked bot paragraphs too, since a
            // manual edit may have dropped the slot marker while retaining old quotes.
            val text = block.getJSONObject("paragraph").getJSONArray("rich_text").plain()
            if (text.isNotEmpty() && !SLOT_PATTERN.matches(text)) {
                val blockId = uuid(block.getString("id"))
                mutate("PATCH", "blocks/$blockId", obj("paragraph" to obj("rich_text" to JSONArray())))
            }
            if (block.optBoolean("has_children")) hasOther = true
        }
        mutate("PATCH", "pages/$id", obj("properties" to titleProperty(RETIRED_TITLE)))
        if (!hasOther) mutate("PATCH", "pages/$id", obj("in_trash" to true))
    }

    private fun reconcile(
        pageId: String, key: String, bot: String, desired: Array<TranscriptSlot>, createMissing: Boolean,
        mutate: (String, String, JSONObject) -> JSONObject
    ) {
        val blocks = children(pageId)
        val known = journal.entries("$key/").mapNotNull { (slotKey,id) ->
            slotKey.substringAfterLast('/').toIntOrNull()?.let { id to it }
        }.toMap()
        val groups = mutableMapOf<Int, MutableList<JSONObject>>()
        for (block in blocks) {
            if (block.optString("type") != "paragraph" || !inParent(block, pageId)) {
                continue
            }
            val id = uuid(block.getString("id"))
            val value = block.getJSONObject("paragraph").optJSONArray("rich_text")?.plain().orEmpty()
            val last = value.substringAfterLast('\n')
            val slot = known[id] ?: SLOT_PATTERN.matchEntire(last)?.groupValues?.get(1)?.toIntOrNull()?.minus(1)
            if (slot == null || slot < 0) continue
            val creator = author(block) ?: throw NotionFailure(403, 0, "Notion 브리핑 칸의 작성 권한을 확인할 수 없습니다.")
            if (creator != bot) continue
            groups.getOrPut(slot) { mutableListOf() }.add(block)
        }
        val missing = JSONArray()
        for (i in (desired.indices.toSet() + groups.keys).sorted()) {
            val matched = groups[i].orEmpty().sortedWith(compareBy<JSONObject> {
                uuid(it.getString("id")) != journal.get("$key/$i")
            }.thenBy { it.getString("id") })
            if (matched.isEmpty() && createMissing) missing.put(paragraphBlock(i, desired[i]))
            matched.forEachIndexed { n, block ->
                val id = uuid(block.getString("id"))
                val keep = n == 0 && i in desired.indices
                val value = if (keep) desired[i] else TranscriptSlot.EMPTY
                val expected = if (value.text.isEmpty()) keyFor(i) else value.text + "\n" + keyFor(i)
                val existing = block.getJSONObject("paragraph").getJSONArray("rich_text").plain()
                if (existing != expected) mutate("PATCH", "blocks/$id", obj("paragraph" to paragraph(i, value)))
                if (keep) journal.put("$key/$i", id)
                else mutate("PATCH", "blocks/$id", obj("in_trash" to true))
            }
        }
        for (batch in (0 until missing.length()).chunked(100)) {
            val batchBlocks = JSONArray().apply { batch.forEach { put(missing.get(it)) } }
            val added = mutate("PATCH", "blocks/$pageId/children", obj("children" to batchBlocks))
            if ((added.optJSONArray("results")?.length() ?: 0) != batchBlocks.length()) {
                throw IOException("누락된 Notion 칸을 다음 동기화에서 확인합니다.")
            }
        }
    }

    companion object {
        private const val TRANSCRIPT_TITLE = "개인정보를 가린 대화"
        private const val ACTION_TITLE = "내 할 일과 약속"
        private const val RETIRED_TITLE = "톡플러그인 이전 사본"
        private val LEGACY_ROOM = Regex("[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
        private val LEGACY_PAGE = Regex(""" · \[대화노트 (${LEGACY_ROOM.pattern})]$""")
        private fun isManagedTitle(title: String) = title == ACTION_TITLE || title == TRANSCRIPT_TITLE || title == RETIRED_TITLE || title == "대화노트 이전 사본" || LEGACY_PAGE.containsMatchIn(title)
        private val SLOT_PATTERN = Regex("""\[CB (\d{2,9})]""")
    }
}
