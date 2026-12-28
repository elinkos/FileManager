package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.archive.ArchiveManager
import com.example.core.archive.ArchivePasswordVault
import com.example.core.audit.CleanupCandidate
import com.example.core.backend.BackendRouter
import com.example.core.backend.TrashManager
import com.example.core.database.*
import com.example.core.model.*
import com.example.core.prefs.PreferencesRepository
import com.example.core.rename.BatchRenamer
import com.example.core.search.SearchEngine
import com.example.core.transfer.BackupAndExportService
import com.example.core.transfer.LocalSendManager
import com.example.core.transfer.OrganizePlanService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var router: BackendRouter
    private lateinit var trashManager: TrashManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        router = BackendRouter(context, db.transferTxDao())
        trashManager = TrashManager(
            context = context,
            trashDao = db.trashDao(),
            fileIndexDao = db.fileIndexDao(),
            collectionDao = db.collectionDao(),
            router = router
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun readStringFromContext_matchesAppName() {
        val appName = context.getString(R.string.app_name)
        assertEquals("文件管理器", appName)
    }

    @Test
    fun batchRenamer_pipelinePositionalDeleteUndoAndPresetsRoundTrip() = runTest {
        val dir = tmp.newFolder("rename_dir")
        val f1 = File(dir, "PRE_10.jpg").apply { writeText("a") }
        val f2 = File(dir, "PRE_2.jpg").apply { writeText("b") }

        val nodes = listOf(f1, f2).map { f ->
            FileNode(
                ref = FileRef(BackendType.LOCAL, f.absolutePath),
                parentPath = dir.absolutePath,
                name = f.name,
                isDirectory = false,
                size = f.length(),
                modified = f.lastModified(),
                mimeType = "image/jpeg"
            )
        }

        val rules = listOf(
            RenameRule.FindReplace(
                id = "r1",
                find = "",
                replace = "",
                deleteFromStartOffset = 0,
                deleteCount = 4
            ),
            RenameRule.SequenceNumber(
                id = "r2",
                start = 1,
                step = 1,
                padding = 2,
                atStart = true,
                separator = "_",
                sortBy = RenameSortBy.NATURAL_NAME
            )
        )

        val serialized = BatchRenamer.serializeRules(rules)
        val restored = BatchRenamer.deserializeRules(serialized)
        assertEquals(2, restored.size)

        val renamer = BatchRenamer(db, router)
        val preview = renamer.buildPreview(nodes, restored, sortBy = RenameSortBy.NATURAL_NAME)
        assertFalse(preview.any { it.hasConflict })
        assertEquals("01_2.jpg", preview[0].targetName)
        assertEquals("02_10.jpg", preview[1].targetName)

        val batch = renamer.execute(preview).getOrThrow()
        assertTrue(File(dir, "01_2.jpg").exists())
        assertTrue(File(dir, "02_10.jpg").exists())

        renamer.undo(batch).getOrThrow()
        assertTrue(f1.exists())
        assertTrue(f2.exists())
    }

    @Test
    fun organizePlanService_cleanupMovesToTrashAndRollbacksSafely() = runTest {
        val dir = tmp.newFolder("clean_dir")
        val junk = File(dir, "empty.tmp").apply { writeText("temp") }
        val planService = OrganizePlanService(db, router, trashManager)

        val planId = planService.createCleanupPlan(
            title = "清理测试",
            candidates = listOf(
                CleanupCandidate(
                    path = junk.absolutePath,
                    name = junk.name,
                    size = junk.length(),
                    isDirectory = false,
                    category = "临时/日志残留"
                )
            )
        )

        val doneCount = planService.applyPlan(planId).getOrThrow()
        assertEquals(1, doneCount)
        assertFalse(junk.exists())

        val rolledCount = planService.rollbackPlan(planId).getOrThrow()
        assertEquals(1, rolledCount)
        assertTrue(junk.exists())
    }

    @Test
    fun backupAndExportService_v2RoundTripPreservesCollectionsTagsAndBookmarks() = runTest {
        val prefs = PreferencesRepository(context)
        val service = BackupAndExportService(context, db, prefs)

        val colId = db.collectionDao().upsert(
            CollectionEntity(
                name = "测试漫画",
                type = CollectionType.COMIC,
                sourceType = CollectionSourceType.FOLDER,
                confidence = 0.95f,
                status = CollectionStatus.LOCKED,
                backendType = BackendType.LOCAL,
                sourcePath = "/tmp/comic_test",
                memberCount = 10,
                totalSize = 2048L,
                userModified = true
            )
        )
        val tagId = db.collectionDao().insertTag(TagEntity(name = "完结", dimension = TagDimension.STATUS))
        db.collectionDao().insertCollectionTag(CollectionTagCrossRef(colId, tagId))
        db.bookmarkDao().upsert(BookmarkEntity(title = "ComicRoot", path = "/tmp/comic_test", backendType = BackendType.LOCAL))

        val backupFile = service.exportBackupJson().getOrThrow()
        val json = backupFile.readText()

        // Wipe and restore into fresh DB assertions
        db.clearAllTables()
        val restoredCount = service.importBackupJson(json).getOrThrow()
        assertEquals(1, restoredCount)

        val restoredCol = db.collectionDao().getBySourcePath("/tmp/comic_test")
        assertNotNull(restoredCol)
        assertEquals(CollectionStatus.LOCKED, restoredCol!!.status)
        assertEquals(1, db.collectionDao().getAllCollectionTagsSync().size)
        assertEquals(1, db.bookmarkDao().getAllSync().size)
    }

    @Test
    fun archivePasswordVault_encryptsPersistsAndRanksByUsage() = runTest {
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val vault1 = ArchivePasswordVault(context, scope1)
            val first = vault1.addOrUpdate("常用密码A", "alpha_pw")
            val second = vault1.addOrUpdate("常用密码B", "beta_pw")
            vault1.recordSuccess(second.id)
            vault1.recordSuccess(second.id)
            vault1.updateLabel(first.id, "字幕组A")

            // Reload from disk in fresh vault instance to verify AES-GCM decryption & persistence
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val vault2 = ArchivePasswordVault(context, scope2)
                vault2.reload()
                val items = vault2.candidatesForAutoTry()
                assertEquals(2, items.size)
                assertEquals("beta_pw", items[0].password)
                assertEquals(3, items[0].usedCount)
                assertEquals("字幕组A", items[1].label)
                assertEquals("alpha_pw", items[1].password)
            } finally {
                scope2.cancel()
            }
        } finally {
            scope1.cancel()
        }
    }

    @Test
    fun searchEngine_supportsFtsPrefixAndCjkSubstringFallback() = runTest {
        val colId = db.collectionDao().upsert(
            CollectionEntity(
                name = "Kotlin 实战",
                type = CollectionType.COURSE,
                sourceType = CollectionSourceType.FOLDER,
                confidence = 0.9f,
                status = CollectionStatus.CONFIRMED,
                backendType = BackendType.LOCAL,
                sourcePath = "/tmp/course"
            )
        )
        db.fileIndexDao().upsertAll(
            listOf(
                FileIndexEntity(
                    parentPath = "/tmp/course",
                    path = "/tmp/course/kotlin_coroutines.pdf",
                    name = "kotlin_coroutines.pdf",
                    ext = "pdf",
                    size = 2048L,
                    modified = 1000L,
                    mimeType = "application/pdf",
                    isDirectory = false,
                    collectionId = colId,
                    collectionName = "Kotlin 实战"
                ),
                FileIndexEntity(
                    parentPath = "/tmp/loose",
                    path = "/tmp/loose/第一卷_初遇.jpg",
                    name = "第一卷_初遇.jpg",
                    ext = "jpg",
                    size = 4096L,
                    modified = 2000L,
                    mimeType = "image/jpeg",
                    isDirectory = false
                ),
                FileIndexEntity(
                    parentPath = "/tmp/loose",
                    path = "/tmp/loose/.secret_draft.txt",
                    name = ".secret_draft.txt",
                    ext = "txt",
                    size = 128L,
                    modified = 3000L,
                    mimeType = "text/plain",
                    isDirectory = false,
                    isHidden = true
                )
            )
        )

        val engine = SearchEngine(db)
        val asciiRes = engine.search("kotl type:doc", defaultIncludeHidden = false)
        assertEquals(1, asciiRes.collectionHits.size)
        assertEquals("kotlin_coroutines.pdf", asciiRes.collectionHits.first().matchedFiles.first().name)

        val cjkRes = engine.search("初遇", defaultIncludeHidden = false)
        assertEquals(1, cjkRes.unclassifiedFiles.size)
        assertEquals("第一卷_初遇.jpg", cjkRes.unclassifiedFiles.first().name)

        val hiddenExcluded = engine.search("secret", defaultIncludeHidden = false)
        assertEquals(0, hiddenExcluded.totalMatches)

        val hiddenIncluded = engine.search("secret hidden:true", defaultIncludeHidden = false)
        assertEquals(1, hiddenIncluded.unclassifiedFiles.size)
    }

    @Test
    fun transferDao_recordsAndUpdatesConversationalMessages() = runTest {
        val m1 = db.transferDao().insertMessage(
            TransferMessageEntity(
                peerFingerprint = "PEER_01",
                peerAlias = "桌面端",
                direction = TransferDirection.SEND,
                kind = ChatMessageKind.TEXT,
                textContent = "先发密码再发合集",
                status = TransferStatus.PENDING
            )
        )
        db.transferDao().updateMessage(m1, TransferStatus.COMPLETED)

        val m2 = db.transferDao().insertMessage(
            TransferMessageEntity(
                peerFingerprint = "PEER_01",
                peerAlias = "桌面端",
                direction = TransferDirection.RECEIVE,
                kind = ChatMessageKind.COLLECTION_BATCH,
                textContent = "接收漫画",
                disposition = ReceiveDisposition.PENDING_INTAKE,
                status = TransferStatus.ACCEPTED
            )
        )
        db.transferDao().updateMessage(
            id = m2,
            status = TransferStatus.COMPLETED,
            disposition = ReceiveDisposition.NEW_COLLECTION,
            collectionId = 77L,
            localDirPath = "/tmp/recv"
        )

        val thread = db.transferDao().observeMessagesForPeer("PEER_01").first()
        assertEquals(2, thread.size)
        assertEquals(TransferStatus.COMPLETED, thread[0].status)
        assertEquals(ReceiveDisposition.NEW_COLLECTION, thread[1].disposition)
        assertEquals(77L, thread[1].collectionId)
    }

    @Test
    fun localSendManager_selectiveReceiveAndChatMessageLoopback() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = LocalSendManager(
            context = context,
            db = db,
            archiveManager = ArchiveManager(),
            scope = scope,
            prefsRepo = PreferencesRepository(context)
        )
        try {
            manager.startDiscoveryAndServer("TestPhone")
            delay(300)

            val selfPeer = LocalSendPeer(
                fingerprint = "TEST_LOOPBACK_PEER",
                alias = "TestLoopback",
                ip = "127.0.0.1",
                port = LocalSendManager.PORT,
                isCustomApp = true
            )

            // 1. Conversational password note message
            val msgRes = manager.sendTextMessage(selfPeer, "unlock_777", ChatMessageKind.PASSWORD_NOTE)
            assertTrue(msgRes.exceptionOrNull()?.stackTraceToString() ?: "", msgRes.isSuccess)
            val allMsgs = db.transferDao().observeAllMessages().first()
            assertTrue(allMsgs.any { it.kind == ChatMessageKind.PASSWORD_NOTE && it.textContent == "unlock_777" })

            // 2. Selective file receive (accept only 1 of 2 offered files -> NEW_COLLECTION)
            val f1 = tmp.newFile("keep_me.jpg").apply { writeText("img1") }
            val f2 = tmp.newFile("skip_me.jpg").apply { writeText("img2") }

            val responderJob = launch {
                var prompt = manager.incomingPrompt.value
                var waited = 0
                while (prompt == null && waited < 40) {
                    delay(50)
                    waited++
                    prompt = manager.incomingPrompt.value
                }
                assertNotNull(prompt)
                val keepOffer = prompt!!.offeredFiles.first { it.fileName == "keep_me.jpg" }
                manager.respondIncomingPrompt(
                    IncomingTransferDecision(
                        acceptedFileIds = setOf(keepOffer.fileId),
                        disposition = ReceiveDisposition.NEW_COLLECTION,
                        targetCollectionName = "精选传输合集",
                        targetCollectionType = CollectionType.COMIC
                    )
                )
            }

            val sendRes = manager.sendFiles(
                peer = selfPeer,
                files = listOf(f1, f2),
                collectionTitle = "原合集"
            )
            responderJob.join()
            assertTrue(sendRes.isSuccess)

            val cols = db.collectionDao().getAllSync()
            val created = cols.firstOrNull { it.name == "精选传输合集" }
            assertNotNull(created)
            assertEquals(1, created!!.memberCount)
            assertEquals(CollectionType.COMIC, created.type)
        } finally {
            manager.stopDiscoveryAndServer()
            scope.cancel()
        }
    }

    @Test
    fun batchRenamer_supportsWildcardInsertOffsetStepAndReverseDelete() = runTest {
        val dir = tmp.newFolder("ff_rules")
        val f1 = File(dir, "ep_alpha_tmp.mp4").apply { writeText("1") }
        val f2 = File(dir, "ep_beta_tmp.mp4").apply { writeText("2") }
        val nodes = listOf(f1, f2).map { f ->
            FileNode(
                ref = FileRef(BackendType.LOCAL, f.absolutePath),
                parentPath = dir.absolutePath,
                name = f.name,
                isDirectory = false,
                size = f.length(),
                modified = f.lastModified(),
                mimeType = "video/mp4"
            )
        }
        val rules = listOf(
            RenameRule.FindReplace(
                id = "w1",
                find = "*_tmp",
                replace = "",
                useWildcard = true
            ),
            RenameRule.InsertAffix(
                id = "i1",
                prefix = "",
                suffix = "",
                insertOffset = 0,
                insertText = "V_"
            ),
            RenameRule.SequenceNumber(
                id = "s1",
                start = 10,
                step = 2,
                padding = 3,
                atStart = true,
                separator = "_"
            )
        )
        val renamer = BatchRenamer(db, router)
        val preview = renamer.buildPreview(nodes, rules, sortBy = RenameSortBy.NATURAL_NAME)
        assertFalse(preview.any { it.hasConflict })
        assertEquals("010_V_", preview[0].targetName.substringBeforeLast('.'))
        assertEquals("012_V_", preview[1].targetName.substringBeforeLast('.'))
    }

    @Test
    fun trashManager_deleteForeverRemovesFileFromDiskAndDatabase() = runTest {
        val dir = tmp.newFolder("trash_test")
        val f = File(dir, "to_wipe.txt").apply { writeText("bye") }
        val node = FileNode(
            ref = FileRef(BackendType.LOCAL, f.absolutePath),
            parentPath = dir.absolutePath,
            name = f.name,
            isDirectory = false,
            size = f.length(),
            modified = f.lastModified(),
            mimeType = "text/plain"
        )
        val entry = trashManager.moveToTrash(node).getOrThrow()
        assertFalse(f.exists())
        assertTrue(File(entry.trashPath).exists())

        trashManager.deleteForever(entry).getOrThrow()
        assertFalse(File(entry.trashPath).exists())
        assertTrue(db.trashDao().getAllSync().isEmpty())
    }

    @Test
    fun batchRenamer_supportsDelimitersWidthConvertRomanAndTimestamp() = runTest {
        val dir = tmp.newFolder("adv_rename")
        val f1 = File(dir, "[RAW]　Test　One.JPG").apply { writeText("11") }
        val f2 = File(dir, "[RAW]　Test　Two.JPG").apply { writeText("22") }
        val nodes = listOf(f1, f2).map { f ->
            FileNode(
                ref = FileRef(BackendType.LOCAL, f.absolutePath),
                parentPath = dir.absolutePath,
                name = f.name,
                isDirectory = false,
                size = f.length(),
                modified = f.lastModified(),
                mimeType = "image/jpeg"
            )
        }
        val rules = listOf(
            RenameRule.FindReplace(id = "d1", deleteBetweenStart = "[", deleteBetweenEnd = "]", includeDelimiters = true),
            RenameRule.CaseAndExt(id = "c1", caseMode = CaseMode.LOWER, widthMode = WidthConvertMode.TO_HALF, collapseSpaces = true, extCaseMode = CaseMode.LOWER),
            RenameRule.SequenceNumber(id = "s1", start = 1, step = 1, style = SequenceStyle.ROMAN, atStart = true, separator = "-")
        )
        val renamer = BatchRenamer(db, router)
        val preview = renamer.buildPreview(nodes, rules, sortBy = RenameSortBy.NATURAL_NAME)
        assertFalse(preview.any { it.hasConflict })
        assertEquals("I-test one.jpg", preview[0].targetName)
        assertEquals("II-test two.jpg", preview[1].targetName)

        val fixedTs = 1700000000000L
        val updated = renamer.applyBatchTimestamp(nodes, targetEpochMs = fixedTs, syncFromExif = false).getOrThrow()
        assertEquals(2, updated)
    }

    @Test
    fun storageAuditService_comparesTwoFoldersForDuplicatesAndDiff() = runTest {
        val a = tmp.newFolder("dir_a")
        val b = tmp.newFolder("dir_b")
        File(a, "shared.bin").apply { writeText("same-content-12345") }
        File(b, "shared_copy.bin").apply { writeText("same-content-12345") }
        File(a, "only_a.bin").apply { writeText("unique-a-content") }
        File(b, "only_b.bin").apply { writeText("unique-b-content") }

        val audit = com.example.core.audit.StorageAuditService(db)
        val diff = audit.findDuplicatesInScope(
            mode = com.example.core.audit.DuplicateScopeMode.COMPARE_TWO_FOLDERS,
            folderA = a.absolutePath,
            folderB = b.absolutePath,
            recursive = true,
            minSizeBytes = 0L,
            category = null,
            matchByNameAndSizeOnly = false
        ).getOrThrow()
        assertEquals(1, diff.duplicateGroups.size)
        assertEquals(2, diff.duplicateGroups.first().members.size)
        assertEquals(1, diff.onlyInA.size)
        assertEquals("only_a.bin", diff.onlyInA.first().fileName)
        assertEquals(1, diff.onlyInB.size)
        assertEquals("only_b.bin", diff.onlyInB.first().fileName)
    }

    @Test
    fun batchRenamer_detectsRealMagicExtensions() = runTest {
        val dir = tmp.newFolder("magic_ext")
        val fakePng = File(dir, "photo.bin").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        val fakePdf = File(dir, "doc.download").apply {
            writeBytes("%PDF-1.7\n".toByteArray())
        }
        val renamer = BatchRenamer(db, router)
        assertEquals("png", renamer.detectRealExtension(fakePng))
        assertEquals("pdf", renamer.detectRealExtension(fakePdf))

        val nodes = listOf(fakePng, fakePdf).map { f ->
            FileNode(
                ref = FileRef(BackendType.LOCAL, f.absolutePath),
                parentPath = dir.absolutePath,
                name = f.name,
                isDirectory = false,
                size = f.length(),
                modified = f.lastModified(),
                mimeType = "application/octet-stream"
            )
        }
        renamer.preloadMeta(nodes, needMagicExt = true)
        val preview = renamer.buildPreview(
            nodes,
            listOf(RenameRule.CaseAndExt(id = "m1", detectRealExtension = true))
        )
        assertEquals("photo.png", preview[0].targetName)
        assertEquals("doc.pdf", preview[1].targetName)
    }

    @Test
    fun aiAssistant_skillsSerializeRoundTrip() {
        val skills = com.example.core.ai.AiAssistantService.builtInSkills
        val json = com.example.core.ai.AiAssistantService.serializeSkills(skills)
        val restored = com.example.core.ai.AiAssistantService.deserializeSkills(json)
        assertEquals(skills.size, restored.size)
        assertEquals(skills.first().name, restored.first().name)
    }

    @Test
    fun storageAuditService_excludesApksFromCleanupAndCaptures12MbLargeFile() = runTest {
        val dir = tmp.newFolder("audit_fix")
        val apkFile = File(dir, "keep_me.apk").apply { writeBytes(ByteArray(1024)) }
        val tmpFile = File(dir, "junk.tmp").apply { writeBytes(ByteArray(2048)) }
        val emptyFile = File(dir, "zero.txt").apply { writeBytes(ByteArray(0)) }
        val twelveMb = 12L * 1024 * 1024
        val bigFile = File(dir, "movie_clip.mp4").apply { writeBytes(ByteArray(16)) }

        val entries = listOf(
            FileIndexEntity(
                path = apkFile.absolutePath, parentPath = dir.absolutePath, name = apkFile.name,
                ext = "apk", isDirectory = false, size = apkFile.length(), modified = apkFile.lastModified(),
                mimeType = "application/vnd.android.package-archive", isHidden = false
            ),
            FileIndexEntity(
                path = tmpFile.absolutePath, parentPath = dir.absolutePath, name = tmpFile.name,
                ext = "tmp", isDirectory = false, size = tmpFile.length(), modified = tmpFile.lastModified(),
                mimeType = "application/octet-stream", isHidden = false
            ),
            FileIndexEntity(
                path = emptyFile.absolutePath, parentPath = dir.absolutePath, name = emptyFile.name,
                ext = "txt", isDirectory = false, size = 0L, modified = emptyFile.lastModified(),
                mimeType = "text/plain", isHidden = false
            ),
            FileIndexEntity(
                path = bigFile.absolutePath, parentPath = dir.absolutePath, name = bigFile.name,
                ext = "mp4", isDirectory = false, size = twelveMb, modified = bigFile.lastModified(),
                mimeType = "video/mp4", isHidden = false
            )
        )
        db.fileIndexDao().upsertAll(entries)

        val audit = com.example.core.audit.StorageAuditService(db)
        val candidates = audit.findCleanupCandidates()
        assertFalse(candidates.any { it.name == "keep_me.apk" })
        assertTrue(candidates.any { it.name == "junk.tmp" })
        assertTrue(candidates.any { it.name == "zero.txt" })

        val snapId = audit.runFullAudit().getOrThrow()
        val large10 = db.auditDao().observeLargeItems(snapId, 10L * 1024 * 1024).first()
        assertEquals(1, large10.size)
        assertEquals("movie_clip.mp4", large10.first().displayName)

        val flat = audit.findLargeSingleFiles(10L * 1024 * 1024)
        assertEquals(1, flat.size)
        assertEquals("movie_clip.mp4", flat.first().displayName)
    }

    @Test
    fun storageAuditService_keepsCandidateCollectionLargeFilesAndSkipsGhostEntriesAndStandardDirs() = runTest {
        val dir = tmp.newFolder("edge_audit")
        val candColId = db.collectionDao().upsert(
            CollectionEntity(
                name = "PendingPack",
                type = CollectionType.COMIC,
                sourceType = CollectionSourceType.FOLDER,
                confidence = 0.65f,
                status = CollectionStatus.CANDIDATE,
                backendType = BackendType.LOCAL,
                sourcePath = dir.absolutePath,
                memberCount = 1,
                totalSize = 15L * 1024 * 1024
            )
        )
        val realBig = File(dir, "real_15mb.cbz").apply { writeBytes(ByteArray(16)) }
        val ghostBigPath = File(dir, "deleted_outside.mp4").absolutePath
        val stdDownload = File("/storage/emulated/0/Download")

        db.fileIndexDao().upsertAll(
            listOf(
                FileIndexEntity(
                    path = realBig.absolutePath, parentPath = dir.absolutePath, name = realBig.name,
                    ext = "cbz", isDirectory = false, size = 15L * 1024 * 1024, modified = realBig.lastModified(),
                    mimeType = "application/zip", isHidden = false, collectionId = candColId
                ),
                FileIndexEntity(
                    path = ghostBigPath, parentPath = dir.absolutePath, name = "deleted_outside.mp4",
                    ext = "mp4", isDirectory = false, size = 25L * 1024 * 1024, modified = 100L,
                    mimeType = "video/mp4", isHidden = false
                ),
                FileIndexEntity(
                    path = stdDownload.absolutePath, parentPath = "/storage/emulated/0", name = "Download",
                    ext = "", isDirectory = true, size = 0L, modified = 100L,
                    mimeType = "vnd.android.document/directory", isHidden = false
                )
            )
        )

        val audit = com.example.core.audit.StorageAuditService(db)
        val snapId = audit.runFullAudit().getOrThrow()
        val large10 = db.auditDao().observeLargeItems(snapId, 10L * 1024 * 1024).first()
        assertEquals(1, large10.size)
        assertEquals("real_15mb.cbz", large10.first().displayName)

        val flat = audit.findLargeSingleFiles(10L * 1024 * 1024)
        assertEquals(1, flat.size)
        assertEquals("real_15mb.cbz", flat.first().displayName)

        val cleanup = audit.findCleanupCandidates()
        assertFalse(cleanup.any { it.path == stdDownload.absolutePath })
    }
}
