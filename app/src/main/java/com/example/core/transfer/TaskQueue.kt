package com.example.core.transfer

import com.example.core.model.TaskProgress
import com.example.core.model.TaskType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TaskQueue(private val appScope: CoroutineScope) {
    private val _tasks = MutableStateFlow<List<TaskProgress>>(emptyList())
    val tasks: StateFlow<List<TaskProgress>> = _tasks.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()

    fun launchTask(
        type: TaskType,
        title: String,
        indeterminate: Boolean = true,
        block: suspend (update: (detail: String, processed: Int, total: Int) -> Unit) -> Unit
    ): String {
        val id = UUID.randomUUID().toString().take(8)
        val initial = TaskProgress(
            id = id,
            type = type,
            title = title,
            isIndeterminate = indeterminate,
            isRunning = true
        )
        _tasks.update { (listOf(initial) + it).take(30) }

        val job = appScope.launch {
            try {
                block { detail, processed, total ->
                    _tasks.update { list ->
                        list.map {
                            if (it.id == id) {
                                it.copy(
                                    detail = detail,
                                    processed = processed,
                                    total = total,
                                    isIndeterminate = total <= 0
                                )
                            } else it
                        }
                    }
                }
                _tasks.update { list ->
                    list.map {
                        if (it.id == id) it.copy(isRunning = false, detail = "已完成", processed = it.total) else it
                    }
                }
            } catch (ce: CancellationException) {
                _tasks.update { list ->
                    list.map {
                        if (it.id == id) it.copy(isRunning = false, isFailed = true, detail = "已取消") else it
                    }
                }
                throw ce
            } catch (t: Throwable) {
                _tasks.update { list ->
                    list.map {
                        if (it.id == id) it.copy(
                            isRunning = false,
                            isFailed = true,
                            error = t.message ?: "执行失败",
                            detail = t.message ?: "执行失败"
                        ) else it
                    }
                }
            } finally {
                jobs.remove(id)
            }
        }
        jobs[id] = job
        return id
    }

    fun cancel(taskId: String) {
        jobs[taskId]?.cancel()
    }

    fun clearFinished() {
        _tasks.update { list -> list.filter { it.isRunning } }
    }
}
