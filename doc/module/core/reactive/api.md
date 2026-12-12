# core/reactive API 速览

> 每个 API 一行描述 + 最小可用写法。想看完整 KDoc（参数、异常、设计点）点「详细」列。
> 原理与设计取舍见 [architecture.md](architecture.md)，上手教程见 [guide.md](guide.md)。

## 目录

- [工厂函数（index.kt）](#工厂函数indexkt)
- [门面类型（types.kt）](#门面类型typeskt)
- [调度（scheduler.kt）](#调度schedulerkt)
- [异常与日志（utils.kt）](#异常与日志utilskt)
- [节点模型（core.kt）](#节点模型corekt)

---

## 工厂函数（index.kt）

模块唯一的公开入口，全部是顶层函数，创建对应的节点并包一层门面。

| API | 一行描述 | 最小用法 | 详细 |
|---|---|---|---|
| `signal(data)` | 创建一个可写值源，写入会通知所有读到它的地方。 | `val count = signal(0)` | [→](api/index.md#f-signal) |
| `memo(eager, callback)` | 创建一个派生值，读到什么就依赖什么，默认惰性求值。 | `val doubled = memo { count.value * 2 }` | [→](api/index.md#f-memo) |
| `effect(callback)` | 创建一个副作用，创建时立刻执行一次，之后在上游变更时重跑。 | `val stop = effect { label.textContent = count.value.toString() }` | [→](api/index.md#f-effect) |
| `consume(sources, compute, write)` | 订阅一组值，变更后算出一次写入交给宿主；创建时同步执行一次。 | `consume(sources = listOf(w), compute = { ... }, write = { ... })` | [→](api/index.md#f-consume) |
| `untrack(callback)` | 执行回调但跳过依赖收集，读过的值不会让外层重跑。 | `val tag = untrack { config.value }` | [→](api/index.md#f-untrack) |
| `batch(callback)` | 把多次写入合并成一次刷新，嵌套时只刷新最外层。 | `batch { a.value = 1; b.value = 2 }` | [→](api/index.md#f-batch) |

## 门面类型（types.kt）

对外可见的类型，只做属性委托与释放，不承载图逻辑；除 `Value` 外都实现 `Disposable`。

| API | 一行描述 | 最小用法 | 详细 |
|---|---|---|---|
| `Value<out T>` | 可读取的值，常量类型与信号/派生值共同实现，供上层按类型分流。 | `val p: Value<Int> = signal(4)` | [→](api/types.md#t-value) |
| `Signal<T>` | 可读写值源门面，`value` 读会登记依赖、写会触发传播；支持 `by` 委托。 | `var name by signal("Ada")` | [→](api/types.md#t-signal) |
| `Memo<T>` | 派生值门面，只读 `value`，过期时自动重算。 | `val full = memo { "$first $last" }` | [→](api/types.md#t-memo) |
| `Effect` | 副作用句柄，只用于 `dispose` 停止监听。 | `stop.dispose()` | [→](api/types.md#t-effect) |
| `ValueConsumer<T>` | 值消费者句柄，只用于 `dispose` 停止订阅。 | `binding.dispose()` | [→](api/types.md#t-valueconsumer) |
| `Disposable` | 统一释放接口，`dispose` 必须幂等。 | `fun teardown(d: Disposable) = d.dispose()` | [→](api/types.md#t-disposable) |
| `Basic<T>` | 门面公共基类，把读写转发给节点并负责解绑。 | 由 `Signal`/`Memo` 继承，一般不直接使用 | [→](api/types.md#t-basic) |

> 门面的构造器都是 `internal`，外部只能通过 `signal(...)` / `memo { ... }` / `effect { ... }` /
> `consume(...)` 创建。

## 调度（scheduler.kt）

| API | 一行描述 | 最小用法 | 详细 |
|---|---|---|---|
| `schedulerScope` | 执行 flush 的协程作用域，默认 `Dispatchers.Main`。 | 无需设置；测试里换成 `TestScope` | [→](api/scheduler.md#p-schedulerscope) |
| `scheduleFlush()` | 按需提交一次 flush，batch 未结束或已排队时直接返回。 | 由写入路径内部调用 | [→](api/scheduler.md#f-scheduleflush) |
| `flushEffects()` | 实际执行积压的任务，逐个隔离异常。 | 由 `scheduleFlush` 在微任务里调用 | [→](api/scheduler.md#f-flusheffects) |
| `resetSchedulerScope(scope)` | 替换调度作用域并重置全局状态，**仅供测试**。 | `resetSchedulerScope(this)` | [→](api/scheduler.md#f-resetschedulerscope) |

> 这四个都是 `internal`。应用代码不需要直接调用调度器。

## 异常与日志（utils.kt）

| API | 一行描述 | 最小用法 | 详细 |
|---|---|---|---|
| `UninitializedException` | 节点在成功计算前被读取时抛出。 | `catch (e: UninitializedException)` | [→](api/utils.md#t-uninitializedexception) |
| `CircularDependencyException` | 计算过程直接或间接读回自身时抛出。 | `catch (e: CircularDependencyException)` | [→](api/utils.md#t-circulardependencyexception) |
| `logger` | 内部统一 logger，effect 异常只记日志不抛出。 | 内部使用 | [→](api/utils.md#p-logger) |

## 节点模型（core.kt）

`internal` 类型，应用代码不直接接触，但理解它们才能看懂原理。完整条目见 [api/core.md](api/core.md)。

| API | 一行描述 | 详细 |
|---|---|---|
| `TrackingContext` | 全局追踪上下文：当前观察者、batch 深度、待执行任务、调度标志。 | [→](api/core.md#t-trackingcontext) |
| `PendingTask` | 可被调度器批量执行的任务：effect 与消费者节点共用。 | [→](api/core.md#t-pendingtask) |
| `ObservedNode<T>` | 能产出值、能被观察的节点：缓存值、脏标记、计算标记与依赖登记。 | [→](api/core.md#t-observednode) |
| `ObserverNode` | 能消费值的节点：维护上游集合，负责依赖重建与回滚。 | [→](api/core.md#t-observernode) |
| `WritableNode<T>` | 可写节点：统一写入入口，等值短路后传播。 | [→](api/core.md#t-writablenode) |
| `SignalNode` / `MemoNode` / `EffectNode` / `ValueConsumerNode` | 四个具体节点：值源、派生、副作用、值消费者。 | [→](api/core.md#t-signalnode) |

---

## 速查：该用哪一个

| 你想做的事 | 用这个 |
|---|---|
| 存一个可变状态 | `signal(value)` |
| 从状态算出一个新值 | `memo { ... }` |
| 值变了做点事（改 DOM、打日志） | `effect { ... }` |
| 值变了要交给宿主写元素（切类名 / 写 CSS 变量） | `consume(sources, compute, write)` |
| 一次改好几个状态、只想刷新一次 | `batch { ... }` |
| 读值但不想被它触发 | `untrack { ... }` |
| 停止一个副作用或消费者 | `handle.dispose()` |
| 写异步测试 | `runTest + resetSchedulerScope(this) + runCurrent()` |
