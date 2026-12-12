package org.lignting.thestar.reactive

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 值消费者测试。
 *
 * 覆盖范围：
 * - 同一个消费者类型承载「切类名」与「写变量」两种假消费者
 * - 初始同步执行、微任务批量合并、显式订阅边界
 * - 输出未变化时跳过写入、写回订阅源的自反馈保护
 * - 释放语义（含幂等）、常量实现、重复订阅、执行异常后的订阅存活
 */
class ValueConsumerTest {

    // ========================================================================
    // 两种假消费者：切类名 / 写变量
    // ========================================================================

    @Test
    fun `class-switching consumer writes once per microtask flush`() = runTest {
        resetSchedulerScope(this)
        val size = signal(Size.SMALL)
        val applied = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(size),
            compute = { if (size.value == Size.SMALL) "size-small" else "size-large" },
            write = { applied.add(it) },
        )

        assertEquals(listOf("size-small"), applied)

        size.value = Size.LARGE
        runCurrent()

        assertEquals(listOf("size-small", "size-large"), applied)
        consumer.dispose()
    }

    @Test
    fun `variable-writing consumer writes once per microtask flush`() = runTest {
        resetSchedulerScope(this)
        val width = signal(4)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(width),
            compute = { "--width: ${width.value}px" },
            write = { writes.add(it) },
        )

        assertEquals(listOf("--width: 4px"), writes)

        width.value = 8
        runCurrent()

        assertEquals(listOf("--width: 4px", "--width: 8px"), writes)
        consumer.dispose()
    }

    // ========================================================================
    // 订阅与调度
    // ========================================================================

    @Test
    fun `multiple writes in one batch produce a single write`() = runTest {
        resetSchedulerScope(this)
        val width = signal(4)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(width),
            compute = { "${width.value}px" },
            write = { writes.add(it) },
        )

        batch {
            width.value = 5
            width.value = 6
        }
        runCurrent()

        assertEquals(listOf("4px", "6px"), writes)
        consumer.dispose()
    }

    @Test
    fun `values read inside compute but not listed are not tracked`() = runTest {
        resetSchedulerScope(this)
        val tracked = signal(1)
        val untracked = signal(10)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(tracked),
            compute = { "${tracked.value + untracked.value}" },
            write = { writes.add(it) },
        )

        untracked.value = 20
        runCurrent()
        assertEquals(listOf("11"), writes)

        tracked.value = 2
        runCurrent()
        assertEquals(listOf("11", "22"), writes)
        consumer.dispose()
    }

    @Test
    fun `duplicate sources subscribe the node only once`() = runTest {
        resetSchedulerScope(this)
        val width = signal(1)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(width, width),
            compute = { "${width.value}px" },
            write = { writes.add(it) },
        )

        assertEquals(1, width.node.observers.size)

        width.value = 2
        runCurrent()

        assertEquals(listOf("1px", "2px"), writes)
        consumer.dispose()
    }

    // ========================================================================
    // 常量、释放与异常
    // ========================================================================

    @Test
    fun `identical output is not written twice`() = runTest {
        resetSchedulerScope(this)
        val size = signal(Size.SMALL)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(size),
            compute = { "size-small" },
            write = { writes.add(it) },
        )

        assertEquals(listOf("size-small"), writes)

        size.value = Size.LARGE
        runCurrent()

        assertEquals(listOf("size-small"), writes)
        consumer.dispose()
    }

    @Test
    fun `writing back to a subscribed source does not loop`() = runTest {
        resetSchedulerScope(this)
        val width = signal(1)
        var writes = 0
        val consumer = consume(
            sources = listOf(width),
            compute = { width.value + 1 },
            write = { value ->
                writes++
                width.value = value
            },
        )

        runCurrent()

        assertEquals(1, writes)
        consumer.dispose()
    }

    @Test
    fun `dispose is idempotent`() = runTest {
        resetSchedulerScope(this)
        val width = signal(1)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(width),
            compute = { "${width.value}px" },
            write = { writes.add(it) },
        )

        consumer.dispose()
        consumer.dispose()
        width.value = 2
        runCurrent()

        assertEquals(listOf("1px"), writes)
    }

    @Test
    fun `constant-only sources write once and never reschedule`() = runTest {
        resetSchedulerScope(this)
        val length = FixedLength(4)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(length),
            compute = { "${length.value}px" },
            write = { writes.add(it) },
        )

        assertEquals(listOf("4px"), writes)
        assertFalse(TrackingContext.scheduled)
        consumer.dispose()
    }

    @Test
    fun `dispose stops subscription and pending writes`() = runTest {
        resetSchedulerScope(this)
        val width = signal(4)
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(width),
            compute = { "${width.value}px" },
            write = { writes.add(it) },
        )

        consumer.dispose()
        width.value = 9
        runCurrent()

        assertEquals(listOf("4px"), writes)
        assertTrue(width.node.observers.isEmpty())
    }

    @Test
    fun `initial compute failure leaves no subscription`() = runTest {
        resetSchedulerScope(this)
        val width = signal(1)

        val failure = assertFailsWith<IllegalStateException> {
            consume(
                sources = listOf(width),
                compute = { throw IllegalStateException("boom") },
                write = { },
            )
        }

        assertEquals("boom", failure.message)
        assertTrue(width.node.observers.isEmpty())
    }

    @Test
    fun `a failing flush keeps the subscription alive`() = runTest {
        resetSchedulerScope(this)
        val width = signal(4)
        var shouldFail = false
        val writes = mutableListOf<String>()
        val consumer = consume(
            sources = listOf(width),
            compute = { if (shouldFail) throw IllegalStateException("boom") else "${width.value}px" },
            write = { writes.add(it) },
        )

        shouldFail = true
        width.value = 5
        runCurrent()
        assertEquals(listOf("4px"), writes)

        shouldFail = false
        width.value = 6
        runCurrent()
        assertEquals(listOf("4px", "6px"), writes)
        consumer.dispose()
    }
}

/** 假消费者使用的可枚举值。 */
private enum class Size {
    SMALL,
    LARGE,
}

/** 模拟编译期常量：自身实现[Value]，没有底层节点。 */
private class FixedLength(private val px: Int) : Value<Int> {

    /** 常量值，构造后不再变化。 */
    override val value: Int
        get() = px
}
