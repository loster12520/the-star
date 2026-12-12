# core/reactive 架构与关键技术点

> 适用版本：0.0.1-SNAPSHOT　｜　对应源码：`core/reactive/src/jsMain/kotlin/org/lignting/thestar/reactive/`
> 本文只讲「为什么这样设计、边界在哪」。逐条 API 说明见 [api.md](api.md)，完整条目见 [api/](api/index.md)，上手用法见 [guide.md](guide.md)。

## 0. 读之前

响应式系统要解决的核心问题只有一个：**当值变了，怎么以最小代价让依赖它的东西重算**。围绕它拆成五件事：

| 问题 | 本模块的答案 | 主要位置 |
|---|---|---|
| 谁依赖谁 | 读取时顺带登记，双向集合 | `ObservedNode.read` / `ObserverNode.sources` |
| 值变了通知谁 | 脏标记顺下游传播，单点失败不阻断其余 | `ObservedNode.markDirty` / `notifyObservers` |
| 什么时候真正执行 | 标记与执行分离，微任务批量 flush | `scheduler.kt` |
| 依赖变了怎么办 | 每次执行重建依赖，异常回滚 | `cleanupSourcesSafety` |
| 值怎么离开系统 | 副作用自己执行；消费者把值交给宿主 | `EffectNode` / `ValueConsumerNode` |

模块按文件分五层，读源码时不要把层混起来：

```text
index.kt  工厂函数        —— 参数 → Node → 门面
types.kt  门面 / 委托      —— 只转发，不含图逻辑
core.kt   节点 / 追踪上下文 —— 全部图算法
scheduler.kt 调度         —— 何时执行积压的任务
utils.kt  异常 / 日志      —— 失败类型
```

## 1. 全局追踪上下文：依赖收集的锚点

**要解决什么。** 读取一个 Signal 时，系统必须知道「是谁在读」，才能把这些下游记进依赖图。Kotlin 没有隐式的读取上下文，只能靠一个全局槽位。

**代码位置。** `core.kt`：`TrackingContext`、`changeCurrentObserver`、`emptyObserver`。

**机制拆解。**

- `TrackingContext.currentObserver` 是一个全局可变槽位，类型是 `ObserverNode?`，初始值 `emptyObserver`（即 `null`）。
- 任何 `ObservedNode.read` 都会做同一件事：把 `currentObserver` 加进自己的 `observers`，同时反向把自己加进对方的 `sources`。槽位为空则跳过——这就是「只读不订阅」。
- `changeCurrentObserver` 是唯一修改该槽位的地方：进入时保存旧值，**在 finally 里恢复**。异常路径同样恢复，避免一次失败把后续所有读取的依赖都记到错误的节点上。
- `untrack` 直接复用这个机制：把槽位切成 `null` 再执行回调，回调里读到的值不会登记到外层观察者。

```mermaid
sequenceDiagram
    participant M as MemoNode
    participant C as TrackingContext
    participant S as SignalNode
    M->>C: changeCurrentObserver(this)
    M->>S: read()
    S->>C: currentObserver
    C-->>S: MemoNode
    S->>S: observers += MemoNode
    S->>M: addSource(SignalNode)
    M->>C: finally 恢复旧观察者
```

**边界与失败路径。**

- 嵌套计算（Memo 内读另一个 Memo）：内层 `recompute` 会再切一次槽位，退出时恢复成外层，因此内层的上游不会误挂到外层。
- 回调抛异常：finally 保证槽位回滚，但已经登记的边由 `cleanupSourcesSafety` 负责回滚（见第 6 节）。
- 多线程 / Worker 场景需要额外设计：槽位是单例，同一时刻只支持一条收集链。当前是 Kotlin/JS 单线程模型，所以没问题；将来引入并发时要改成显式上下文或栈。

**为什么这样设计。** 把「上下文」收敛成一个槽位，比给每个读取方法加 observer 参数侵入性小得多，也让 `untrack`、`batch` 这类控制流函数可以不改 API 就改变收集行为。

## 2. 节点二分与双向登记

**要解决什么。** 一个响应式图里有两类角色：产生值的（Signal、Memo）和消费值的（Memo、Effect）。它们需要的能力不同，但都要能被「标脏」。

**代码位置。** `core.kt`：`ReactiveNode` → `ObservedNode` / `ObserverNode` → `WritableNode`；`BasicObservedNode` / `BasicObserverNode`。

**机制拆解。**

```mermaid
classDiagram
    class ReactiveNode {
        <<interface>>
        +markDirty()
    }
    class ObservedNode {
        <<interface>>
        +observers
        +value
        +dirty
        +computing
        +read() T
    }
    class ObserverNode {
        <<interface>>
        +sources
        +cleanupSources()
    }
    class WritableNode {
        <<interface>>
        +write(newValue) Boolean
    }
    class PendingTask {
        <<interface>>
        +execute()
    }
    class SignalNode
    class MemoNode
    class EffectNode
    class ValueConsumerNode
    ReactiveNode <|-- ObservedNode
    ReactiveNode <|-- ObserverNode
    ObservedNode <|-- WritableNode
    WritableNode <|.. SignalNode
    ObservedNode <|.. MemoNode
    ObserverNode <|.. MemoNode
    ObserverNode <|.. EffectNode
    ObserverNode <|.. ValueConsumerNode
    PendingTask <|.. EffectNode
    PendingTask <|.. ValueConsumerNode
```

- **Observed** 持有 `observers`（下游）与 `value`/`dirty`/`computing`；**Observer** 持有 `sources`（上游）。
- Memo 同时是两者：它既被下游观察，也观察上游。Signal 只被别人观察、自己不观察任何节点（`WritableNode` 是 `ObservedNode` 的写入扩展）。Effect 与 ValueConsumer 只观察别人，永远不被观察——所以它们没有 `observers`。
- `PendingTask` 是「可被批量执行」的最小能力，Effect 与 ValueConsumer 都实现它；调度器只认这个接口，不关心任务内部是副作用还是值写入。
- 双向登记的意义：传播要顺 `observers` 走（第 3 节），清理与回滚要逆 `sources` 走（第 6、8 节）。只有单向表的话，dispose 时找不到要断的边。
- 门面层（`types.kt`）只持有节点并转发：`Signal.value` 的 get/set 就是 `node.read()` / `node.write(v)`。图算法一行都不在门面里，这样新增门面类型（比如未来的 ssr 变体）不需要重写算法。

**边界与失败路径。**

- `observers` 是 `MutableSet`：同一个下游读同一个上游两次只登记一次，天然去重。
- 集合可能在传播过程中被修改（effect 里 dispose 自己），所以传播与清理时统一先 `toList()` 快照。
- 缓存值是可空的 `T?`：只有完成首次计算后才有值，所以 `read()` 里用 `?:` 兜底抛 `UninitializedException`，而不是静默返回 null。

**为什么这样设计。** 「能标脏」抽成最小的 `ReactiveNode`，读写语义再把接口拆细；实现类型只继承需要的部分，避免出现「Effect 也有 `observers` 却永远为空」这种假契约。

## 3. 脏标记传播：先置位，再递归

**要解决什么。** 一次写入要通知所有下游，同时不能被菱形依赖（A→B、A→C、B→D、C→D）打成指数级，也不能被环打成死循环。

**代码位置。** `core.kt`：`ObservedNode.markDirty`、`WritableNode.write`、`MemoNode.markDirty`、`EffectNode.markDirty`。

**机制拆解。**

```kotlin
override fun markDirty() {
    if (dirty && (propagated || propagating)) return  // 已通知过 / 正在传播，直接返回
    dirty = true
    propagated = false
    propagating = true
    val failure = notifyObservers(observers)
    propagating = false
    propagated = failure == null   // 有失败就保留「未通知」，下一次写入会重试
    failure?.let { throw it }
}
```

- 三个布尔位分工：`dirty` 表示值已过期，`propagated` 表示「本轮脏状态已通知到下游」，`propagating` 表示「正在通知」。
- **环安全**：传播中再次被标记时 `propagating` 直接返回；菱形依赖里第二条路径命中 `propagated` 也返回，不需要额外的 visited 集合。
- **失败不永久静默**：通知失败或重算失败时把 `propagated` 置回 false，下一次上游写入会重新传播；否则失败节点会把整棵子树晾在旧值。
- **单点失败不阻断传播**：`notifyObservers` 收集每个下游的异常，先跑完剩余观察者，再把首个异常抛给调用方（其余作为 suppressed）。日志不在这一层记录——异常会被调用方原样重抛，逐层记日志会让深链产生 O(深度) 条重复堆栈。
- `EffectNode` 覆写了这个语义：它不置 `dirty`，而是把自己塞进 `TrackingContext.pendingTasks` 并请求调度——「标记」与「执行」在这里第一次分离。

**边界与失败路径。**

- `WritableNode.write` 先做 `if (value == newValue) return false`：同值写入不产生任何传播，也不调度 flush。
- 写入路径同样隔离：先通知完全部观察者、再调度 flush，最后才把首个异常抛给写入方——异常不会让后续观察者漏标，也不会跳过调度。
- `MemoNode.markDirty` 分两条路：eager 且已初始化时同步重算（第 5 节），其余走 `super.markDirty()` 纯标记。
- 传播顺序不保证拓扑序：只保证「最终都会脏」。真正的执行顺序由调度器兜底。

**为什么这样设计。** 用 `dirty` 一个字段同时承担「过期状态」和「已访问标记」两个职责，省掉了每次传播的临时集合分配——这是压力测试里的关键开销。

## 4. 惰性求值与循环依赖检测

**要解决什么。** Memo 默认不该在没人读的时候白算；同时，用户写出 `memo { m.value }` 这种自引用时必须立刻给出可读的错误，而不是深递归到 StackOverflow。

**代码位置。** `core.kt`：`ObservedNode.compute`、`ObservedNode.ensureNotComputing`、`MemoNode.read`、`MemoNode.recompute`；异常定义在 `utils.kt`。

**机制拆解。**

```kotlin
fun <R> compute(callback: () -> R): R {
    ensureNotComputing()      // computing 已是 true → 成环，抛错
    computing = true
    try { return callback() } finally { computing = false }
}
```

- 每个 `ObservedNode` 带一个 `computing` 布尔位。间接环 A→B→A 时，回到 A 的那一刻 A 的 `computing` 仍是 true，于是抛 `CircularDependencyException`。
- `MemoNode.read` 的顺序是：先 `if (dirty || !initialized) recompute()`，再 `super.read()`。后一步才做依赖登记与「未初始化」校验——所以首次读取时先算、再登记、再返回。
- `recompute` 三层嵌套：`compute`（环检测）→ `cleanupSourcesSafety`（依赖原子重建）→ `changeCurrentObserver`（把自己设为收集目标）→ 执行 callback → 重置 `initialized`/`dirty`。

**边界与失败路径。**

- callback 抛异常：`computing` 在 finally 复位；`cleanupSourcesSafety` 回滚依赖；`initialized` 不会置 true，下次读会重试。
- eager 路径重算失败：显式把 `dirty` 置回 true（见第 5 节），保证修复上游后还能重试。
- `ensureNotComputing` 在 `read` 开头也调用一次：即使不走 `compute`，正在计算的节点也不允许被读。

**为什么这样设计。** 用一个布尔位而不是调用栈快照：既便宜，又足够表达「该节点正在算」。代价是只检测「回到自身」，不检测更复杂的资源环——那本来也不是响应式图的职责。

## 5. eager Memo 的值相等裁剪

**要解决什么。** 惰性 Memo 只有在被读时才重算，一个变更会一路把「脏」传下去，即使最终值没变。对于被很多下游共享的派生值，这会造成大量无效刷新。

**代码位置。** `core.kt`：`MemoNode.markDirty`、`MemoNode.recompute` 的返回值。

**机制拆解。** `recompute()` 返回 `Boolean`：新旧值是否结构相等。`markDirty` 在 `eager && initialized` 时走同步重算：

```kotlin
override fun markDirty() {
    if (dirty && (propagated || propagating)) return
    if (eager && initialized) {
        val unchanged = try {
            recompute()
        } catch (e: Throwable) {
            dirty = true          // 保持脏，修好上游还能重试
            propagated = false    // 让下一次写入重新触发重算与传播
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
```

- 值没变：不向下游传播，脏标记链在这里断开。
- 值变了：继续传播，下游照常处理；下游通知同样隔离单个失败。
- 注意 eager 分支**没有先置 `dirty`**：它选择立即算出结果而不是标记过期，所以不存在「先脏再算」的中间态。
- 重算失败时保留 `dirty` 并清掉 `propagated`，下一次上游写入会重新尝试——失败节点的下游不会永远停在旧值。

**边界与失败路径。**

- 相等判断用 `value?.equals(newValue) ?: false`：首次计算（`value` 为 null）一律视为「变了」。
- eager Memo 的同步重算会沿依赖链递归，深链场景下这就是递归深度；StressTest 的深链用例锁住了这一点。
- eager 只影响「何时算」，不影响「读时是否算」——`read` 仍然会在脏时 recompute。

**为什么这样设计。** 把「值是否变化」的裁剪权交给最了解语义的一方（Memo 自己），上游 Signal 不需要知道下游是聚合值还是投影值。

## 6. 依赖的原子重建

**要解决什么。** Memo 的函数体里可能有条件分支，每次执行读到的东西不一样。如果只增不减，旧的依赖会永久滞留在图里，造成两个后果：无效刷新，以及内存泄漏。

**代码位置。** `core.kt`：`ObserverNode.cleanupSourcesSafety`、`cleanupSources`。

**机制拆解。**

1. 快照旧依赖 `oldSources`；
2. 清空 `sources`；
3. 执行回调——执行期间读到的上游重新登记进来；
4. 正常结束：遍历 `oldSources`，把「不再被订阅」的旧上游里的 `observers` 移除；
5. 抛异常：把 `sources` 恢复成 `oldSources`，并把本次新登记（且不在旧集合里）的边反向摘掉，然后重新抛出。

**边界与失败路径。**

- 第 5 步是重点：如果不回滚，一个算到一半的 Memo 会留下「半成品依赖图」——它订阅了上游，但自己的缓存是旧的，值永远对不上。
- `cleanupSources`（无回调版）用于 dispose：只做单向摘除，不做重建。
- 依赖重建发生在每次执行，因此同一个 Memo 在不同状态下可以有完全不同的上游集合。

**为什么这样设计。** 「先清空再重建」比「diff 后增删」简单得多，代价是每次执行都要重挂边；对一个以「读」为热点的系统来说，这个代价换来的正确性更划算。

## 7. 批量调度：标记与执行分离

**要解决什么。** 一次「写入 + 读取 + 写入」的连续操作如果每个 effect 都立刻跑，就会出现中间态闪烁与重复渲染。同时必须保证：同一个事件循环内的多次写入只刷新一次。

**代码位置。** `scheduler.kt` 全部；`core.kt` 的 `TrackingContext.batchDepth`/`scheduled`/`pendingTasks`；`index.kt` 的 `batch`。

**机制拆解。**

```mermaid
sequenceDiagram
    participant U as 调用方
    participant S as SignalNode
    participant E as EffectNode / ValueConsumerNode
    participant T as TrackingContext
    participant SC as schedulerScope
    U->>S: value = x
    S->>E: markDirty()
    E->>T: pendingTasks += this
    E->>T: scheduleFlush()
    alt batchDepth > 0 或 scheduled 或队列空
        T-->>E: 直接返回
    else 可以调度
        T->>T: scheduled = true
        T->>SC: launch { flushTasks() }
        SC-->>E: 微任务：execute()
    end
```

- 三个短路条件对应三种「不用重复调度」的情形：还在 batch 里、已经有 flush 排队、根本没有积压。少任何一个都会浪费协程或丢调度。
- `flushTasks` 先 `scheduled = false` 再快照清空：执行期间新产生的任务进入下一轮，不会在本轮被重复执行。
- 单个任务抛异常只记日志，不中断同批其他任务——副作用与写入互不牵连。
- 作用域不可用（已取消）时 `launch` 返回一个不会执行的任务体，`scheduled` 必须复位，否则后续写入全部短路、永远等不到 flush。复位分两条路：launch 当场返回已取消任务时直接检查 `isCancelled`；取消/分发失败发生在协作阶段时由 `invokeOnCompletion` 兜底。每次调度带一个 token，旧任务的迟到回调不会清掉新一轮调度。
- `launch` 本身失败属于环境错误（例如协程上下文损坏）：复位后原样抛出，保持可观测性，不静默降级成「永远不刷新」。

**batch 的语义。** `batch` 只做两件事：`batchDepth++` 和 try/finally 里 `batchDepth--`，归零时才 `scheduleFlush`。因此嵌套 batch 只有最外层触发刷新，中途任何一次写入都不会漏掉——脏标记在写的时候就落下了，只是执行被推迟。

**边界与失败路径。**

- `schedulerScope` 默认 `Dispatchers.Main`：在浏览器里等同微任务；在 Node/测试环境没有 Main，所以测试必须先 `resetSchedulerScope(this)` 换成 `TestScope`。
- `resetSchedulerScope` 不只换 scope，还重置 `scheduled`/`batchDepth`/`pendingTasks`——前一个用例的残留会让后一个用例永远不 flush。
- 写入后立刻读 DOM 拿不到新值：flush 在微任务里，要等当前同步代码跑完。

**为什么这样设计。** 把「何时执行」从「是否过期」里拆出来，才可能既保证最终一致，又允许调用方用 `batch` 主动收窄刷新范围。

## 8. 生命周期与幂等释放

**要解决什么。** 组件卸载时，effect 要停止监听、memo 要断开上游，否则图里会残留永远不会被清理的边。

**代码位置。** `types.kt`（`Disposable`、`Basic.dispose`、`Effect.dispose`、`ValueConsumer.dispose`）、`core.kt`（`MemoNode.dispose`、`EffectNode.dispose`、`ValueConsumerNode.dispose`）。

**机制拆解。**

- `Basic.dispose`：遍历 `basicNode.observers`，从每个下游的 `sources` 里摘掉自己，再清空 `observers`；最后若节点自身是 `Disposable`，交给节点清理。
- `EffectNode.dispose`：置 `disposed`，清理 `sources`，并从 `pendingTasks` 中移除——否则一个已释放的 effect 还会被下一轮 flush 执行。
- `ValueConsumerNode.dispose`：置 `disposed`，双向摘除显式订阅，从 `pendingTasks` 移除。
- `MemoNode.dispose`：清理 `sources` 与 `observers`，相当于从图里完全摘除。

**边界与失败路径。**

- 幂等：`Effect`/`EffectNode` 用 `disposed` 守卫，重复 dispose 直接返回；Signal 重复 dispose 只是清空已空的集合。
- dispose 后再写入：effect 的 `markDirty`/`execute` 都会因 `disposed` 直接返回，不会再被调度。
- dispose 发生在 effect 执行中（effect 里释放自己）：传播与 flush 都基于 `toList()` 快照，不会 `ConcurrentModificationException`。

**为什么这样设计。** 释放的入口放在门面（`Basic`）而不是每个节点各写一遍，保证「解绑下游」这一步不会被漏掉——那是泄漏最常见的来源。

## 9. 值接口与消费者：显式订阅的写入通道

**要解决什么。** 上层模块（样式运行时）需要「值变了，先把该写什么算出来，再交给宿主去写」，同时不能把节点交出去。`effect` 做不到：它只给「执行一段代码」，没有稳定的输出端，也没有专门给消费者的释放语义。

**代码位置。** `types.kt` 的 `Value`、`ValueConsumer`；`index.kt` 的 `consume`；`core.kt` 的 `ValueConsumerNode`。

**机制拆解。**

- `Value<out T>` 只承诺 `val value: T`。`Observables` 继承它，于是 `Signal`/`Memo` 自动成为值；上层自己的常量类型实现同一个接口，就能和信号放进同一张订阅表。
- `consume(sources, compute, write)` 把一次消费拆成三段：显式订阅 → 变更时算一次 → 交给写入回调。创建时同步执行一次，之后 `markDirty` 只把节点塞进 `pendingTasks`。
- 订阅时用 `is Basic<*>` 取底层节点：常量实现没有节点，直接跳过，因此订阅表可以混常量与信号；**只有 `Signal`/`Memo` 会被订阅**，自定义 `Value` 实现需要响应变化时请用 signal/memo 包装。
- `compute` 在 `emptyObserver` 上下文里执行，读到订阅表之外的值不会登记依赖。
- 输出与上次成功写入相同时跳过 `write`：样式热路径上「输入变了但类名没变」不该触发一次宿主写。
- 执行期间再次被标记（写入回调改了订阅源）会忽略这次自反馈并告警，否则微任务队列会无限循环。

```kotlin
// 计算与写入分离：核心不碰 DOM，写入端由宿主注入
consume(
    sources = listOf(width, visible),
    compute = { if (visible.value) "--w: ${width.value}px" else "" },
    write = { declaration -> host.setAttribute("style", declaration) },
)
```

**边界与失败路径。**

- 初始执行异常直接抛给调用方；此时还没有挂任何订阅，不会留下半挂状态。
- flush 期间的异常由调度器隔离记录，订阅保留——下一次上游变更仍会重算，不会变成静默失效的死句柄。
- 同一批次内多次上游写入只产生一个待执行任务，因此只写一次；输出没变时连这一次也跳过。
- `dispose` 从上游 `observers` 与 `pendingTasks` 两侧摘除，幂等。
- 写入失败时不会更新「上次输出」，下一次触发会重试同一个结果。

**为什么这样设计。** 显式订阅让「谁会触发重算」可以静态阅读，也避免写入回调里的读取污染依赖图；把写入交给宿主，核心模块才能保持无 DOM 依赖，同时在无 UI 层的阶段也能单测验证。

## 10. 一次写入的完整链路

把前面九节串起来，一次 `count.value = 1` 的实际路径是：

1. `Signal.value` setter → `SignalNode.write(1)`；
2. 等值短路：相同值直接返回，链路结束；
3. 写入 `value`，遍历 `observers` 逐个 `markDirty()`；
4. 下游 Memo：若 eager 则同步重算并可能继续向下传播，否则只置 `dirty`；
5. 下游 Effect / 消费者：塞进 `pendingTasks`，调用 `scheduleFlush()`；
6. 三个短路条件（还在 batch 内 / 已有 flush 排队 / 队列为空）都不成立时，`scheduled = true` 并 `scope.launch`；
7. 微任务里 `flushTasks`：复位 `scheduled`，快照清空队列，逐个 `execute()`，单个失败只记日志；
8. Effect 在 `changeCurrentObserver(effect)` 里执行回调，读到的上游重新登记为它的 `sources`；消费者则按显式订阅表读值、算出结果并交给写入回调；
9. 直到下一次写入前，图保持静止。

## 11. 设计取舍与已知限制

| 取舍 | 表现 | 后果 |
|---|---|---|
| 脏标记用布尔位，不用版本号 | 重复标脏提前返回 | 图规模大时更省，但无法表达「在哪个版本脏的」 |
| 微任务 flush | 写入后同 tick 读不到更新结果 | 需要 `runCurrent()` / 等一帧；不适合要求同步渲染的场景 |
| 结构相等短路 | `data class`、字符串等会被判等 | 原地 mutate 的对象改内容后写回同一引用不会触发刷新 |
| 全局单例上下文 | 同一时刻一条收集链 | JS 单线程下成立；引入 Worker 需改为栈或上下文参数 |
| effect 首执行异常被吞 | 创建即执行，异常只进日志 | 调用方一定拿到句柄，但错误不会抛给调用方 |
| 消费者用显式订阅，不用执行时追踪 | 计算中读到的其他值不建立依赖 | 依赖可静态阅读；漏写订阅表会导致该值变更不触发重算 |
| 消费者初始执行同步、异常外抛 | 绑定即写入一次 | 元素无闪烁；初始化失败直接暴露给调用方 |
| 传播与 flush 都隔离单点失败 | 错误只进日志，不中断其余节点 | 图保持一致；错误可能被忽略，排障要看日志 |
| 失败节点保留「未通知」标记 | 重算失败后下一次写入会重试 | 子树不会永久停在旧值；代价是失败期间每次写入都会再尝试一次 |
| 消费者输出相等时跳过写入 | `compute` 结果与上次相同则不调用 `write` | 减少宿主写；`compute` 必须是纯函数，否则「相同」判断没有意义 |
| 消费者忽略写入触发的自反馈 | 写入回调改订阅源时只告警一次 | 避免微任务死循环；写回自己的源属于调用方错误 |
| `Signal` / `Memo` 的 `dispose` 不是终态 | 释放后仍可被重新读取/订阅 | 图可以复用已释放节点；需要终态语义时要额外加标记 |
| 门面只委托 | `Signal.value` 与 `basicNode.read()` 两条入口 | 分层清晰；但绕过门面直接操作节点会破坏契约 |

## 附：符号索引

| 符号 | 所在文件 | 详细条目 |
|---|---|---|
| `signal` / `memo` / `effect` / `consume` / `untrack` / `batch` | index.kt | [api/index.md](api/index.md) |
| `Value` / `Disposable` / `Basic` / `Signal` / `Memo` / `Effect` / `ValueConsumer` | types.kt | [api/types.md](api/types.md) |
| `TrackingContext` / `PendingTask` / 节点三兄弟 / `notifyObservers` / `ValueConsumerNode` | core.kt | [api/core.md](api/core.md) |
| `scheduleFlush` / `flushTasks` | scheduler.kt | [api/scheduler.md](api/scheduler.md) |
| 异常与 `logger` | utils.kt | [api/utils.md](api/utils.md) |
