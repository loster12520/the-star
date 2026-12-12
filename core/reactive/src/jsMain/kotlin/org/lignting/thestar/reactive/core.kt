package org.lignting.thestar.reactive

/**
 * 一个空[ObserverNode]常量，简化[untrack]的调用。
 *
 * @see untrack
 * @author lignting
 * @since 0.0.1
 */
internal val emptyObserver: ObserverNode? = null

/**
 * 全局追踪上下文单例。
 *
 * 负责维护全局统一的状态管理器，用于追踪响应式图中的依赖关系和调度副作用。
 *
 * @author lignting
 * @since 0.0.1
 */
internal object TrackingContext {

    /**
     * 当前正在创建的观察者节点。
     *
     * 用于在[ObservedNode.read]被调用时，能够获取到当前的观察者节点进行保存。
     *
     * @author lignting
     * @since 0.0.1
     */
    var currentObserver: ObserverNode? = emptyObserver

    /**
     * 目前[batch]的深度计数器。
     *
     * 进入或者退出[batch]时会增加或减少该计数器，用于判断是否需要立即调度副作用。
     * [batchDepth] > 0 时积压到最外层 [batch] 结束时统一 [scheduleFlush]。
     *
     * @author lignting
     * @since 0.0.1
     */
    var batchDepth: Int = 0

    /**
     * 当前积压的待执行任务池。
     *
     * [effect]与值消费者在收到脏标记后把自己登记进来，由调度器在微任务中批量执行；
     * 调用[EffectNode.dispose]或消费者释放时会从池内移除。
     *
     * @author lignting
     * @since 0.0.1
     */
    val pendingTasks: MutableSet<PendingTask> = mutableSetOf()

    /**
     * 是否已经提交了一次 flush 微任务。
     *
     * 用来防止同一轮重复提交：置位后由[flushEffects]复位；
     * 作用域不可用导致协程体没有执行时，由[scheduleFlush]负责复位。
     *
     * @author lignting
     * @since 0.0.1
     */
    var scheduled: Boolean = false

    /**
     * 最近一次提交的 flush 标记。
     *
     * 每次[scheduleFlush]写入一个新 token；协程完成回调只有在它仍是最新一次时才允许复位
     * [scheduled]，避免已取消任务的迟到回调清掉新一轮调度。
     *
     * @author lignting
     * @since 0.0.1
     */
    var flushToken: Any? = null
}

/**
 * 在 [callback] 执行期间临时切换全局观察者。
 *
 * 关键设计点：
 * - 使用 finally 恢复原观察者，异常路径也不会污染后续依赖追踪
 * - 传入 null 表示临时关闭依赖收集，[untrack] 依赖这一语义
 *
 * @param callback 需要在指定观察者上下文中执行的逻辑
 * @return [callback] 的返回值
 * @author lignting
 * @since 0.0.1
 */
internal fun <T : Any> ObserverNode?.changeCurrentObserver(callback: () -> T): T {
    val prev = TrackingContext.currentObserver
    TrackingContext.currentObserver = this
    try {
        return callback()
    } finally {
        TrackingContext.currentObserver = prev
    }
}

/**
 * 可被调度器批量执行的待办任务。
 *
 * [EffectNode] 与消费者节点都实现该接口，调度器只依赖「执行一次」这一最小能力，
 * 不关心任务内部是副作用还是值写入。
 *
 * @author lignting
 * @since 0.0.1
 */
internal interface PendingTask {

    /** 在 flush 阶段执行一次；同一批次内被多次标记也只执行一次。 */
    fun execute()
}

/**
 * 逐个通知下游观察者，并隔离单个观察者抛出的异常。
 *
 * 关键设计点：
 * - 一个下游失败不能让其余下游漏掉脏标记，否则图会长期不一致
 * - 这里只收集、不记录：首个异常会由调用方原样重抛，若每层都记日志，
 *   深链里同一次失败会被记录 O(深度) 次；其余异常作为 suppressed 保留
 * - 观察者集合为空时直接返回，避免裸信号写入路径的空快照分配
 *
 * @param observers 下游观察者集合，内部按快照遍历
 * @return 首个异常；全部成功时为 null
 * @author lignting
 * @since 0.0.1
 */
internal fun notifyObservers(observers: Collection<ObserverNode>): Throwable? {
    if (observers.isEmpty()) return null

    var failure: Throwable? = null
    for (observer in observers.toList()) {
        try {
            observer.markDirty()
        } catch (e: Throwable) {
            if (failure == null) failure = e else failure.addSuppressed(e)
        }
    }
    return failure
}

/**
 * 响应式图中所有可以接收脏标记的节点。
 *
 * 该接口只描述“被标记为过期”这一最小能力，读写语义分别由[ObservedNode]和[WritableNode]补充。
 *
 * @author lignting
 * @since 0.0.1
 */
internal interface ReactiveNode {

    /**
     * 把节点标记为脏。
     *
     * 由上游值变更或下游重新计算触发，具体传播范围由实现决定。
     */
    fun markDirty()
}

/**
 * 可被观察的节点，拥有值、脏标记与下游观察者集合。
 *
 * [SignalNode] 与 [MemoNode] 都实现该接口；[read] 负责登记依赖，[markDirty] 负责向下游传播过期状态。
 *
 * @author lignting
 * @since 0.0.1
 */
internal interface ObservedNode<T> : ReactiveNode {

    /** 订阅当前节点值的下游观察者集合。 */
    val observers: MutableSet<ObserverNode>

    /** 节点当前缓存值；未完成首次计算时为 null。 */
    var value: T?

    /** 节点是否已过期，需要重新计算后才能读取最新值。 */
    var dirty: Boolean

    /** 节点是否正在执行计算，用于识别读取路径上的循环依赖。 */
    var computing: Boolean

    /** 下游是否已经收到当前这轮脏标记；为 false 时下一次标记会重新传播（重算失败后的重试依赖它）。 */
    var propagated: Boolean

    /** 是否正在向下游传播脏标记；传播中再次被标记说明图里成环，直接返回以保证环安全。 */
    var propagating: Boolean

    /**
     * 读取当前值，并把 [TrackingContext.currentObserver] 登记为观察者。
     *
     * 关键设计点：
     * - 读取前先用 [ensureNotComputing] 拦截计算中的重入读取，避免无限递归
     * - 读取成功后通过 [ObserverNode.subscribe] 双向登记依赖，保证 [markDirty] 能顺图传播
     *
     * @return 节点当前值
     * @throws UninitializedException 节点尚未完成初始化
     * @throws CircularDependencyException 节点正在计算时被再次读取
     */
    fun read(): T {
        ensureNotComputing()

        val observer = TrackingContext.currentObserver
        if (observer != null) {
            observer.subscribe(this)
        }
        return value ?: throw this::class.uninitializedException()
    }

    /**
     * 标记节点为脏，并把脏标记传播给所有下游观察者。
     *
     * 关键设计点：
     * - 已脏且下游收到过通知时提前返回；[propagating] 保证传播中成环时不会无限递归
     * - 上一次重算失败（[propagated] 为 false）时仍会重新传播，让失败节点有机会恢复
     * - 单个下游抛异常不会中断传播：先把其余观察者标记完，最后重抛首个异常
     */
    override fun markDirty() {
        if (dirty && (propagated || propagating)) return
        dirty = true
        propagated = false

        propagating = true
        val failure = notifyObservers(observers)
        propagating = false
        propagated = failure == null
        failure?.let { throw it }
    }

    /**
     * 执行一次受保护的节点计算。
     *
     * 关键设计点：
     * - 计算期间将 [computing] 置为 true，结束后在 finally 中复位
     * - 若节点已经在计算中，说明依赖图成环，直接抛错而不是继续递归
     *
     * @param callback 实际计算逻辑
     * @return [callback] 的计算结果
     * @throws CircularDependencyException 节点已经在计算中
     */
    fun <R> compute(callback: () -> R): R {
        ensureNotComputing()

        computing = true
        try {
            return callback()
        } finally {
            computing = false
        }
    }

    /**
     * 校验当前节点没有处于计算中。
     *
     * @throws CircularDependencyException 节点正在计算
     */
    fun ensureNotComputing() {
        if (computing) throw this::class.circularDependencyException()
    }
}

/**
 * 可写的观察节点，在[ObservedNode]基础上增加统一写入入口。
 *
 * [SignalNode] 是唯一实现者；写入时会通知下游并调度 effect。
 *
 * @author lignting
 * @since 0.0.1
 */
internal interface WritableNode<T> : ObservedNode<T> {

    /**
     * 写入新值并按需通知下游。
     *
     * 关键设计点：
     * - 先做结构相等判断，相同值不触发任何传播
     * - 值变化后先通知全部直接观察者并隔离单个失败，再调度 flush；
     *   首个异常在调度之后才抛给写入方，保证兄弟节点与调度都不会被跳过
     *
     * @param newValue 新值
     * @return 是否真的发生了变化
     */
    fun write(newValue: T): Boolean {
        if (value == newValue) return false
        value = newValue

        // 先通知完所有下游并对失败兜底，再统一调度；异常在调度之后才抛给写入方
        val failure = notifyObservers(observers)
        scheduleFlush()
        failure?.let { throw it }
        return true
    }
}

/**
 * 观察者节点的公共能力，维护自己订阅的上游集合。
 *
 * [MemoNode] 与 [EffectNode] 在每次执行时重建依赖；[ValueConsumerNode] 则按显式订阅表维护。
 *
 * @author lignting
 * @since 0.0.1
 */
internal interface ObserverNode : ReactiveNode {

    /** 当前观察者订阅的上游节点集合。 */
    val sources: MutableSet<ObservedNode<*>>

    /**
     * 记录一个上游依赖。
     *
     * @param source 被读取的上游节点
     */
    fun addSource(source: ObservedNode<*>) {
        sources.add(source)
    }

    /**
     * 双向建立依赖：自己记下上游，同时把当前观察者挂到上游的观察者集合上。
     *
     * 关键设计点：读取路径与显式订阅共用这一处实现，避免两套登记逻辑走偏；
     * 两侧都是 Set，重复订阅天然去重。
     *
     * @param source 需要订阅的上游节点
     */
    fun subscribe(source: ObservedNode<*>) {
        addSource(source)
        source.observers.add(this)
    }

    /**
     * 断开当前观察者与所有上游节点的关系。
     */
    fun cleanupSources() {
        for (source in sources) {
            source.observers.remove(this)
        }
        sources.clear()
    }

    /**
     * 在清理旧依赖的前提下执行一次依赖重建。
     *
     * 关键设计点：
     * - 执行前清空 [sources]，执行中读取到的新依赖会重新写入
     * - 正常结束后只移除不再被订阅的旧依赖
     * - 执行抛异常时回滚到旧依赖集合，避免半成品依赖图
     *
     * @param callback 需要重建依赖的执行逻辑
     * @return [callback] 的返回值
     */
    fun <T> cleanupSourcesSafety(callback: () -> T): T {
        val oldSources = sources.toSet()
        sources.clear()

        try {
            val result = callback()
            for (oldSource in oldSources) {
                if (oldSource !in sources) {
                    oldSource.observers.remove(this)
                }
            }
            return result
        } catch (e: Throwable) {
            val newSources = sources.toSet()
            sources.clear()
            sources.addAll(oldSources)
            for (newSource in newSources) {
                if (newSource !in oldSources) {
                    newSource.observers.remove(this)
                }
            }
            throw e
        }
    }
}

/**
 * [ObservedNode] 的基础实现，统一持有观察者集合、脏标记与计算标记。
 *
 * @author lignting
 * @since 0.0.1
 */
internal abstract class BasicObservedNode<T> : ObservedNode<T> {

    /** 订阅当前节点值的下游观察者集合。 */
    override val observers: MutableSet<ObserverNode> = mutableSetOf()

    /** 当前节点是否已过期，需要重新计算才能读取最新值。 */
    override var dirty: Boolean = false

    /** 当前节点是否正在执行[ObservedNode.compute]，用于循环依赖检测。 */
    override var computing: Boolean = false

    /** 下游是否已经收到当前这轮脏标记；初始无待传播状态，视为已通知。 */
    override var propagated: Boolean = true

    /** 是否正在向下游传播脏标记；用于传播成环时提前返回。 */
    override var propagating: Boolean = false
}

/**
 * [ObserverNode] 的基础实现，统一持有上游依赖集合。
 *
 * @author lignting
 * @since 0.0.1
 */
internal abstract class BasicObserverNode : ObserverNode {

    /** 当前观察者订阅的上游节点集合。 */
    override val sources: MutableSet<ObservedNode<*>> = mutableSetOf()
}

/**
 * 可写信号节点，是响应式图中的值源头。
 *
 * 只保存值与观察者关系，不参与计算；写入由[WritableNode.write]统一处理。
 *
 * @param initialValue 初始值
 * @author lignting
 * @since 0.0.1
 */
internal class SignalNode<T>(
    initialValue: T
) : BasicObservedNode<T>(), WritableNode<T> {

    /** 当前信号值；读取时会由[ObservedNode.read]登记观察者。 */
    override var value: T? = initialValue
}

/**
 * 派生节点，用纯函数从上游响应式值计算并缓存结果。
 *
 * 默认惰性求值；[eager] 为 true 时会在构造和上游变更时立即重算。
 *
 * @param eager 是否在上游变更时立即重算
 * @param callback 纯计算函数，内部读取的响应式值会被自动追踪
 * @author lignting
 * @since 0.0.1
 */
internal class MemoNode<T>(
    private val eager: Boolean = false,
    private val callback: () -> T,
) : BasicObservedNode<T>(), ObserverNode, Disposable {

    /** 当前节点订阅的上游集合，由[cleanupSourcesSafety]维护。 */
    override val sources: MutableSet<ObservedNode<*>> = mutableSetOf()

    /** 最近一次成功计算得到的缓存值。 */
    override var value: T? = null

    /** 是否已完成首次计算，未初始化读取会抛[UninitializedException]。 */
    private var initialized: Boolean = false

    init {
        // 如果是eager模式，则立刻更新一下值
        if (eager) {
            recompute()
        }
    }

    /**
     * 标记节点为脏，并按 eager 模式决定是否立即重算。
     *
     * 关键设计点：
     * - eager 且已初始化时同步重算，值没变就不再向下游传播
     * - 重算抛异常时保持[ObservedNode.dirty]并清掉[ObservedNode.propagated]，
     *   下一次上游写入会重新触发重算，避免失败节点把整棵子树永久晾在旧值
     * - 重算成功后若值有变化，下游通知同样隔离单个失败
     */
    override fun markDirty() {
        if (dirty && (propagated || propagating)) return
        if (eager && initialized) {
            val unchanged = try {
                recompute()
            } catch (e: Throwable) {
                // 保持脏并把「已通知」清掉：修复上游后再写入即可重试
                dirty = true
                propagated = false
                throw e
            }
            if (!unchanged) {
                propagated = false
                propagating = true
                val failure = notifyObservers(observers)
                propagating = false
                propagated = failure == null
                failure?.let { throw it }
            } else {
                propagated = true
            }
        } else {
            super.markDirty()
        }
    }

    /**
     * 读取缓存值；未初始化或已过期时先重算。
     *
     * 关键设计点：实际读取交给[ObservedNode.read]，由它在返回前再次校验计算状态
     * 并登记当前观察者；重算失败时清掉[ObservedNode.propagated]，
     * 让下一次上游写入能重新传播，而不是让下游一直等不到通知。
     *
     * @return 当前派生值
     */
    override fun read(): T {
        if (dirty || !initialized) {
            try {
                recompute()
            } catch (e: Throwable) {
                propagated = false
                throw e
            }
        }
        return super.read()
    }

    /**
     * 重新执行[callback]并刷新缓存。
     *
     * 关键设计点：
     * - 通过[ObservedNode.compute]标记计算状态，重入读取会被识别为循环依赖
     * - 依赖登记通过[cleanupSourcesSafety]原子更新，异常时回滚
     * - 返回值表示新旧值是否结构相等，供 eager 模式裁剪下游传播
     *
     * @return 新旧值是否相等
     */
    private fun recompute(): Boolean =
        compute {
            cleanupSourcesSafety {
                changeCurrentObserver {
                    val newValue = callback()
                    val compare = value?.equals(newValue) ?: false
                    value = newValue
                    compare
                }.also {
                    initialized = true
                    dirty = false
                    propagated = true
                }
            }
        }

    /**
     * 断开上游依赖并清空下游观察者，释放该派生节点。
     */
    override fun dispose() {
        cleanupSources()
        observers.clear()
    }
}

/**
 * 副作用节点，只订阅上游而不被下游订阅。
 *
 * 脏标记时进入[TrackingContext.pendingTasks]，由调度器在微任务中批量执行。
 *
 * @param callback 副作用逻辑，内部读取的响应式值会被自动追踪
 * @author lignting
 * @since 0.0.1
 */
internal class EffectNode(
    private val callback: () -> Unit
) : BasicObserverNode(), ObserverNode, PendingTask, Disposable {

    /** 是否已释放；释放后不再响应脏标记与调度。 */
    private var disposed: Boolean = false

    /**
     * 标记脏并进入待执行集合。
     *
     * 关键设计点：只登记、不执行，真正的执行时机交给[scheduleFlush]。
     */
    override fun markDirty() {
        if (disposed) return
        TrackingContext.pendingTasks.add(this)
        scheduleFlush()
    }

    /**
     * 在追踪上下文中执行一次副作用。
     *
     * 关键设计点：依赖通过[cleanupSourcesSafety]重建，异常时保留旧依赖。
     */
    override fun execute() {
        if (disposed) return
        cleanupSourcesSafety {
            changeCurrentObserver(callback)
        }
    }

    /**
     * 释放节点，清理上游依赖、待执行状态与下游关系。
     */
    override fun dispose() {
        if (disposed) return
        disposed = true
        cleanupSources()
        TrackingContext.pendingTasks.remove(this)
    }
}

/**
 * 值消费者节点：订阅一组上游值，变更时计算并写入一次结果。
 *
 * 与[EffectNode]的区别是依赖来源：这里不靠执行时追踪，而是由调用方显式给出订阅列表，
 * 因此[compute]中读到未列出的值不会意外建立依赖。
 *
 * 关键设计点：
 * - 初始执行由[consume]同步完成，保证绑定后立即可见
 * - 之后只登记不执行，交给[scheduleFlush]在微任务中批量处理
 * - 执行异常不清空订阅：调度器记录错误后，后续上游变更仍能再次触发
 *
 * @param compute 把上游当前值换算成一次写入所需的数据
 * @param write 实际写入动作，由宿主注入
 * @author lignting
 * @since 0.0.1
 */
internal class ValueConsumerNode<T : Any>(
    private val compute: () -> T,
    private val write: (T) -> Unit,
) : BasicObserverNode(), PendingTask, Disposable {

    /** 是否已释放；释放后不再响应脏标记与调度。 */
    private var disposed: Boolean = false

    /** 是否正在执行计算与写入；用于识别写入回写订阅源造成的自反馈。 */
    private var executing: Boolean = false

    /** 上一次成功写入的结果，用于跳过输出未变化的重复写入。 */
    private var lastValue: T? = null

    /** [lastValue] 是否有效；首次执行时即使结果与默认值相同也必须写入。 */
    private var hasValue: Boolean = false

    /**
     * 标记脏并进入待执行集合。
     *
     * 关键设计点：
     * - 待执行集合是 Set，同一批次内多次标记只会留下一个任务，因此一批上游写入只产生一次下游写入
     * - 执行期间再次被标记说明写入回调改了本消费者订阅的源；忽略这次自反馈并告警，
     *   否则会在微任务队列里无限循环
     */
    override fun markDirty() {
        if (disposed) return
        if (executing) {
            logger.warn { "ValueConsumer write mutated its own source; self-feedback ignored" }
            return
        }
        TrackingContext.pendingTasks.add(this)
        scheduleFlush()
    }

    /**
     * 执行一次「计算 + 写入」。
     *
     * 关键设计点：
     * - 计算在非追踪上下文中执行，读到未列在订阅表里的值不会变成依赖
     * - 输出与上次成功写入相同时跳过写入，避免「输入变但结果没变」时的冗余宿主写
     * - 写入失败时不更新缓存，下一次触发仍会重试同一个结果
     */
    override fun execute() {
        if (disposed || executing) return
        executing = true
        try {
            val next = emptyObserver.changeCurrentObserver(compute)
            if (hasValue && lastValue == next) return
            write(next)
            lastValue = next
            hasValue = true
        } finally {
            executing = false
        }
    }

    /**
     * 订阅一组值。
     *
     * 关键设计点：
     * - 只有 `Signal` / `Memo` 这类可观察实现带节点，常量实现没有节点、直接跳过；
     *   自定义 [Value] 实现不会被订阅，需要响应变化时请用 signal/memo 包装
     * - 重复传入同一个值只会挂一次观察者
     *
     * @param values 需要订阅的值
     */
    fun subscribe(values: List<Value<*>>) {
        for (value in values) {
            if (value !is Basic<*>) continue
            subscribe(value.basicNode)
        }
    }

    /**
     * 释放节点，清理订阅与待执行状态。
     */
    override fun dispose() {
        if (disposed) return
        disposed = true
        cleanupSources()
        TrackingContext.pendingTasks.remove(this)
    }
}
