# API · types.kt

> **来源**：`core/reactive/src/jsMain/kotlin/org/lignting/thestar/reactive/types.kt` 的 KDoc 提取。
> 本文件是人工摘录，**改源码注释时必须同步本文件**；条目不得新增源码里没有的结论。
> [返回 API 速览](../api.md) · [原理剖析](../architecture.md) · [快速上手](../guide.md)

公开门面层：值抽象、属性委托、释放与基类复用，图算法一律在 [core.md](core.md) 的节点里。

---

<a id="t-disposable"></a>
### `interface Disposable`

**公开** · 接口

可释放资源的统一接口。

[Signal](#t-signal)、[Memo](#t-memo)、[Effect](#t-effect)、[ValueConsumer](#t-valueconsumer) 都实现该接口，
[dispose](#m-disposable-dispose) 必须幂等。

| 标签 | 内容 |
|---|---|
| `@author lignting` | |
| `@since` | 0.0.1 |

<a id="m-disposable-dispose"></a>
#### `Disposable.dispose()`

释放当前对象持有的依赖、观察者与调度状态。

---

<a id="t-value"></a>
### `interface Value<out T : Any>`

**公开** · 接口

可读取的值。

它是「常量值类型」与「响应式值」的共同抽象：样式等上层模块可以用同一类型的属性同时接受
编译期常量与运行期信号，再按静态类型分流。

- **关键设计点**：
  - 协变声明：`Value<String>` 可以作为 `Value<Any>` 传给只读消费者；
  - 只承诺「能读到当前值」；能被订阅的是 [Signal](#t-signal) 与 [Memo](#t-memo)，
    自定义实现只会被当作常量读取，需要响应变化时用 signal / memo 包装。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-value-value"></a>
#### `Value.value: T`

当前值；响应式实现会在计算过程中读取时自动登记依赖。

---

<a id="t-observables"></a>
### `interface Observables<T : Any> : Value<T>, Disposable`

**internal** · 接口

只读响应式值的公共门面。

- **关键设计点**：把 Kotlin 属性委托协议与底层节点解耦，调用方既可以写 [value](#m-observables-value)，
  也可以通过 `by` 当作普通属性读取；同时作为 [Value](#t-value) 的实现接入统一的值抽象。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-observables-value"></a>
#### `Observables.value: T`

当前值；在 [MemoNode](core.md#t-memonode)/[EffectNode](core.md#t-effectnode) 的计算过程中读取会自动登记依赖。

<a id="m-observables-getvalue"></a>
#### `Observables.getValue(thisRef: Any?, property: KProperty<*>): T`

属性委托的读取入口，等价于直接访问 [value](#m-observables-value)。

| 标签 | 内容 |
|---|---|
| `@param thisRef` | 属性所在对象 |
| `@param property` | 被委托的属性元信息 |
| `@return` | 当前值 |

---

<a id="t-writable"></a>
### `interface Writable<T : Any> : Observables<T>`

**internal** · 接口

可写响应式值的公共门面。在只读门面基础上补充属性委托的写入入口。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-writable-value"></a>
#### `Writable.value: T`

可读写当前值；写入会触发依赖传播与 effect 调度。

<a id="m-writable-setvalue"></a>
#### `Writable.setValue(thisRef: Any?, property: KProperty<*>, value: T)`

属性委托的写入入口，等价于给 [value](#m-writable-value) 赋值。

| 标签 | 内容 |
|---|---|
| `@param thisRef` | 属性所在对象 |
| `@param property` | 被委托的属性元信息 |
| `@param value` | 新值 |

---

<a id="t-basic"></a>
### `abstract class Basic<T : Any> : Observables<T>`

**公开** · 抽象类

响应式门面的公共基类，负责把读写请求委托给底层节点。

- **关键设计点**：构造器为 `internal`，子类只提供节点；[dispose](#m-basic-dispose) 先双向解绑观察者关系，
  再交给节点自身清理内部状态（如 [MemoNode](core.md#t-memonode) 的上游订阅、
  [EffectNode](core.md#t-effectnode) 的待执行状态）。

| 标签 | 内容 |
|---|---|
| `@property basicNode` | 底层节点，负责真正的值存储与依赖追踪 |
| `@since` | 0.0.1 |

<a id="m-basic-value"></a>
#### `Basic.value: T`

读取底层节点当前值；是否需要重算由节点自身决定。

<a id="m-basic-dispose"></a>
#### `Basic.dispose()`

断开底层节点与上下游的所有关系。

---

<a id="t-signal"></a>
### `class Signal<T : Any> : Basic<T>, Writable<T>`

**公开** · 类

可写信号门面，是响应式图中的可变源。构造器为 `internal`，外部统一通过 [signal](index.md#f-signal) 工厂创建。

| 标签 | 内容 |
|---|---|
| `@property node` | 底层信号节点，保存当前值与观察者集合 |
| `@since` | 0.0.1 |

<a id="m-signal-value"></a>
#### `Signal.value: T`

读写信号当前值；读取登记依赖，写入走 [SignalNode.write](core.md#m-writablenode-write)。

---

<a id="t-memo"></a>
### `class Memo<T : Any> : Basic<T>, Observables<T>`

**公开** · 类

派生值门面，对应惰性或 eager 的 [MemoNode](core.md#t-memonode)。

| 标签 | 内容 |
|---|---|
| `@param node` | 底层派生节点 |
| `@since` | 0.0.1 |

> 只读：没有 `value` 的 setter。释放用继承自 [Basic](#m-basic-dispose) 的 `dispose()`。

---

<a id="t-effect"></a>
### `class Effect : Disposable`

**公开** · 类

副作用句柄，用于停止 [effect](index.md#f-effect) 创建的订阅。

| 标签 | 内容 |
|---|---|
| `@param node` | 底层副作用节点 |
| `@since` | 0.0.1 |

<a id="m-effect-dispose"></a>
#### `Effect.dispose()`

停止监听并清理依赖与待执行状态。

---

<a id="t-valueconsumer"></a>
### `class ValueConsumer<T : Any> : Disposable`

**公开** · 类

值消费者句柄，由 [consume](index.md#f-consume) 创建。

订阅与写入逻辑全部在内部节点，句柄只负责释放，避免把图内部状态暴露给调用方。

| 标签 | 内容 |
|---|---|
| `@param node` | 底层消费者节点 |
| `@since` | 0.0.1 |

<a id="m-valueconsumer-dispose"></a>
#### `ValueConsumer.dispose()`

停止订阅，并丢弃尚未执行的写入。

---

## 本文件符号

| 符号 | 可见性 | 锚点 |
|---|---|---|
| `Disposable` | public | [t-disposable](#t-disposable) |
| `Value` | public | [t-value](#t-value) |
| `Observables` | internal | [t-observables](#t-observables) |
| `Writable` | internal | [t-writable](#t-writable) |
| `Basic` | public | [t-basic](#t-basic) |
| `Signal` | public | [t-signal](#t-signal) |
| `Memo` | public | [t-memo](#t-memo) |
| `Effect` | public | [t-effect](#t-effect) |
| `ValueConsumer` | public | [t-valueconsumer](#t-valueconsumer) |
