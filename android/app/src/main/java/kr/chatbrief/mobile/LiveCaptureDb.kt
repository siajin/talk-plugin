package kr.chatbrief.mobile

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** Called in the same write transaction as the room lookup. Two services cannot both claim a row. */
internal object LiveCaptureDb {
    fun install(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE rooms ADD COLUMN live_shortcut TEXT")
        db.execSQL("ALTER TABLE rooms ADD COLUMN live_conflict INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE messages ADD COLUMN notice_key TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN screen_order INTEGER")
        db.execSQL("ALTER TABLE messages ADD COLUMN author_key TEXT")
        db.execSQL("CREATE UNIQUE INDEX live_notice ON messages(room,notice_key)")
        db.execSQL("CREATE INDEX live_body ON messages(room,fingerprint)")
        db.execSQL("CREATE INDEX live_order ON messages(room,screen_order)")
        db.execSQL("CREATE UNIQUE INDEX live_title ON rooms(header_hash) WHERE file_source=2")
        db.execSQL("CREATE TABLE live_plain(room TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,slot TEXT NOT NULL,payload TEXT NOT NULL,message INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,PRIMARY KEY(room,slot))")
        db.execSQL("CREATE TABLE live_views(room TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE, signature TEXT NOT NULL, captured INTEGER NOT NULL, PRIMARY KEY(room,signature))")
    }

    fun installDayLinks(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN inferred_day INTEGER")
        db.execSQL("CREATE TABLE live_day_edges(room TEXT NOT NULL, a INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE, b INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE, PRIMARY KEY(room,a,b))")
    }

    fun installOrderLinks(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE live_order_edges(room TEXT NOT NULL, earlier INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE, later INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE, date_evidence INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(room,earlier,later))")
        // Older versions only recorded pairs observed together on one side of a day marker.
        db.execSQL("""INSERT INTO live_order_edges(room,earlier,later)
            SELECT e.room, CASE WHEN a.screen_order < b.screen_order THEN a.id ELSE b.id END,
            CASE WHEN a.screen_order < b.screen_order THEN b.id ELSE a.id END
            FROM live_day_edges e JOIN messages a ON a.id=e.a JOIN messages b ON b.id=e.b
            WHERE a.screen_order != b.screen_order""")
    }

    private fun recoverDays(db: SQLiteDatabase, room: String) {
        val anchors = mutableMapOf<Long,Long>()
        val previous = mutableMapOf<Long,Long>()
        db.rawQuery("SELECT id,occurred,screen_day,inferred_day FROM messages WHERE room=?",arrayOf(room)).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (!c.isNull(1)) anchors[id] = seoulStart(c.getLong(1))
                else if (!c.isNull(2)) anchors[id] = c.getLong(2)
                if (!c.isNull(3)) previous[id] = c.getLong(3)
            }
        }
        val edges = mutableListOf<Pair<Long,Long>>()
        db.rawQuery("SELECT a,b FROM live_day_edges WHERE room=?",arrayOf(room)).use { c ->
            while (c.moveToNext()) edges.add(c.getLong(0) to c.getLong(1))
        }
        val resolved = resolveRoomDays(anchors,edges)
        for (id in previous.keys + resolved.keys) if (previous[id] != resolved[id])
            db.execSQL("UPDATE messages SET inferred_day=? WHERE id=?",arrayOf(resolved[id],id))
    }

    private fun localBody(body: String) =
        if (StoragePrivacy.safeToStore(body)) body else MaskedMessage.beforeLocalStorage(body)

    private fun bodyKey(local: String) = Vault.tag("live-body",normalizedLive(local))

    fun adoptArchive(db: SQLiteDatabase, room: String) {
        db.rawQuery("SELECT id,text,sender_name FROM messages WHERE room=? ORDER BY COALESCE(occurred,captured),id",arrayOf(room)).use { c ->
            var order = 0L
            while (c.moveToNext()) {
                val sender = if (c.isNull(2)) null else normalizedLive(Vault.open(c.getBlob(2)))
                db.execSQL("UPDATE messages SET fingerprint=?,author_key=?,screen_order=? WHERE id=?",
                    arrayOf(bodyKey(Vault.open(c.getBlob(1))),sender?.let { Vault.tag("live-author",it) },order++,c.getLong(0)))
            }
        }
    }

    // Some archive bodies were already redacted before encryption. Their old import key
    // still authenticates the original, including its timestamp and sender. Recover identity
    // only on an exact match, so unrelated redacted sentences keep separate live identities.
    private fun restoreArchivedFingerprint(db: SQLiteDatabase, room: String, text: LiveText, rawKey: String) {
        if (StoragePrivacy.safeToStore(text.body)) return
        val localKey = bodyKey(localBody(text.body))
        if (rawKey == localKey) return
        db.rawQuery("SELECT id,occurred,sender_name,import_key FROM messages WHERE room=? AND fingerprint=? AND sender_name IS NOT NULL AND occurred IS NOT NULL AND instr(import_key,'.')>0",arrayOf(room,localKey)).use { c ->
            while (c.moveToNext()) {
                val original = Vault.tag("import",c.getLong(1).toString(),Vault.open(c.getBlob(2)),text.body)
                if (c.getString(3).substringBefore('.') == original)
                    db.execSQL("UPDATE messages SET fingerprint=? WHERE id=?",arrayOf(rawKey,c.getLong(0)))
            }
        }
    }

    private fun bubble(text: LiveText) = Bubble(
        bodyKey(text.body),
        text.side, text.author?.let { Vault.tag("live-author", normalizedLive(it)) }, text.screenDay, text.clock
    )

    private fun insert(db: SQLiteDatabase, room: String, text: LiveText, key: Bubble, now: Long, sent: Long?): Long {
        val local = localBody(text.body)
        return db.insertOrThrow("messages", null, ContentValues().apply {
            put("room", room)
            put("text", Vault.seal(local))
            put("speaker", key.side)
            put("occurred", sent)
            put("screen_day", text.screenDay)
            put("screen_clock", text.clock)
            put("captured", now)
            put("fingerprint", key.body)
            put("author_key", key.author)
            text.author?.let { put("sender_name", Vault.seal(it)) }
            // Existing projection selects rows with a durable canonical key.
            put("import_key", java.util.UUID.randomUUID().toString())
        })
    }

    private fun enrich(db: SQLiteDatabase, id: Long, key: Bubble, author: String?) {
        db.execSQL("UPDATE messages SET speaker=CASE WHEN speaker='UNKNOWN' THEN ? ELSE speaker END, author_key=COALESCE(author_key,?),sender_name=COALESCE(sender_name,?) WHERE id=?",
            arrayOf(key.side, key.author, author?.let(Vault::seal), id))
    }

    private fun unpaired(db: SQLiteDatabase, room: String, key: Bubble, condition: String, args: Array<String> = emptyArray(), bounds: WindowBounds = WindowBounds()): Long? {
        val dayCondition = if (key.day == null) "" else
            " AND (screen_day IS NULL OR screen_day=CAST(? AS INTEGER)) AND (occurred IS NULL OR (occurred>=CAST(? AS INTEGER) AND occurred<CAST(? AS INTEGER)))"
        val days = key.day?.let { arrayOf(it.toString(),it.toString(),(it+86_400_000L).toString()) } ?: emptyArray()
        return db.rawQuery("SELECT id,screen_clock,occurred,screen_day FROM messages WHERE room=? AND fingerprint=? AND (speaker=? OR speaker='UNKNOWN' OR ?='UNKNOWN') AND (author_key IS NULL OR ?='' OR author_key=?) AND " +
            condition + dayCondition + " ORDER BY CASE WHEN author_key=? THEN 0 ELSE 1 END,COALESCE(occurred,captured),id",
            arrayOf(room,key.body,key.side,key.side,key.author.orEmpty(),key.author.orEmpty(),*args,*days,key.author.orEmpty())).use {
            while (it.moveToNext()) {
                val instant = if (it.isNull(2)) null else it.getLong(2)
                val day = if (it.isNull(3)) null else it.getLong(3)
                if (bounds.accepts(day,instant) && clocksAgree(key.clock, key.instant, it.getString(1), instant)) return it.getLong(0)
            }
            null
        }
    }

    fun notice(db: SQLiteDatabase, room: String, notice: NoticeText, now: Long): Boolean {
        val token = notice.evidence
        val key = bubble(notice.text).copy(day=notice.occurredAt?.let(::seoulStart), instant=notice.occurredAt)
        val payload = Vault.tag("plain-payload",key.body,key.author.orEmpty())
        val slot = notice.slot
        if (slot != null) {
            val repost = db.rawQuery("SELECT 1 FROM live_plain WHERE room=? AND slot=? AND payload=?",
                arrayOf(room,slot,payload)).use { it.moveToFirst() }
            if (repost) return false
        }
        val existing = db.rawQuery("SELECT id FROM messages WHERE room=? AND notice_key=?",arrayOf(room,token)).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }
        if (existing != null) {
            if (slot != null) saveSlot(db,room,slot,payload,existing)
            return false
        }
        // A screen has an observation time only. A later, genuinely new notification must never
        // consume an identical screen-only message from a previous day.
        val prior = unpaired(db,room,key,"screen_order IS NOT NULL AND notice_key IS NULL AND captured>=CAST(? AS INTEGER)",
            arrayOf((notice.sent - 15_000).toString()))
        val id = prior ?: insert(db,room,notice.text,key,now,notice.occurredAt)
        if (prior != null) enrich(db,id,key,notice.text.author)
        db.execSQL("UPDATE messages SET notice_key=?,occurred=COALESCE(?,occurred) WHERE id=?",arrayOf(token,notice.occurredAt,id))
        if (slot != null) saveSlot(db,room,slot,payload,id)
        if (prior != null && notice.occurredAt != null) recoverDays(db,room)
        return true
    }

    private fun saveSlot(db: SQLiteDatabase, room: String, slot: String, payload: String, id: Long) {
        db.execSQL("INSERT OR REPLACE INTO live_plain(room,slot,payload,message) VALUES(?,?,?,?)",
            arrayOf(room,slot,payload,id))
    }

    fun screen(db: SQLiteDatabase, room: String, texts: List<LiveText>, now: Long, positions: ViewportPositions? = null): Boolean {
        val parts = buildList {
            add("viewport-v9")
            for (text in texts) {
                add(text.body)
                add(text.side)
                add(text.daySection?.toString().orEmpty())
                add(text.author.orEmpty())
                add(text.screenDay?.toString().orEmpty())
                add(text.clock.orEmpty())
            }
        }
        val signature = Vault.tag(*parts.toTypedArray())
        val seen = db.rawQuery("SELECT 1 FROM live_views WHERE room=? AND signature=?",arrayOf(room,signature)).use { it.moveToFirst() }
        val slots = texts.map { it.slot }
        if (seen && (positions == null || positions.unchanged(signature,slots))) return false
        val keys = texts.map(::bubble)
        texts.forEachIndexed { i,text -> restoreArchivedFingerprint(db,room,text,keys[i].body) }
        val history = mutableListOf<Bubble>()
        val ids = mutableListOf<Long>()
        val priorOrders = mutableMapOf<Long,Long>()
        db.rawQuery("SELECT id,fingerprint,speaker,author_key,occurred,screen_day,screen_clock,screen_order FROM messages WHERE room=? AND screen_order IS NOT NULL ORDER BY screen_order,id",arrayOf(room)).use { c ->
            while (c.moveToNext()) {
                ids.add(c.getLong(0))
                priorOrders[c.getLong(0)] = c.getLong(7)
                val day = when { !c.isNull(4) -> seoulStart(c.getLong(4)); !c.isNull(5) -> c.getLong(5); else -> null }
                history.add(Bubble(c.getString(1),c.getString(2),c.getString(3),day,c.getString(6),if (c.isNull(4)) null else c.getLong(4)))
            }
        }
        // Session slots are independent of message text, including repeated short replies.
        fun permitted(p: Int, i: Int): Boolean {
            val slot = texts[i].slot ?: return true
            return positions?.permits(ids[p],slot) != false
        }
        val knownStart = knownViewport(history,keys)
        val initial = if (knownStart != null) keys.indices.map { Placement(knownStart+it,knownStart+it) }
            else alignWindow(history,keys,::permitted)
        if (seen && positions != null && initial.indices.all { i ->
                val p = initial[i].prior
                val slot = texts[i].slot
                p != null && slot != null && positions.matches(slot,ids[p])
            }) {
            positions.remember(signature,slots)
            return false
        }
        val context = windowContext(history,keys,initial)
        val pendingCondition = "screen_order IS NULL AND notice_key IS NOT NULL"
        fun observedInOrder(earlier: Int, later: Int): Boolean {
            if (earlier >= later) return false
            // Follow only witnessed links that agree with the saved order. Independent
            // windows can still be joined in either order when a later view bridges them.
            return db.rawQuery("""WITH RECURSIVE reachable(id) AS (
                SELECT CAST(? AS INTEGER) UNION
                SELECT e.later FROM reachable r JOIN live_order_edges e ON e.room=? AND e.earlier=r.id
                JOIN messages a ON a.id=e.earlier JOIN messages b ON b.id=e.later
                WHERE a.screen_order < b.screen_order AND b.screen_order <= CAST(? AS INTEGER))
                SELECT 1 FROM reachable WHERE id=CAST(? AS INTEGER) LIMIT 1""",
                arrayOf(ids[earlier].toString(),room,priorOrders.getValue(ids[later]).toString(),ids[later].toString())
            ).use { it.moveToFirst() }
        }
        fun contradicts(p: Int, c: VisibleContext): Boolean =
            c.left?.let { p < it && observedInOrder(p,it) } == true ||
            c.right?.let { it < p && observedInOrder(it,p) } == true
        val outside = initial.indices.filter { i ->
            val p = initial[i].prior ?: return@filter false
            !context[i].bounds.accepts(history[p].day,history[p].instant) ||
                (context[i].crosses(p) && (contradicts(p,context[i]) ||
                    unpaired(db,room,keys[i],pendingCondition,bounds=context[i].bounds) != null))
        }.toSet()
        val layout = if (knownStart != null || outside.isEmpty()) initial else alignWindow(history,keys) { p,i ->
            permitted(p,i) && context[i].bounds.accepts(history[p].day,history[p].instant) && (i !in outside || !context[i].crosses(p))
        }
        val visibleIds = LongArray(texts.size)
        var changed = false
        for ((i,place) in layout.withIndex()) {
            val key = keys[i]
            val existing = place.prior
            if (existing != null) {
                visibleIds[i] = ids[existing]
                if (history[existing].clock == null && history[existing].instant == null && key.clock != null) {
                    db.execSQL("UPDATE messages SET screen_clock=? WHERE id=?",arrayOf(key.clock,ids[existing]))
                    changed = true
                }
                if (history[existing].day == null && key.day != null) {
                    db.execSQL("UPDATE messages SET screen_day=? WHERE id=?",arrayOf(key.day,ids[existing]))
                    changed = true
                }
                if (history[existing] != key && (history[existing].author == null && key.author != null ||
                    history[existing].side == "UNKNOWN" && key.side != "UNKNOWN")) {
                    enrich(db,ids[existing],key,texts[i].author)
                    changed = true
                }
                continue
            }
            val prior = unpaired(db,room,key,pendingCondition,bounds=context[i].bounds)
            val id = prior ?: insert(db,room,texts[i],key,now,null)
            if (prior != null) enrich(db,id,key,texts[i].author)
            db.execSQL("UPDATE messages SET screen_order=-1,screen_day=COALESCE(screen_day,?),screen_clock=COALESCE(screen_clock,?) WHERE id=?", arrayOf(key.day,key.clock,id))
            visibleIds[i] = id
            changed = true
        }
        // Probe only visible fingerprints using the live_body index.
        val unique = keys.map { it.body }.distinct().filterTo(mutableSetOf()) { body ->
            db.rawQuery("SELECT 1 FROM messages WHERE room=? AND fingerprint=? LIMIT 1 OFFSET 1",arrayOf(room,body)).use { !it.moveToFirst() }
        }
        val anchors = layout.mapNotNull { it.prior }
        val flipped = anchors.zipWithNext().any { (a,b) -> a > b }
        val reorder = flipped && anchors.all { history[it].body in unique }
        val firstSlot = texts.first().slot
        val lastSlot = texts.last().slot
        fun neighbor(slot: Int?, earlier: Boolean): Long? = slot?.let { positions?.neighbor(it,earlier) }
            ?.takeIf { it in priorOrders && it !in visibleIds }
        val left = neighbor(firstSlot,true)
        val right = neighbor(lastSlot,false)
        if (visibleIds.any { it !in priorOrders } || reorder) {
            val observed = listOfNotNull(left) + visibleIds.toList() + listOfNotNull(right)
            val ordered = mergeObservedOrder(ids,observed,reorder)
            db.compileStatement("UPDATE messages SET screen_order=? WHERE id=?").use { update ->
                ordered.forEachIndexed { i,id ->
                    if (priorOrders[id] != i.toLong()) {
                        update.bindLong(1,i.toLong())
                        update.bindLong(2,id)
                        update.executeUpdateDelete()
                        changed = true
                    }
                }
            }
        }
        db.compileStatement("INSERT OR IGNORE INTO live_order_edges(room,earlier,later,date_evidence) VALUES(?,?,?,?)").use { insert ->
            fun bridge(a: Long, b: Long) {
                insert.bindString(1,room)
                insert.bindLong(2,a)
                insert.bindLong(3,b)
                insert.bindLong(4,0)
                if (insert.executeInsert() != -1L) changed = true
            }
            if (left != null) bridge(left,visibleIds.first())
            if (right != null) bridge(visibleIds.last(),right)
            for (i in 1 until visibleIds.size) {
                val unambiguous = keys[i-1].body in unique && keys[i].body in unique
                if (reorder && unambiguous) {
                    db.execSQL("DELETE FROM live_order_edges WHERE room=? AND earlier=? AND later=?",
                        arrayOf(room,visibleIds[i],visibleIds[i-1]))
                }
                insert.bindString(1, room)
                insert.bindLong(2, visibleIds[i-1])
                insert.bindLong(3, visibleIds[i])
                insert.bindLong(4, if (unambiguous) 1L else 0L)
                if (insert.executeInsert() != -1L) changed = true
            }
        }
        db.compileStatement("INSERT OR IGNORE INTO live_day_edges(room,a,b) VALUES(?,?,?)").use { insert ->
            for (i in 1 until texts.size) {
                val section = texts[i].daySection ?: continue
                if (section != texts[i-1].daySection || keys[i].body !in unique || keys[i-1].body !in unique) continue
                insert.bindString(1,room)
                insert.bindLong(2,minOf(visibleIds[i-1],visibleIds[i]))
                insert.bindLong(3,maxOf(visibleIds[i-1],visibleIds[i]))
                if (insert.executeInsert() != -1L) changed = true
            }
        }
        if (changed) {
            recoverDays(db,room)
            db.delete("live_views", "room=?",arrayOf(room))
        }
        db.execSQL("INSERT OR IGNORE INTO live_views VALUES(?,?,?)",arrayOf(room,signature,now))
        for (i in texts.indices) texts[i].slot?.let { positions?.record(it,visibleIds[i]) }
        positions?.remember(signature,slots)
        return changed
    }
}

