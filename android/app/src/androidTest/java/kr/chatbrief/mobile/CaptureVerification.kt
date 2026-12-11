package kr.chatbrief.mobile

import android.app.Activity
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Bundle

/** Use a fresh emulator so personal data and accounts are never part of this test. */
class CaptureVerification : Instrumentation() {
    private var preview = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        preview = arguments?.getString("preview") == "true"
        start()
    }

    private fun inspectScreens() {
        val activity = startActivitySync(android.content.Intent(targetContext,MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            // Only the disposable emulator fixture is capturable for these design checks.
            runOnMainSync { activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
            fun find(label: String): android.view.accessibility.AccessibilityNodeInfo {
                fun walk(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                    if (node == null || node.text?.toString() == label) return node
                    for (i in 0 until node.childCount) walk(node.getChild(i))?.let { return it }
                    return null
                }
                repeat(60) {
                    walk(uiAutomation.rootInActiveWindow)?.let { return it }
                    Thread.sleep(250)
                }
                error("Control missing: $label")
            }
            fun capture(name: String) {
                waitForIdleSync()
                Thread.sleep(400)
                val image=checkNotNull(uiAutomation.takeScreenshot())
                try { targetContext.openFileOutput(name,android.content.Context.MODE_PRIVATE).use {
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                } } finally { image.recycle() }
            }
            find("오늘 받은 카톡")
            find("보관 중인 방 2개")
            capture("drive-today.png")
            var link=find("수집·연결")
            while(!link.isClickable) link=checkNotNull(link.parent)
            check(link.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            find("모든 카톡방 보관")
            capture("capture-settings.png")
            var drive=find("Drive 연결")
            while(!drive.isClickable) drive=checkNotNull(drive.parent)
            check(drive.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            find("내 Google Drive")
            capture("drive-connect.png")
        } finally { runOnMainSync { activity.finish() } }
    }

    override fun onStart() {
        val report = Bundle()
        var ownsFixture = false
        var result = Activity.RESULT_CANCELED
        try {
            check(Build.HARDWARE in setOf("goldfish", "ranchu")) { "Disposable Android emulator required" }
            CaptureCore.initialize(targetContext)
            check(CaptureCore.rooms().isEmpty() && Connection.owner.isEmpty()) { "Fresh test installation required" }
            ownsFixture = true
            Connection.configure("https://example.invalid")
            val launch = Connection.begin()
            val state = requireNotNull(launch.getQueryParameter("state"))
            check(launch.path == "/oauth/start" && requireNotNull(launch.getQueryParameter("challenge")).length == 43)
            runCatching { Connection.handleCallback(Uri.parse("kr.chatbrief.mobile:/oauth?error=access_denied&state=wrong")) }
            check(Connection.oauthPending) { "An unrelated login cancelled a pending request" }
            runCatching { Connection.handleCallback(Uri.parse("kr.chatbrief.mobile:/oauth?error=access_denied&state=" + state)) }
            check(!Connection.oauthPending)

            val owner = "fixture-owner-a"
            val original = "민지야, 엄마 항암치료 때문에 내일 회의 못 가. 금요일 오후 세 시까지 견적서 보내줘"
            CaptureCore.setOwner(owner)
            val incoming = LiveText("자동 보관 확인","OTHER","테스트")
            fun discovery(title: String, text: LiveText) {
                val now = System.currentTimeMillis()
                CaptureCore.observeLive(owner,title,"test-$title",listOf(NoticeText(text,now,"one-$title")),discover=true)
            }
            discovery("자동 방",incoming)
            check(CaptureCore.rooms().isEmpty())
            CaptureCore.setAllRooms(true)
            discovery("자동 방",incoming)
            CaptureCore.observeLive(owner,"자동 방",null,emptyList(),listOf(incoming),discover=true)
            CaptureCore.observeLive(owner,"자동 방",null,emptyList(),listOf(incoming),discover=true)
            val autoRoom = CaptureCore.rooms().single()
            check(CaptureCore.search("자동 보관 확인",autoRoom.id).size == 1)
            CaptureCore.observeLive(owner,"화면 방",null,emptyList(),listOf(incoming),discover=true)
            check(CaptureCore.rooms().size == 2)
            if (preview) inspectScreens()
            CaptureCore.setAllRooms(false)
            discovery("중지 후 새 방",incoming)
            check(CaptureCore.rooms().none { it.enabled } && CaptureCore.rooms().size==2)
            CaptureCore.rooms().forEach { CaptureCore.deleteLocalRoom(it.id) }
            val room = CaptureCore.registerLiveRoom("비공개 샘플",owner)
            val other = CaptureCore.registerLiveRoom("두번째 방",owner)
            val now = System.currentTimeMillis()
            val one = LiveText(original,"OTHER","민수")
            fun screen(title: String, vararg lines: LiveText) =
                CaptureCore.observeLive(owner,title,null,emptyList(),lines.toList())
            fun notify(title: String, items: List<NoticeText>) =
                CaptureCore.observeLive(owner,title,"channel-"+title,items)
            val orderRoom = CaptureCore.registerLiveRoom("순서 검증방", owner)
            val oldest = LiveText("앞쪽 기준", "OTHER", screenDay = seoulStart(now - 3 * 86_400_000L))
            val middle = LiveText("가운데 기록", "OTHER")
            val newest = LiveText("뒤쪽 기준", "OTHER", screenDay = seoulStart(now - 86_400_000L))
            // Scroll back, then reopen the most recent window. Each overlap has one common bubble.
            screen(orderRoom.title, middle, newest)
            screen(orderRoom.title, oldest, middle)
            screen(orderRoom.title, middle, newest)
            val ordered = CaptureCore.search("", orderRoom.id).asReversed()
            check(ordered.map { it.text } == listOf(oldest.body, middle.body, newest.body))
            check(ordered[1].observedAfterIds == listOf(ordered[0].id))
            check(ordered[2].observedAfterIds == listOf(ordered[1].id))
            check(ordered[1].occurredAt == null && ordered[1].screenDayStart == null)
            check(ordered[1].estimatedStart == oldest.screenDay && ordered[1].estimatedEnd == newest.screenDay)
            check(CaptureCore.roomPreviews()[orderRoom.id]?.text == newest.body)
            val stamped = middle.copy(clock="14:35")
            screen(orderRoom.title, oldest, stamped, newest)
            val revision = CaptureCore.captureGeneration()
            repeat(3) { screen(orderRoom.title, oldest, stamped, newest) }
            check(revision == CaptureCore.captureGeneration())
            val after = CaptureCore.search("", orderRoom.id).asReversed()
            check(after.map { it.id } == ordered.map { it.id })
            check(after[1].messageClock() == "14:35" && after[1].occurredAt == null)
            val stampedAgain = middle.copy(clock="14:36")
            screen(orderRoom.title, stamped, stampedAgain, newest)
            screen(orderRoom.title, stamped, stampedAgain, newest)
            check(CaptureCore.search(middle.body,orderRoom.id).map { it.messageClock() } == listOf("14:36","14:35"))
            CaptureCore.resetRoomHistory(owner,orderRoom.id)
            check(CaptureCore.search("",orderRoom.id).isEmpty())
            check(CaptureCore.rooms().any { it.id==orderRoom.id })
            val repeated = LiveText("반복 본문","OTHER","샘플")
            val dated = LiveText("오늘의 기준","OTHER",screenDay=seoulStart(now))
            val tail = LiveText("뒤쪽 메시지","ME")
            screen(orderRoom.title,repeated.copy(screenDay=seoulStart(now)-86_400_000L),dated,tail)
            val sent = System.currentTimeMillis()+1
            notify(orderRoom.title,listOf(NoticeText(repeated,sent,"another-reply")))
            screen(orderRoom.title,dated,tail,repeated)
            val rebuilt = CaptureCore.search("",orderRoom.id).asReversed()
            check(rebuilt.map { it.text } == listOf(repeated.body,dated.body,tail.body,repeated.body))
            check(rebuilt.last().occurredAt==sent && rebuilt.last().screenOrder!=null)
            val generation = CaptureCore.captureGeneration()
            screen(orderRoom.title,dated,tail,repeated)
            check(CaptureCore.captureGeneration()==generation)
            CaptureCore.deleteLocalRoom(orderRoom.id)
            val plain = android.app.Notification.Builder(targetContext,"test")
                .setContentTitle("민수").setContentText(original).setSubText(room.title).setWhen(now).build()
            val decoded = requireNotNull(decodeKakaoNotice(plain,"first",now))
            check(decoded.first == room.title && decoded.second.single().text == one)
            val notification = decoded.second.single()
            screen("미등록 방",one)
            check(CaptureCore.search("").isEmpty())
            notify(room.title,listOf(notification))
            screen(room.title,one.copy(author=null))
            screen(room.title,one)
            notify(room.title,listOf(notification))
            // Some applications rebuild the active plain notification with a fresh timestamp.
            notify(room.title,listOf(notification.copy(sent=now+2,evidence="restamped")))
            check(CaptureCore.search("견적서",room.id).single().senderName == "민수")
            val reply = LiveText("네","OTHER")
            screen(other.title,reply,reply)
            val style = android.app.Notification.MessagingStyle("본인").setConversationTitle(other.title)
                .addMessage("네",now,"하나").addMessage("네",now+1,"하나")
            val styled = android.app.Notification.Builder(targetContext,"test").setStyle(style).build()
            val styledRows = requireNotNull(decodeKakaoNotice(styled,"slot",now)).second
            check(styledRows.size == 2 && styledRows[0].evidence != styledRows[1].evidence)
            val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val screenUpdate = workers.submit { screen(other.title,reply,reply) }
                val notificationUpdate = workers.submit { notify(other.title,styledRows) }
                screenUpdate.get()
                notificationUpdate.get()
            } finally { workers.shutdownNow() }
            screen(other.title,reply,reply)
            notify(other.title,styledRows)
            check(CaptureCore.search("네",other.id).size == 2)
            screen(other.title,reply.copy(side="ME"))
            check(CaptureCore.search("네",other.id).size == 3)
            CaptureCore.observeLive(owner,other.title,"unrelated-shortcut",listOf(notification))
            check(CaptureCore.rooms().single { it.id == other.id }.conflict)
            CaptureCore.deleteLocalRoom(other.id)
            val file = targetContext.getDatabasePath("capture.db")
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT text, sender_name FROM messages",null).use { c ->
                    check(c.moveToFirst() && !c.getBlob(0).toString(Charsets.UTF_8).contains("항암"))
                    check(!c.getBlob(1).toString(Charsets.UTF_8).contains("민수"))
                }
            }
            val transcript = CaptureCore.maskedTranscript(owner,driveRooms=setOf(room.id)).single().text
            check("견적서" in transcript && listOf("민지","민수","항암","엄마").none { it in transcript })
            check(CaptureCore.maskedTranscript(owner,driveRooms=setOf(room.id)).single().text == transcript)
            check(CaptureCore.maskedTranscript(owner).isEmpty())
            check(CaptureCore.search("견적서").size == 1) { "Cleanup removed a recent message" }
            val expired = System.currentTimeMillis() - 31L * 86_400_000L
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("UPDATE messages SET occurred=?, captured=? WHERE room=?", arrayOf(expired,expired,room.id))
            }
            CaptureCore.purge()
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT count(*) FROM messages WHERE room=?",arrayOf(room.id)).use {
                    check(it.moveToFirst() && it.getInt(0) == 0) { "Expired message still persisted" }
                }
            }
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
                val title = "이전 방"
                val author = "테스트"
                val body = "확인 요청"
                val legacyKey = Vault.tag("import",now.toString(),author,body)
                db.execSQL("INSERT INTO rooms(id,title,alias,enabled,shared,epoch,since,group_room,file_source,profile_set,header_hash) VALUES(?,?,?,1,1,1,?,1,1,1,?)",
                    arrayOf("legacy",Vault.seal(title),Vault.seal(title),now,Vault.tag("source",title)))
                db.execSQL("INSERT INTO messages(room,text,speaker,occurred,captured,fingerprint,import_key,sender_name) VALUES(?,?,?,?,?,?,?,?)",
                    arrayOf("legacy",Vault.seal(body),"OTHER",now,now,legacyKey,legacyKey+".0",Vault.seal(author)))
                val adopted = CaptureCore.registerLiveRoom(title,owner)
                check(adopted.id == "legacy" && !adopted.shared && adopted.live)
                screen(title,LiveText(body,"OTHER",author))
                check(CaptureCore.search(body,adopted.id).size == 1)
            }
            CaptureCore.setOwner("fixture-owner-b")
            check(CaptureCore.rooms().isEmpty() && CaptureCore.search("견적서").isEmpty())
            report.putString("stream","PASS: OAuth state/cancel, live room capture and duplicate handling, overlapping screens with bounded dates, local sender search, encrypted fields, source collision, opt-in/revocation, 30-day retention and account isolation\n")
            result = Activity.RESULT_OK
        } catch (failure: Throwable) {
            report.putString("stream","FAIL: " + failure.stackTraceToString())
        } finally {
            if (ownsFixture) CaptureCore.setOwner(null)
            finish(result,report)
        }
    }
}
