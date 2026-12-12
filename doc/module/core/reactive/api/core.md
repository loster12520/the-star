# API · core.kt

> **来源**：`core/reactive/src/jsMain/kotlin/org/lignting/thestar/reactive/core.kt` 的 KDoc 提取。
> 本文件是人工摘录，**改源码注释时必须同步本文件**；条目不得新增源码里没有的结论。
> [返回 API 速览](../api.md) · [原理剖析](../architecture.md) · [快速上手](../guide.md)

响应式图的核心实现：全局追踪上下文、三层节点接口、待办任务抽象、两个基类、三个具体节点
与一个值消费者节点。
本文件里的符号**全部是 `internal`**，应用代码不直接接触；原理说明见
[architecture.md 第 2–9 节](../architecture.md)。

---

<a id="p-emptyobserver"></a>
### `val emptyObserver: ObserverNode? = null`

**internal** · 顶层属性

一个空 [ObserverNode](#t-observernode) 常量，简化 [untrack](index.md#f-untrack) 的调用。

| 标签 | 内容 |
|---|---|
| `@see` | [untrack](index.md#f-untrack) |
| `@since` | 0.0.1 |

---

<a id="t-trackingcontext"></a>
### `object TrackingContext`

**internal** · 单例对象

全局追踪上下文单例。负责维护全局统一的状态管理器，用于追踪响应式图中的依赖关系和调度副作用。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-trackingcontext-currentobserver"></a>
#### `TrackingContext.currentObserver: ObserverNode?`

当前正在创建的观察者节点。用于在 [ObservedNode.read](#m-observednode-read) 被调用时，
能够获取到当前的观察者节点进行保存。默认值为 [emptyObserver](#p-emptyobserver)。

<a id="m-trackingcontext-batchdepth"></a>
#### `TrackingContext.batchDepth: Int`

目前 [batch](index.md#f-batch) 的深度计数器。进入或者退出 `batch` 时会增加或减少该计数器，
用于判断是否需要立即调度副作用。`batchDepth > 0` 时积压到最外层 `batch` 结束时统一
[scheduleFlush](scheduler.md#f-scheduleflush)。

<a id="m-trackingcontext-pendingtasks"></a>
#### `TrackingContext.pendingTasks: MutableSet<PendingTask>`

当前积压的待执行任务池。[effect](index.md#f-effect) 与值消费者在收到脏标记后把自己登记进来，
由调度器在微任务中批量执行；调用 [EffectNode.dispose](#m-effectnode-dispose) 或消费者释放时会从池内移除。

<a id="m-trackingcontext-scheduled"></a>
#### `TrackingContext.scheduled: Boolean`

是否已经提交了一次 flush 微任务。

用来防止同一轮重复提交：置位后由 [flushTasks](scheduler.md#f-flushtasks) 复位；
作用域不可用导致协程体没有执行时，由 [scheduleFlush](scheduler.md#f-scheduleflush) 负责复位。

<a id="m-trackingcontext-flushtoken"></a>
#### `TrackingContext.flushToken: Any?`

最近一次提交的 flush 标记。

每次 [scheduleFlush](scheduler.md#f-scheduleflush) 写入一个新 token；协程完成回调只有在它仍是最新一次时
才允许复位 [scheduled](#m-trackingcontext-scheduled)，避免已取消任务的迟到回调清掉新一轮调度。

---

<a id="f-changecurrentobserver"></a>
### `ObserverNode?.changeCurrentObserver(callback: () -> T): T`

**internal** · 扩展函数

在 `callback` 执行期间临时切换全局观察者。

- **关键设计点**：
  - 使用 `finally` 恢复原观察者，异常路径也不会污染后续依赖追踪；
  - 传入 `null` 表示临时关闭依赖收集，[untrack](index.md#f-untrack) 依赖这一语义。

| 标签 | 内容 |
|---|---|
| `@param callback` | 需要在指定观察者上下文中执行的逻辑 |
| `@return` | `callback` 的返回值 |
| `@since` | 0.0.1 |

---

<a id="t-pendingtask"></a>
### `interface PendingTask`

**internal** · 接口

可被调度器批量执行的待办任务。

[EffectNode](#t-effectnode) 与消费者节点都实现该接口，调度器只依赖「执行一次」这一最小能力，
不关心任务内部是副作用还是值写入。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-pendingtask-execute"></a>
#### `PendingTask.execute()`

在 flush 阶段执行一次；同一批次内被多次标记也只执行一次。

---

<a id="f-notifyobservers"></a>
### `notifyObservers(observers: Collection<ObserverNode>): Throwable?`

**internal** · 函数

逐个通知下游观察者，并隔离单个观察者抛出的异常。

- **关键设计点**：
  - 一个下游失败不能让其余下游漏掉脏标记，否则图会长期不一致；
  - 这里只收集、不记录：首个异常会由调用方原样重抛，若每层都记日志，深链里同一次失败会被记录 O(深度) 次；
    其余异常作为 suppressed 保留；
  - 观察者集合为空时直接返回，避免裸信号写入路径的空快照分配。

| 标签 | 内容 |
|---|---|
| `@param observers` | 下游观察者集合，内部按快照遍历 |
| `@return` | 首个异常；全部成功时为 `null` |
| `@since` | 0.0.1 |

---

<a id="t-reactivenode"></a>
### `interface ReactiveNode`

**internal** · 接口

响应式图中所有可以接收脏标记的节点。该接口只描述「被标记为过期」这一最小能力，
读写语义分别由 [ObservedNode](#t-observednode) 和 [WritableNode](#t-writablenode) 补充。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-reactivenode-markdirty"></a>
#### `ReactiveNode.markDirty()`

把节点标记为脏。由上游值变更或下游重新计算触发，具体传播范围由实现决定。

---

<a id="t-observednode"></a>
### `interface ObservedNode<T> : ReactiveNode`

**internal** · 接口

可被观察的节点，拥有值、脏标记与下游观察者集合。
[SignalNode](#t-signalnode) 与 [MemoNode](#t-memonode) 都实现该接口；
[read](#m-observednode-read) 负责登记依赖，[markDirty](#m-observednode-markdirty) 负责向下游传播过期状态。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-observednode-observers"></a>
#### `ObservedNode.observers: MutableSet<ObserverNode>`

订阅当前节点值的下游观察者集合。

<a id="m-observednode-value"></a>
#### `ObservedNode.value: T?`

节点当前缓存值；未完成首次计算时为 `null`。

<a id="m-observednode-dirty"></a>
#### `ObservedNode.dirty: Boolean`

节点是否已过期，需要重新计算后才能读取最新值。

<a id="m-observednode-computing"></a>
#### `ObservedNode.computing: Boolean`

节点是否正在执行计算，用于识别读取路径上的循环依赖。

<a id="m-observednode-propagated"></a>
#### `ObservedNode.propagated: Boolean`

下游是否已经收到当前这轮脏标记；为 `false` 时下一次标记会重新传播（重算失败后的重试依赖它）。

<a id="m-observednode-propagating"></a>
#### `ObservedNode.propagating: Boolean`

是否正在向下游传播脏标记；传播中再次被标记说明图里成环，直接返回以保证环安全。

<a id="m-observednode-read"></a>
#### `ObservedNode.read(): T`

读取当前值，并把 [TrackingContext.currentObserver](#m-trackingcontext-currentobserver) 登记为观察者。

- **关键设计点**：
  - 读取前先用 [ensureNotComputing](#m-observednode-ensurenotcomputing) 拦截计算中的重入读取，避免无限递归；
  - 读取成功后通过 [ObserverNode.subscribe](#m-observernode-subscribe) 双向登记依赖，保证 [markDirty](#m-observednode-markdirty) 能顺图传播。

| 标签 | 内容 |
|---|---|
| `@return` | 节点当前值 |
| `@throws UninitializedException` | 节点尚未完成初始化 |
| `@throws CircularDependencyException` | 节点正在计算时被再次读取 |

<a id="m-observednode-markdirty"></a>
#### `ObservedNode.markDirty()`

标记节点为脏，并把脏标记传播给所有下游观察者。

- **关键设计点**：
  - 已脏且下游收到过通知时提前返回；[propagating](#m-observednode-propagating) 保证传播中成环时不会无限递归；
  - 上一次重算失败（[propagated](#m-observednode-propagated) 为 `false`）时仍会重新传播，让失败节点有机会恢复；
  - 单个下游抛异常不会中断传播：先把其余观察者标记完，最后重抛首个异常。

<a id="m-observednode-compute"></a>
#### `ObservedNode.compute(callback: () -> R): R`

执行一次受保护的节点计算。

- **关键设计点**：
  - 计算期间将 [computing](#m-observednode-computing) 置为 `true`，结束后在 `finally` 中复位；
  - 若节点已经在计算中，说明依赖图成环，直接抛错而不是继续递归。

| 标签 | 内容 |
|---|---|
| `@param callback` | 实际计算逻辑 |
| `@return` | `callback` 的计算结果 |
| `@throws CircularDependencyException` | 节点已经在计算中 |

<a id="m-observednode-ensurenotcomputing"></a>
#### `ObservedNode.ensureNotComputing()`

校验当前节点没有处于计算中。

| 标签 | 内容 |
|---|---|
| `@throws CircularDependencyException` | 节点正在计算 |

---

<a id="t-writablenode"></a>
### `interface WritableNode<T> : ObservedNode<T>`

**internal** · 接口

可写的观察节点，在 [ObservedNode](#t-observednode) 基础上增加统一写入入口。
[SignalNode](#t-signalnode) 是唯一实现者；写入时会通知下游并调度 effect。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-writablenode-write"></a>
#### `WritableNode.write(newValue: T): Boolean`

写入新值并按需通知下游。

- **关键设计点**：
  - 先做结构相等判断，相同值不触发任何传播；
  - 值变化后先通知全部直接观察者并隔离单个失败，再调度 flush；首个异常在调度之后才抛给写入方，
    保证兄弟节点与调度都不会被跳过（见 [notifyObservers](#f-notifyobservers)）。

| 标签 | 内容 |
|---|---|
| `@param newValue` | 新值 |
| `@return` | 是否真的发生了变化 |

---

<a id="t-observernode"></a>
### `interface ObserverNode : ReactiveNode`

**internal** · 接口

观察者节点的公共能力，维护自己订阅的上游集合。
[MemoNode](#t-memonode) 与 [EffectNode](#t-effectnode) 在每次执行时重建依赖；
[ValueConsumerNode](#t-valueconsumernode) 则按显式订阅表维护。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

<a id="m-observernode-sources"></a>
#### `ObserverNode.sources: MutableSet<ObservedNode<*>>`

当前观察者订阅的上游节点集合。

<a id="m-observernode-addsource"></a>
#### `ObserverNode.addSource(source: ObservedNode<*>)`

记录一个上游依赖。

| 标签 | 内容 |
|---|---|
| `@param source` | 被读取的上游节点 |

<a id="m-observernode-subscribe"></a>
#### `ObserverNode.subscribe(source: ObservedNode<*>)`

双向建立依赖：自己记下上游，同时把当前观察者挂到上游的观察者集合上。

- **关键设计点**：读取路径与显式订阅共用这一处实现，避免两套登记逻辑走偏；
  两侧都是 `Set`，重复订阅天然去重。

| 标签 | 内容 |
|---|---|
| `@param source` | 需要订阅的上游节点 |

<a id="m-observernode-cleanupsources"></a>
#### `ObserverNode.cleanupSources()`

断开当前观察者与所有上游节点的关系。

<a id="m-observernode-cleanupsourcessafety"></a>
#### `ObserverNode.cleanupSourcesSafety(callback: () -> T): T`

在清理旧依赖的前提下执行一次依赖重建。

- **关键设计点**：
  - 执行前清空 [sources](#m-observernode-sources)，执行中读取到的新依赖会重新写入；
  - 正常结束后只移除不再被订阅的旧依赖；
  - 执行抛异常时回滚到旧依赖集合，避免半成品依赖图。

| 标签 | 内容 |
|---|---|
| `@param callback` | 需要重建依赖的执行逻辑 |
| `@return` | `callback` 的返回值 |

---

<a id="t-basicobservednode"></a>
### `abstract class BasicObservedNode<T> : ObservedNode<T>`

**internal** · 抽象类

[ObservedNode](#t-observednode) 的基础实现，统一持有观察者集合、脏标记与计算标记。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

---

<a id="t-basicobservernode"></a>
### `abstract class BasicObserverNode : ObserverNode`

**internal** · 抽象类

[ObserverNode](#t-observernode) 的基础实现，统一持有上游依赖集合。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

---

<a id="t-signalnode"></a>
### `class SignalNode<T>(initialValue: T) : BasicObservedNode<T>, WritableNode<T>`

**internal** · 类

可写信号节点，是响应式图中的值源头。只保存值与观察者关系，不参与计算；
写入由 [WritableNode.write](#m-writablenode-write) 统一处理。

| 标签 | 内容 |
|---|---|
| `@param initialValue` | 初始值 |
| `@since` | 0.0.1 |

<a id="m-signalnode-value"></a>
#### `SignalNode.value: T?`

当前信号值；读取时会由 [ObservedNode.read](#m-observednode-read) 登记观察者。

---

<a id="t-memonode"></a>
### `class MemoNode<T>(eager: Boolean, callback: () -> T) : BasicObservedNode<T>, ObserverNode, Disposable`

**internal** · 类

派生节点，用纯函数从上游响应式值计算并缓存结果。默认惰性求值；
`eager` 为 `true` 时会在构造和上游变更时立即重算。

| 标签 | 内容 |
|---|---|
| `@param eager` | 是否在上游变更时立即重算 |
| `@param callback` | 纯计算函数，内部读取的响应式值会被自动追踪 |
| `@since` | 0.0.1 |

<a id="m-memonode-markdirty"></a>
#### `MemoNode.markDirty()`

标记节点为脏，并按 eager 模式决定是否立即重算。

- **关键设计点**：
  - eager 且已初始化时同步重算，值没变就不再向下游传播；
  - 重算抛异常时保持 [ObservedNode.dirty](#m-observednode-dirty) 并清掉
    [ObservedNode.propagated](#m-observednode-propagated)，下一次上游写入会重新触发重算，
    避免失败节点把整棵子树永久晾在旧值；
  - 重算成功后若值有变化，下游通知同样隔离单个失败。

<a id="m-memonode-read"></a>
#### `MemoNode.read(): T`

读取缓存值；未初始化或已过期时先重算。

- **关键设计点**：实际读取交给 [ObservedNode.read](#m-observednode-read)，
  由它在返回前再次校验计算状态并登记当前观察者；重算失败时清掉
  [ObservedNode.propagated](#m-observednode-propagated)，让下一次上游写入能重新传播，而不是让下游一直等不到通知。

| 标签 | 内容 |
|---|---|
| `@return` | 当前派生值 |

<a id="m-memonode-recompute"></a>
#### `MemoNode.recompute(): Boolean`

重新执行 `callback` 并刷新缓存。

- **关键设计点**：
  - 通过 [ObservedNode.compute](#m-observednode-compute) 标记计算状态，重入读取会被识别为循环依赖；
  - 依赖登记通过 [cleanupSourcesSafety](#m-observernode-cleanupsourcessafety) 原子更新，异常时回滚；
  - 返回值表示新旧值是否结构相等，供 eager 模式裁剪下游传播。

| 标签 | 内容 |
|---|---|
| `@return` | 新旧值是否相等 |

<a id="m-memonode-dispose"></a>
#### `MemoNode.dispose()`

断开上游依赖并清空下游观察者，释放该派生节点。

---

<a id="t-effectnode"></a>
### `class EffectNode(callback: () -> Unit) : BasicObserverNode, ObserverNode, PendingTask, Disposable`

**internal** · 类

副作用节点，只订阅上游而不被下游订阅。脏标记时进入
[TrackingContext.pendingTasks](#m-trackingcontext-pendingtasks)，由调度器在微任务中批量执行。

| 标签 | 内容 |
|---|---|
| `@param callback` | 副作用逻辑，内部读取的响应式值会被自动追踪 |
| `@since` | 0.0.1 |

<a id="m-effectnode-markdirty"></a>
#### `EffectNode.markDirty()`

标记脏并进入待执行集合。

- **关键设计点**：只登记、不执行，真正的执行时机交给
  [scheduleFlush](scheduler.md#f-scheduleflush)。

<a id="m-effectnode-execute"></a>
#### `EffectNode.execute()`

在追踪上下文中执行一次副作用。

- **关键设计点**：依赖通过 [cleanupSourcesSafety](#m-observernode-cleanupsourcessafety) 重建，
  异常时保留旧依赖。

<a id="m-effectnode-dispose"></a>
#### `EffectNode.dispose()`

释放节点，清理上游依赖、待执行状态与下游关系。

---

<a id="t-valueconsumernode"></a>
### `class ValueConsumerNode<T : Any>(compute: () -> T, write: (T) -> Unit) : BasicObserverNode, PendingTask, Disposable`

**internal** · 类

值消费者节点：订阅一组上游值，变更时计算并写入一次结果。

与 [EffectNode](#t-effectnode) 的区别是依赖来源：这里不靠执行时追踪，而是由调用方显式给出订阅列表，
因此 `compute` 中读到未列出的值不会意外建立依赖。

- **关键设计点**：
  - 初始执行由 [consume](index.md#f-consume) 同步完成，保证绑定后立即可见；
  - 之后只登记不执行，交给 [scheduleFlush](scheduler.md#f-scheduleflush) 在微任务中批量处理；
  - 输出未变化时跳过写入；执行异常不清空订阅，后续上游变更仍能再次触发。

| 标签 | 内容 |
|---|---|
| `@param compute` | 把上游当前值换算成一次写入所需的数据 |
| `@param write` | 实际写入动作，由宿主注入 |
| `@since` | 0.0.1 |

<a id="m-valueconsumernode-markdirty"></a>
#### `ValueConsumerNode.markDirty()`

标记脏并进入待执行集合。

- **关键设计点**：
  - 待执行集合是 `Set`，同一批次内多次标记只会留下一个任务，因此一批上游写入只产生一次下游写入；
  - 执行期间再次被标记说明写入回调改了本消费者订阅的源；忽略这次自反馈并告警，否则会在微任务队列里无限循环。

<a id="m-valueconsumernode-execute"></a>
#### `ValueConsumerNode.execute()`

执行一次「计算 + 写入」。

- **关键设计点**：
  - 计算在非追踪上下文中执行，读到未列在订阅表里的值不会变成依赖；
  - 输出与上次成功写入相同时跳过写入，避免「输入变但结果没变」时的冗余宿主写；
  - 写入失败时不更新缓存，下一次触发仍会重试同一个结果。

<a id="m-valueconsumernode-subscribe"></a>
#### `ValueConsumerNode.subscribe(values: List<Value<*>>)`

订阅一组值。

- **关键设计点**：
  - 只有 `Signal` / `Memo` 这类可观察实现带节点，常量实现没有节点、直接跳过；
    自定义 `Value` 实现不会被订阅，需要响应变化时请用 signal/memo 包装；
  - 重复传入同一个值只会挂一次观察者。

| 标签 | 内容 |
|---|---|
| `@param values` | 需要订阅的值 |

<a id="m-valueconsumernode-dispose"></a>
#### `ValueConsumerNode.dispose()`

释放节点，清理订阅与待执行状态。

---

## 本文件符号

| 符号 | 可见性 | 锚点 |
|---|---|---|
| `emptyObserver` | internal | [p-emptyobserver](#p-emptyobserver) |
| `TrackingContext` | internal | [t-trackingcontext](#t-trackingcontext) |
| `changeCurrentObserver` | internal | [f-changecurrentobserver](#f-changecurrentobserver) |
| `PendingTask` | internal | [t-pendingtask](#t-pendingtask) |
| `notifyObservers` | internal | [f-notifyobservers](#f-notifyobservers) |
| `ReactiveNode` | internal | [t-reactivenode](#t-reactivenode) |
| `ObservedNode` | internal | [t-observednode](#t-observednode) |
| `WritableNode` | internal | [t-writablenode](#t-writablenode) |
| `ObserverNode` | internal | [t-observernode](#t-observernode) |
| `BasicObservedNode` | internal | [t-basicobservednode](#t-basicobservednode) |
| `BasicObserverNode` | internal | [t-basicobservernode](#t-basicobservernode) |
| `SignalNode` | internal | [t-signalnode](#t-signalnode) |
| `MemoNode` | internal | [t-memonode](#t-memonode) |
| `EffectNode` | internal | [t-effectnode](#t-effectnode) |
| `ValueConsumerNode` | internal | [t-valueconsumernode](#t-valueconsumernode) |
