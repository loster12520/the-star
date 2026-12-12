# API · scheduler.kt

> **来源**：`core/reactive/src/jsMain/kotlin/org/lignting/thestar/reactive/scheduler.kt` 的 KDoc 提取。
> 本文件是人工摘录，**改源码注释时必须同步本文件**；条目不得新增源码里没有的结论。
> [返回 API 速览](../api.md) · [原理剖析](../architecture.md) · [快速上手](../guide.md)

把「标记过期」与「真正执行」分开：写入只登记，执行交给微任务批量完成。
本文件里的「scope」「scheduleFlush」都是 `internal`，应用代码不需要直接调用。
原理说明见 [architecture.md 第 7 节](../architecture.md)。

---

<a id="p-schedulerscope"></a>
### `var schedulerScope: CoroutineScope`

**internal** · 顶层属性

调度器使用的协程作用域。默认为 `Dispatchers.Main`。测试环境可通过
[resetSchedulerScope](#f-resetschedulerscope) 替换为测试调度器（如 `runTest` 提供的 `TestScope`）。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

---

<a id="f-resetschedulerscope"></a>
### `resetSchedulerScope(scope: CoroutineScope)`

**internal** · 函数 · 仅供测试

重置调度器作用域（仅供测试使用）。

- **关键设计点**：除了替换作用域，还重置 [TrackingContext](core.md#t-trackingcontext) 的全局状态，
  避免前一个用例遗留的待执行任务 / batch 深度污染后续用例。

调用示例（在 `runTest` 中）：

```kotlin
@Test
fun test() = runTest {
    resetSchedulerScope(this)  // this 即 TestScope
    // ... 测试逻辑，runCurrent() 将正确驱动 flush
}
```

| 标签 | 内容 |
|---|---|
| `@param scope` | 用于执行 flush 的协程作用域 |
| `@since` | 0.0.1 |

> 该函数是 `internal`：只有与本模块同包的测试能直接调用，外部模块不可见。

---

<a id="f-scheduleflush"></a>
### `scheduleFlush()`

**internal** · 函数

按需调度一次 flush。

- **关键设计点**：
  - [batch](index.md#f-batch) 深度大于 0 时直接返回，把 flush 推迟到最外层 batch 结束；
  - [TrackingContext.scheduled](core.md#m-trackingcontext-scheduled) 防止同一轮重复提交协程任务；
  - 没有待执行任务时不创建协程，避免空转；
  - 协程体没有机会执行时（作用域已取消 / 分发失败）复位 `scheduled`，否则后续写入会被永久短路；
    启动本身失败属于环境错误，复位后原样抛出，保持可观测。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

---

<a id="f-flushtasks"></a>
### `flushTasks()`

**internal** · 私有函数

批量执行当前积压的任务。

- **关键设计点**：
  - 先快照再清空，执行期间新产生的任务留到下一轮处理；
  - 单个任务的异常被隔离记录，不影响同批其他任务。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

---

## 本文件符号

| 符号 | 可见性 | 锚点 |
|---|---|---|
| `schedulerScope` | internal | [p-schedulerscope](#p-schedulerscope) |
| `resetSchedulerScope` | internal | [f-resetschedulerscope](#f-resetschedulerscope) |
| `scheduleFlush` | internal | [f-scheduleflush](#f-scheduleflush) |
| `flushTasks` | internal, private | [f-flushtasks](#f-flushtasks) |
