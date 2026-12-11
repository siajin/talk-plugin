package kr.chatbrief.mobile

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.*
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object DriveLink {
    const val authority="com.google.android.apps.docs.storage"
    const val grantFlags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    fun prefs(ctx:Context)=ctx.getSharedPreferences("drive.document.v1",Context.MODE_PRIVATE)
    fun active(ctx:Context):Boolean = CaptureCore.currentOwner()?.let { prefs(ctx).getString("owner",null)==it && prefs(ctx).contains("uri") }==true
    suspend fun attach(ctx: Context, owner: String?, grant: Uri, binding: String, defaultFolder: Boolean, readable: Boolean = false) {
        require(!(readable && defaultFolder))
        require(owner == CaptureCore.currentOwner())
        require(grant.scheme == "content" && grant.authority == authority) {
            "위치 메뉴에서 본인 Google Drive 계정을 선택하세요."
        }
        val resolver = ctx.contentResolver
        val state = prefs(ctx)
        val previous = (state.getString("grantUri", null) ?: state.getString("uri", null))?.let(Uri::parse)
        val all = !active(ctx) || allRooms(ctx)
        val selectedRooms = if (active(ctx)) rooms(ctx) else emptySet()
        resolver.takePersistableUriPermission(grant, grantFlags)
        try {
            check(resolver.persistedUriPermissions.any { it.uri == grant && it.isReadPermission && it.isWritePermission })
            val currentFileId = state.getString("uri", null)?.takeIf { active(ctx) && !state.getBoolean("readable", false) }?.let { android.provider.DocumentsContract.getDocumentId(Uri.parse(it)) }
            val uri = if (defaultFolder) DriveFolder.openFeed(resolver, grant, filename(binding), currentFileId) else grant
            if (defaultFolder && currentFileId == android.provider.DocumentsContract.getDocumentId(uri)) {
                check(state.edit().putBoolean("defaultFolder", true).commit())
                if (grant != previous) resolver.releasePersistableUriPermission(grant, grantFlags)
                DriveSync.enqueue(ctx, force = true)
                return
            }
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: error("파일 이름을 읽지 못했습니다.")
            require(resolver.openInputStream(uri)?.use { it.read() == -1 } == true) {
                "기존 내용이 있는 파일입니다. 새 파일을 선택하세요."
            }
            val key = if (readable) null else DriveEnvelope.key()
            val generation = CaptureCore.captureGeneration()
            val selected = if (all) CaptureCore.rooms().map { it.id }.toSet() else selectedRooms
            val messages = owner?.let { CaptureCore.maskedTranscript(it, driveRooms = selected) }.orEmpty()
            val now = System.currentTimeMillis()
            check(owner == CaptureCore.currentOwner() && generation == CaptureCore.captureGeneration())
            val document = driveDocument(messages, now, binding, key)
            writeVerified(resolver, uri, document.bytes)
            check(owner == CaptureCore.currentOwner())
            // On first use a provider error must leave the next connection attempt as a first use.
            if (owner == null) Connection.startOffline()
            val connectedOwner = requireNotNull(CaptureCore.currentOwner())
            check(state.edit().clear().putString("owner", connectedOwner).putString("uri", uri.toString())
                .putString("grantUri", grant.toString()).putBoolean("defaultFolder", defaultFolder)
                .putString("binding", binding).putString("name", name)
                .putBoolean("readable", readable).putString("key", key?.let { DriveEnvelope.encode(Vault.seal(it)) })
                .putBoolean("all-rooms", all).putStringSet("rooms", selectedRooms)
                .putLong("written", now).putString("status", "Drive 파일 기록 확인 · ${document.count}건").commit())
            if (owner == null) CaptureCore.setAllRooms(true)
        } catch (error: Exception) {
            if (grant != previous) runCatching { resolver.releasePersistableUriPermission(grant, grantFlags) }
            throw error
        }
        if (previous != null && previous != grant) runCatching { resolver.releasePersistableUriPermission(previous, grantFlags) }
        DriveSync.schedule(ctx)
        DriveSync.enqueue(ctx, force = true)
    }

    fun filename(binding: String) = "톡플러그인-" + binding.take(12) + ".json"
    fun key(ctx:Context)=Vault.open(java.util.Base64.getUrlDecoder().decode(prefs(ctx).getString("key",null)))
    fun pairing(ctx:Context):String {
        check(active(ctx))
        val state=prefs(ctx)
        val json=JSONObject().put("name",state.getString("name",null)).put("binding",state.getString("binding",null)).put("key",key(ctx))
        return "CD1."+DriveEnvelope.encode(json.toString().toByteArray(Charsets.UTF_8))
    }
    fun rooms(ctx: Context): Set<String> = prefs(ctx).getStringSet("rooms",null).orEmpty().toSet()
    fun allRooms(ctx: Context): Boolean = active(ctx) && prefs(ctx).getBoolean("all-rooms",false)
    fun setAll(ctx: Context, enabled: Boolean) {
        check(active(ctx))
        check(prefs(ctx).edit().putBoolean("all-rooms",enabled).commit())
        DriveSync.enqueue(ctx)
    }
    fun setRoom(ctx: Context, room: String, enabled: Boolean) {
        check(active(ctx))
        val selected = rooms(ctx).toMutableSet()
        if (enabled) selected.add(room) else selected.remove(room)
        check(prefs(ctx).edit().putStringSet("rooms",selected).commit())
        DriveSync.enqueue(ctx)
    }
    fun notify(ctx: Context) {
        ctx.sendBroadcast(Intent(ctx.packageName + ".CAPTURE_CHANGED").setPackage(ctx.packageName))
    }
    fun disconnect(ctx: Context) {
        val state = prefs(ctx)
        val uri = (state.getString("grantUri", null) ?: state.getString("uri", null))?.let(Uri::parse)
        check(prefs(ctx).edit().clear().commit())
        if(uri!=null) runCatching { ctx.contentResolver.releasePersistableUriPermission(uri,grantFlags) }
        WorkManager.getInstance(ctx).cancelUniqueWork("drive-refresh")
        WorkManager.getInstance(ctx).cancelUniqueWork("drive-write")
        notify(ctx)
    }
}

private fun writeVerified(resolver: android.content.ContentResolver, uri: Uri, data: ByteArray) {
    fun output(mode:String)=resolver.openOutputStream(uri,mode) ?: throw IOException("provider unavailable")
    val stream=try {output("wt")} catch(_:FileNotFoundException){output("w")}
    stream.use { it.write(data) }
    // Providers differ in truncate and remote flush behavior. Verify the entire local provider copy.
    val matches=resolver.openInputStream(uri)?.use { input ->
        val expected=java.security.MessageDigest.getInstance("SHA-256").digest(data)
        val actual=java.security.MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(8192)
        var n=input.read(buffer)
        while(n!=-1){actual.update(buffer,0,n);n=input.read(buffer)}
        expected.contentEquals(actual.digest())
    }==true
    if(!matches) throw IOException("verification failed")
}

class DriveSync(private val ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx,params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!DriveLink.active(ctx)) return@withLock Result.success()
            val prefs=DriveLink.prefs(ctx)
            val owner=checkNotNull(CaptureCore.currentOwner())
            val binding=checkNotNull(prefs.getString("binding",null))
            fun status(message:String) {
                if(binding==prefs.getString("binding",null)) {
                    prefs.edit().putString("status",message).apply()
                    DriveLink.notify(ctx)
                }
            }
            try {
                val generation=CaptureCore.captureGeneration()
                val selected=if(DriveLink.allRooms(ctx)) CaptureCore.rooms().map { it.id }.toSet() else DriveLink.rooms(ctx)
                val messages=CaptureCore.maskedTranscript(owner,driveRooms=selected)
                val now=System.currentTimeMillis()
                val signature=Vault.tag("drive.timeline.v4",*messages.flatMap { listOf(it.text,it.receivedDay.orEmpty(),it.roomLabel,it.messageDay.orEmpty(),it.dateFrom.orEmpty(),it.dateTo.orEmpty(),it.messageTime.orEmpty(),it.timeRange.orEmpty(),it.recordId.toString(),it.observedAfterIds.joinToString(",")) }.toTypedArray())
                if(signature==prefs.getString("signature",null) && !inputData.getBoolean("force",false) &&
                    now-prefs.getLong("written",0) in 0..21_600_000L) return@withLock Result.success()
                val key = if (prefs.getBoolean("readable", false)) null else DriveLink.key(ctx)
                val document = driveDocument(messages, now, binding, key)
                val uri=Uri.parse(prefs.getString("uri",null))
                if(owner!=CaptureCore.currentOwner() || generation!=CaptureCore.captureGeneration()) return@withLock Result.retry()
                writeVerified(ctx.contentResolver, uri, document.bytes)
                check(prefs.edit().putString("signature",signature).putLong("written",now).commit())
                status("Drive 파일 기록 확인 · ${document.count}건")
                Result.success()
            } catch(e:CancellationException){throw e}
            catch(_:SecurityException){status("파일 접근 권한이 필요합니다. 다시 연결하세요.");Result.failure()}
            catch(_:Exception){status("Drive 파일 쓰기 또는 확인 실패 · 재시도 대기");Result.retry()}
        }
    }
    companion object {
        internal val lock = Mutex()
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun enqueue(ctx: Context, force: Boolean = false) {
            if (!DriveLink.active(ctx)) return
            val work = OneTimeWorkRequestBuilder<DriveSync>().setConstraints(network).setInputData(workDataOf("force" to force))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                work.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            WorkManager.getInstance(ctx).enqueueUniqueWork("drive-write",ExistingWorkPolicy.APPEND_OR_REPLACE,work.build())
        }
        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("drive-refresh",ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<DriveSync>(6,TimeUnit.HOURS).setConstraints(network).setInputData(workDataOf("force" to true)).build())
        }
    }
}
