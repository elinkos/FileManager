package com.example.core.transfer

import com.example.core.audit.CleanupCandidate
import com.example.core.backend.BackendRouter
import com.example.core.backend.IoDispatchers
import com.example.core.backend.LocalFileBackend
import com.example.core.backend.TrashManager
import com.example.core.database.*
import com.example.core.model.*
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Manages persisted OrganizePlan + OrganizeAction staging, execution, and rollback.
 * High-risk cleanups go through TrashManager rather than permanent deletion.
 */
class OrganizePlanService(
    private val db: AppDatabase,
    private val router: BackendRouter,
    private val trashManager: TrashManager
) {
    private val planDao = db.organizePlanDao()

    suspend fun createCleanupPlan(title: String, candidates: List<CleanupCandidate>): Long =
        withContext(IoDispatchers.scan) {
            val planId = planDao.insertPlan(
                OrganizePlanEntity(
                    title = title,
                    status = OrganizePlanStatus.DRAFT,
                    actionCount = candidates.size
                )
            )
            val actions = candidates.map { c ->
                OrganizeActionEntity(
                    planId = planId,
                    actionType = OrganizeActionType.CLEAN,
                    fromPath = c.path,
                    toPath = null,
                    collectionId = null
                )
            }
            planDao.insertActions(actions)
            planId
        }

    suspend fun createDuplicateCleanPlan(title: String, members: List<StorageDuplicateMemberEntity>): Long =
        withContext(IoDispatchers.scan) {
            val planId = planDao.insertPlan(
                OrganizePlanEntity(
                    title = title,
                    status = OrganizePlanStatus.DRAFT,
                    actionCount = members.size
                )
            )
            val actions = members.map { m ->
                OrganizeActionEntity(
                    planId = planId,
                    actionType = OrganizeActionType.CLEAN,
                    fromPath = m.filePath,
                    toPath = null,
                    collectionId = m.collectionId
                )
            }
            planDao.insertActions(actions)
            planId
        }

    suspend fun createMovePlan(title: String, fromPath: String, toDirPath: String, collectionId: Long?): Long =
        withContext(IoDispatchers.scan) {
            val name = File(fromPath).name
            val planId = planDao.insertPlan(
                OrganizePlanEntity(
                    title = title,
                    status = OrganizePlanStatus.DRAFT,
                    actionCount = 1
                )
            )
            planDao.insertActions(
                listOf(
                    OrganizeActionEntity(
                        planId = planId,
                        actionType = OrganizeActionType.MOVE,
                        fromPath = fromPath,
                        toPath = File(toDirPath, name).absolutePath,
                        collectionId = collectionId
                    )
                )
            )
            planId
        }

    suspend fun applyPlan(planId: Long): Result<Int> = withContext(IoDispatchers.heavy) {
        runCatching {
            val actions = planDao.getActionsForPlan(planId)
            planDao.updatePlanStatus(planId, OrganizePlanStatus.APPLYING, null)
            var done = 0
            try {
                for (act in actions) {
                    if (act.status == OrganizeActionStatus.DONE) {
                        done++
                        continue
                    }
                    when (act.actionType) {
                        OrganizeActionType.CLEAN -> {
                            val f = File(act.fromPath)
                            if (f.exists()) {
                                val node = FileNode(
                                    ref = FileRef(BackendType.LOCAL, f.absolutePath),
                                    parentPath = f.parent ?: "",
                                    name = f.name,
                                    isDirectory = f.isDirectory,
                                    size = if (f.isFile) f.length() else 0L,
                                    modified = f.lastModified(),
                                    mimeType = if (f.isDirectory) "vnd.android.document/directory" else LocalFileBackend.guessMime(f.name)
                                )
                                trashManager.moveToTrash(node, act.collectionId).getOrThrow()
                            }
                        }
                        OrganizeActionType.MOVE -> {
                            val src = File(act.fromPath)
                            val dst = File(act.toPath ?: error("缺少目标路径"))
                            if (src.exists()) {
                                val node = FileNode(
                                    ref = FileRef(BackendType.LOCAL, src.absolutePath),
                                    parentPath = src.parent ?: "",
                                    name = src.name,
                                    isDirectory = src.isDirectory,
                                    size = if (src.isFile) src.length() else 0L,
                                    modified = src.lastModified(),
                                    mimeType = LocalFileBackend.guessMime(src.name),
                                    collectionId = act.collectionId
                                )
                                dst.parentFile?.mkdirs()
                                router.copyOrMove(
                                    node = node,
                                    dstParent = FileRef(BackendType.LOCAL, dst.parentFile!!.absolutePath),
                                    isMove = true,
                                    policy = act.conflictPolicy,
                                    verificationLevel = VerificationLevel.SIZE_ONLY
                                ).getOrThrow()
                                act.collectionId?.let { cid ->
                                    db.collectionDao().updateNameAndPath(cid, dst.name, dst.absolutePath)
                                }
                            }
                        }
                        OrganizeActionType.RENAME -> {
                            val src = File(act.fromPath)
                            val dst = File(act.toPath ?: error("缺少新路径"))
                            if (src.exists()) {
                                if (!src.renameTo(dst)) throw IllegalStateException("重命名失败: ${src.name}")
                                db.collectionDao().updateMemberPath(src.absolutePath, dst.absolutePath, dst.name)
                            }
                        }
                        OrganizeActionType.TAG -> Unit
                    }
                    planDao.updateActionStatus(act.id, OrganizeActionStatus.DONE, null)
                    done++
                }
                planDao.updatePlanStatus(planId, OrganizePlanStatus.APPLIED, System.currentTimeMillis())
                done
            } catch (e: Throwable) {
                planDao.updatePlanStatus(planId, OrganizePlanStatus.FAILED, null)
                throw e
            }
        }
    }

    suspend fun rollbackPlan(planId: Long): Result<Int> = withContext(IoDispatchers.heavy) {
        runCatching {
            val actions = planDao.getActionsForPlan(planId).reversed()
            var rolled = 0
            val trashAll = db.trashDao().getAllSync()
            for (act in actions) {
                if (act.status != OrganizeActionStatus.DONE) continue
                when (act.actionType) {
                    OrganizeActionType.CLEAN -> {
                        val match = trashAll.firstOrNull { it.originalPath == act.fromPath }
                        if (match != null) {
                            trashManager.restore(match, ConflictPolicy.KEEP_BOTH).getOrThrow()
                        }
                    }
                    OrganizeActionType.MOVE, OrganizeActionType.RENAME -> {
                        val current = act.toPath?.let { File(it) }
                        val orig = File(act.fromPath)
                        if (current != null && current.exists()) {
                            orig.parentFile?.mkdirs()
                            current.renameTo(orig)
                            act.collectionId?.let { cid ->
                                db.collectionDao().updateNameAndPath(cid, orig.name, orig.absolutePath)
                            }
                        }
                    }
                    OrganizeActionType.TAG -> Unit
                }
                planDao.updateActionStatus(act.id, OrganizeActionStatus.ROLLED_BACK, null)
                rolled++
            }
            planDao.updatePlanStatus(planId, OrganizePlanStatus.ROLLED_BACK, null)
            rolled
        }
    }

    suspend fun deletePlan(planId: Long) {
        planDao.deletePlan(planId)
    }
}
