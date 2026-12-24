package com.example.core.resolver

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import com.example.core.backend.IoDispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

data class SampledMediaStats(
    val aspectRatioVarianceLow: Boolean = false,
    val consistentAudioAlbum: String? = null,
    val consistentVideoSpec: Boolean = false
)

class MetadataSampler {
    private val maxSampleCount = 10

    suspend fun sampleFolder(files: List<File>): SampledMediaStats = withContext(IoDispatchers.scan) {
        val images = files.filter { isImage(it.name) }.take(maxSampleCount)
        val audios = files.filter { isAudio(it.name) }.take(maxSampleCount)
        val videos = files.filter { isVideo(it.name) }.take(maxSampleCount)

        val aspectConsistent = if (images.size >= 4) {
            val ratios = images.mapNotNull { img ->
                runCatching {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(img.absolutePath, opts)
                    if (opts.outWidth > 0 && opts.outHeight > 0) {
                        opts.outWidth.toFloat() / opts.outHeight.toFloat()
                    } else null
                }.getOrNull()
            }
            if (ratios.size >= 3) {
                val avg = ratios.average().toFloat()
                ratios.count { abs(it - avg) < 0.25f } >= (ratios.size * 0.7f)
            } else false
        } else false

        val albumName = if (audios.size >= 3) {
            val albums = audios.mapNotNull { audio ->
                runCatching {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(audio.absolutePath)
                        mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.takeIf { it.isNotEmpty() }
                    } finally {
                        mmr.release()
                    }
                }.getOrNull()
            }
            val top = albums.groupingBy { it }.eachCount().maxByOrNull { it.value }
            if (top != null && top.value >= 2) top.key else null
        } else null

        val videoConsistent = if (videos.size >= 2) {
            val specs = videos.mapNotNull { vid ->
                runCatching {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(vid.absolutePath)
                        val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: ""
                        val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: ""
                        if (w.isNotEmpty() && h.isNotEmpty()) "${w}x$h" else null
                    } finally {
                        mmr.release()
                    }
                }.getOrNull()
            }
            specs.size >= 2 && specs.distinct().size <= 2
        } else false

        SampledMediaStats(
            aspectRatioVarianceLow = aspectConsistent,
            consistentAudioAlbum = albumName,
            consistentVideoSpec = videoConsistent
        )
    }

    companion object {
        val imgExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif")
        val audioExts = setOf("mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "ape")
        val videoExts = setOf("mp4", "mkv", "avi", "mov", "webm", "flv", "ts", "m4v", "3gp")
        val docExts = setOf("pdf", "epub", "mobi", "txt", "md", "doc", "docx", "ppt", "pptx", "xls", "xlsx", "csv")
        val archiveExts = setOf("zip", "cbz", "cbr", "7z", "tar", "gz", "tgz", "rar", "xz")
        val apkExts = setOf("apk", "apks", "xapk", "aab")

        val godotExts = setOf("godot", "tscn", "tres", "gd", "gdshader", "import", "escn")
        val unityExts = setOf("unity", "prefab", "mat", "asset", "anim", "controller", "meta", "unitypackage")
        val unrealExts = setOf("uproject", "uasset", "umap", "uplugin")
        val design3dExts = setOf("psd", "ai", "fig", "sketch", "xd", "svg", "blend", "fbx", "glb", "gltf", "obj", "aseprite", "tmx", "tsx", "dwg", "dxf", "stl", "step")
        val codeExts = setOf(
            "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "c", "cpp", "cc", "h", "hpp",
            "cs", "rs", "go", "lua", "dart", "swift", "sh", "bat", "ps1", "sql", "html", "css",
            "scss", "xml", "json", "toml", "yaml", "yml", "ini", "cfg", "gradle", "sln", "csproj", "cmake"
        )
        val projectExts = godotExts + unityExts + unrealExts + design3dExts + codeExts

        fun ext(name: String) = name.substringAfterLast('.', "").lowercase()
        fun isImage(name: String) = ext(name) in imgExts
        fun isAudio(name: String) = ext(name) in audioExts
        fun isVideo(name: String) = ext(name) in videoExts
        fun isDoc(name: String) = ext(name) in docExts
        fun isArchive(name: String) = ext(name) in archiveExts
        fun isApk(name: String) = ext(name) in apkExts
        fun isProjectOrCode(name: String) = ext(name) in projectExts

        fun extensionsForCategory(category: com.example.core.model.FileCategory): List<String> = when (category) {
            com.example.core.model.FileCategory.IMAGES -> imgExts.toList()
            com.example.core.model.FileCategory.VIDEOS -> videoExts.toList()
            com.example.core.model.FileCategory.AUDIO -> audioExts.toList()
            com.example.core.model.FileCategory.DOCS -> docExts.toList()
            com.example.core.model.FileCategory.ARCHIVES -> archiveExts.toList()
            com.example.core.model.FileCategory.PROJECTS -> projectExts.toList()
            com.example.core.model.FileCategory.APKS -> apkExts.toList()
        }
    }
}
