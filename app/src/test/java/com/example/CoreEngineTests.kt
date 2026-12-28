package com.example

import com.example.core.archive.ArchiveManager
import com.example.core.archive.ArchivePasswordRequiredException
import com.example.core.backend.NaturalSort
import com.example.core.database.CorrectionMemoryEntity
import com.example.core.model.*
import com.example.core.resolver.CollectionResolver
import com.example.core.resolver.MetadataSampler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CoreEngineTests {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun naturalSort_ordersChaptersCorrectly() {
        val names = listOf("第10话.jpg", "第2话.jpg", "第1话.jpg", "003.jpg", "01.jpg")
        val sorted = names.sortedWith { a, b -> NaturalSort.compareNames(a, b) }
        assertEquals(listOf("01.jpg", "003.jpg", "第1话.jpg", "第2话.jpg", "第10话.jpg"), sorted)
    }

    @Test
    fun archiveManager_blocksZipSlipAndWrapsFlatArchive() = runTest {
        val maliciousZip = tmp.newFile("evil.zip")
        ZipOutputStream(FileOutputStream(maliciousZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../outside.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }
        val manager = ArchiveManager()
        val res = manager.smartExtract(maliciousZip, tmp.newFolder("out"))
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull() is SecurityException)

        val flatZip = tmp.newFile("comic_pack.zip")
        ZipOutputStream(FileOutputStream(flatZip)).use { zos ->
            for (i in 1..4) {
                zos.putNextEntry(ZipEntry("0$i.jpg"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }
        }
        val okOut = tmp.newFolder("ok_out")
        val okRes = manager.smartExtract(flatZip, okOut).getOrThrow()
        assertEquals(4, okRes.extractedCount)
        assertTrue(okRes.wrappedInSubfolder)
        assertTrue(File(okOut, "comic_pack/01.jpg").exists())
    }

    @Test
    fun collectionResolver_recognizesFlatComicArchiveAndRespectsSuppression() = runTest {
        val resolver = CollectionResolver(MetadataSampler(), ArchiveManager())
        val cbz = tmp.newFile("Volume01.cbz")
        ZipOutputStream(FileOutputStream(cbz)).use { zos ->
            for (i in 1..12) {
                zos.putNextEntry(ZipEntry("page_${i.toString().padStart(2, '0')}.jpg"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }
        }

        val candidate = resolver.evaluateArchive(cbz, emptyList(), 0.80f, 0.55f)
        assertNotNull(candidate)
        assertEquals(CollectionType.COMIC, candidate!!.type)
        assertEquals(CollectionStatus.CONFIRMED, candidate.status)
        assertTrue(candidate.confidence >= 0.80f)

        val suppressed = resolver.evaluateArchive(
            cbz,
            listOf(
                CorrectionMemoryEntity(
                    patternType = CorrectionPatternType.EXACT_PATH,
                    pattern = cbz.absolutePath,
                    action = CorrectionAction.SUPPRESS
                )
            ),
            0.80f,
            0.55f
        )
        assertNull(suppressed)
    }

    @Test
    fun archiveManager_supportsAesEncryptedZipAndTarGzAnd7z() = runTest {
        val manager = ArchiveManager()
        val srcDir = tmp.newFolder("archive_src")
        val f1 = File(srcDir, "alpha.txt").apply { writeText("hello alpha") }
        val f2 = File(srcDir, "beta.txt").apply { writeText("hello beta") }

        // 1. AES-256 encrypted ZIP
        val encZip = File(tmp.root, "secret.zip")
        manager.createArchive(
            sources = listOf(f1, f2),
            outputFile = encZip,
            options = ArchivePackOptions(
                archiveName = encZip.name,
                format = ArchiveFormat.ZIP,
                level = ZipCompressionLevel.NORMAL,
                password = "pass123"
            )
        ).getOrThrow()

        val inspectEnc = manager.inspectArchive(encZip).getOrThrow()
        assertTrue(inspectEnc.isEncrypted)

        val noPassRes = manager.smartExtract(encZip, tmp.newFolder("enc_fail"))
        assertTrue(noPassRes.isFailure)
        assertTrue(noPassRes.exceptionOrNull() is ArchivePasswordRequiredException)

        val okEncDir = tmp.newFolder("enc_ok")
        val okEncRes = manager.smartExtract(encZip, okEncDir, password = "pass123").getOrThrow()
        assertEquals(2, okEncRes.extractedCount)
        assertEquals("hello alpha", File(okEncDir, "secret/alpha.txt").readText())

        // 2. TAR.GZ
        val tarGz = File(tmp.root, "bundle.tar.gz")
        manager.createArchive(
            sources = listOf(f1, f2),
            outputFile = tarGz,
            options = ArchivePackOptions(archiveName = tarGz.name, format = ArchiveFormat.TAR_GZ)
        ).getOrThrow()
        val tarOut = tmp.newFolder("tar_out")
        val tarRes = manager.smartExtract(tarGz, tarOut).getOrThrow()
        assertEquals(2, tarRes.extractedCount)
        assertEquals("hello beta", File(tarOut, "bundle/beta.txt").readText())

        // 3. 7z
        val sevenZ = File(tmp.root, "pack.7z")
        manager.createArchive(
            sources = listOf(f1, f2),
            outputFile = sevenZ,
            options = ArchivePackOptions(archiveName = sevenZ.name, format = ArchiveFormat.SEVEN_Z)
        ).getOrThrow()
        val inspect7z = manager.inspectArchive(sevenZ).getOrThrow()
        assertEquals(2, inspect7z.entries.size)
        val out7z = tmp.newFolder("out_7z")
        val res7z = manager.smartExtract(sevenZ, out7z).getOrThrow()
        assertEquals(2, res7z.extractedCount)
        assertEquals("hello alpha", File(out7z, "pack/alpha.txt").readText())
    }

    @Test
    fun archiveManager_smartExtractWithCandidates_matchesRightPasswordAndReportsMiss() = runTest {
        val manager = ArchiveManager()
        val src = tmp.newFile("note.txt").apply { writeText("vault content") }
        val encZip = File(tmp.root, "protected.zip")
        manager.createArchive(
            sources = listOf(src),
            outputFile = encZip,
            options = ArchivePackOptions(
                archiveName = encZip.name,
                format = ArchiveFormat.ZIP,
                password = "right_password_42"
            )
        ).getOrThrow()

        val wrongOnly = listOf(
            ArchivePasswordEntry(id = "p1", label = "错1", password = "wrong1"),
            ArchivePasswordEntry(id = "p2", label = "错2", password = "wrong2")
        )
        val missRes = manager.smartExtractWithCandidates(encZip, tmp.newFolder("miss_out"), wrongOnly)
        assertTrue(missRes.isFailure)
        assertTrue(missRes.exceptionOrNull() is ArchivePasswordRequiredException)

        val withRight = wrongOnly + ArchivePasswordEntry(id = "p3", label = "漫画组", password = "right_password_42")
        val hitOut = tmp.newFolder("hit_out")
        val (extractRes, matchedEntry) = manager.smartExtractWithCandidates(encZip, hitOut, withRight).getOrThrow()
        assertNotNull(matchedEntry)
        assertEquals("p3", matchedEntry!!.id)
        assertEquals(1, extractRes.extractedCount)
        assertEquals("vault content", File(hitOut, "protected/note.txt").readText())
    }

    @Test
    fun collectionResolver_recognizesGodotAndCodeProjects() = runTest {
        val resolver = CollectionResolver(MetadataSampler(), ArchiveManager())
        val godotDir = tmp.newFolder("MyGodotGame")
        val fProject = File(godotDir, "project.godot").apply { writeText("config_version=5") }
        val fScene = File(godotDir, "main.tscn").apply { writeText("[gd_scene format=3]") }
        val fScript = File(godotDir, "player.gd").apply { writeText("extends Node2D") }
        val subScenes = File(godotDir, "scenes").apply { mkdirs() }

        val res = resolver.evaluateFolder(
            dir = godotDir,
            directFiles = listOf(fProject, fScene, fScript),
            directSubdirs = listOf(subScenes),
            memories = emptyList(),
            confirmThreshold = 0.80f,
            pendingThreshold = 0.55f
        )
        assertNotNull(res)
        assertEquals(CollectionType.PROJECT, res!!.type)
        assertEquals(CollectionStatus.CONFIRMED, res.status)
        assertTrue(res.extraTags.contains("Godot"))
    }

    @Test
    fun collectionResolver_recognizesMultiModuleUmbrellaProject() = runTest {
        val resolver = CollectionResolver(MetadataSampler(), ArchiveManager())
        val root = tmp.newFolder("SuperApp")
        val fe = File(root, "前端").apply { mkdirs() }
        val be = File(root, "后端").apply { mkdirs() }
        val ops = File(root, "运营").apply { mkdirs() }
        val readme = File(root, "README.md").apply { writeText("# SuperApp") }

        val res = resolver.evaluateFolder(
            dir = root,
            directFiles = listOf(readme),
            directSubdirs = listOf(fe, be, ops),
            memories = emptyList(),
            confirmThreshold = 0.80f,
            pendingThreshold = 0.55f
        )
        assertNotNull(res)
        assertEquals(CollectionType.PROJECT, res!!.type)
        assertEquals(CollectionStatus.CONFIRMED, res.status)
        assertTrue(res.extraTags.contains("多模块项目"))
    }

    @Test
    fun archiveManager_autoDetectsGb18030ChineseFilenames() = runTest {
        val gbkZip = tmp.newFile("legacy_win.zip")
        ZipOutputStream(FileOutputStream(gbkZip), java.nio.charset.Charset.forName("GB18030")).use { zos ->
            zos.putNextEntry(ZipEntry("中文漫画/第01话_初遇.jpg"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()
        }
        val manager = ArchiveManager()
        val inspection = manager.inspectArchive(gbkZip, "AUTO").getOrThrow()
        assertTrue(inspection.entries.first().path.contains("中文漫画"))
        assertTrue(inspection.entries.first().name.contains("初遇"))
    }

    @Test
    fun apkInspector_classifiesVersionsAndDuplicatesCorrectly() {
        val raw = listOf(
            ApkPackageInfo("NewApp", "com.example.new", "1.0", 10, 1000L, "/dl/new.apk", "sig", modified = 100L),
            ApkPackageInfo("UpApp", "com.example.up", "2.0", 20, 1000L, "/dl/up_v2.apk", "sig", modified = 200L),
            ApkPackageInfo("SameApp", "com.example.same", "1.0", 10, 1000L, "/dl/same_old_file.apk", "sig", modified = 100L),
            ApkPackageInfo("SameApp", "com.example.same", "1.0", 10, 1000L, "/dl/same_new_file.apk", "sig", modified = 300L),
            ApkPackageInfo("OldApp", "com.example.old", "0.9", 5, 1000L, "/dl/old.apk", "sig", modified = 150L)
        )
        val installed = mapOf(
            "com.example.up" to 15L,
            "com.example.same" to 10L,
            "com.example.old" to 12L
        )
        val installedSigs = mapOf(
            "com.example.up" to "other_sig",
            "com.example.same" to "sig"
        )
        val out = com.example.core.audit.ApkInspector.classifyLocalApks(raw, installed, installedSigs).associateBy { it.filePath }
        assertEquals(ApkInstallStatus.NOT_INSTALLED, out["/dl/new.apk"]!!.installStatus)
        assertFalse(out["/dl/new.apk"]!!.isSafeToClean)
        assertEquals(ApkInstallStatus.NEWER_VERSION, out["/dl/up_v2.apk"]!!.installStatus)
        assertTrue(out["/dl/up_v2.apk"]!!.signatureMismatch)
        assertFalse(out["/dl/up_v2.apk"]!!.isSafeToClean)
        assertEquals(ApkInstallStatus.DUPLICATE, out["/dl/same_old_file.apk"]!!.installStatus)
        assertTrue(out["/dl/same_old_file.apk"]!!.isSafeToClean)
        assertEquals(ApkInstallStatus.ALREADY_INSTALLED, out["/dl/same_new_file.apk"]!!.installStatus)
        assertFalse(out["/dl/same_new_file.apk"]!!.signatureMismatch)
        assertTrue(out["/dl/same_new_file.apk"]!!.isSafeToClean)
        assertEquals(ApkInstallStatus.OLDER_VERSION, out["/dl/old.apk"]!!.installStatus)
        assertTrue(out["/dl/old.apk"]!!.isSafeToClean)
    }
}

