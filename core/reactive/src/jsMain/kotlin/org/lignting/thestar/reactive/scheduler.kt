package org.lignting.thestar.reactive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 调度器使用的协程作用域。
 *
 * 默认为[Dispatchers.Main]。测试环境可通过[resetSchedulerScope]替换为
 * 测试调度器（如 `runTest` 提供的 `TestScope`）。
 *
 * @author lignting
 * @since 0.0.1
 */
internal var schedulerScope: CoroutineScope = CoroutineScope(Dispatchers.Main)

/**
 * 重置调度器作用域（仅供测试使用）。
 *
 * 关键设计点：除了替换作用域，还重置[TrackingContext]的全局状态，
 * 避免前一个用例遗留的待执行任务 / batch 深度污染后续用例。
 *
 * 调用示例（在 `runTest` 中）：
 * ```kotlin
 * @Test
 * fun test() = runTest {
 *     resetSchedulerScope(this)  // this 即 TestScope
 *     // ... 测试逻辑，runCurrent() 将正确驱动 flush
 * }
 * ```
 *
 * @param scope 用于执行 flush 的协程作用域
 * @author lignting
 * @since 0.0.1
 */
internal fun resetSchedulerScope(scope: CoroutineScope) {
    schedulerScope = scope
    // 重置全局状态，防止前一个测试留下的脏状态污染当前测试
    TrackingContext.scheduled = false
    TrackingContext.batchDepth = 0
    TrackingContext.flushToken = null
    TrackingContext.pendingTasks.clear()
}

/**
 * 按需调度一次 flush。
 *
 * 关键设计点：
 * - batch 深度大于 0 时直接返回，把 flush 推迟到最外层 batch 结束
 * - [TrackingContext.scheduled] 防止同一轮重复提交协程任务
 * - 没有待执行任务时不创建协程，避免空转
 * - 协程体没有机会执行时（作用域已取消 / 分发失败）复位[TrackingContext.scheduled]，
 *   否则后续写入会被永久短路；启动本身失败属于环境错误，复位后原样抛出，保持可观测
 *
 * @author lignting
 * @since 0.0.1
 */
internal fun scheduleFlush() {
    if (
        TrackingContext.batchDepth > 0 ||
        TrackingContext.scheduled ||
        TrackingContext.pendingTasks.isEmpty()
    )
        return

    TrackingContext.scheduled = true
    val token = Any()
    TrackingContext.flushToken = token
    var entered = false
    val job = try {
        schedulerScope.launch {
            entered = true
            flushTasks()
        }
    } catch (e: Throwable) {
        TrackingContext.scheduled = false
        throw e
    }

    // 作用域预取消时 launch 当场返回已取消任务，此时完成回调可能晚一拍，直接检查一次
    if (job.isCancelled) {
        TrackingContext.scheduled = false
    }

    // 正常完成时 flushTasks 已在入口复位，这里只兜住「协程体一次都没跑」的情况；
    // token 保证旧任务的迟到回调不会清掉新一轮调度
    job.invokeOnCompletion {
        if (!entered && TrackingContext.flushToken === token) {
            TrackingContext.scheduled = false
        }
    }
}

/**
 * 批量执行当前积压的任务。
 *
 * 关键设计点：
 * - 先快照再清空，执行期间新产生的任务留到下一轮处理
 * - 单个任务的异常被隔离记录，不影响同批其他任务
 *
 * @author lignting
 * @since 0.0.1
 */
private fun flushTasks() {
    TrackingContext.scheduled = false

    // 快照并清空（执行期间可能有新任务加入）
    val tasks = TrackingContext.pendingTasks.toList()
    TrackingContext.pendingTasks.clear()

    for (task in tasks) {
        try {
            task.execute()
        } catch (e: Throwable) {
            logger.error { "Error while flushing task: $e" }
        }
    }
}
