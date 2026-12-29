package dev.gregory.lumenlive.account

import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.Portal
import dev.gregory.lumenlive.guide.ChannelIndex
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import kotlinx.coroutines.runBlocking
import javax.crypto.Cipher
import org.json.JSONObject
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AccountVaultTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun restoresOnlyLatestChannelAndClearsItOnReplacementOrSignOut() {
        val file = temporary.newFile().also { it.delete() }
        val keys = MemoryKeys()
        val first = Account(Portal.parse("https://fixture.test"), "Fixture user", "synthetic vault canary")
        val second = Account(first.portal, "Replacement fixture", "different synthetic value")
        val vault = AccountVault(file, keys)
        vault.save(first)
        vault.remember(first, LiveRecents("news", "11", "news"))
        vault.remember(first, LiveRecents("news", "12", "news"))
        val reopened = AccountVault(file, keys)
        assertEquals(first.password, reopened.load(false)?.password)
        assertEquals("12", reopened.restore(false)?.recents?.channel)
        assertFalse(file.readBytes().toString(Charsets.UTF_8).contains(first.password))
        reopened.save(first)
        assertEquals("12", reopened.restore(false)?.recents?.channel)
        reopened.save(second)
        assertEquals(second.username, reopened.load(false)?.username)
        assertNull(reopened.restore(false)?.recents?.channel)
        reopened.clear()
        assertFalse(file.exists())
        assertNull(keys.key(false))
        assertNull(vault.load(false))
        assertNull(vault.restore(true)?.recents?.channel)
        vault.remember(first, LiveRecents("news", "13", "news"))
        assertFalse(file.exists())
    }

    @Test
    fun authenticatesStoredBytesAndFailedReplacementKeepsPreviousState() {
        val file = File(temporary.root, "account")
        val keys = MemoryKeys()
        val vault = AccountVault(file, keys)
        val first = Account(Portal.parse("http://127.0.0.1:8080", true), "fixture", "synthetic")
        vault.save(first)
        vault.remember(first, LiveRecents("news", "27", "news"))
        assertNull(vault.load(false))
        assertNotNull(vault.load(true))
        val previous = file.readBytes()
        keys.unavailable = true
        assertThrows(AccountStorageFailure::class.java) {
            vault.save(Account(first.portal, "changed", "another synthetic value"))
        }
        assertArrayEquals(previous, file.readBytes())
        keys.unavailable = false
        assertEquals(first.username, vault.load(true)?.username)
        assertEquals("27", vault.restore(true)?.recents?.channel)
        previous[previous.lastIndex] = (previous.last().toInt() xor 1).toByte()
        file.writeBytes(previous)
        assertNull(vault.load(true))
        assertNull(vault.restore(true)?.recents?.channel)
    }

    @Test
    fun legacyIdsAreQuarantinedBeforeConnectingAndCheckedAgainstCurrentLabels() = runBlocking {
        val file = temporary.newFile()
        val keys = MemoryKeys()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keys.key(true))
        cipher.updateAAD("dev.gregory.lumenlive.account/v1".toByteArray())
        val old = JSONObject().put("portal", "https://fixture.test").put("username", "fixture")
            .put("password", "synthetic").put("channel", "42").put("group", "g")
        file.writeBytes(cipher.iv + cipher.doFinal(old.toString().toByteArray()))
        val vault = AccountVault(file, keys)
        val pending = checkNotNull(vault.restore(false))
        assertTrue(pending.legacy)
        assertEquals(LiveRecents(), AccountVault(file, keys).restore(false)?.recents)
        val mixed = Group("g", "UK | TV")
        val station = Channel("42", "News", "g", "ts")
        assertEquals(LiveRecents(), pending.recents.checked(listOf(mixed.copy(name = "FOR ADULTS"))))
        assertEquals(LiveRecents("g"), pending.recents.browsed(mixed,
            ChannelIndex.build(listOf(station.copy(name = "UK | 18+ Night")))))
        assertEquals(LiveRecents("g", "42", "g"), pending.recents.browsed(mixed, ChannelIndex.build(listOf(station))))
    }

    @Test
    fun explicitAdultBrowsingAndTuningDoNotDisplaceSafeRecents() = runBlocking {
        val adult = Group("a", "FOR ADULTS")
        val mixed = Group("m", "UK | TV")
        val groups = listOf(adult, mixed)
        assertNull(automaticGroup(listOf(adult), null))
        assertEquals(mixed, automaticGroup(groups, adult.id))
        assertEquals(mixed, automaticGroup(groups, null))
        val news = Channel("1", "News", "m", "ts")
        val other = Channel("2", "Station", "a", "ts")
        val safe = LiveRecents().tuned(mixed, news)
        assertEquals(LiveRecents("m", "1", "m"), safe)
        assertEquals(safe, safe.browsed(adult, ChannelIndex.build(listOf(other))).tuned(adult, other))
        assertEquals(safe, safe.tuned(mixed, other))
        for (label in listOf("Station [XXX]", "UK | Station 18+", "Night - XXX")) {
            assertEquals(safe, safe.tuned(mixed, news.copy(id = "3", name = label)))
        }
    }

    private class MemoryKeys : VaultKeys {
        private var current: SecretKey? = null
        var unavailable = false

        override fun key(create: Boolean): SecretKey? {
            if (unavailable) throw GeneralSecurityException("synthetic provider failure")
            if (current == null && create) current = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            return current
        }

        override fun delete() { current = null }
    }
}
