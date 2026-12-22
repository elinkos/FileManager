package com.example.core.resolver

import android.content.Context
import android.os.Environment
import androidx.work.*
import com.example.FolioVaultApp
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Background incremental scanner scheduled via WorkManager under battery-not-low constraints.
 */
class ScanWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? FolioVaultApp ?: return Result.success()
        val prefs = app.container.prefsRepo.prefsFlow.first()
        if (!prefs.autoBackgroundScan) return Result.success()

        val ext = Environment.getExternalStorageDirectory()
        val roots: List<File> = if (ext.exists() && ext.canRead() && !ext.listFiles().isNullOrEmpty()) {
            listOf(ext)
        } else {
            listOfNotNull(app.getExternalFilesDir(null), app.filesDir)
        }

        return app.container.scannerEngine.scanRoots(roots)
            .fold(
                onSuccess = { Result.success() },
                onFailure = { if (runAttemptCount < 2) Result.retry() else Result.failure() }
            )
    }

    companion object {
        private const val WORK_NAME = "foliovault_periodic_incremental_scan"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<ScanWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req
            )
        }
    }
}
