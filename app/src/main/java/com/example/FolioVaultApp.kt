package com.example

import android.app.Application
import com.example.core.archive.ArchiveManager
import com.example.core.audit.ApkInspector
import com.example.core.audit.StorageAuditService
import com.example.core.backend.BackendRouter
import com.example.core.backend.ThumbnailGenerator
import com.example.core.backend.TrashManager
import com.example.core.database.AppDatabase
import com.example.core.prefs.PreferencesRepository
import com.example.core.rename.BatchRenamer
import com.example.core.resolver.CollectionResolver
import com.example.core.resolver.HotZoneWatcher
import com.example.core.resolver.MetadataSampler
import com.example.core.resolver.ScanWorker
import com.example.core.resolver.ScannerEngine
import com.example.core.search.SearchEngine
import com.example.core.transfer.BackupAndExportService
import com.example.core.transfer.LocalSendManager
import com.example.core.transfer.OrganizePlanService
import com.example.core.transfer.TaskQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db: AppDatabase = AppDatabase.build(app)
    val prefsRepo = PreferencesRepository(app)
    val backendRouter = BackendRouter(app, db.transferTxDao())
    val trashManager = TrashManager(app, db.trashDao(), db.fileIndexDao(), db.collectionDao(), backendRouter)
    val archiveManager = ArchiveManager()
    val passwordVault = com.example.core.archive.ArchivePasswordVault(app, appScope)
    val thumbnailGenerator = ThumbnailGenerator(app, archiveManager)
    val metadataSampler = MetadataSampler()
    val collectionResolver = CollectionResolver(metadataSampler, archiveManager)
    val scannerEngine = ScannerEngine(db, collectionResolver, archiveManager, prefsRepo)
    val hotZoneWatcher = HotZoneWatcher(app, appScope)
    val auditService = StorageAuditService(db)
    val apkInspector = ApkInspector(app, db)
    val searchEngine = SearchEngine(db)
    val batchRenamer = BatchRenamer(db, backendRouter)
    val organizePlanService = OrganizePlanService(db, backendRouter, trashManager)
    val backupService = BackupAndExportService(app, db, prefsRepo)
    val taskQueue = TaskQueue(appScope)
    val localSendManager = LocalSendManager(app, db, archiveManager, appScope, prefsRepo)
}

class FolioVaultApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.appScope.launch {
            val enabled = runCatching { container.prefsRepo.prefsFlow.first().autoBackgroundScan }.getOrDefault(true)
            ScanWorker.schedule(this@FolioVaultApp, enabled)
        }
    }
}
