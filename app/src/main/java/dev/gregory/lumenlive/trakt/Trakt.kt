package dev.gregory.lumenlive.trakt

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dev.gregory.lumenlive.BuildConfig
import kotlinx.coroutines.*
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class Episode(val air: Instant, val show: String, val detail: String)

internal fun upcoming(rows: JSONArray, now: Instant): List<Episode> {
    val end = now.plus(7, ChronoUnit.DAYS)
    return (0 until rows.length()).mapNotNull { i ->
        val row = rows.getJSONObject(i)
        if (row.isNull("first_aired")) return@mapNotNull null
        val air = Instant.parse(row.getString("first_aired"))
        if (air < now || air >= end) return@mapNotNull null
        val ep = row.getJSONObject("episode")
        val number = "S${ep.getInt("season")} E${ep.getInt("number")}"
        val title = if (ep.isNull("title")) "" else "   ${ep.getString("title")}"
        Episode(air, row.getJSONObject("show").getString("title"), number + title)
    }.sortedBy { it.air }
}

internal class TraktState(
    val linked: Boolean = false,
    val items: List<DiscoveryItem> = emptyList(),
    val more: Boolean = false,
    val episodes: List<Episode> = emptyList(),
    val error: String? = null,
)

internal class Failure(val reason: String, val status: Int = 0, val waitSeconds: Long = 60) : Exception()
internal class Tokens(val access: String, val refresh: String, val expires: Long)

internal interface TraktStorage {
    var syncEnabled: Boolean
    fun exists(): Boolean
    fun read(): Tokens?
    fun write(tokens: Tokens)
    fun clear()
}

internal class TraktTiming(
    val now: () -> Instant = Instant::now,
    val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    val wait: suspend (Long) -> Unit = { delay(it) },
)

internal fun withRenewal(expired: Boolean, refresh: () -> Unit, send: () -> String): String {
    if (expired) refresh()
    return try { send() } catch (e: Failure) {
        if (expired || e.status != 401) throw e
        refresh()
        send()
    }
}

private val defaultHttp = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(15, TimeUnit.SECONDS).build()
private val lock = Any()
// Invalidate personal categories in both retained tabs, even if relinked before leaving Settings.
internal val traktSession = kotlinx.coroutines.flow.MutableStateFlow(0)

internal class TraktHttp(private val clientId: String, interceptor: Interceptor? = null) {
    private val http = if (interceptor == null) defaultHttp else defaultHttp.newBuilder().addInterceptor(interceptor).build()
    val configured get() = clientId.isNotBlank()

    fun request(path: String, body: JSONObject? = null, access: String? = null): String {
        val builder = Request.Builder().header("Accept", "application/json")
        if (access == null) {
            requireNotNull(body).put("client_id", clientId)
            builder.url("https://auth.trakt.tv/oauth/$path")
        } else {
            builder.url("https://api.trakt.tv/$path").header("trakt-api-version", "2")
                .header("trakt-api-key", clientId).header("Authorization", "Bearer $access")
        }
        if (body != null) {
            val json = body.toString()
            builder.post(object : RequestBody() {
                override fun contentType() = "application/json".toMediaType()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) { sink.writeUtf8(json) }
            })
        }
        http.newCall(builder.build()).execute().use {
            if (!it.isSuccessful) throw Failure("Trakt returned HTTP ${it.code}. Try again later.", it.code,
                it.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 86400L) ?: 60L)
            return it.body?.string().orEmpty()
        }
    }
}

internal class Trakt(
    private val vault: TraktStorage,
    private val http: TraktHttp,
    private val time: TraktTiming = TraktTiming(),
    private val displayDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    constructor(context: Context) : this(TokenVault(context.applicationContext), TraktHttp(BuildConfig.TRAKT_CLIENT_ID))

    var syncEnabled: Boolean
        get() = vault.syncEnabled
        set(value) { vault.syncEnabled = value }
    val configured get() = http.configured
    fun isLinked(): Boolean = vault.exists()

    suspend fun connect(display: (String, String) -> Unit): TraktState = run {
        val start = time.elapsedMillis()
        val code = JSONObject(http.request("device/code", JSONObject()))
        val lifetime = code.getLong("expires_in") * 1000
        var wait = code.getLong("interval").coerceAtLeast(1) * 1000
        withContext(displayDispatcher) { display(code.getString("verification_url"), code.getString("user_code")) }
        val payload = JSONObject().put("code", code.getString("device_code"))
        while (true) {
            val left = lifetime - (time.elapsedMillis() - start)
            time.wait(minOf(wait, left))
            if (time.elapsedMillis() - start >= lifetime) throw Failure("Code expired. Connect again.")
            val result = try {
                http.request("device/token", payload)
            } catch (e: Failure) {
                when (e.status) {
                    400 -> continue
                    429 -> { wait += 5000; continue }
                    404, 409, 410 -> throw Failure("Code expired or already used. Connect again.")
                    418 -> throw Failure("Trakt access denied. Connect again to retry.")
                    else -> throw e
                }
            }
            currentCoroutineContext().ensureActive()
            synchronized(lock) { syncEnabled = false; save(result); traktSession.value++ }
            break
        }
        TraktState(linked = true)
    }

    suspend fun read(feed: Feed = Feed.Calendar, series: Boolean = false, batch: Int = 1): TraktState = run {
        synchronized(lock) {
            if (!vault.exists()) return@synchronized TraktState()
            if (feed == Feed.Calendar) return@synchronized load()
            val rows = JSONArray(api(feed.path(series, batch)))
            TraktState(linked = true, items = feed.parse(rows, series, java.time.LocalDate.now()),
                more = feed.paged && rows.length() >= BATCH)
        }
    }

    // Relative API paths only. Never retry ambiguous writes after a transport failure.
    internal suspend fun authenticated(path: String, body: JSONObject? = null): String = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        synchronized(lock) {
            job.ensureActive()
            api(path, body)
        }
    }

    suspend fun disconnect(): TraktState = run {
        syncEnabled = false
        synchronized(lock) {
            val revoked = try {
                val tokens = vault.read()
                if (tokens != null && configured) {
                    http.request("revoke", JSONObject().put("token", (if (expired(tokens)) refresh(tokens) else tokens).access))
                    true
                } else tokens == null
            } catch (_: Exception) { false }
            vault.clear()
            traktSession.value++
            TraktState(error = if (revoked) null else "Removed locally. Revoke Lumen in Trakt’s connected apps.")
        }
    }

    private suspend fun run(block: suspend () -> TraktState) = withContext(Dispatchers.IO) {
        try { block() } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            TraktState(linked = vault.exists(), error = message(e))
        }
    }

    private fun message(e: Exception) = when (e) {
        is Failure -> e.reason
        is IOException -> "Could not reach Trakt. Check the connection and retry."
        else -> "Could not read Trakt data. Retry or disconnect and reconnect."
    }

    // All reads, exchanges and revocations share the same lock across sheet instances.
    private fun api(path: String, body: JSONObject? = null): String {
        if (!configured) throw Failure("Trakt is not configured in this build.")
        var tokens = vault.read() ?: throw Failure("Connect Trakt to continue.")
        fun requireWriteConsent() {
            if (body != null && !syncEnabled) throw Failure("Playback sync is off.")
        }
        return withRenewal(expired(tokens), {
            // Renewal is itself a network request and consumes a single-use token.
            requireWriteConsent()
            tokens = refresh(tokens)
        }) {
            requireWriteConsent()
            http.request(path, body, tokens.access)
        }
    }

    private fun load(): TraktState {
        val now = time.now()
        val start = now.atZone(ZoneOffset.UTC).toLocalDate()
        // Eight UTC dates cover the entire rolling seven-day window.
        val rows = JSONArray(api("calendars/my/shows/$start/8"))
        return TraktState(linked = true, episodes = upcoming(rows, now))
    }

    private fun expired(tokens: Tokens) = tokens.expires <= time.now().epochSecond + 60

    private fun refresh(tokens: Tokens): Tokens {
        // Never replay a potentially consumed grant after a lost response or process death.
        vault.clear()
        return try {
            save(http.request("token", JSONObject().put("refresh_token", tokens.refresh)
                .put("grant_type", "refresh_token").put("redirect_uri", "dev.gregory.lumenlive://oauth/trakt")))
        } catch (_: Exception) {
            syncEnabled = false
            throw Failure("Trakt could not renew access. Connect again.")
        }
    }

    private fun save(raw: String): Tokens {
        val json = JSONObject(raw)
        return Tokens(json.getString("access_token"), json.getString("refresh_token"),
            json.getLong("created_at") + json.getLong("expires_in")).also { vault.write(it) }
    }
}

private class TokenVault(private val context: Context) : TraktStorage {
    private val sync = context.getSharedPreferences("trakt-sync", 0)
    override var syncEnabled: Boolean
        get() = sync.getBoolean("enabled", false)
        set(value) { sync.edit().putBoolean("enabled", value).apply() }

    private val file by lazy { AtomicFile(File(context.noBackupFilesDir, "trakt.v1")) }
    private val alias = "dev.gregory.lumenlive.trakt.v1"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    override fun exists() = file.baseFile.exists()
    override fun clear() {
        file.delete()
        if (exists()) throw Failure("Could not remove Trakt data on this TV.")
    }

    override fun read(): Tokens? {
        if (!exists()) return null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val json = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        return Tokens(json.getString("access"), json.getString("refresh"), json.getLong("expires"))
    }

    override fun write(tokens: Tokens) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val payload = JSONObject().put("access", tokens.access).put("refresh", tokens.refresh).put("expires", tokens.expires)
        val encrypted = cipher.iv + cipher.doFinal(payload.toString().toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (e: Exception) { file.failWrite(stream); throw e }
        if (!file.readFully().contentEquals(encrypted)) throw Failure("Could not save Trakt access on this TV.")
    }
}