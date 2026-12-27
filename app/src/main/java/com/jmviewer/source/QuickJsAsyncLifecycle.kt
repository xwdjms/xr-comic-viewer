package com.jmviewer.source

import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 兼容 quickjs-kt 1.0.0-alpha13 的异步任务收尾。
 * 思路来自 Ciallo-Reader（MIT）的 QuickJsAsyncLifecycle：每次求值后等待
 * native promise 消费完并清理已完成的异步任务，避免长时间运行后上下文失稳。
 */
internal object QuickJsAsyncLifecycle {
    private fun field(name: String) = QuickJs::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val jobsField = field("asyncJobs")
    private val mutexField = field("jobsMutex")
    private val scopeField = field("coroutineScope")
    private val dispatcherField = field("jobDispatcher")
    private val handlerField = field("exceptionHandler")
    private val exceptionField = field("evalException")

    suspend fun settle(runtime: QuickJs) {
        val mutex = mutexField.get(runtime) as Mutex
        @Suppress("UNCHECKED_CAST")
        val jobs = jobsField.get(runtime) as MutableList<Job>
        val pending = mutex.withLock { jobs.filter { !it.isCompleted } }
        pending.joinAll()
        mutex.withLock { jobs.removeAll { it.isCompleted } }
        val scope = scopeField.get(runtime) as CoroutineScope
        if (scope.coroutineContext[Job]?.isActive == false) {
            scopeField.set(
                runtime,
                CoroutineScope(
                    (dispatcherField.get(runtime) as CoroutineDispatcher) +
                        (handlerField.get(runtime) as kotlinx.coroutines.CoroutineExceptionHandler),
                ),
            )
        }
        exceptionField.set(runtime, null)
        runtime.gc()
    }
}
