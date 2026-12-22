package com.example.core.archive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.core.backend.IoDispatchers
import com.example.core.model.ArchivePasswordEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted local vault for frequently used archive passwords ("密码本").
 * Uses AndroidKeyStore AES/GCM/NoPadding on device, with a private key fallback in unit-test sandboxes.
 */
class ArchivePasswordVault(
    private val context: Context,
    scope: CoroutineScope
) {
    private val vaultFile: File get() = File(context.filesDir, ".archive_passwords.enc")
    private val fallbackKeyFile: File get() = File(context.filesDir, ".archive_vault_k.bin")
    private val keyAlias = "foliovault_archive_pw_key_v1"

    private val _passwords = MutableStateFlow<List<ArchivePasswordEntry>>(emptyList())
    val passwords: StateFlow<List<ArchivePasswordEntry>> = _passwords.asStateFlow()

    init {
        scope.launch { reload() }
    }

    suspend fun reload() = withContext(IoDispatchers.scan) {
        val loaded = readEncryptedList()
        _passwords.value = sortEntries(loaded)
    }

    suspend fun addOrUpdate(label: String, password: String): ArchivePasswordEntry = withContext(IoDispatchers.heavy) {
        val cleanPw = password
        val cleanLabel = label.trim().ifBlank { "常用解压密码" }
        val current = _passwords.value.toMutableList()
        val existingIdx = current.indexOfFirst { it.password == cleanPw }
        val now = System.currentTimeMillis()
        val entry = if (existingIdx >= 0) {
            val prev = current[existingIdx]
            prev.copy(
                label = if (label.isNotBlank()) cleanLabel else prev.label,
                lastUsedAt = now
            ).also { current[existingIdx] = it }
        } else {
            ArchivePasswordEntry(
                id = UUID.randomUUID().toString().take(8),
                label = cleanLabel,
                password = cleanPw,
                usedCount = 1,
                lastUsedAt = now
            ).also { current.add(it) }
        }
        val sorted = sortEntries(current)
        writeEncryptedList(sorted)
        _passwords.value = sorted
        entry
    }

    suspend fun updateLabel(id: String, newLabel: String) = withContext(IoDispatchers.heavy) {
        val clean = newLabel.trim().ifBlank { "未命名密码" }
        val updated = sortEntries(_passwords.value.map { if (it.id == id) it.copy(label = clean) else it })
        writeEncryptedList(updated)
        _passwords.value = updated
    }

    suspend fun remove(id: String) = withContext(IoDispatchers.heavy) {
        val updated = sortEntries(_passwords.value.filterNot { it.id == id })
        writeEncryptedList(updated)
        _passwords.value = updated
    }

    suspend fun recordSuccess(id: String) = withContext(IoDispatchers.heavy) {
        val now = System.currentTimeMillis()
        val updated = sortEntries(
            _passwords.value.map {
                if (it.id == id) it.copy(usedCount = it.usedCount + 1, lastUsedAt = now) else it
            }
        )
        writeEncryptedList(updated)
        _passwords.value = updated
    }

    fun candidatesForAutoTry(): List<ArchivePasswordEntry> = sortEntries(_passwords.value)

    private fun sortEntries(list: List<ArchivePasswordEntry>): List<ArchivePasswordEntry> =
        list.sortedWith(compareByDescending<ArchivePasswordEntry> { it.usedCount }.thenByDescending { it.lastUsedAt })

    private fun readEncryptedList(): List<ArchivePasswordEntry> {
        val f = vaultFile
        if (!f.exists() || f.length() == 0L) return emptyList()
        return runCatching {
            val raw = f.readText(Charsets.UTF_8).trim()
            val parts = raw.split(":")
            if (parts.size != 2) return emptyList()
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            val plain = String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            val arr = JSONArray(plain)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ArchivePasswordEntry(
                    id = o.getString("id"),
                    label = o.getString("label"),
                    password = o.getString("password"),
                    usedCount = o.optInt("usedCount", 0),
                    lastUsedAt = o.optLong("lastUsedAt", System.currentTimeMillis())
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeEncryptedList(entries: List<ArchivePasswordEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("label", e.label)
                put("password", e.password)
                put("usedCount", e.usedCount)
                put("lastUsedAt", e.lastUsedAt)
            })
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val enc = cipher.doFinal(arr.toString().toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
        vaultFile.writeText(encoded, Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keystoreKey = runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(keyAlias, null) as? SecretKey) ?: run {
                val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                gen.init(
                    KeyGenParameterSpec.Builder(
                        keyAlias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                gen.generateKey()
            }
        }.getOrNull()
        if (keystoreKey != null) return keystoreKey

        // Fallback private AES-256 key when AndroidKeyStore is unavailable (e.g. Robolectric JVM tests)
        val rawBytes = if (fallbackKeyFile.exists() && fallbackKeyFile.length() == 32L) {
            fallbackKeyFile.readBytes()
        } else {
            ByteArray(32).also {
                SecureRandom().nextBytes(it)
                fallbackKeyFile.writeBytes(it)
            }
        }
        return SecretKeySpec(rawBytes, "AES")
    }
}
