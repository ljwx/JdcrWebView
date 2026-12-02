# JdcrHybrid

面向 Android 的 Hybrid 容器骨架。一个 `Hybrid` 持有一台 WebView，可以离屏加载、在 Activity 或 Fragment 之间转移，并在同一台 WebView 上依次加载不同网页。示例提供 Android System WebView 和可选的 AndroidX WebMessage 桥。首次接入，建议跟着搜索示例观察预加载、挂载和换页。[Android 使用指南](docs/getting-started.md)

## 从场景推导职责

ToolsSDK 的 `PreloadRegistry` 按工具类型保存预加载实例，还记录作品过期和销毁标志。`CTDSWebView` 已经使用 `MutableContextWrapper` 支持宿主变化。这两个做法给出了重构的出发点。WebView 可以在宿主出现前创建，也可以在宿主离开后继续持有。作品状态和实例保留策略由使用它的业务决定。

| 场景 | 哪些对象应该继续存活 | 哪些对象应该结束 |
| --- | --- | --- |
| 预加载完成后进入 Fragment | Hybrid、WebView、当前文档、JS 运行状态 | 进入页面前的等待任务可独立结束 |
| 把同一张网页从 Activity A 移到 B | Hybrid、WebView、当前文档、JS 运行状态 | A 的挂载、A 的 Context 引用、属于 A 的调用 |
| 在 B 上从 URL 1 加载到 URL 2 | Hybrid、WebView、B 的挂载 | URL 1 的桥、插件、权限和未完成的调用 |
| 同时展示两个独立页面 | 两个各自拥有 WebView 的 Hybrid | 每端独立决定何时关闭 |

从这几种变化可以推导出三个生命周期。

- **`com.jdcr.hybrid.Hybrid`** 拥有 WebView。页面打开前可以由业务创建，业务会话结束时调用 `close()`。上版使用 `reuseKey`、`retain` 和容量决定实例何时复用。现在调用方只要持有同一个对象就能复用，两个页面则各自创建。代价是调用方要选好持有者并负责释放，例如同一功能流程的协调对象。
- **`com.jdcr.hybrid.HostLease`** 拥有一次挂载。换到 B 会先结束 A 的 Lease，再建立 B 的 Lease。同一个 Lease 可以跨多次文档加载。这样 A 迟到的销毁事件和取消操作仍只对 A 生效。
- **`com.jdcr.hybrid.internal.DocumentSession`** 拥有一次主文档的通信和任务。一个 URL 可以加载多次，每次都需要重新确定就绪条件和权限，启用桥时还会建立新的通信入口。`Hybrid.Document` 是调用方得到的就绪句柄。它追踪自己那次加载，调用方可以准确知道失败发生在哪一轮。

三层交叉的地方是一次 JS 调用。发起调用时，它绑定当时的 Lease 和文档。换宿主或者换文档，旧调用都会结束。已经交给网页或业务服务执行的操作是否能终止，由对应协议和实现决定。

## 使用方式

Provider 可以与应用或业务会话同寿命。宿主应用需要声明网络权限。所有创建和挂载操作在 Android 主线程执行。

```kotlin
val provider = HybridProvider(
    context = applicationContext,
    allowedOrigins = setOf("https://h5.example.com"),
    allowUrl = {
        it == "https://h5.example.com/help" || it == "https://h5.example.com/faq"
    }
)
val hybrid = provider.create()
val help = Hybrid.PageRequest("https://h5.example.com/help")

// 在页面出现前，由业务会话的协程发起预加载。
val preloading = sessionScope.async { hybrid.preload(help) }

// Fragment 使用自身 View 的生命周期；Activity 可以直接作为 LifecycleOwner。
val hostA = AndroidHost(requireContext(), binding.webContainer, viewLifecycleOwner)
val leaseA = hybrid.attach(hostA)
```

宿主可以在预加载过程中挂载。需要等待这一轮预加载时，可以在协程里调用 `preloading.await()`。直接打开且无需预加载时，用 `hybrid.load(help)`，再在协程里等待返回的 `Document.awaitReady()`。

```kotlin
// 第二个 Activity 或 Fragment 接续同一张网页。旧宿主也可以先自行退出。
val leaseB = hybrid.transfer(hostB)

// 宿主 B 继续持有同一台 WebView，网页开始一轮新的加载。
val faq = hybrid.load(Hybrid.PageRequest("https://h5.example.com/faq"))
viewLifecycleOwner.lifecycleScope.launch { faq.awaitReady() }

// 同时展示另一个页面时，由另一个业务持有者管理它。
val secondHybrid = provider.create()
```

`AndroidHost` 会在生命周期销毁时关闭自己的 Lease。页面隐藏或 Fragment 的 View 被销毁后，业务持有的 Hybrid 仍可以再次挂载。在业务会话结束时，由持有者在主线程调用 `hybrid.close()`。

## 准备稳定下来的 API

| 接口 | 行为约定 |
| --- | --- |
| `load(request)` | 每次开启一轮主文档加载，即使请求和 URL 相同。当前挂载继续有效。 |
| `preload(request)` | 当前健康文档的完整请求相同时，共用这一轮启动。传入不同请求会替换当前文档。需要保留两张网页时使用两个 Hybrid。 |
| `Document.awaitReady()` | 普通页等引擎报告主文档加载完成，启用桥的页面等本轮 JS 握手。ToolsSDK 的作品打开成功由业务另行确认。 |
| `attach(host)` / `transfer(host)` | 同时只允许一个宿主。已有挂载时 `attach` 报错，`transfer` 显式结束旧挂载。 |
| `HostLease.close()` / `Hybrid.close()` | 前者结束挂载，后者释放整台 WebView，均可重复调用。 |
| `HostLease.callJs()` | 启用桥时等当前文档就绪，再调用 H5。普通页立即返回 JS_BRIDGE_DISABLED 错误。 |

UI 对象的创建、加载、挂载、可见性和释放操作由主线程串行处理。挂起的预加载、就绪等待和调用会切到 UI 调度器。等待超时只结束当前等待者。文档的启动时限由 `PageRequest.startupTimeoutMs` 负责。加载、绑定或握手失败可以在原 Hybrid 再开一轮。渲染器失效会关闭整个 Hybrid，由业务重新创建。参数错误、URL 被策略拒绝或 Transport 工厂创建失败可从 `load` 同步抛出。文档创建后的加载和握手错误由就绪句柄报告。异常消息用于诊断，业务依赖接口的生命周期和成功、失败语义。

第一版的 `Hybrid.Config`、`reuseKey`、`retain` 和容量配置已由 `PageRequest` 与显式实例持有替代。文档加载和宿主挂载现在可以各自独立发生。

## 为什么把引擎与桥分开

`com.jdcr.hybrid.WebEngine` 负责实际 WebView 的加载、挂载、解绑与销毁。Android 的 `adapter.engine.ContextBoundEngine` 在挂载时绑定宿主 Context，解绑后恢复到 Application Context。`adapter.host.AndroidHost` 把 Android 生命周期映射成挂载和可见性。

`com.jdcr.hybrid.Transport` 只负责一轮文档的 JS 协议和回调。即使先后加载的是同源页面，两个文档也必须拥有独立的桥入口。每轮重新创建 Transport 并注销旧入口，让系统 WebView 和 X5 都能遵守同一个约定。ToolsSDK 的 `CTX5WebView` 和 `ICTDSWebView` 可以分别作为渲染容器和旧桥接入的参考。

```kotlin
val x5DsBridge = Hybrid.Backend(x5Engine) { request ->
    createDsBridgeTransport(x5View, request)
}
```

通过 `HybridProvider.additionalBackends` 注册自己的工厂。工厂每次创建一台 View，让 Engine 及后续每一轮的 Transport 工厂共享它。库的示例在创建新 Hybrid 时选择具体组合。替换 X5 或 System 意味着换一台 WebView，已有网页的 JS 内存和视图状态也会随旧实例结束。替换 DSBridge 影响 Transport 和对应的 H5 协议。需要原有 H5 接口时，接入层负责兼容。

`com.jdcr.hybrid.HybridPlugin` 用于注册相机、分享或业务能力。每次加载启用桥的文档时按工厂创建，默认需要正在挂载的宿主。完全独立于 UI 的能力可以将 `requiresHost` 设为 `false`，再由 `PageRequest.allowedMethods` 决定当前文档能调用什么。账号切换时，由业务关闭旧实例并处理 WebView Cookie 和存储。创建两个 Hybrid 只隔离 View 和 JS 会话，Cookie 仍按平台的 WebView 配置管理。

## AndroidX 参考桥与页面导航

由受信的 H5 引入脚本，注册业务方法后发起握手。[jdcr-hybrid.js](src/main/assets/jdcr-hybrid.js)

```javascript
JdcrHybrid.register("page.title", () => document.title);
await JdcrHybrid.connect();
```

桥接只接受允许的 HTTPS 来源和主 Frame。System 参考组合在启用桥的页面上要求运行时 WebView 支持 `WEB_MESSAGE_LISTENER` 和 `DOCUMENT_START_SCRIPT`。前者收发消息，后者让每轮加载拥有独立的通信入口。设备能力在创建本轮 Transport 时检查。普通页使用引擎的主文档完成回调。主文档从原生 `load` 开始，初始的可信重定向由 URL 策略批准。页面内的 SPA 路由可继续使用。页面需要整页跳转时，由宿主取得请求并调用 `load`，使权限、插件和桥一起更新。若平台报告未受控的主文档替换，参考实现会关闭 Hybrid。Android 的导航回调提供 URL，连续加载同一 URL 时，某些迟到的加载错误可能与本轮错误无法区分。就绪握手和 JS 回包仍使用每轮独立的桥。桥的信任单位是整个 HTTPS 来源。URL 策略负责导航，接入方应选择自己控制的来源部署 H5。[AndroidX WebViewCompat](https://developer.android.com/reference/androidx/webkit/WebViewCompat) · [Android WebViewClient](https://developer.android.com/reference/android/webkit/WebViewClient)

## 将来迁到 KMP/CMP

核心的 `Hybrid`、`HostLease`、`DocumentSession` 和几份接口使用 Kotlin、协程和 JSON，可以作为迁入 `commonMain` 的起点。Engine、Transport、Host、UI 调度器的具体实现归平台。CMP 只负责挂载，Android 可用 `AndroidView` 承载容器，组合离开时释放 Lease。跨页面继续持有同一个 Hybrid 时，把它放在比组合更长寿的业务对象里。
