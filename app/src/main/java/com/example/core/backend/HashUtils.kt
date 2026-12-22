package com.example.core.backend

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.CRC32

@OptIn(ExperimentalCoroutinesApi::class)
object IoDispatchers {
    /** Bounded dispatcher for directory traversal (prevents flash I/O saturation). */
    val scan = Dispatchers.IO.limitedParallelism(3)

    /** Bounded dispatcher for hashing, archive compression, and cross-volume copying. */
    val heavy = Dispatchers.IO.limitedParallelism(2)
}

object HashUtils {
    private const val SAMPLE_CHUNK = 4096

    fun fastSampleHash(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val len = file.length()
        if (len <= 0L) return "0:0"
        return runCatching {
            val crc = CRC32()
            val buf = ByteArray(SAMPLE_CHUNK)
            RandomAccessFile(file, "r").use { raf ->
                if (len <= SAMPLE_CHUNK * 3L) {
                    var r: Int
                    while (raf.read(buf).also { r = it } != -1) {
                        crc.update(buf, 0, r)
                    }
                } else {
                    // Head 4KB
                    raf.seek(0L)
                    val h = raf.read(buf)
                    if (h > 0) crc.update(buf, 0, h)
                    // Mid 4KB
                    raf.seek((len / 2L) - (SAMPLE_CHUNK / 2L))
                    val m = raf.read(buf)
                    if (m > 0) crc.update(buf, 0, m)
                    // Tail 4KB
                    raf.seek(len - SAMPLE_CHUNK)
                    val t = raf.read(buf)
                    if (t > 0) crc.update(buf, 0, t)
                }
            }
            "${len}:${java.lang.Long.toHexString(crc.value)}"
        }.getOrNull()
    }

    /** Deterministic multi-offset sampling for >4GB files. */
    fun deterministicLargeSampleSha256(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val len = file.length()
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        val offsets = listOf(0L, len / 8, len / 4, len / 2, (len * 3) / 4, (len - buf.size).coerceAtLeast(0L))
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                offsets.distinct().forEach { offset ->
                    raf.seek(offset.coerceIn(0L, (len - 1).coerceAtLeast(0L)))
                    val read = raf.read(buf)
                    if (read > 0) digest.update(buf, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    fun streamDigest(input: InputStream, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        val buf = ByteArray(32 * 1024)
        var read: Int
        while (input.read(buf).also { read = it } != -1) {
            digest.update(buf, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun fileHashes(file: File): Triple<String, String, String>? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val md5 = MessageDigest.getInstance("MD5")
            val sha1 = MessageDigest.getInstance("SHA-1")
            val sha256 = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(32 * 1024)
            file.inputStream().buffered().use { ins ->
                var read: Int
                while (ins.read(buf).also { read = it } != -1) {
                    md5.update(buf, 0, read)
                    sha1.update(buf, 0, read)
                    sha256.update(buf, 0, read)
                }
            }
            Triple(
                md5.digest().joinToString("") { "%02x".format(it) },
                sha1.digest().joinToString("") { "%02x".format(it) },
                sha256.digest().joinToString("") { "%02x".format(it) }
            )
        }.getOrNull()
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "%.1f KB".format(kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return "%.1f MB".format(mb)
        val gb = mb / 1024.0
        return "%.2f GB".format(gb)
    }
}
