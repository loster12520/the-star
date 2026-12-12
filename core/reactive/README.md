# core/reactive

> the-star 的响应式内核：Signal 值源 + Memo 派生 + Effect 副作用，微任务批量刷新。
> 纯 Kotlin/JS 实现，不依赖 DOM，也不依赖任何 UI 框架。

## 模块定位

- 值从 `Signal` 流入，经 `Memo` 派生，最后由 `Effect` 或 `consume` 落到 DOM、日志等副作用上。
  `Effect` 自己决定做什么；`consume` 只算「该写什么值」，写入端由宿主注入。
- `Value` 是常量与信号共同实现的只读抽象，让上层用同一类型接收编译期常量与运行期信号。
- 一次写入只负责「标记脏」，真正的执行由调度器在微任务里统一 flush，
  因此同一个事件循环内的多次写入只会刷新一次。
- 门面（public）与节点（internal）严格分离：门面只做属性委托，依赖追踪、脏标记、
  循环检测、调度这些图逻辑全部在节点层。

## 目录结构

```text
core/reactive/
├── build.gradle.kts                 Kotlin/JS browser 目标 + 两项运行时依赖
└── src/
    ├── jsMain/kotlin/org/lignting/thestar/reactive/
    │   ├── index.kt                 公开工厂函数（唯一对外入口）
    │   ├── types.kt                 公开门面类型与属性委托协议
    │   ├── core.kt                  节点模型、追踪上下文、依赖图算法
    │   ├── scheduler.kt             微任务批量调度
    │   └── utils.kt                 异常类型与 logger
    └── jsTest/kotlin/org/lignting/thestar/reactive/
        └── *Test.kt                 12 个测试文件，见下文逐行说明
```

## 源文件导读

> 粒度说明：源文件 5 个（少于 8 个）逐个展开 3~5 行；测试文件 12 个（8~20 个区间）
> 每个只写一行。后续模块新增文件时，按这个规则重新分档。

### `index.kt` — 公开入口

模块唯一的 public 函数集合：`signal`、`memo`、`effect`、`consume`、`untrack`、`batch`。
职责只有「把工厂参数转成对应的 Node，再包一层门面」，不含任何图算法。
三个容易忽略的行为：`effect` 创建时同步执行一次并把异常记日志后吞掉（保证调用方一定
拿得到句柄）；`consume` 创建时同步执行一次、异常直接抛给调用方，之后只按显式订阅列表响应；
`batch` 用 try/finally 维护深度计数器，异常路径也能正确回落。
只想用 API 的读者看完这个文件就够了。

### `types.kt` — 门面层

`Value` 值抽象、`Disposable` 接口、`Observables`/`Writable` 两个属性委托协议、`Basic` 基类，
以及 `Signal`/`Memo`/`Effect`/`ValueConsumer` 四个门面类型，构造器全部 `internal`。
`Basic` 只做两件事：把 `value` 转发给底层节点的 `read()`，以及 `dispose` 时
先双向解绑再交给节点清理。写新门面类型时照抄这里的分层，不要把逻辑塞进门面。

### `core.kt` — 节点模型（模块实现的主体）

`TrackingContext` 全局追踪上下文、`ObservedNode`/`ObserverNode`/`WritableNode`
三层接口、`PendingTask` 待办抽象、`BasicObservedNode`/`BasicObserverNode` 基类，
以及 `SignalNode`/`MemoNode`/`EffectNode`/`ValueConsumerNode` 四个节点实现。
脏标记传播（含单点失败隔离）、循环依赖检测、依赖原子重建、批量写入入口都在这里。
读它之前先读 `architecture.md`，否则容易迷失在接口默认方法里。

### `scheduler.kt` — 调度

`schedulerScope`（默认 `Dispatchers.Main`）、`scheduleFlush`、`flushTasks`
与测试专用的 `resetSchedulerScope`。核心是三个短路条件——batch 未结束、已有 flush
在排队、没有待执行任务——保证不重复提交、不空转；作用域不可用时复位 `scheduled`，
避免后续写入永远调度不了。改调度行为必须同时看 `core.kt` 里各节点的 `markDirty` 登记逻辑。

### `utils.kt` — 异常与日志

两个公开异常（`UninitializedException`、`CircularDependencyException`）、
对应的 `KClass` 扩展构造器，以及 `KotlinLogging` 提供的 `logger`。
没有业务逻辑，改它基本只为了加新的失败类型。

## 测试导读

| 测试文件 | 锁定什么行为 |
|---|---|
| `SignalTest.kt` | 创建、读写、`by` 委托、同值不通知、dispose 生命周期、多信号独立性 |
| `MemoTest.kt` | 惰性与 eager 两种求值模式、多依赖/链式依赖/无依赖、值不变裁剪、异常回滚、dispose |
| `EffectTest.kt` | 创建即执行、dispose 后不再响应、多个 effect 共享信号、异常隔离、依赖动态增删 |
| `BatchTest.kt` | 批量合并、嵌套 batch、不丢更新、异常时深度复位、空 batch 边界 |
| `UntrackTest.kt` | 阻止依赖登记、返回值透传、嵌套 untrack、与 batch 组合 |
| `AsyncTest.kt` | 微任务调度时序、effect 合并、batch 后异步 flush、快速连续写入、协程内写入 |
| `CircularDependencyTest.kt` | 直接/间接自引用抛 `CircularDependencyException`、eager 路径同样拦截、异常后依赖回滚、菱形共享不误报 |
| `DisposableTest.kt` | 四个门面都实现 `Disposable`、dispose 幂等、dispose 后上下游关系被清理 |
| `IntegrationTest.kt` | 多 API 协同：TODO 应用、表单级联、复杂依赖图、动态订阅、错误恢复、混合模式 |
| `ValueConsumerTest.kt` | 同一消费者承载切类名/写变量、初始同步执行、批量合并、显式订阅边界、输出相等跳过、自反馈保护、常量、重复订阅、释放（含幂等）与异常后订阅存活 |
| `FailureIsolationTest.kt` | 单个下游重算异常不阻断兄弟节点标记、失败后下一次写入会重试、调度作用域预取消/分发前取消后 `scheduled` 复位 |
| `StressTest.kt` | 万级信号、深链、宽扇出、大批量 batch、创建销毁循环；只断言正确性不断言耗时 |

## 推荐阅读顺序

1. `index.kt` — 先知道有哪些 API。
2. `types.kt` — 理解「门面只委托」这一层。
3. `core.kt` — 逐段读，配合 `doc/module/core/reactive/architecture.md` 的技术点。
4. `scheduler.kt` — 最后看调度，因为它是图逻辑的收尾。
5. `utils.kt` — 顺手看完。

只想用 API、不打算改内核：直接跳 `doc/module/core/reactive/guide.md`。

## 数据流一览

```mermaid
graph LR
    W["signal.value = x"] --> WD["WritableNode.write<br/>等值短路"]
    WD --> MD["markDirty<br/>顺 observers 传播（单个失败不阻断）"]
    MD -->|Memo| R["下游 Memo 标脏"]
    MD -->|Effect / ValueConsumer| P["pendingTasks 登记"]
    P --> SF["scheduleFlush"]
    SF -->|微任务| FL["flushTasks<br/>快照 + 清空 + 异常隔离"]
    FL --> EX["EffectNode.execute<br/>重建 sources"]
    FL --> CW["ValueConsumerNode.execute<br/>compute → write"]
    R --> RD["下次 read() 时 recompute"]
```

## 构建与测试

```bash
./gradlew :core:reactive:jsBrowserTest     # 跑本模块全部测试
./gradlew :core:reactive:build             # 出产包
```

运行时依赖只有两项（见 `build.gradle.kts`）：

- `kotlinx-coroutines-core` — `Dispatchers.Main` 与微任务调度；
- `kotlin-logging-js` — `utils.kt` 的 `logger`。

测试额外依赖 `kotlin-test` 与 `kotlinx-coroutines-test`；所有异步用例都通过
`resetSchedulerScope(this)` 把调度器换成 `TestScope`，再用 `runCurrent()` 驱动。

## 继续阅读

- [架构与关键技术点](../../doc/module/core/reactive/architecture.md) — 脏标记、循环检测、原子依赖重建、批量调度、值消费者
- [快速上手](../../doc/module/core/reactive/guide.md) — 从零写一个响应式页面
- [API 速览](../../doc/module/core/reactive/api.md) — 每个 API 一行描述 + 最小用法
- [API 参考](../../doc/module/core/reactive/api/index.md) — 由 KDoc 提取的完整条目
