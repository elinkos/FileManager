package com.example.core.audit

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.example.core.backend.IoDispatchers
import com.example.core.database.AppDatabase
import com.example.core.model.ApkInstallStatus
import com.example.core.model.ApkPackageInfo
import com.example.core.resolver.MetadataSampler
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * APK Inspector & Backup manager:
 * - Queries installed launcher apps first to compare versionCode
 * - Recursively scans Download/Documents/FileIndex for .apk/.apks/.xapk/.aab
 * - Classifies each local installer as: NOT_INSTALLED / NEWER_VERSION / ALREADY_INSTALLED / OLDER_VERSION / DUPLICATE
 */
class ApkInspector(
    private val context: Context,
    private val db: AppDatabase
) {
    suspend fun scanApks(): List<ApkPackageInfo> = withContext(IoDispatchers.scan) {
        val pm = context.packageManager
        val installedList = mutableListOf<ApkPackageInfo>()
        val installedVersionByPkg = mutableMapOf<String, Long>()
        val installedSigByPkg = mutableMapOf<String, String>()
        val localList = mutableListOf<ApkPackageInfo>()
        val seenPaths = mutableSetOf<String>()

        val sigFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

        // 1. Collect visible installed apps first so we can classify local APKs accurately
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
                    installedVersionByPkg[pkg] = verCode
                    val sigHex = extractCertSha256(pkgInfo)
                    if (sigHex != "无签名信息") installedSigByPkg[pkg] = sigHex
                    val label = pkgInfo.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: pkg
                    installedList.add(
                        ApkPackageInfo(
                            name = label,
                            packageName = pkg,
                            versionName = pkgInfo.versionName ?: "-",
                            versionCode = verCode,
                            sizeBytes = if (apkFile.exists()) apkFile.length() else 0L,
                            filePath = srcPath,
                            signatureSha256 = sigHex,
                            isInstalledApp = true,
                            modified = if (apkFile.exists()) apkFile.lastModified() else 0L,
                            installStatus = ApkInstallStatus.INSTALLED_APP,
                            installedVersionCode = verCode
                        )
                    )
                }
            }
        }

        // 2. Collect local installer files from FileIndex + recursive Download/Documents scan
        val candidateFiles = mutableListOf<File>()
        db.fileIndexDao().getAllFilesSync()
            .filter { it.ext.lowercase() in MetadataSampler.apkExts }
            .forEach { candidateFiles.add(File(it.path)) }

        val skipRootDirs = setOf(
            "android", ".mng_trash", ".mng_trash_fallback", "node_modules",
            ".git", ".gradle", ".cache", "cache", ".thumbnails", "thumbnails", "lost+found"
        )
        val publicDirs = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        )
        for (dir in publicDirs) {
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
            runCatching {
                dir.walkTopDown()
                    .maxDepth(4)
                    .onEnter { it.name.lowercase() !in skipRootDirs }
                    .filter { it.isFile && MetadataSampler.isApk(it.name) }
                    .take(500)
                    .forEach { candidateFiles.add(it) }
            }
        }
        val extRoot = Environment.getExternalStorageDirectory()
        if (extRoot.exists() && extRoot.isDirectory && extRoot.canRead()) {
            runCatching {
                extRoot.walkTopDown()
                    .maxDepth(2)
                    .onEnter { it == extRoot || it.name.lowercase() !in skipRootDirs }
                    .filter { it.isFile && MetadataSampler.isApk(it.name) }
                    .take(300)
                    .forEach { candidateFiles.add(it) }
            }
        }

        val parsedLocals = mutableListOf<ApkPackageInfo>()
        for (file in candidateFiles) {
            if (!file.exists() || !file.isFile || !seenPaths.add(file.absolutePath)) continue
            val isStandardApk = file.extension.equals("apk", ignoreCase = true)
            val pkgInfo = if (isStandardApk) {
                runCatching {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(file.absolutePath, sigFlag)
                        ?: pm.getPackageArchiveInfo(file.absolutePath, 0)
                }.getOrNull()
            } else null

            val appLabel = pkgInfo?.applicationInfo?.let { ai ->
                ai.sourceDir = file.absolutePath
                ai.publicSourceDir = file.absolutePath
                runCatching { pm.getApplicationLabel(ai).toString() }.getOrNull()
            } ?: file.nameWithoutExtension

            val verCode = if (pkgInfo != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode
                else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
            } else 0L

            val pkgName = pkgInfo?.packageName ?: if (isStandardApk) "未知包名" else "安装包容器"
            val installedVer = if (pkgInfo != null) {
                installedVersionByPkg[pkgName] ?: lookupInstalledVersionFallback(pm, pkgName)
            } else null
            val localSig = extractCertSha256(pkgInfo)
            val instSig = if (pkgInfo != null && installedVer != null) {
                installedSigByPkg[pkgName] ?: lookupInstalledSigFallback(pm, pkgName, sigFlag)
            } else null
            val sigMismatch = localSig != "无签名信息" && instSig != null && instSig != "无签名信息" && localSig != instSig

            val status = when {
                installedVer == null -> ApkInstallStatus.NOT_INSTALLED
                verCode > installedVer -> ApkInstallStatus.NEWER_VERSION
                verCode == installedVer -> ApkInstallStatus.ALREADY_INSTALLED
                else -> ApkInstallStatus.OLDER_VERSION
            }

            parsedLocals.add(
                ApkPackageInfo(
                    name = appLabel,
                    packageName = pkgName,
                    versionName = pkgInfo?.versionName ?: file.extension.uppercase(),
                    versionCode = verCode,
                    sizeBytes = file.length(),
                    filePath = file.absolutePath,
                    signatureSha256 = localSig,
                    isInstalledApp = false,
                    modified = file.lastModified(),
                    installStatus = status,
                    installedVersionCode = installedVer,
                    signatureMismatch = sigMismatch
                )
            )
        }

        // 3. Mark duplicate local installers (same packageName + versionCode, keep newest modified file)
        val byPkgVer = parsedLocals
            .filter { it.packageName != "未知包名" && it.packageName != "安装包容器" && it.versionCode > 0L }
            .groupBy { "${it.packageName}::${it.versionCode}" }
        val dupPaths = mutableSetOf<String>()
        for ((_, group) in byPkgVer) {
            if (group.size >= 2) {
                val keep = group.maxByOrNull { it.modified }
                group.filter { it.filePath != keep?.filePath }.forEach { dupPaths.add(it.filePath) }
            }
        }

        localList += parsedLocals.map { info ->
            if (info.filePath in dupPaths) info.copy(installStatus = ApkInstallStatus.DUPLICATE) else info
        }.sortedWith(
            compareBy<ApkPackageInfo> { it.isSafeToClean } // actionable items stay clear; filterable in UI
                .thenByDescending { it.modified }
        )

        localList + installedList.sortedBy { it.name.lowercase() }
    }

    private fun lookupInstalledVersionFallback(pm: PackageManager, pkg: String): Long? {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
            else @Suppress("DEPRECATION") info.versionCode.toLong()
        }.getOrNull()
    }

    private fun lookupInstalledSigFallback(pm: PackageManager, pkg: String, sigFlag: Int): String? {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(sigFlag.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, sigFlag)
            }
            extractCertSha256(info)
        }.getOrNull()
    }

    suspend fun backupApk(info: ApkPackageInfo): Result<File> = withContext(IoDispatchers.heavy) {
        runCatching {
            val src = File(info.filePath)
            if (!src.exists() || !src.canRead()) {
                throw IllegalStateException("无法读取源 APK 文件")
            }
            val publicDl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val publicBackupDir = publicDl?.let { File(it, "ApkBackups") }
            val outDir = if (publicBackupDir != null && (publicBackupDir.exists() || publicBackupDir.mkdirs()) && publicBackupDir.canWrite()) {
                publicBackupDir
            } else {
                File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "ApkBackups")
                    .apply { mkdirs() }
            }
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

    companion object {
        /** Pure helper for unit-testing local APK classification & duplicate detection. */
        fun classifyLocalApks(
            rawLocals: List<ApkPackageInfo>,
            installedVersions: Map<String, Long>,
            installedSignatures: Map<String, String> = emptyMap()
        ): List<ApkPackageInfo> {
            val withStatus = rawLocals.map { item ->
                val isKnownPkg = item.packageName != "未知包名" && item.packageName != "安装包容器"
                val instVer = if (isKnownPkg) installedVersions[item.packageName] else null
                val instSig = if (isKnownPkg) installedSignatures[item.packageName] else null
                val mismatch = item.signatureSha256 != "无签名信息" && instSig != null && instSig != "无签名信息" && item.signatureSha256 != instSig
                val status = when {
                    instVer == null -> ApkInstallStatus.NOT_INSTALLED
                    item.versionCode > instVer -> ApkInstallStatus.NEWER_VERSION
                    item.versionCode == instVer -> ApkInstallStatus.ALREADY_INSTALLED
                    else -> ApkInstallStatus.OLDER_VERSION
                }
                item.copy(
                    installStatus = status,
                    installedVersionCode = instVer,
                    signatureMismatch = mismatch
                )
            }
            val dupPaths = mutableSetOf<String>()
            withStatus.filter { it.packageName != "未知包名" && it.packageName != "安装包容器" && it.versionCode > 0L }
                .groupBy { "${it.packageName}::${it.versionCode}" }
                .values
                .filter { it.size >= 2 }
                .forEach { grp ->
                    val keep = grp.maxByOrNull { it.modified }
                    grp.filter { it.filePath != keep?.filePath }.forEach { dupPaths.add(it.filePath) }
                }
            return withStatus.map { if (it.filePath in dupPaths) it.copy(installStatus = ApkInstallStatus.DUPLICATE) else it }
        }
    }
}
