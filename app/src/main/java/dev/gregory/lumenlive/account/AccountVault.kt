package dev.gregory.lumenlive.account

import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.Portal
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

class AccountStorageFailure internal constructor(message: String) : Exception(message)

internal interface VaultKeys {
    fun key(create: Boolean): SecretKey?
    fun delete()
}

/** One authenticated snapshot; channel history never survives account replacement. */
internal class AccountVault(private val file: File, private val keys: VaultKeys) {
    private val staged = File(file.parentFile, "${file.name}.new")

    fun load(allowFixture: Boolean): Account? = synchronized(lock) { read(allowFixture)?.account }

    fun save(account: Account): Unit = synchronized(lock) {
        val old = read(allowFixture = true)
        if (old != null && sameAccount(old.account, account)) return@synchronized
        writeSafely(State(account, LiveRecents()))
    }

    // Old snapshots had no channel provenance. Remove their IDs even if the portal is offline;
    // the controller may re-save them only after checking the category and its scoped rows.
    fun restore(allowFixture: Boolean): State? = synchronized(lock) {
        val state = read(allowFixture) ?: return@synchronized null
        if (state.legacy) writeSafely(State(state.account, LiveRecents()))
        state
    }

    fun remember(account: Account, recents: LiveRecents): Unit = synchronized(lock) {
        val old = read(allowFixture = true) ?: return@synchronized
        if (sameAccount(old.account, account) && (old.legacy || old.recents != recents)) {
            writeSafely(State(account, recents))
        }
    }

    fun clear(): Unit = synchronized(lock) {
        try {
            try {
                keys.delete()
            } finally {
                try {
                    Files.deleteIfExists(file.toPath())
                } finally {
                    Files.deleteIfExists(staged.toPath())
                }
            }
        } catch (_: Exception) {
            throw AccountStorageFailure("Couldn't clear the saved account.")
        }
    }

    private fun read(allowFixture: Boolean): State? = try {
        readSnapshot(allowFixture)
    } catch (_: Exception) {
        // Missing, unreadable, tampered or invalidated state is not an account we can restore.
        null
    }

    private fun readSnapshot(allowFixture: Boolean): State? {
        val size = file.length()
        if (size !in (ivSize + 16L)..maxBytes.toLong()) return null
        val bytes = ByteArray(size.toInt())
        DataInputStream(file.inputStream()).use {
            it.readFully(bytes)
            if (it.read() != -1) return null
        }
        val key = keys.key(create = false) ?: return null
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, ivSize))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(bytes, ivSize, bytes.size - ivSize)
        return try {
            val state = JSONObject(plain.toString(Charsets.UTF_8))
            val account = Account(Portal.parse(state.getString("portal"), allowFixture),
                state.getString("username"), state.getString("password"))
            fun id(key: String) = (state.opt(key) as? String)?.takeIf(::usableId)
            val legacy = state.has("channel") || state.has("group")
            val recents = if (legacy) LiveRecents(id("group"), id("channel"), id("group"))
                else LiveRecents(id("safeGroup"), id("safeChannel"), id("channelGroup"))
            State(account, recents, legacy)
        } finally {
            plain.fill(0)
        }
    }

    private fun writeSafely(state: State) {
        try {
            val key = keys.key(create = true) ?: throw IOException()
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            val plain = JSONObject().put("portal", state.account.portal.url)
                .put("username", state.account.username).put("password", state.account.password)
                .put("safeChannel", state.recents.channel).put("safeGroup", state.recents.group)
                .put("channelGroup", state.recents.channelGroup).toString().toByteArray(Charsets.UTF_8)
            val sealed = try { cipher.doFinal(plain) } finally { plain.fill(0) }
            val iv = cipher.iv
            if (iv.size != ivSize || iv.size + sealed.size > maxBytes) throw IOException()
            FileOutputStream(staged).use {
                it.write(iv)
                it.write(sealed)
                it.fd.sync()
            }
            Files.move(staged.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: Exception) {
            runCatching { Files.deleteIfExists(staged.toPath()) }
            throw AccountStorageFailure("Couldn't save the account on this device.")
        }
    }

    private fun sameAccount(a: Account, b: Account) = a.portal.url == b.portal.url &&
        a.username == b.username && a.password == b.password

    private fun usableId(value: String) = value.isNotBlank() && value.length <= 256 && value.none(Char::isISOControl)

    data class State(val account: Account, val recents: LiveRecents, val legacy: Boolean = false)

    companion object {
        private val lock = Any()
        private const val transformation = "AES/GCM/NoPadding"
        private const val ivSize = 12
        private const val maxBytes = 64 * 1024
        private val aad = "dev.gregory.lumenlive.account/v1".toByteArray(Charsets.UTF_8)
    }
}
