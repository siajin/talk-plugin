package kr.chatbrief.mobile

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

internal data class NotionSession(
    val owner: String,
    val access: String,
    val refresh: String,
    val workspace: String,
    val bot: String,
    val user: String,
    val name: String,
    val parent: String,
    val pageTitle: String,
) {
    fun json() =
        JSONObject()
            .put("owner", owner)
            .put("access", access)
            .put("refresh", refresh)
            .put("workspace", workspace)
            .put("bot", bot)
            .put("user", user)
            .put("name", name)
            .put("parent", parent)
            .put("pageTitle", pageTitle)

    companion object {
        fun read(j: JSONObject) =
            NotionSession(
                j.getString("owner"),
                j.getString("access"),
                j.getString("refresh"),
                j.getString("workspace"),
                j.getString("bot"),
                j.optString("user"),
                j.optString("name"),
                j.optString("parent"),
                j.optString("pageTitle"),
            )
    }
}

internal object Connection {
    private lateinit var app: Context
    private val settings
        get() = app.getSharedPreferences("notion.connection", Context.MODE_PRIVATE)

    private const val KEY = "chatbrief.notion.oauth.v1"
    private val refreshLock = Any()
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(KEY, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                KEY,
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build()
                    )
                }
                .generateKey()
    }

    fun init(context: Context) {
        app = context.applicationContext
        // CaptureCore is the authority across process death during a link or unlink.
        val active = session()
        if (active != null && active.owner != owner) {
            settings.edit().remove("active").remove("unlink").remove("oauth").commit()
        }
    }

    val owner
        get() = CaptureCore.currentOwner().orEmpty()

    val origin
        get() = settings.getString("broker", BuildConfig.BROKER_ORIGIN).orEmpty()

    val waitingToUnlink
        get() = settings.getBoolean("unlink", false)

    val oauthPending
        get() = settings.contains("oauth")

    private fun b64(bytes: ByteArray) =
        Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)

    private fun random() = b64(ByteArray(32).also { SecureRandom().nextBytes(it) })

    private fun encrypted(value: JSONObject): String {
        val cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        return b64(cipher.iv + cipher.doFinal(value.toString().toByteArray()))
    }

    private fun read(name: String): JSONObject? {
        val value = settings.getString(name, null) ?: return null
        val raw = Base64.decode(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            }
        return JSONObject(cipher.doFinal(raw.copyOfRange(12, raw.size)).decodeToString())
    }

    @Synchronized fun session() = read("active")?.let(NotionSession::read)

    @Synchronized fun staged() = read("staged")?.let(NotionSession::read)

    @Synchronized
    fun configure(value: String) {
        check(!oauthPending && !settings.contains("staged") && !settings.contains("active")) {
            "현재 연결을 해제한 뒤 인증 서버를 바꿀 수 있습니다."
        }
        val uri = URI(value.trim())
        require(
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.rawPath.orEmpty() in setOf("", "/") &&
                uri.rawQuery == null &&
                uri.rawFragment == null
        ) {
            "HTTPS 서버 주소만 입력하세요."
        }
        settings.edit().putString("broker", "https://" + uri.rawAuthority).commit()
    }

    @Synchronized
    fun startOffline() {
        check(owner.isEmpty())
        val id = "offline:" + UUID.randomUUID()
        CaptureCore.setOwner(id)
    }

    @Synchronized
    fun begin(): Uri {
        check(origin.isNotBlank()) { "배포한 인증 서버의 주소를 먼저 설정하세요." }
        val endpoint = URI(origin)
        require(
            endpoint.scheme == "https" &&
                !endpoint.host.isNullOrBlank() &&
                endpoint.rawUserInfo == null &&
                endpoint.rawPath.orEmpty() in setOf("", "/") &&
                endpoint.rawQuery == null &&
                endpoint.rawFragment == null
        ) {
            "HTTPS 서버 주소를 확인하세요."
        }
        check(!settings.contains("staged")) { "연결할 페이지를 선택하세요." }
        val state = random()
        val verifier = random()
        val challenge =
            b64(
                MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            )
        settings
            .edit()
            .putString(
                "oauth",
                encrypted(
                    JSONObject()
                        .put("state", state)
                        .put("verifier", verifier)
                        .put("time", System.currentTimeMillis())
                ),
            )
            .commit()
        return Uri.parse(origin + "/oauth/start")
            .buildUpon()
            .appendQueryParameter("state", state)
            .appendQueryParameter("challenge", challenge)
            .build()
    }

    @Synchronized
    fun cancelBrowser() {
        settings.edit().remove("oauth").commit()
    }

    /**
     * Call on a worker dispatcher. Only an echoed high-entropy state can consume the pending
     * request.
     */
    fun handleCallback(uri: Uri) {
        require(
            uri.scheme == "kr.chatbrief.mobile" && uri.authority == null && uri.path == "/oauth"
        )
        val state = uri.getQueryParameter("state") ?: error("연결 상태를 확인할 수 없습니다.")
        val pending =
            synchronized(this) {
                val p = read("oauth") ?: error("진행 중인 연결이 없습니다.")
                require(p.getString("state") == state) { "연결 요청이 일치하지 않습니다." }
                require(System.currentTimeMillis() - p.getLong("time") in 0..900_000) {
                    "연결 시간이 지났습니다. 다시 연결하세요."
                }
                p
            }
        if (uri.getQueryParameter("error") != null) {
            cancelBrowser()
            error("노션 연결이 취소되었습니다.")
        }
        val ticket = uri.getQueryParameter("ticket") ?: error("연결 티켓이 없습니다.")
        val result =
            broker(
                "/oauth/exchange",
                JSONObject()
                    .put("state", state)
                    .put("verifier", pending.getString("verifier"))
                    .put("ticket", ticket),
            )
        val access = result.getString("accessToken")
        val workspace = result.getString("workspaceId")
        val bot = result.getString("botId")
        val user = result.optString("ownerUserId").takeUnless { it == "null" }.orEmpty()
        val ownerKey = "notion:" + workspace + ":" + bot + ":" + user
        val account =
            NotionSession(
                ownerKey,
                access,
                result.getString("refreshToken"),
                workspace,
                bot,
                user,
                result.optString("workspaceName"),
                "",
                "",
            )
        try {
            val me = NotionClient(access, app).identity()
            check(
                workspace.isNotBlank() &&
                    bot.isNotBlank() &&
                    me.workspaceId == workspace &&
                    me.botId == bot
            ) {
                "노션 계정을 확인할 수 없습니다."
            }
            synchronized(this) {
                check(read("oauth")?.getString("state") == state) { "다른 연결이 시작되었습니다." }
                require(owner.isEmpty() || owner.startsWith("offline:") || owner == ownerKey) {
                    "기존에 연결한 노션 계정으로 로그인하세요."
                }
                val active = session()
                if (active != null) {
                    settings
                        .edit()
                        .putString(
                            "active",
                            encrypted(
                                account
                                    .copy(parent = active.parent, pageTitle = active.pageTitle)
                                    .json()
                            ),
                        )
                        .remove("oauth")
                        .commit()
                } else
                    settings
                        .edit()
                        .putString("staged", encrypted(account.json()))
                        .remove("oauth")
                        .commit()
            }
        } catch (e: Exception) {
            runCatching { broker("/oauth/revoke", JSONObject().put("accessToken", access)) }
            synchronized(this) { if (read("oauth")?.getString("state") == state) cancelBrowser() }
            throw e
        }
    }

    fun activate(id: String) {
        val account = checkNotNull(staged()) { "노션에 다시 연결하세요." }
        val page = NotionClient(account.access, app).verifyParent(id)
        synchronized(this) {
            check(staged() == account) { "연결 상태가 변경되었습니다." }
            if (owner.startsWith("offline:"))
                check(CaptureCore.claimOffline(owner, account.owner)) { "기기 자료를 연결할 수 없습니다." }
            else {
                check(owner.isEmpty() || owner == account.owner)
                CaptureCore.setOwner(account.owner)
            }
            settings
                .edit()
                .putString(
                    "active",
                    encrypted(account.copy(parent = page.id, pageTitle = page.title).json()),
                )
                .remove("staged")
                .commit()
        }
    }

    fun dropStage() {
        val stage = staged() ?: return
        try {
            broker("/oauth/revoke", JSONObject().put("accessToken", stage.access))
        } catch (e: BrokerError) {
            if (e.status != 401) throw e
        }
        synchronized(this) { if (staged() == stage) settings.edit().remove("staged").commit() }
    }

    fun <T> withClient(account: NotionSession, action: (NotionClient) -> T): T {
        try {
            return action(NotionClient(account.access, app))
        } catch (error: NotionFailure) {
            if (error.status != 401) throw error
        }
        val next =
            synchronized(refreshLock) {
                val cur = session() ?: error("노션에 다시 연결하세요.")
                check(cur.owner == account.owner && cur.parent == account.parent)
                if (cur.access != account.access) cur
                else {
                    val result =
                        broker("/oauth/refresh", JSONObject().put("refreshToken", cur.refresh))
                    check(
                        result.optString("workspaceId").ifBlank { cur.workspace } ==
                            cur.workspace &&
                            result.optString("botId").ifBlank { cur.bot } == cur.bot &&
                            result.optString("ownerUserId").ifBlank { cur.user } == cur.user
                    ) {
                        "인증 계정이 변경되었습니다."
                    }
                    val updated =
                        cur.copy(
                            access = result.getString("accessToken"),
                            refresh = result.getString("refreshToken"),
                        )
                    synchronized(this) {
                        check(session() == cur) { "연결 상태가 변경되었습니다." }
                        settings.edit().putString("active", encrypted(updated.json())).commit()
                    }
                    updated
                }
            }
        return action(NotionClient(next.access, app))
    }

    @Synchronized
    fun requestUnlink() {
        check(session() != null)
        settings.edit().putBoolean("unlink", true).commit()
        CaptureCore.clearPickleSharing()
        SyncWorker.enqueue(app)
    }

    fun completeUnlink(account: NotionSession, remote: Boolean = true) {
        if (remote) {
            val active = session() ?: return
            check(active.owner == account.owner)
            try {
                broker("/oauth/revoke", JSONObject().put("accessToken", active.access))
            } catch (e: BrokerError) {
                if (e.status != 401) throw e
            }
        }
        synchronized(this) {
            if (owner != account.owner) return
            val local = "offline:" + UUID.randomUUID()
            check(CaptureCore.releaseToOffline(owner, local))
            SyncState.clear(app)
            settings
                .edit()
                .remove("active")
                .remove("staged")
                .remove("oauth")
                .remove("unlink")
                .commit()
        }
    }

    @Synchronized
    fun resetLocal() {
        check(session() == null && staged() == null)
        CaptureCore.setOwner(null)
        SyncState.clear(app)
        app.getSharedPreferences("notion.managed.ids", Context.MODE_PRIVATE).edit().clear().commit()
        settings.edit().remove("oauth").commit()
    }

    private fun broker(path: String, data: JSONObject): JSONObject {
        val uri = URI(origin.trimEnd('/') + path)
        require(uri.scheme == "https")
        val conn = uri.toURL().openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 12_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.useCaches = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(data.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) throw BrokerError(conn.responseCode)
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return if (body.isBlank()) JSONObject() else JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }
}

internal class BrokerError(val status: Int) : IOException("인증 서버 응답 " + status)
