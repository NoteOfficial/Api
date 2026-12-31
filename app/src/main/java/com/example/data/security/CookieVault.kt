package com.example.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware/Android Keystore backed AES-256-GCM Cookie Vault.
 * Stored strictly inside noBackupFilesDir; never backed up or logged in plaintext.
 */
class CookieVault(private val context: Context) {

    private val vaultFile: File
        get() = File(context.noBackupFilesDir, "flux_cookie_vault.enc")

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    suspend fun saveCookies(
        rawCookies: String,
        defaultDomain: String? = null,
        mergeWithExisting: Boolean = false
    ): Result<VaultHealthReport> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawCookies.trim()
            if (trimmed.isEmpty()) {
                clear()
                return@runCatching VaultHealthReport()
            }
            val (detectedFormat, parsedEntries) = CookieFormatter.parseInput(
                rawInput = trimmed,
                defaultDomain = defaultDomain
            )
            require(parsedEntries.isNotEmpty()) {
                "No valid cookie entries found. Use Netscape cookies.txt, Cookie-Editor JSON, or select a platform for Cookie header text."
            }

            val finalNetscape = if (mergeWithExisting) {
                val current = loadDecryptedCookies().orEmpty()
                CookieFormatter.mergeNetscape(current, parsedEntries)
            } else {
                CookieFormatter.formatNetscape(parsedEntries)
            }

            encryptAndPersist(finalNetscape)
            val report = CookieFormatter.inspectVault(finalNetscape).copy(detectedFormat = detectedFormat)
            LogSanitizer.record(
                "I",
                "CookieVault",
                "Encrypted cookie store updated via $detectedFormat (${report.summary})"
            )
            report
        }
    }

    suspend fun mergePlatformCookies(
        platform: CookiePlatform,
        incomingEntries: List<NormalizedCookie>
    ): Result<VaultHealthReport> = withContext(Dispatchers.IO) {
        runCatching {
            require(incomingEntries.isNotEmpty()) {
                "No ${platform.displayName} cookies detected yet. Finish signing in first, then tap Save."
            }
            val current = loadDecryptedCookies().orEmpty()
            val merged = CookieFormatter.mergeNetscape(
                existingNetscape = current,
                incomingEntries = incomingEntries,
                replacePlatform = platform
            )
            encryptAndPersist(merged)
            val report = CookieFormatter.inspectVault(merged).copy(detectedFormat = "In-app ${platform.displayName} sign-in")
            LogSanitizer.record(
                "I",
                "CookieVault",
                "${platform.displayName} session merged (${report.summary})"
            )
            report
        }
    }

    private fun encryptAndPersist(plainNetscape: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plainNetscape.toByteArray(Charsets.UTF_8))

        vaultFile.outputStream().use { out ->
            out.write(iv.size)
            out.write(iv)
            out.write(ciphertext)
        }
    }

    suspend fun loadDecryptedCookies(): String? = withContext(Dispatchers.IO) {
        runCatching {
            if (!vaultFile.exists()) return@runCatching null
            val bytes = vaultFile.readBytes()
            if (bytes.size < 14) return@runCatching null
            val ivLength = bytes[0].toInt() and 0xFF
            if (bytes.size <= 1 + ivLength) return@runCatching null
            val iv = bytes.copyOfRange(1, 1 + ivLength)
            val ciphertext = bytes.copyOfRange(1 + ivLength, bytes.size)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.onFailure {
            LogSanitizer.record("W", "CookieVault", "Unable to decrypt cookie vault; clear and re-import if needed.")
        }.getOrNull()
    }

    suspend fun getVaultHealth(): VaultHealthReport = withContext(Dispatchers.IO) {
        if (!vaultFile.exists()) return@withContext VaultHealthReport()
        val plain = loadDecryptedCookies() ?: return@withContext VaultHealthReport(
            summary = "Locked / unreadable"
        )
        CookieFormatter.inspectVault(plain)
    }

    suspend fun getMaskedSummary(): String = getVaultHealth().summary

    fun hasStoredCookies(): Boolean = vaultFile.exists() && vaultFile.length() > 0L

    suspend fun clear() = withContext(Dispatchers.IO) {
        if (vaultFile.exists()) {
            vaultFile.delete()
        }
        val tmpDir = File(context.cacheDir, "vault_tmp")
        if (tmpDir.exists()) {
            tmpDir.listFiles()?.forEach { runCatching { it.delete() } }
        }
        LogSanitizer.record("I", "CookieVault", "Encrypted cookie store and temp files cleared.")
    }

    /**
     * Writes a short-lived Netscape cookie file inside app-private cache for Chaquopy/yt-dlp execution.
     * Caller MUST delete this file inside a finally {} block.
     */
    suspend fun materializeTempCookieFile(): File? = withContext(Dispatchers.IO) {
        val cookies = loadDecryptedCookies() ?: return@withContext null
        val (_, entries) = CookieFormatter.parseInput(cookies)
        val normalized = if (entries.isNotEmpty()) CookieFormatter.formatNetscape(entries) else cookies
        val dir = File(context.cacheDir, "vault_tmp").apply { mkdirs() }
        val file = File(dir, "cookies_${System.nanoTime()}.txt")
        file.writeText(normalized)
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
        file
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "fluxfetch_cookie_vault_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
