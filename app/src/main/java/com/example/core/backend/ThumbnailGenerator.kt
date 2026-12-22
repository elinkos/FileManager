package com.example.core.backend

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import com.example.core.archive.ArchiveManager
import com.example.core.resolver.MetadataSampler
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Disk-cached on-demand thumbnail generator for video frames, PDF page 1, and archive covers.
 * Strictly cancels when scrolling items leave viewport.
 */
class ThumbnailGenerator(
    private val context: Context,
    private val archiveManager: ArchiveManager
) {
    private val thumbDir: File
        get() = File(context.cacheDir, "thumbnails").apply { mkdirs() }

    suspend fun getOrCreateThumbnail(file: File): File? = withContext(IoDispatchers.heavy) {
        if (!file.exists() || !file.isFile) return@withContext null
        coroutineContext.ensureActive()

        val key = sha256Hex("${file.absolutePath}_${file.lastModified()}_${file.length()}").take(24)
        val cached = File(thumbDir, "$key.jpg")
        if (cached.exists() && cached.length() > 0) return@withContext cached

        val lower = file.name.lowercase()
        val ok = when {
            MetadataSampler.isVideo(lower) -> renderVideoThumb(file, cached)
            lower.endsWith(".pdf") -> renderPdfThumb(file, cached)
            lower.endsWith(".zip") || lower.endsWith(".cbz") -> renderArchiveThumb(file, cached)
            else -> false
        }
        if (ok && cached.exists() && cached.length() > 0) cached else null
    }

    private fun renderVideoThumb(videoFile: File, out: File): Boolean {
        val retriever = MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(videoFile.absolutePath)
            val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)
            } else {
                @Suppress("DEPRECATION")
                retriever.frameAtTime?.let { raw ->
                    val ratio = 240f / raw.width.coerceAtLeast(1)
                    val h = (raw.height * ratio).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(raw, 240, h, true).also {
                        if (it != raw) raw.recycle()
                    }
                }
            } ?: return false
            FileOutputStream(out).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, fos)
            }
            bmp.recycle()
            true
        }.getOrDefault(false).also {
            runCatching { retriever.release() }
        }
    }

    private fun renderPdfThumb(pdfFile: File, out: File): Boolean {
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return false
                    renderer.openPage(0).use { page ->
                        val targetW = 280
                        val targetH = ((targetW.toFloat() / page.width.coerceAtLeast(1)) * page.height).toInt().coerceIn(80, 420)
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        FileOutputStream(out).use { fos ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos)
                        }
                        bmp.recycle()
                        true
                    }
                }
            }
        }.getOrDefault(false)
    }

    private suspend fun renderArchiveThumb(archiveFile: File, out: File): Boolean {
        val inspection = archiveManager.inspectArchive(archiveFile).getOrNull() ?: return false
        if (inspection.isEncrypted) return false
        val firstImage = inspection.entries.firstOrNull { !it.isDirectory && MetadataSampler.isImage(it.name) && it.size in 1L..(8L * 1024 * 1024) }
            ?: return false
        val extracted = archiveManager.extractSingleEntry(archiveFile, firstImage.path, thumbDir).getOrNull()
            ?: return false
        return runCatching {
            extracted.copyTo(out, overwrite = true)
            extracted.delete()
            true
        }.getOrDefault(false)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
