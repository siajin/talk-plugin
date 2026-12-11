package kr.chatbrief.mobile

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

import java.text.Normalizer
import java.util.UUID

private const val DAY = 86_400_000L
private const val MASK_TABLE = "CREATE TABLE masked_messages(message INTEGER PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE, profile TEXT NOT NULL, body BLOB NOT NULL)"

private const val ADD_CUSTOM_ALIAS = "ALTER TABLE rooms ADD COLUMN custom_alias INTEGER NOT NULL DEFAULT 0"

private class CaptureDb(context: Context) : SQLiteOpenHelper(context, "capture.db", null, 13) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE rooms(id TEXT PRIMARY KEY,title BLOB NOT NULL,alias BLOB NOT NULL,enabled INTEGER NOT NULL,shared INTEGER NOT NULL DEFAULT 0,epoch INTEGER NOT NULL DEFAULT 0,since INTEGER NOT NULL,group_room INTEGER NOT NULL,file_source INTEGER NOT NULL DEFAULT 1,profile_set INTEGER NOT NULL DEFAULT 0,self_name BLOB,header_hash TEXT,peer_hash TEXT)"
        )
        db.execSQL(
            "CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT,room TEXT NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,text BLOB NOT NULL,speaker TEXT NOT NULL,occurred INTEGER,captured INTEGER NOT NULL,fingerprint TEXT NOT NULL,import_key TEXT,sender_name BLOB)"
        )
        db.execSQL("CREATE UNIQUE INDEX message_import ON messages(room,import_key)")
        db.execSQL("CREATE INDEX message_by_day ON messages(room,occurred)")
        db.execSQL(MASK_TABLE)
        LiveCaptureDb.install(db)
        db.execSQL("ALTER TABLE rooms ADD COLUMN discovered INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE messages ADD COLUMN screen_day INTEGER")
        db.execSQL(ADD_CUSTOM_ALIAS)
        LiveCaptureDb.installDayLinks(db)
        LiveCaptureDb.installOrderLinks(db)
        db.execSQL("ALTER TABLE messages ADD COLUMN screen_clock TEXT")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            // Keep previously saved local history, but never reuse earlier screen/web-sharing
            // consent.
            db.execSQL("ALTER TABLE rooms ADD COLUMN file_source INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE rooms ADD COLUMN profile_set INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE rooms ADD COLUMN self_name BLOB")
            db.execSQL("ALTER TABLE rooms ADD COLUMN header_hash TEXT")
            db.execSQL("ALTER TABLE messages ADD COLUMN import_key TEXT")
            db.execSQL("CREATE UNIQUE INDEX message_import ON messages(room,import_key)")
            db.execSQL("UPDATE rooms SET shared=0,enabled=0,epoch=0")
            db.execSQL("DROP TABLE IF EXISTS screen_edges")
            db.execSQL("DROP TABLE IF EXISTS snapshots")
            db.execSQL("DROP TABLE IF EXISTS days")
        }
        if (oldVersion < 4) db.execSQL("ALTER TABLE messages ADD COLUMN sender_name BLOB")
        if (oldVersion < 5) db.execSQL("ALTER TABLE rooms ADD COLUMN peer_hash TEXT")
        if (oldVersion < 6) {
            db.execSQL(MASK_TABLE)
            db.execSQL("UPDATE rooms SET shared=0,epoch=epoch+1 WHERE shared=1")
        }
        if (oldVersion < 7) LiveCaptureDb.install(db)
        if (oldVersion < 8) db.execSQL("ALTER TABLE messages ADD COLUMN screen_day INTEGER")
        if (oldVersion < 9) db.execSQL("ALTER TABLE rooms ADD COLUMN discovered INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 10) db.execSQL(ADD_CUSTOM_ALIAS)
        if (oldVersion < 11) LiveCaptureDb.installDayLinks(db)
        if (oldVersion < 12) LiveCaptureDb.installOrderLinks(db)
        if (oldVersion < 13) db.execSQL("ALTER TABLE messages ADD COLUMN screen_clock TEXT")
    }
}

object CaptureCore {
    private lateinit var app: Context
    private lateinit var helper: CaptureDb
    private val db
        get() = helper.writableDatabase

    private val prefs
        get() = app.getSharedPreferences("capture.settings", Context.MODE_PRIVATE)

    private var version = 1L
    @Synchronized
    fun initialize(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        helper = CaptureDb(app)
    }

    fun currentOwner(): String? = prefs.getString("owner", null)

    private inline fun <T> transaction(action: () -> T): T {
        val database = db
        database.beginTransaction()
        try {
            val result = action()
            database.setTransactionSuccessful()
            return result
        } finally {
            database.endTransaction()
        }
    }

    private inline fun <T> rows(
        sql: String,
        args: Array<String> = emptyArray(),
        map: (Cursor) -> T,
    ): List<T> =
        db.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(map(c)) } }

    private fun refresh(driveRoom: String? = null) {
        version++
        app.sendBroadcast(Intent(app.packageName + ".CAPTURE_CHANGED").setPackage(app.packageName))
        if (driveRoom == null || DriveLink.allRooms(app) || driveRoom in DriveLink.rooms(app)) DriveSync.enqueue(app)
    }

    @Synchronized
    fun setOwner(subject: String?) {
        require(subject == null || subject.isNotBlank())
        if (subject == currentOwner()) return
        db.delete("rooms", null, null)
        check(prefs.edit().clear().putString("owner", subject).commit())
        refresh()
    }

    @Synchronized
    fun claimOffline(oldSubject: String, verifiedSubject: String): Boolean {
        if (
            currentOwner() != oldSubject ||
                !oldSubject.startsWith("offline:") ||
                verifiedSubject.isBlank() ||
                verifiedSubject.startsWith("offline:") ||
                rooms().any { it.shared }
        )
            return false
        val ok = prefs.edit().putString("owner", verifiedSubject).commit()
        if (ok) {
            refresh()
        }
        return ok
    }

    @Synchronized
    fun releaseToOffline(previous: String, nextOffline: String): Boolean {
        if (
            currentOwner() != previous ||
                previous.startsWith("offline:") ||
                !nextOffline.startsWith("offline:")
        )
            return false
        db.execSQL("UPDATE rooms SET shared=0,epoch=0")
        val ok = prefs.edit().putString("owner", nextOffline).commit()
        refresh()
        return ok
    }

    @Synchronized
    fun rooms(): List<LocalRoom> =
        rows("SELECT id,title,alias,enabled,shared,epoch,file_source,live_conflict,discovered,rowid,custom_alias FROM rooms ORDER BY rowid") {
            val title=Vault.open(it.getBlob(1))
            val alias=Vault.open(it.getBlob(2))
            LocalRoom(
                it.getString(0),
                title,alias,
                it.getInt(3) == 1 && (it.getInt(8) == 0 || allRooms()),
                it.getInt(4) == 1,
                it.getLong(5), it.getInt(6)==2, it.getInt(7)==1,it.getInt(9), it.getInt(10)==1 || alias!=title,
            )
        }

    @Synchronized
    fun registerLiveRoom(title: String, owner: String): LocalRoom {
        require(owner.isNotBlank() && currentOwner() == owner) { "먼저 기기 보관을 시작해 주세요." }
        val name = liveTitle(title)
        require(name.length in 1..150) { "카톡방 제목을 확인해 주세요." }
        val hash = Vault.tag("live-room",name)
        val existing = rows("SELECT id,discovered,live_conflict FROM rooms WHERE header_hash=? AND file_source=2",arrayOf(hash)) {
            Triple(it.getString(0),it.getInt(1)==1,it.getInt(2)==1)
        }
        existing.singleOrNull()?.let { (id,discovered,conflict) ->
            if (discovered && !conflict && !allRooms()) {
                db.execSQL("UPDATE rooms SET discovered=0,enabled=1,since=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                refresh()
                return rooms().single { it.id==id }
            }
        }
        require(existing.isEmpty()) { "이미 등록된 방 이름입니다." }
        val archives = rows("SELECT id FROM rooms WHERE header_hash=? AND file_source=1",arrayOf(Vault.tag("source",name))) { it.getString(0) }
        require(archives.size <= 1) { "이 제목과 일치하는 이전 기록이 여러 개입니다. 카톡에서 고유한 제목으로 변경한 뒤 등록하세요." }
        archives.singleOrNull()?.let { id ->
            val room = rooms().single { it.id == id }
            transaction {
                LiveCaptureDb.adoptArchive(db,id)
                db.execSQL("UPDATE rooms SET title=?,header_hash=?,file_source=2,enabled=1,profile_set=1,shared=0,epoch=epoch+?,since=? WHERE id=?",
                    arrayOf(Vault.seal(name),hash,if (room.shared) 1 else 0,System.currentTimeMillis(),id))
            }
            refresh(room.id)
            return rooms().single { it.id == id }
        }
        val id = insertLiveRoom(name,hash,System.currentTimeMillis(),false)
        refresh()
        return LocalRoom(id,name,name,true,false,0,live=true)
    }

    private fun insertLiveRoom(name: String, hash: String, since: Long, discovered: Boolean): String {
        val id = UUID.randomUUID().toString()
        db.insertOrThrow("rooms", null, ContentValues().apply {
            put("id",id)
            put("title",Vault.seal(name))
            put("alias",Vault.seal(name))
            put("since",since)
            put("discovered",if (discovered) 1 else 0)
            put("enabled",1)
            put("file_source",2)
            put("group_room",1)
            put("profile_set",1)
            put("header_hash",hash)
        })
        return id
    }

    internal fun allRooms() = prefs.getLong("all-rooms-since",0) > 0

    internal fun showPickleRoomTitles() = prefs.getBoolean("pickle-room-titles",false)

    @Synchronized internal fun setPickleRoomTitles(owner: String,on: Boolean) {
        require(owner.isNotEmpty() && owner==currentOwner())
        if(on==showPickleRoomTitles()) return
        check(prefs.edit().putBoolean("pickle-room-titles",on).commit())
        refresh()
    }

    @Synchronized internal fun setAllRooms(on: Boolean) {
        check(currentOwner() != null)
        if (allRooms() == on) return
        check(prefs.edit().putLong("all-rooms-since",if (on) System.currentTimeMillis() else 0L).commit())
        refresh()
    }

    @Synchronized internal fun todayReceived(): Int {
        val start = seoulStart(System.currentTimeMillis())
        return rows("SELECT COUNT(*) FROM messages WHERE speaker='OTHER' AND COALESCE(occurred,screen_day)>=CAST(? AS INTEGER) AND COALESCE(occurred,screen_day)<CAST(? AS INTEGER)",
            arrayOf(start.toString(),(start + DAY).toString())) { it.getInt(0) }.single()
    }

    @Synchronized internal fun captureGeneration() = version

    @Synchronized internal fun clearPickleSharing() {
        db.execSQL("UPDATE rooms SET shared=0, epoch=epoch+1 WHERE shared=1")
        refresh()
    }

    private fun liveTitle(value: String) = Normalizer.normalize(value, Normalizer.Form.NFC).trim()

    @Synchronized
    internal fun liveRoomId(owner: String, title: String): String? {
        if (owner != currentOwner()) return null
        return rows("SELECT id FROM rooms WHERE file_source=2 AND enabled=1 AND live_conflict=0 AND header_hash=? AND (discovered=0 OR ?='1')",
            arrayOf(Vault.tag("live-room",liveTitle(title)),if (allRooms()) "1" else "0")) { it.getString(0) }.singleOrNull()
    }

    @Synchronized
    internal fun endPlainNotice(owner: String, slot: String) {
        if (owner == currentOwner()) db.delete("live_plain","slot=?",arrayOf(slot))
    }

    @Synchronized
    internal fun observeLive(owner: String, title: String, shortcut: String?, notices: List<NoticeText>,
        screen: List<LiveText> = emptyList(), expectedRoom: String? = null, observedAt: Long = System.currentTimeMillis(),
        discover: Boolean = false, positions: ViewportPositions? = null) {
        if (owner != currentOwner() || owner.isBlank() || title.isBlank()) return
        val hash = Vault.tag("live-room",liveTitle(title))
        val now = System.currentTimeMillis()
        var changed = false
        var share = false
        var room = ""
        transaction {
            val sinceAll = prefs.getLong("all-rooms-since",0)
            if (discover && sinceAll > 0 && observedAt >= sinceAll && expectedRoom == null && title.length <= 150 &&
                (screen.isNotEmpty() || notices.any { it.sent in sinceAll..(now+60_000) }) &&
                rows("SELECT 1 FROM rooms WHERE header_hash=? AND file_source=2",arrayOf(hash)) { true }.isEmpty()) {
                insertLiveRoom(liveTitle(title),hash,sinceAll,true)
            }
            db.rawQuery("SELECT id,since,shared,live_shortcut,discovered FROM rooms WHERE header_hash=? AND file_source=2 AND enabled=1 AND live_conflict=0",arrayOf(hash)).use { c ->
                if (!c.moveToFirst()) return@transaction
                val auto = c.getInt(4) == 1
                if (auto && sinceAll == 0L) return@transaction
                room = c.getString(0)
                if (expectedRoom != null && expectedRoom != room) return@transaction
                val since = if (auto) maxOf(c.getLong(1),sinceAll) else c.getLong(1)
                if (observedAt < since) return@transaction
                share = c.getInt(2) == 1
                if (!shortcut.isNullOrBlank()) {
                    val tagged = Vault.tag("shortcut",shortcut)
                    if (!c.isNull(3) && c.getString(3) != tagged) {
                        db.execSQL("UPDATE rooms SET enabled=0,shared=0,live_conflict=1,epoch=epoch+1 WHERE id=?",arrayOf(room))
                        changed = true
                        return@transaction
                    }
                    if (c.isNull(3)) db.execSQL("UPDATE rooms SET live_shortcut=? WHERE id=?",arrayOf(tagged,room))
                }
                for (notice in notices) {
                    if (notice.sent < maxOf(since, now - 30 * DAY) || notice.sent > now + 60_000) continue
                    if (LiveCaptureDb.notice(db,room,notice,now)) changed = true
                }
                if (changed) db.delete("live_views","room=?",arrayOf(room))
                if (screen.isNotEmpty() && LiveCaptureDb.screen(db,room,screen,now,positions)) changed = true
                if (changed && share) db.execSQL("UPDATE rooms SET epoch=epoch+1 WHERE id=?",arrayOf(room))
            }
        }
        if (changed) {
            refresh(room)
        }
    }

    @Synchronized
    fun importProfile(roomId: String): ImportProfile? =
        rows(
                "SELECT self_name,group_room FROM rooms WHERE id=? AND file_source IN (1,2) AND profile_set=1",
                arrayOf(roomId),
            ) {
                ImportProfile(
                    if (it.isNull(0)) null else Vault.open(it.getBlob(0)),
                    it.getInt(1) == 1,
                )
            }
            .singleOrNull()

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        val row = rooms().firstOrNull { it.id == id } ?: return
        if (row.enabled == enabled) return
        val update =
            ContentValues().apply {
                put("enabled", if (enabled) 1 else 0)
                if (enabled && !allRooms()) put("discovered",0)
                if (enabled) put("since",System.currentTimeMillis())
                if (!enabled && row.shared) {
                    put("shared", 0)
                    put("epoch", row.epoch + 1)
                }
            }
        db.update("rooms", update, "id=? AND file_source=2 AND live_conflict=0", arrayOf(id))
        refresh()
    }

    @Synchronized fun resetRoomHistory(owner: String,id: String) {
        require(owner.isNotBlank() && owner == currentOwner())
        transaction {
            db.execSQL("UPDATE rooms SET since=?,epoch=epoch+1 WHERE id=?",arrayOf(System.currentTimeMillis(),id))
            db.delete("live_views","room=?",arrayOf(id))
            db.delete("messages","room=?",arrayOf(id))
        }
        refresh(id)
    }

    @Synchronized fun deleteLocalRoom(id: String) {
        db.delete("rooms","id=?",arrayOf(id))
        refresh()
    }

    private fun msg(c: Cursor) =
        LocalMessage(
            c.getLong(0),
            c.getString(1),
            if (c.isNull(2)) "" else Vault.open(c.getBlob(2)),
            c.getString(3),
            if (c.isNull(4)) null else c.getLong(4),
            c.getLong(5),
            if (c.isNull(6)) null else Vault.open(c.getBlob(6)),
            if (c.isNull(7)) null else c.getLong(7),
            if (c.isNull(8)) null else c.getLong(8),
            if (c.isNull(9)) null else c.getLong(9),
            if (c.isNull(9)) null else c.getLong(9),
            c.getString(10),
        )

    @Synchronized fun setRoomAlias(owner: String,roomId: String,value: String) {
        require(owner.isNotEmpty() && owner==currentOwner())
        val room=rooms().single { it.id==roomId }
        val alias=value.trim().ifBlank { room.title }
        require(alias==room.title || (alias.length<=40 && alias.none { it.isISOControl() }))
        db.execSQL("UPDATE rooms SET alias=?,custom_alias=? WHERE id=?",arrayOf(Vault.seal(alias),if(value.isBlank()) 0 else 1,roomId))
        refresh(roomId)
    }

    private fun timeline(room: String, includeBody: Boolean = true): List<LocalMessage> {
        val body = if (includeBody) "text" else "NULL"
        val sender = if (includeBody) "sender_name" else "NULL"
        val records = rows("""SELECT id,room,$body,speaker,occurred,captured,$sender,screen_day,screen_order,inferred_day,screen_clock
            FROM messages WHERE room=? AND COALESCE(occurred,screen_day,inferred_day,captured)>CAST(? AS INTEGER)""",
            arrayOf(room, (System.currentTimeMillis()-30*DAY).toString()), ::msg)
        val links = rows("SELECT earlier,later,date_evidence FROM live_order_edges WHERE room=?", arrayOf(room)) {
            RoomOrderLink(it.getLong(0), it.getLong(1), it.getInt(2) != 0)
        }
        return roomTimeline(records, links)
    }

    @Synchronized fun roomPreviews(): Map<String,LocalMessage> =
        rooms().mapNotNull { room ->
            val last = timeline(room.id, includeBody = false).lastOrNull() ?: return@mapNotNull null
            val preview = rows("SELECT text,sender_name FROM messages WHERE id=?", arrayOf(last.id.toString())) {
                last.copy(text = Vault.open(it.getBlob(0)), senderName = if (it.isNull(1)) null else Vault.open(it.getBlob(1)))
            }.single()
            room.id to preview
        }.toMap()

    @Synchronized fun search(query: String, roomId: String? = null): List<LocalMessage> {
        val term = query.trim()
        fun matches(m: LocalMessage) = m.text.contains(term,true) || m.senderName?.contains(term,true) == true
        if (roomId != null) {
            val recent = timeline(roomId).asReversed()
            return if (term.isEmpty()) recent else recent.filter(::matches).take(100)
        }
        // Present matching rooms by recency while keeping each room's witnessed order.
        return rooms().map { timeline(it.id).asReversed().filter(::matches).take(100) }
            .filter { it.isNotEmpty() }
            .sortedByDescending { hits -> hits.first().let { it.occurredAt ?: it.screenDayStart ?: it.estimatedEnd ?: it.estimatedStart ?: it.capturedAt } }
            .flatten().take(100)
    }

    private val piiModel by lazy {
        val vocab = app.assets.open("veil/vocab.txt").bufferedReader().use { reader ->
            reader.readLines().mapIndexed { i, word -> word to i }.toMap()
        }
        val file = java.io.File(app.codeCacheDir,"veil-a8343030.onnx")
        if (file.length() != 142980906L) {
            val atomic = android.util.AtomicFile(file)
            val out = atomic.startWrite()
            try {
                val size = app.assets.open("veil/model.int8.onnx").use { it.copyTo(out) }
                check(size == 142980906L)
                atomic.finishWrite(out)
            } catch (e: Throwable) {
                atomic.failWrite(out)
                throw e
            }
        }
        KoreanPiiModel(file, vocab)
    }

    @Synchronized internal fun transcriptVersion(owner: String): List<String> {
        check(currentOwner() == owner)
        return rows("SELECT room,COUNT(*),MAX(messages.id) FROM messages JOIN rooms ON rooms.id=messages.room WHERE shared=1 AND import_key IS NOT NULL AND COALESCE(occurred,screen_day,inferred_day,captured)>CAST(? AS INTEGER) GROUP BY room ORDER BY room",
            arrayOf((System.currentTimeMillis()-30*DAY).toString())) { c -> "${c.getString(0)}/${c.getLong(1)}/${c.getLong(2)}" }
    }

    internal fun maskedTranscript(owner: String, includeRoom: String? = null, driveRooms: Set<String>? = null): List<MaskedMessage> {
        val (showTitles,sources) = synchronized(this) {
            check(currentOwner() == owner)
            showPickleRoomTitles() to rooms().filter {
                when {
                    driveRooms != null -> it.id in driveRooms && it.enabled && !it.conflict
                    includeRoom != null -> it.id == includeRoom
                    else -> it.shared && it.enabled
                }
            }.map { room ->
                val eligible = rows("SELECT id FROM messages WHERE room=? AND import_key IS NOT NULL", arrayOf(room.id)) { it.getLong(0) }.toHashSet()
                val messages = timeline(room.id).filter { it.id in eligible }
                val names = messages.mapNotNull { it.senderName }.toMutableSet()
                listOfNotNull(room.title,room.alias,importProfile(room.id)?.selfName).forEach(names::add)
                val fingerprint = Vault.tag("veil-ko-lite-a8343030-v1",room.id,*names.sorted().toTypedArray())
                val prior = rows("SELECT message,body FROM masked_messages JOIN messages ON id=message WHERE room=? AND profile=?",arrayOf(room.id,fingerprint)) {
                    it.getLong(0) to it.getBlob(1)
                }.toMap()
                RoomTranscript(room,messages,names,fingerprint,prior)
            }
        }
        return sources.flatMap { (room,messages,names,profile,cached) ->
            val label = room.pickleLabel(showTitles) { piiModel }
            messages.map { message ->
                val masked = cached[message.id]?.let(MaskedMessage::fromCache) ?: run {
                    val value = MaskedMessage.from(message.text,names,piiModel)
                    synchronized(this) {
                        check(currentOwner() == owner)
                        db.execSQL("INSERT OR REPLACE INTO masked_messages(message,profile,body) SELECT id,?,? FROM messages WHERE id=?",
                            arrayOf(profile,Vault.seal(value.text),message.id))
                    }
                    value
                }
                masked.withHeader(room.number,message,label)
            }
        }
    }

    @Synchronized
    fun purge() {
        val cutoff = System.currentTimeMillis() - 30 * DAY
        db.delete("live_views", "captured<=CAST(? AS INTEGER)",arrayOf(cutoff.toString()))
        db.execSQL("DELETE FROM live_views WHERE room IN (SELECT room FROM messages WHERE COALESCE(occurred,screen_day,inferred_day,captured)<=?)",arrayOf(cutoff))
        val count =
            db.delete("messages", "COALESCE(occurred,screen_day,inferred_day,captured)<=CAST(? AS INTEGER)", arrayOf(cutoff.toString()))
        if (count > 0) {
            refresh()
        }
    }
}
