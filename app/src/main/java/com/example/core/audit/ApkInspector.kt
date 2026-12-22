package com.example.core.audit

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.example.core.backend.IoDispatchers
import com.example.core.database.AppDatabase
import com.example.core.model.ApkPackageInfo
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Play-compliant APK Inspector & Backup manager:
 * - Scans local .apk files from indexed storage & Download folder
 * - Queries only ACTION_MAIN LAUNCHER visible apps per AndroidManifest <queries> (no QUERY_ALL_PACKAGES)
 */
class ApkInspector(
    private val context: Context,
    private val db: AppDatabase
) {
    suspend fun scanApks(): List<ApkPackageInfo> = withContext(IoDispatchers.scan) {
        val pm = context.packageManager
        val results = mutableListOf<ApkPackageInfo>()
        val seenPaths = mutableSetOf<String>()

        // 1. Local .apk files in FileIndex + Download
        val localApkFiles = db.fileIndexDao().getAllFilesSync()
            .filter { it.ext.equals("apk", ignoreCase = true) }
            .map { File(it.path) }
            .toMutableList()

        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (dlDir != null && dlDir.isDirectory && dlDir.canRead()) {
            dlDir.listFiles()?.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }?.forEach {
                localApkFiles.add(it)
            }
        }

        val sigFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

        for (file in localApkFiles) {
            if (!file.exists() || !seenPaths.add(file.absolutePath)) continue
            runCatching {
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageArchiveInfo(file.absolutePath, sigFlag)
                val appLabel = pkgInfo?.applicationInfo?.let { ai ->
                    ai.sourceDir = file.absolutePath
                    ai.publicSourceDir = file.absolutePath
                    runCatching { pm.getApplicationLabel(ai).toString() }.getOrNull()
                } ?: file.nameWithoutExtension
                val verCode = if (pkgInfo != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode
                    else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
                } else 0L
                results.add(
                    ApkPackageInfo(
                        name = appLabel,
                        packageName = pkgInfo?.packageName ?: "未知包名",
                        versionName = pkgInfo?.versionName ?: "-",
                        versionCode = verCode,
                        sizeBytes = file.length(),
                        filePath = file.absolutePath,
                        signatureSha256 = extractCertSha256(pkgInfo),
                        isInstalledApp = false
                    )
                )
            }
        }

        // 2. Visible launcher apps via Play-compliant <queries> ACTION_MAIN + CATEGORY_LAUNCHER
        runCatching {
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }
            val seenPkgs = mutableSetOf<String>()
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (!seenPkgs.add(pkg)) continue
                runCatching {
                    val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(sigFlag.toLong()))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(pkg, sigFlag)
                    }
                    val srcPath = pkgInfo.applicationInfo?.sourceDir ?: continue
                    val apkFile = File(srcPath)
                    val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode
                    else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
                    val label = pkgInfo.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: pkg
                    results.add(
                        ApkPackageInfo(
                            name = label,
                            packageName = pkg,
                            versionName = pkgInfo.versionName ?: "-",
                            versionCode = verCode,
                            sizeBytes = if (apkFile.exists()) apkFile.length() else 0L,
                            filePath = srcPath,
                            signatureSha256 = extractCertSha256(pkgInfo),
                            isInstalledApp = true
                        )
                    )
                }
            }
        }

        results
    }

    suspend fun backupApk(info: ApkPackageInfo): Result<File> = withContext(IoDispatchers.heavy) {
        runCatching {
            val src = File(info.filePath)
            if (!src.exists() || !src.canRead()) {
                throw IllegalStateException("无法读取源 APK 文件")
            }
            val outDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "ApkBackups")
                .apply { mkdirs() }
            val safeName = "${info.name}_${info.versionName}".replace(Regex("""[/\\:*?"<>|]"""), "_")
            val dst = File(outDir, "$safeName.apk")
            src.inputStream().use { ins -> dst.outputStream().use { os -> ins.copyTo(os) } }
            dst
        }
    }

    private fun extractCertSha256(pkgInfo: PackageInfo?): String {
        if (pkgInfo == null) return "无签名信息"
        val sigBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = pkgInfo.signingInfo
            val certs = si?.apkContentsSigners ?: si?.signingCertificateHistory
            certs?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.firstOrNull()?.toByteArray()
        }
        if (sigBytes == null) return "无签名信息"
        val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
        return digest.joinToString(":") { "%02X".format(it) }.take(47)
    }
}
