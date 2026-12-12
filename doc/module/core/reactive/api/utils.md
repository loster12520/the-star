# API · utils.kt

> **来源**：`core/reactive/src/jsMain/kotlin/org/lignting/thestar/reactive/utils.kt` 的 KDoc 提取。
> 本文件是人工摘录，**改源码注释时必须同步本文件**；条目不得新增源码里没有的结论。
> [返回 API 速览](../api.md) · [原理剖析](../architecture.md) · [快速上手](../guide.md)

只放失败类型与日志，没有业务逻辑。

---

<a id="t-uninitializedexception"></a>
### `class UninitializedException(message: String) : RuntimeException`

**公开** · 异常

未初始化异常。当节点在完成首次计算前被读取时抛出。

| 标签 | 内容 |
|---|---|
| `@param message` | 报错信息 |
| `@since` | 0.0.1 |

---

<a id="t-circulardependencyexception"></a>
### `class CircularDependencyException(message: String) : RuntimeException`

**公开** · 异常

循环依赖异常。当 [ObservedNode](core.md#t-observednode) 的计算过程直接或间接读取回自身时抛出，
避免无限递归最终以 `StackOverflowError` 收场。

| 标签 | 内容 |
|---|---|
| `@param message` | 报错信息 |
| `@since` | 0.0.1 |

---

<a id="f-uninitializedexception"></a>
### `KClass<T>.uninitializedException(): UninitializedException`

**公开** · 扩展函数

根据当前类返回一个未初始化异常。

| 标签 | 内容 |
|---|---|
| `@receiver` | 当前类的 `KClass` 对象 |
| `@return` | 异常对象 |
| `@since` | 0.0.1 |

---

<a id="f-circulardependencyexception"></a>
### `KClass<T>.circularDependencyException(): CircularDependencyException`

**internal** · 扩展函数

根据当前类返回一个循环依赖异常。

| 标签 | 内容 |
|---|---|
| `@receiver` | 当前类的 `KClass` 对象 |
| `@return` | 异常对象 |
| `@since` | 0.0.1 |

---

<a id="p-logger"></a>
### `val logger: KLogger`

**internal** · 顶层属性

[KotlinLogging](https://github.com/oshai/kotlin-logging) 提供的统一 logger 接口，
让用户自己去选择要打印什么层级的日志。

| 标签 | 内容 |
|---|---|
| `@since` | 0.0.1 |

> [effect](index.md#f-effect) 的首轮执行异常、[flushTasks](scheduler.md#f-flushtasks)
> 里单个任务的异常，都只在这里记日志，不会抛给调用方。

---

## 本文件符号

| 符号 | 可见性 | 锚点 |
|---|---|---|
| `UninitializedException` | public | [t-uninitializedexception](#t-uninitializedexception) |
| `CircularDependencyException` | public | [t-circulardependencyexception](#t-circulardependencyexception) |
| `KClass.uninitializedException` | public | [f-uninitializedexception](#f-uninitializedexception) |
| `KClass.circularDependencyException` | internal | [f-circulardependencyexception](#f-circulardependencyexception) |
| `logger` | internal | [p-logger](#p-logger) |
