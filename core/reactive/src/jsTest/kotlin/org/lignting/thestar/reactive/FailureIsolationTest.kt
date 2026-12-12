package org.lignting.thestar.reactive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 失败隔离与调度恢复测试。
 *
 * 覆盖范围：
 * - 单个下游的重算异常不阻断兄弟节点的脏标记
 * - 调度作用域不可用时 `scheduled` 复位，后续写入仍能调度
 */
class FailureIsolationTest {

    // ========================================================================
    // 脏标记传播
    // ========================================================================

    @Test
    fun `a failing observer does not block siblings from being marked dirty`() = runTest {
        resetSchedulerScope(this)
        val count = signal(1)
        val boom = memo(eager = true) {
            if (count.value == 2) throw IllegalStateException("boom")
            count.value * 10
        }
        val side = memo(eager = true) { count.value * 100 }

        // 首个异常仍抛给写入方，但其余下游必须已经被标记
        val failure = assertFailsWith<IllegalStateException> { count.value = 2 }
        assertEquals("boom", failure.message)

        assertEquals(200, side.value)
        assertTrue(boom.basicNode.dirty)
        boom.dispose()
        side.dispose()
        count.dispose()
    }

    // ========================================================================
    // 调度恢复
    // ========================================================================

    @Test
    fun `scheduled flag is reset when the scheduler scope is cancelled`() = runTest {
        val deadScope = CoroutineScope(Job().apply { cancel() })
        resetSchedulerScope(deadScope)
        val count = signal(0)
        var runs = 0
        val handle = effect {
            count.value
            runs++
        }
        assertEquals(1, runs)

        // 作用域已取消，flush 不会执行；此时必须复位，否则后续写入永远调度不了
        count.value = 1
        assertFalse(TrackingContext.scheduled)

        // 换回可用作用域后，后续写入仍能调度
        schedulerScope = this
        count.value = 2
        runCurrent()
        assertEquals(2, runs)

        handle.dispose()
        count.dispose()
    }
}
