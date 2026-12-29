package dev.gregory.lumenlive.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.gregory.lumenlive.xtream.Account
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Synchronous app-private storage. Invoke from the controller's IO dispatcher. */
class AccountStore(context: Context) {
    private val vault = AccountVault(File(context.noBackupFilesDir, "lumen-account.v1"), AndroidVaultKeys)

    fun load(allowFixture: Boolean): Account? = vault.load(allowFixture)
    fun save(account: Account): Unit = vault.save(account)
    fun clear(): Unit = vault.clear()
    internal fun restore(allowFixture: Boolean) = vault.restore(allowFixture)
    internal fun remember(account: Account, recents: LiveRecents) = vault.remember(account, recents)
}

private object AndroidVaultKeys : VaultKeys {
    private const val provider = "AndroidKeyStore"
    private const val alias = "dev.gregory.lumenlive.account.v1"

    private fun keystore() = KeyStore.getInstance(provider).apply { load(null) }

    override fun key(create: Boolean): SecretKey? {
        val store = keystore()
        if (store.containsAlias(alias)) return store.getKey(alias, null) as SecretKey
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
        }.generateKey()
    }

    override fun delete() {
        val store = keystore()
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }
}
