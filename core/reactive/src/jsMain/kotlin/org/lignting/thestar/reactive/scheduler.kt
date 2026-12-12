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
 * 避免前一个用例遗留的待执行 effect / batch 深度污染后续用例。
 *
 * 调用示例（在 `runTest` 中）：
 * ```kotlin
 * @Test
 * fun test() = runTest {
 *     resetSchedulerScope(this)  // this 即 TestScope
 *     // ... 测试逻辑，runCurrent() 将正确驱动 effect flush
 * }
 * ```
 *
 * @param scope 用于执行 effect flush 的协程作用域
 * @author lignting
 * @since 0.0.1
 */
internal fun resetSchedulerScope(scope: CoroutineScope) {
    schedulerScope = scope
    // 重置全局状态，防止前一个测试留下的脏状态污染当前测试
    TrackingContext.scheduled = false
    TrackingContext.batchDepth = 0
    TrackingContext.pendingTasks.clear()
}

/**
 * 按需调度一次 flush。
 *
 * 关键设计点：
 * - batch 深度大于 0 时直接返回，把 flush 推迟到最外层 batch 结束
 * - [TrackingContext.scheduled] 防止同一轮重复提交协程任务
 * - 没有待执行任务时不创建协程，避免空转
 * - 作用域已取消或启动失败时复位[scheduled]：协程体不会执行，
 *   不复位会让后续写入永远无法再调度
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
    try {
        val job = schedulerScope.launch {
            flushEffects()
        }
        if (job.isCancelled) {
            // 作用域已取消时 launch 返回一个已取消的任务，协程体不会执行
            TrackingContext.scheduled = false
        }
    } catch (e: Throwable) {
        TrackingContext.scheduled = false
        logger.error(e) { "Error while scheduling flush" }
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
private fun flushEffects() {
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
