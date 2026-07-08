# JdcrWebView Bridge 架构与使用文档

一套「协议层自己设计、底层传输可替换」的 Android WebView ↔ H5 通信桥。业务与 H5 都不感知具体传输实现(JsInterface / WebMessagePort / DSBridge …),底层随时可替换。

---

## 目录

- [1. 设计理念](#1-设计理念)
- [2. 整体架构](#2-整体架构)
- [3. 分层与核心概念](#3-分层与核心概念)
- [4. 通信时序](#4-通信时序)
- [5. 协议格式](#5-协议格式)
- [6. 快速开始](#6-快速开始)
- [7. 编写业务插件](#7-编写业务插件)
- [8. H5 侧接入](#8-h5-侧接入)
- [9. Transport 选择与自定义](#9-transport-选择与自定义)
- [10. 安全](#10-安全)
- [11. 线程模型](#11-线程模型)
- [12. 生命周期与资源释放](#12-生命周期与资源释放)
- [13. 错误码](#13-错误码)
- [14. 扩展点速查](#14-扩展点速查)
- [15. 常见问题](#15-常见问题)

---

## 1. 设计理念

不要把设计绑定在 DSBridge、`addJavascriptObject`、`callHandler` 这些具体 API 上——它们只是 **transport(传输)**。真正稳定的是自己定义的 **Bridge 协议**。

因此本库遵循三条原则:

1. **Native 只暴露一个入口**,不向 H5 注入多个 JS 对象。
2. **H5 不感知 DSBridge**,只认 `window.NativeBridge`。
3. **业务不感知 `addJavascriptInterface`**,只认 `bridge.register(plugin)` / `bridge.postEvent(...)`。

底层今天用 JsInterface,明天换 WebMessagePort,协议层、插件、H5 全都不用动。

---

## 2. 整体架构

```
┌───────────────────────────── H5 ─────────────────────────────┐
│  window.NativeBridge.invoke(method, params, options) => Promise │
│  window.NativeBridge.on(event, listener)                        │
│  window.__nativeBridgeDispatch(raw)   ← native 派发入口          │
└───────────────────────────────────────────────────────────────┘
                    ▲ 注入 glue          │ 收发消息
                    │                     ▼
┌───────────────────────────── Transport(可替换)────────────────┐
│  BridgeTransport                                                │
│    ├── JsInterfaceTransport   (addJavascriptInterface,默认兜底) │
│    ├── WebMessageTransport    (AndroidX WebViewCompat,更安全)   │
│    └── (自定义: DsBridgeTransport / UrlSchemeTransport …)        │
└───────────────────────────────────────────────────────────────┘
                    │ receiveFromJs(raw)  ▲ sendToJs(raw)
                    ▼                     │
┌───────────────────────────── BridgeEngine ─────────────────────┐
│  register(plugin) / unregister(ns)                              │
│  receiveFromJs(raw) → 找到插件 → 回执去重 → transport.sendToJs   │
│  postEvent(event, payload)                                      │
│  codec: BridgeCodec (JsonBridgeCodec 默认)                      │
└───────────────────────────────────────────────────────────────┘
                    │ dispatch
                    ▼
┌───────────────────────────── Plugins(业务)────────────────────┐
│  DevicePlugin(namespace="device")                              │
│  AudioPlugin(namespace="audio")                                │
│  …                                                              │
└───────────────────────────────────────────────────────────────┘
```

对外由 `JdcrWebView`(一个 `FrameLayout`)统一封装,内部持有 `BridgeWebView`、`BridgeEngine` 与选定的 `BridgeTransport`。

---

## 3. 分层与核心概念

| 层         | 类型                              | 职责                                                       |
|------------|-----------------------------------|------------------------------------------------------------|
| 容器       | `JdcrWebView` / `IJdcrWebView`     | 对外唯一入口,组合 WebView + Engine + Transport            |
| 调度       | `BridgeEngine`                    | 不感知传输、不感知业务,负责分发、回执去重、异常兜底       |
| 协议       | `BridgeRequest` / `BridgeResponse`| 请求/回执数据模型                                          |
| 编解码     | `BridgeCodec` / `JsonBridgeCodec` | 原始字符串 ↔ 协议对象,可替换为 protobuf 等                |
| 业务       | `BridgePlugin` / `BridgeResponder`| 一个 namespace 一个插件,回调式回执(不强制协程)          |
| 传输       | `BridgeTransport`                 | 底层收发通道,可替换                                       |
| JS 胶水    | `BridgeScripts`                   | 注入 H5 的 `window.NativeBridge` 协议实现                  |

### 关键类速览

- **`BridgeEngine`**:核心调度器。
  - `register(plugin)` / `unregister(namespace)`
  - `receiveFromJs(raw)`:H5 → Native 入口(任意线程)
  - `postEvent(event, payload)`:Native → H5 单向广播
- **`BridgePlugin`**:业务能力单元。
  - `namespace`:如 `"device"`,方法名约定 `"device.xxx"`
  - `canHandle(method)`:默认按 namespace 前缀匹配
  - `handle(request, responder)`:处理并回执(同步/异步均可)
- **`BridgeResponder`**:回执器(`fun interface`),配套扩展 `success(...)` / `failure(...)`。
- **`BridgeTransport`**:`attach` / `onPageStarted` / `sendToJs` / `release`。

---

## 4. 通信时序

### 4.1 H5 调用 Native(request / response)

```
H5                     Transport            BridgeEngine          Plugin
 │ invoke("device.getInfo") │                    │                   │
 │  (Promise, 生成 id)       │                    │                   │
 │──── postMessage(json) ───▶│                    │                   │
 │                           │─ receiveFromJs ───▶│                   │
 │                           │                    │─ canHandle? ────▶ │
 │                           │                    │─ handle(req, cb) ▶│
 │                           │                    │                   │ (可异步)
 │                           │                    │◀── responder ─────│
 │                           │◀── sendToJs(json) ─│ (回执去重)         │
 │◀── __nativeBridgeDispatch │                    │                   │
 │  Promise.resolve(body)    │                    │                   │
```

### 4.2 Native 广播事件(event,单向)

```
Native                     BridgeEngine        Transport            H5
 │ postEvent("work.loaded")  │                   │                   │
 │──────────────────────────▶│─ encodeEvent ────▶│─ sendToJs ───────▶│
 │                           │                   │  __nativeBridgeDispatch
 │                           │                   │  listeners["work.loaded"](payload)
```

---

## 5. 协议格式

统一 JSON(由 `JsonBridgeCodec` 定义,可替换):

**请求(H5 → Native)**

```json
{ "id": "l7x2_1_ab12cd", "type": "request", "method": "device.getInfo", "params": { "k": "v" } }
```

**回执(Native → H5)**

```json
{ "id": "l7x2_1_ab12cd", "type": "response", "status": 0, "body": { "brand": "..." }, "message": null }
```

**事件(Native → H5)**

```json
{ "type": "event", "event": "work.loaded", "payload": { "id": 123 } }
```

- `status == 0` 表示成功,H5 侧 `Promise.resolve(body)`;非 0 则 `reject(整条消息)`。
- `id` 由 H5 生成,用于回执匹配,保证同一次 `invoke` 只被 resolve/reject 一次。

---

## 6. 快速开始

### 6.1 依赖

`jdcrwebview/build.gradle.kts` 已包含:

```kotlin
dependencies {
    api(jdcr.jdcr.dev.base)
    implementation("androidx.webkit:webkit:1.11.0") // WebMessageTransport 需要
}
```

### 6.2 在页面中使用

```kotlin
val jdcrWebView = JdcrWebView(context)

jdcrWebView
    .register(DevicePlugin())
    .register(AudioPlugin())

// 可选:显式指定 transport(必须在 load 之前)
// jdcrWebView.setup(WebMessageTransport(setOf("https://your.h5.com")))

// 可选:设置业务自己的 WebViewClient(bridge 回调会被内部先行处理再转发)
// jdcrWebView.setWebViewClient(myClient)

jdcrWebView.load("https://your.h5.com")

// Native 主动通知 H5
jdcrWebView.postEvent("work.loaded", mapOf("id" to 123))

// 页面销毁
jdcrWebView.destroy()
```

> 不调用 `setup(...)` 时,库会自动选择 transport:设备支持 `WEB_MESSAGE_LISTENER` 则用更安全的 `WebMessageTransport`,否则回退 `JsInterfaceTransport`。

### 6.3 在 XML 中使用

```xml
<com.jdcr.jdcrwebview.JdcrWebView
    android:id="@+id/jdcrWebView"
    android:layout_width="match_parent"
    android:layout_height="match_parent" />
```

---

## 7. 编写业务插件

一个 namespace 一个插件,只需实现 `BridgePlugin`。`handle` 支持同步或异步——异步时在任意线程回调 `responder` 即可(协程/线程/RxJava 都行,库不替你选)。

```kotlin
class DevicePlugin : BridgePlugin {

    override val namespace: String = "device"

    override fun handle(request: BridgeRequest, responder: BridgeResponder) {
        when (request.action) { // "device.getInfo" -> action = "getInfo"
            "getInfo" -> responder.success(
                request.id,
                JSONObject().apply {
                    put("brand", Build.BRAND)
                    put("model", Build.MODEL)
                    put("sdkInt", Build.VERSION.SDK_INT)
                },
            )

            "echo" -> {
                val text = request.params?.optString("text").orEmpty()
                responder.success(request.id, JSONObject().put("echo", text))
            }

            else -> responder.failure(
                request.id,
                BridgeStatus.NOT_FOUND,
                "unknown method: ${request.method}",
            )
        }
    }

    override fun onRelease() {
        // 释放插件持有的资源(可选)
    }
}
```

### 异步示例(协程)

```kotlin
class AudioPlugin(private val scope: CoroutineScope) : BridgePlugin {
    override val namespace = "audio"

    override fun handle(request: BridgeRequest, responder: BridgeResponder) {
        when (request.action) {
            "download" -> scope.launch(Dispatchers.IO) {
                val result = runCatching { doDownload(request.params) }
                result
                    .onSuccess { responder.success(request.id, it) }
                    .onFailure { responder.failure(request.id, message = it.message) }
            }
            else -> responder.failure(request.id, BridgeStatus.NOT_FOUND)
        }
    }
}
```

### 插件约定

- 方法名统一 `"$namespace.action"`,`request.namespace` / `request.action` 已帮你拆好。
- 同一请求 **只应回执一次**;重复回执会被 Engine 忽略并打日志。
- `handle` 里抛出的异常会被 Engine 捕获,自动转成 `500` 错误回执,H5 的 Promise 会 reject。

---

## 8. H5 侧接入

H5 **无需引入任何文件**,`window.NativeBridge` 由 native 在页面加载时(document-start)自动注入。

```js
// 调用 native,返回 Promise
const info = await window.NativeBridge.invoke('device.getInfo')

// 带参数与超时(ms)
try {
  const res = await window.NativeBridge.invoke('device.echo', { text: 'hi' }, { timeout: 5000 })
  console.log(res.echo)
} catch (err) {
  // err 形如 { id, type:'response', status, message } 或超时 { status: 408, message }
  console.warn('invoke failed:', err.status, err.message)
}

// 监听 native 事件,返回取消函数
const off = window.NativeBridge.on('work.loaded', payload => {
  console.log('work loaded', payload)
})
// off()            // 取消该监听
// NativeBridge.off('work.loaded')  // 也可直接按事件名取消
```

### API

| API | 说明 |
|-----|------|
| `invoke(method, params?, options?) => Promise` | 调用 native;`options.timeout` 为毫秒,>0 时超时 reject(`status: 408`) |
| `on(event, listener) => off()` | 监听事件,返回取消函数 |
| `off(event)` | 按事件名取消监听 |

> `invoke` 在 transport 尚未就绪时会自动排队,glue 注入后自动 flush,页面早期调用不会丢。

---

## 9. Transport 选择与自定义

### 内置

| Transport | 底层 | 兼容性 | 安全性 | 适用 |
|-----------|------|--------|--------|------|
| `JsInterfaceTransport` | `addJavascriptInterface` + `evaluateJavascript` | 全部(minSdk 24+) | 一般(暴露给所有 frame) | 兼容老设备、成本最低,默认兜底 |
| `WebMessageTransport` | `WebViewCompat.addWebMessageListener` | 需 `WEB_MESSAGE_LISTENER` 特性 | 更好(支持 origin 白名单、走 MessagePort) | 现代设备、安全要求高 |

自动选择逻辑(不调用 `setup` 时):

```kotlin
if (WebMessageTransport.isSupported()) WebMessageTransport() else JsInterfaceTransport()
```

### 自定义 Transport

实现 `BridgeTransport` 即可接入任意底层(如 DSBridge、URL Scheme):

```kotlin
class DsBridgeTransport : BridgeTransport {
    override fun attach(webView: WebView, engine: BridgeEngine) {
        // 1) 注入 BridgeScripts.CORE + 你的 binding 段
        // 2) 把 H5 消息转交 engine.receiveFromJs(raw)
    }
    override fun onPageStarted(webView: WebView) { /* document-start 不可用时兜底注入 */ }
    override fun sendToJs(message: String) { /* 主线程把 message 投递给 H5 */ }
    override fun release() { /* 解绑资源 */ }
}

jdcrWebView.setup(DsBridgeTransport())
```

关键约束:

- `sendToJs` 必须在主线程执行 `evaluateJavascript`(库内置实现已用 `Handler(mainLooper)` 保证)。
- 接收侧统一调用 `engine.receiveFromJs(raw)`,协议层与业务层零改动。
- glue 注入建议优先 document-start(`WebViewCompat.addDocumentStartJavaScript`),不支持时在 `onPageStarted` 兜底(见 `ScriptInjector`)。

---

## 10. 安全

- **`WebMessageTransport` 支持 `allowedOriginRules`**,可精确控制哪些来源能访问 bridge:

  ```kotlin
  jdcrWebView.setup(WebMessageTransport(setOf("https://your.h5.com")))
  ```

  > 默认值为 `"*"`(等价 JsInterface 的暴露范围)。**上线前强烈建议收紧为具体域名白名单。**

- `JsInterfaceTransport` 会把入口暴露给页面内所有 frame(包括第三方 iframe)。若安全要求高,优先用 `WebMessageTransport`。
- `BridgeWebView` 默认关闭了 `allowFileAccess` / `allowContentAccess`。
- 建议对插件返回的数据做最小化暴露,不要把敏感 native 能力放在无鉴权的 namespace。

---

## 11. 线程模型

- `JavascriptInterface.postMessage` 运行在 WebView 的 **JavaBridge 线程**,不是主线程。
- `BridgeEngine.receiveFromJs` 因此可能在任意线程被调用;它本身线程安全:
  - 插件表用 `CopyOnWriteArrayList`
  - 回执去重用 `ConcurrentHashMap.newKeySet()`
- 插件的 `handle` 默认在调用线程执行;若做耗时操作请自行切线程,并在完成后回调 `responder`(任意线程均可)。
- 所有 `sendToJs`(即 `evaluateJavascript` / `replyProxy.postMessage`)由 transport 统一 `post` 到主线程执行。

---

## 12. 生命周期与资源释放

```kotlin
override fun onDestroy() {
    jdcrWebView.destroy() // 释放 transport、engine(会回调每个插件的 onRelease)、并销毁 WebView
    super.onDestroy()
}
```

`destroy()` 会:

1. `transport.release()`:移除注入、解绑 JS 入口 / MessageListener、清理 Handler。
2. `engine.release()`:回调各插件 `onRelease()`、清空插件与 pending、解绑 transport。
3. 从容器移除并 `WebView.destroy()`。

---

## 13. 错误码

定义于 `BridgeStatus`:

| 常量 | 值 | 含义 |
|------|----|------|
| `OK` | 0 | 成功 |
| `BAD_REQUEST` | 400 | 请求非法 |
| `NOT_FOUND` | 404 | 方法/插件未找到 |
| `TIMEOUT` | 408 | H5 侧 `invoke` 超时(前端产生) |
| `ERROR` | 500 | 插件处理异常(含未捕获异常) |

H5 侧:`status === 0` → resolve;其余 → reject 整条消息。

---

## 14. 扩展点速查

| 我想…… | 做法 |
|--------|------|
| 新增一个业务能力 | 实现 `BridgePlugin`,`jdcrWebView.register(plugin)` |
| 换底层通信方式 | 实现 `BridgeTransport`,`jdcrWebView.setup(transport)` |
| 换协议编码(如 protobuf) | 实现 `BridgeCodec`,构造 `BridgeEngine(codec)`(需自定义容器接线) |
| Native 主动推事件给 H5 | `jdcrWebView.postEvent(event, payload)` |
| 收紧来源安全 | `WebMessageTransport(allowedOriginRules = setOf("https://..."))` |
| 复用自己的 WebViewClient | `jdcrWebView.setWebViewClient(client)` |
| 拿到底层 WebView 做高级配置 | `jdcrWebView.webView` |

---

## 15. 常见问题

**Q: H5 调用没反应?**
- 确认页面已通过 `JdcrWebView.load(...)` 加载(会触发 `ensureAttached()` 注入 glue)。
- 确认方法名是 `"namespace.action"` 且已 `register` 对应插件。
- 用 `WebMessageTransport` 时确认 `allowedOriginRules` 包含当前页面来源。

**Q: `invoke` 一直 pending?**
- 插件可能没回执或回执了错误的 `id`。检查 `handle` 每个分支都调用了 `responder`。
- H5 侧可传 `options.timeout` 兜底,超时会 reject(`status: 408`)。

**Q: 早于页面脚本调用 `invoke` 会丢吗?**
- 不会。glue 未就绪时消息进入 `window.__jdcrBridgeQueue`,注入完成后自动 flush。

**Q: 想同时支持新老设备?**
- 默认自动选择即可:新设备走 `WebMessageTransport`,老设备回退 `JsInterfaceTransport`,H5 与插件代码完全一致。

**Q: 多个插件能否处理同一 namespace?**
- 不建议。`register` 会移除同名 namespace 的旧插件;`receiveFromJs` 取第一个 `canHandle` 命中的插件。
