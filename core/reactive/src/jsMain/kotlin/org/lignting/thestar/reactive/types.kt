package org.lignting.thestar.reactive

import kotlin.reflect.KProperty

/**
 * 可释放资源的统一接口。
 *
 * [Signal]、[Memo]、[Effect]、[ValueConsumer] 都实现该接口，[dispose] 必须幂等。
 *
 * @author lignting
 * @since 0.0.1
 */
interface Disposable {

    /** 释放当前对象持有的依赖、观察者与调度状态。 */
    fun dispose()
}

/**
 * 可读取的值。
 *
 * 它是「常量值类型」与「响应式值」的共同抽象：样式等上层模块可以用同一类型的属性
 * 同时接受编译期常量与运行期信号，再按静态类型分流。
 *
 * 关键设计点：
 * - 协变声明：`Value<String>` 可以作为 `Value<Any>` 传给只读消费者
 * - 只承诺「能读到当前值」；能被订阅的是 [Signal] 与 [Memo]，
 *   自定义实现只会被当作常量读取，需要响应变化时用 signal / memo 包装
 *
 * @author lignting
 * @since 0.0.1
 */
interface Value<out T : Any> {

    /** 当前值；响应式实现会在计算过程中读取时自动登记依赖。 */
    val value: T
}

/**
 * 只读响应式值的公共门面。
 *
 * 关键设计点：把 Kotlin 属性委托协议与底层节点解耦，调用方既可以写 `value`，
 * 也可以通过 `by` 当作普通属性读取；同时作为[Value]的实现接入统一的值抽象。
 *
 * @author lignting
 * @since 0.0.1
 */
internal interface Observables<T : Any> : Value<T>, Disposable {

    /** 当前值；在[MemoNode]/[EffectNode]的计算过程中读取会自动登记依赖。 */
    override val value: T

    /**
     * 属性委托的读取入口，等价于直接访问[value]。
     *
     * @param thisRef 属性所在对象
     * @param property 被委托的属性元信息
     * @return 当前值
     */
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = value
}

/**
 * 可写响应式值的公共门面。
 *
 * 在只读门面基础上补充属性委托的写入入口。
 *
 * @author lignting
 * @since 0.0.1
 */
internal interface Writable<T : Any> : Observables<T> {

    /** 可读写当前值；写入会触发依赖传播与 effect 调度。 */
    override var value: T

    /**
     * 属性委托的写入入口，等价于给[value]赋值。
     *
     * @param thisRef 属性所在对象
     * @param property 被委托的属性元信息
     * @param value 新值
     */
    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        this.value = value
    }
}

/**
 * 响应式门面的公共基类，负责把读写请求委托给底层节点。
 *
 * @property basicNode 底层节点，负责真正的值存储与依赖追踪
 * @author lignting
 * @since 0.0.1
 */
abstract class Basic<T : Any> internal constructor(
    internal val basicNode: ObservedNode<T>
) : Observables<T> {

    /** 读取底层节点当前值；是否需要重算由节点自身决定。 */
    override val value: T
        get() = basicNode.read()

    /**
     * 断开底层节点与上下游的所有关系。
     *
     * 关键设计点：先双向解绑观察者关系，再交给节点自身清理内部状态
     * （如[MemoNode]的上游订阅、[EffectNode]的待执行状态）。
     */
    override fun dispose() {
        basicNode.observers.toList().forEach { observer ->
            observer.sources.remove(basicNode)
        }
        basicNode.observers.clear()

        if (basicNode is Disposable) {
            basicNode.dispose()
        }
    }
}

/**
 * 可写信号门面，是响应式图中的可变源。
 *
 * 构造器为 internal，外部统一通过[signal]工厂创建。
 *
 * @property node 底层信号节点，保存当前值与观察者集合
 * @author lignting
 * @since 0.0.1
 */
class Signal<T : Any> internal constructor(
    internal val node: SignalNode<T>
) : Basic<T>(node), Writable<T> {

    /** 读写信号当前值；读取登记依赖，写入走[SignalNode.write]。 */
    override var value: T
        get() = node.read()
        set(newValue) {
            node.write(newValue)
        }
}

/**
 * 派生值门面，对应惰性或 eager 的[MemoNode]。
 *
 * @param node 底层派生节点
 * @author lignting
 * @since 0.0.1
 */
class Memo<T : Any> internal constructor(
    node: MemoNode<T>
) : Basic<T>(node), Observables<T>

/**
 * 副作用句柄，用于停止[effect]创建的订阅。
 *
 * @param node 底层副作用节点
 * @author lignting
 * @since 0.0.1
 */
class Effect internal constructor(
    private val node: EffectNode
) : Disposable {

    /** 停止监听并清理依赖与待执行状态。 */
    override fun dispose() {
        node.dispose()
    }
}

/**
 * 值消费者句柄，由[consume]创建。
 *
 * 订阅与写入逻辑全部在内部节点，句柄只负责释放，避免把图内部状态暴露给调用方。
 *
 * @param node 底层消费者节点
 * @author lignting
 * @since 0.0.1
 */
class ValueConsumer<T : Any> internal constructor(
    private val node: ValueConsumerNode<T>,
) : Disposable {

    /** 停止订阅，并丢弃尚未执行的写入。 */
    override fun dispose() {
        node.dispose()
    }
}
