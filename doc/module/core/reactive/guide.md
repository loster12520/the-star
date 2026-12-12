# core/reactive 快速上手

> 目标：照着走完，你能用 `core/reactive` 写出一个「值变了界面自动更新」的页面，并知道每个 API 什么时候用。
> 原理部分不在这里，见 [architecture.md](architecture.md)；逐个 API 见 [api.md](api.md)。

## 0. 前置条件

- Kotlin/JS 项目（`js(IR) { browser() }`），JDK 17+、Gradle 用仓库自带的 wrapper。
- 在 `settings.gradle.kts` 里已经 `include(":core:reactive")`。
- 使用方模块加依赖：

```kotlin
// your-app/build.gradle.kts
kotlin {
    js(IR) { browser() }
    sourceSets {
        jsMain.dependencies {
            implementation(project(":core:reactive"))
        }
    }
}
```

可用的公开 API 很小：`signal`、`memo`、`effect`、`consume`、`untrack`、`batch` 六个工厂函数，
`Signal`、`Memo`、`Effect`、`ValueConsumer` 四个门面类型，`Value` 值抽象，
外加 `Disposable` 接口和两个异常。
**没有 `computed`，也没有 `Signal(...)` 构造器**——后者是 `internal`，只能用 `signal(...)` 创建。

## 1. 五分钟跑通

```kotlin
import org.lignting.thestar.reactive.*

fun main() {
    val count = signal(0)
    val doubled = memo { count.value * 2 }

    effect {
        println("count=${count.value}, doubled=${doubled.value}")
    }
    // 创建时立即同步执行一次：count=0, doubled=0

    count.value = 1
    count.value = 2
    // 两次写入都在同一个同步块里，flush 被合并；微任务结束后只打印一次 count=2, doubled=4
}
```

这段代码已经覆盖了三个核心概念：

| 概念 | 写法 | 说明 |
|---|---|---|
| 值源 | `signal(0)` | 可读写，写入后通知下游 |
| 派生 | `memo { ... }` | 纯计算，读到什么就依赖什么 |
| 副作用 | `effect { ... }` | 创建即执行，之后在上游变更时重新执行 |

## 2. 用 `memo` 表达派生状态

```kotlin
val first = signal("Ada")
val last = signal("Lovelace")
val fullName = memo { "${first.value} ${last.value}" }

println(fullName.value)   // Ada Lovelace
first.value = "Grace"
println(fullName.value)   // Grace Lovelace
```

- `memo` 默认**惰性**：没人读就不算，读到过期值才重算。
- 依赖是**动态**的：这次执行读了 `first` 和 `last`，下次执行读什么就依赖什么，旧的边会自动摘掉。
- 依赖链可以任意长：`memo` 里读另一个 `memo` 完全合法。

## 3. 绑定 DOM

```kotlin
import kotlinx.browser.document
import org.lignting.thestar.reactive.effect
import org.lignting.thestar.reactive.signal
import org.w3c.dom.HTMLElement

fun bindCounter() {
    val count = signal(0)
    val label = document.getElementById("count") as HTMLElement
    val button = document.getElementById("inc") as HTMLElement

    // 每次 count 变化，微任务里更新一次文本
    effect { label.textContent = count.value.toString() }

    button.addEventListener("click", { count.value += 1 })
}
```

页面结构只要有两个元素：

```html
<span id="count">0</span>
<button id="inc">+1</button>
```

要点：**`effect` 里读到的任何响应式值都会被自动追踪**，不需要手写订阅/解绑。
一个 `effect` 对应一个「渲染块」，块越小更新越细。

## 4. 用 `batch` 合并一次刷新

```kotlin
val firstName = signal("Ada")
val lastName = signal("Lovelace")

effect { println("${firstName.value} ${lastName.value}") }   // 先打印一次 Ada Lovelace

batch {
    firstName.value = "Grace"
    lastName.value = "Hopper"
}
// 只打印一次 Grace Hopper；没有 batch 就会打印两次中间态
```

- `batch` 可以嵌套，只有最外层结束才触发一次 flush。
- 中途抛异常也不会让计数器失衡（finally 里复位），但**已经发生的写入不会回滚**。
- `batch` 是同步 API，内部不要放 `suspend` 调用。

## 5. 用 `untrack` 读值但不订阅

```kotlin
val count = signal(0)
val verbose = signal(false)

effect {
    val value = count.value                     // 订阅：count 变了要重跑
    val prefix = untrack { verbose.value }      // 只读快照：verbose 变了不重跑
    if (prefix) println("verbose: $value")
}
```

典型用途：日志开关、埋点上下文、只在某个分支里用一次的配置值。

## 6. 什么时候用 `eager = true`

```kotlin
data class Item(val price: Double)

val items = signal(listOf<Item>())
val total = memo(eager = true) { items.value.sumOf { it.price } }
```

| | 惰性（默认） | `eager = true` |
|---|---|---|
| 何时计算 | 被读取且过期时 | 构造时 + 上游变更时立即算 |
| 值没变化 | 下游仍然被标脏 | 不再向下游传播（见 architecture 第 5 节） |
| 适合 | 大多数派生值 | 被大量下游共享、且经常「变了但结果不变」的聚合值 |

不确定就用默认惰性——它是零成本起点。

## 7. 把值交给宿主写入：`consume`

`effect` 适合「自己动手写」；当写入端由外部注入（例如样式运行时把结果交给宿主）时，用 `consume`：

```kotlin
import org.lignting.thestar.reactive.consume
import org.lignting.thestar.reactive.signal

val width = signal(4)
val visible = signal(true)
val host = document.getElementById("box") as HTMLElement

val binding = consume(
    sources = listOf(width, visible),
    compute = { if (visible.value) "${width.value}px" else "0" },
    write = { value -> host.style.setProperty("--w", value) },
)
// 创建时同步写入一次；之后改 width / visible，微任务里再写一次

binding.dispose()   // 停止订阅
```

| | `effect` | `consume` |
|---|---|---|
| 依赖来源 | 执行时自动追踪 | 只在 `sources` 里显式声明 |
| 输出 | 自己执行整段代码 | 算出一个值交给 `write` |
| 初始执行 | 同步，异常被吞进日志 | 同步，异常抛给调用方 |
| 适合 | 组件内自闭环的副作用 | 把结果交给宿主（DOM、样式、埋点） |

- 常量也能放进 `sources`：它没有节点，不参与订阅，只作为计算输入。
- 只有 `Signal` / `Memo` 会被订阅；自定义 `Value` 实现只当作常量，需要响应变化时用 signal/memo 包装。
- `compute` 里读到的值如果不在 `sources` 里，**不会**触发重算——这是显式订阅的代价，也是它的确定性。
- `compute` 结果与上次成功写入相同时不会调用 `write`，所以 `compute` 要保持纯函数。
- **不要**在 `write` 里写回 `sources` 里的订阅源：自反馈会被忽略并打印一条 warn，否则微任务队列会无限循环。

## 8. 生命周期：记得释放

```kotlin
class CounterWidget(private val host: HTMLElement) {
    private val count = signal(0)
    private lateinit var stop: Effect

    fun bind() {
        stop = effect { host.textContent = count.value.toString() }
    }

    fun unbind() {
        stop.dispose()   // 停止监听并清理依赖
        count.dispose()  // 可选：图里没有其他人引用时一并释放
    }
}
```

- `Effect.dispose()`：停止监听、从待执行队列移除，之后写入不再触发它。
- `ValueConsumer.dispose()`：停止订阅、从待执行队列移除，之后上游写入不再触发写入回调。
- `Memo.dispose()`：断开上游、清空下游，等于从图里摘除。
- `dispose` 幂等，重复调用安全；但**不要释放后继续读 `memo.value`**——它的依赖已经没了。

## 9. 给自己的用法写测试

异步行为必须用测试调度器驱动，否则「写完立刻断言」永远拿到旧值：

```kotlin
class CounterTest {
    @Test
    fun `effect flushes after write`() = runTest {
        resetSchedulerScope(this)     // 把调度器换成 TestScope，并清理全局残留
        val count = signal(0)
        var seen = -1
        val stop = effect { seen = count.value }

        assertEquals(0, seen)          // 创建时同步执行过一次
        count.value = 1
        assertEquals(0, seen)          // 还没 flush
        runCurrent()                   // 驱动微任务
        assertEquals(1, seen)

        stop.dispose()
    }
}
```

> `resetSchedulerScope` 是 `internal`，只有与本模块同包的测试能直接调用。
> 外部模块测试自己的响应式代码时，请在自己的测试里用 `Dispatchers.setMain` 提供 Main，
> 或者把测试放进 `core/reactive` 的 `jsTest` 源集。

## 10. 常见坑

1. **`effect` 创建时就同步执行一次**，不是「等第一次变更」。初始化逻辑可以直接写在里面。
2. **写完不会立刻看到结果**：flush 在微任务里。同步代码里连续断言会失败，测试要 `runCurrent()`，浏览器里等一帧。
3. **同值写入不会触发任何东西**。赋一个 `equals` 判等的值（包括内容相同的新 `data class` 实例）等于没写；要让它变，请让新值与旧值不相等（例如换一个字段）。
4. **`UninitializedException` 是防御性异常**：节点在成功算出缓存值之前被读取时抛出。正常走 `memo.value`（失败会直接抛你的回调异常）不会碰到它；只有绕开门面直接操作 internal 节点时才可能出现。
5. **自引用会抛 `CircularDependencyException`**：`memo { m.value + 1 }` 这种写法在运行期被拦截，不会 StackOverflow。
6. **Node / 无 DOM 环境下没有 `Dispatchers.Main`**：不换调度器的话，第一次写入就会抛异常。测试永远先 `resetSchedulerScope(this)`。
7. **忘记 `dispose` 会泄漏**：effect 会一直挂在信号的下游集合里，直到进程结束。
8. **不要用 `Signal(...)` 或 `computed`**：前者是 `internal` 构造器，后者根本不存在。仓库里的 `example/clock` 已按当前 API 修正，可以直接照着抄。
9. **`consume` 的 `sources` 是唯一触发源**：`compute` 里顺手读的 signal 不会订阅，漏写就会「改了不更新」；常量放进去只是为了计算时能读到。
10. **`consume` 初始计算失败会直接抛出来**，且不会留下订阅；`effect` 的初始异常则是记日志后吞掉。两者语义不同，别混着用。
11. **`write` 不要写回自己的订阅源**：会形成自反馈，被忽略并告警；确实需要双向绑定请拆成两个方向或显式判断等值。

## 11. 下一步

- 想理解「为什么这么设计」→ [architecture.md](architecture.md)
- 想查某个 API 的确切签名与异常 → [api.md](api.md) 或 [api/index.md](api/index.md)
- 想在真实页面上看完整用法 → 仓库里的 `example/clock`
