# 第一次使用 JdcrHybrid

打开项目里的搜索 Demo，先停在首页，等到出现“百度预加载完成”再点“打开搜索页”。百度什么时候开始加载？下一步打开 Bing 时，手机里一共创建了几台 WebView？弄清这两个问题，就可以自己写第一个接入页面。

## 一、跟着百度和 Bing 走一遍

用 Android Studio 运行仓库中的 `app`。也可以在仓库根目录运行 `./gradlew :app:installDebug`，然后在设备上打开示例。访问两个站点需要网络。示例模块已经依赖 `implementation(project(":jdcrhybrid"))`，Manifest 也已声明 `android.permission.INTERNET`。

| 你做的事 | 此时 WebView 里有什么 | 谁在显示它 |
| --- | --- | --- |
| 启动 App，停在首页 | SDK 创建一台 WebView，开始加载百度 | 尚未挂到界面 |
| 点“打开搜索页” | 同一个百度页面，加载进度可以继续 | 搜索容器 |
| 点“下一步 · Bing” | 同一台 WebView 开始加载一份新文档 | 原来的搜索容器 |
| 退出当前 Activity | Demo 释放这台 WebView | 本轮演示结束 |

在首页立即点“打开搜索页”再试一次。如果网络较慢，你会看到百度继续加载。两种情况下点击都只触发挂载。界面上的毫秒数从发起加载开始计算，表示等到主文档完成的耗时。[跟读 MainActivity](../../app/src/main/java/com/jdcr/hybrid/MainActivity.kt)

下面是 Demo 三个事件中最值得看的调用。示例的 `onCreate` 在主线程创建 `hybrid`。带有 `preload` 和 `awaitReady` 的语句在协程里执行。实际页面还要处理加载失败与重试，完整处理见上面的 Activity。

```kotlin
val baidu = Hybrid.PageRequest("https://www.baidu.com/", bridgeEnabled = false)
val bing = Hybrid.PageRequest("https://www.bing.com/", bridgeEnabled = false)
val hybrid = DemoPages(applicationContext, ::rendererGone).hybrid

// 首页出现
lifecycleScope.launch { hybrid.preload(baidu) }

// “打开搜索页”点击事件
val lease = hybrid.attach(AndroidHost(this, container, this))

// “下一步”点击事件
lifecycleScope.launch { hybrid.load(bing).awaitReady() }
```

`DemoPages`、`container` 和 `rendererGone` 来自示例 App。Demo 的引擎允许搜索结果里的 HTTPS 链接继续浏览，并处理移动站重定向。它向 SDK 报告主文档加载成功或失败。SDK 自带的 System 引擎也支持普通页，使用它时由宿主显式发起整页导航。[搜索演示的引擎](../../app/src/main/java/com/jdcr/hybrid/DemoPages.kt)

## 二、把它接到自己的页面

假设你的帮助页地址是 `https://docs.example.com/help`。换成实际可访问的网址，并在页面布局里准备一个 `FrameLayout`。下面的代码使用 SDK 提供的 Android 装配示例；变量 `webContainer` 指这个 FrameLayout。示例使用 Kotlin 的 `lifecycleScope`，宿主需提供对应的 AndroidX Lifecycle 依赖。

```kotlin
import com.jdcr.hybrid.Hybrid
import com.jdcr.hybrid.adapter.host.AndroidHost
import com.jdcr.hybrid.example.HybridProvider

val help = Hybrid.PageRequest(
    url = "https://docs.example.com/help",
    bridgeEnabled = false
)
val hybrid = HybridProvider(
    context = applicationContext,
    allowUrl = { url -> url == help.url }
).create()
```

如果服务器会跳转到另一个地址，把实际允许的重定向目标也纳入 `allowUrl`。随后在 Activity 的主线程事件中挂载，再在协程中打开网页。此例由 Activity 持有 Hybrid，Activity 在 `onDestroy()` 调用 `hybrid.close()`。

```kotlin
val lease = hybrid.attach(AndroidHost(this, webContainer, this))
lifecycleScope.launch {
    try {
        hybrid.load(help).awaitReady()
        // 这一轮主文档已完成。可以收起自己的加载提示。
    } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
        // 本次等待超时。允许重试等待；整轮启动另有时限。
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // 显示重试按钮。用户点击时再次调用 hybrid.load(help)。
    }
}
```

如果先预加载再打开，把 `hybrid.preload(help)` 放在前面的业务步骤，在展示步骤只调用 `attach`。需要等待已经启动的网页时，可以在协程里再次调用 `preload(help)`。相同的完整请求共用一轮启动，包括相同的 URL、桥开关、权限和启动时限。显式调用 `load(help)` 会重新打开帮助页。传给 `preload` 的请求发生变化时，也会替换当前文档。

## 三、自己的 H5 什么时候该启用桥

普通网页可以正常运行网页自带的 JavaScript。`bridgeEnabled` 控制的是 **网页与 App 原生代码之间的通信**。

假设你的 H5 编辑器需要让 Android 调用 `work.open` 打开作品。此时页面已下载只是第一步，H5 还需要注册方法，并让原生知道可以开始通信。让 Android 和 H5 按下面的顺序配合。

**Android 在可打开的网址中写入编辑器地址，在桥的来源白名单中写入自己控制的 HTTPS 来源。**

```kotlin
val editor = Hybrid.PageRequest("https://studio.example.com/editor") // 默认启用桥
val hybrid = HybridProvider(
    context = applicationContext,
    allowedOrigins = setOf("https://studio.example.com"),
    allowUrl = { it == editor.url }
).create()
```

**H5 在编辑器页面中引入 SDK 的脚本，注册业务方法，再调用 `connect()`。** 将脚本部署到自己网页实际引用的位置。下面的 `studio.openWork` 是编辑器自己实现的异步函数，作品加载完成时才返回。[SDK 的 H5 脚本](../src/main/assets/jdcr-hybrid.js)

```html
<script src="/jdcr-hybrid.js"></script>
<script>
  JdcrHybrid.register("work.open", async ({ workId }) => {
    await studio.openWork(workId);
    return true;
  });
  JdcrHybrid.connect().catch(console.error);
</script>
```

**Android 拿到本次挂载的 Lease 后调用网页。**

```kotlin
val lease = hybrid.attach(AndroidHost(this, webContainer, this))
lifecycleScope.launch {
    val document = hybrid.load(editor)
    document.awaitReady() // JS 桥握手成功
    val args = buildJsonObject { put("workId", "42") }
    check(lease.callJs("work.open", args) == JsonPrimitive(true)) // 作品 42 已打开
}
```

JSON 示例使用 `kotlinx.serialization.json.buildJsonObject`、`put` 和 `JsonPrimitive`。如果还需要 H5 调用原生相册，则在 Provider 注册 `HybridPlugin` 工厂，把相应方法名加入这个页面的 `allowedMethods`，由 `JdcrHybrid.callNative(...)` 发起。空白名单仍允许 Android 调用已注册的 H5 方法。普通页应保留空白名单。

在同一个 Hybrid 上混合使用两种页面时，创建 Provider 时配置受信任 H5 的来源，在 `allowUrl` 中列入两种页面允许打开的地址。然后用各自的 `PageRequest` 依次加载。切到普通页会释放旧文档的桥、插件和等待中的调用；回到编辑器会重新握手。

### 为什么有三个“完成”

| 信号 | 发生了什么 | 接下来可以做什么 |
| --- | --- | --- |
| 主文档加载完成 | 引擎收到了本次主文档的完成回调，屏幕首帧仍由 WebView 安排绘制 | 普通页的 `awaitReady()` 返回 |
| JS 握手成功 | 编辑器已经注册方法并与原生桥完成通信握手 | 启用桥的 `awaitReady()` 返回，可以调用 `work.open` |
| 作品已打开 | 编辑器完成读取和恢复作品，`work.open` 返回业务结果 | 开放编辑、保存或全屏预览按钮 |

可以做一个小实验。暂时去掉编辑器里的 `connect()`，重新打开页面，你会看到 H5 内容已经出现，但 Android 仍在等待握手。恢复这一行，再在 `studio.openWork` 中加一个短延迟，就能观察到“桥已经就绪、作品仍在加载”的阶段。

## 四、下一步究竟该调用哪个方法

| 眼前的需求 | 用法 | 选择的理由 |
| --- | --- | --- |
| 在另一个 Fragment 里继续编辑未保存的草稿 | `hybrid.transfer(AndroidHost(requireContext(), containerB, viewLifecycleOwner))` | 原网页的 JS 状态随 WebView 一起移动，旧宿主的 Lease 结束 |
| 同一个容器切到版本历史 | `hybrid.load(history).awaitReady()` | 宿主继续有效，框架为新文档建立新的就绪条件 |
| 同屏显示两份独立作品 | `provider.create()` 两次 | 两份作品各自有一台 WebView 和独立的网页内存 |
| 暂时移走视图，稍后还要回来 | `lease.close()` | 只结束这次挂载，业务持有的 Hybrid 可再次挂载 |
| 结束整次编辑流程 | `hybrid.close()` | 一起回收文档、挂载和 WebView |

跨 Fragment 时，由两端共享的业务持有者保存 Hybrid，在每次创建 Fragment View 时提供新的 AndroidHost。AndroidHost 监听 `viewLifecycleOwner`；旧 View 销毁时关闭的是旧 Lease。切换 Activity/Fragment 并不等于自动保存作品，写盘或上传仍由业务负责。

已有接入方升级 AAR 时，请重新编译使用 `PageRequest` 的模块和自定义引擎适配器。本次修改了公开构造签名和引擎接口。原有 Kotlin 桥接页面继续使用默认配置。自定义 Android 引擎需要支持普通页时，实现 `loadNative(url, onPageFinished, onFailure)`，只将本次主文档的完成事件交给 SDK。

## 五、用现象定位问题

| 看到的现象 | 先检查什么 |
| --- | --- |
| 普通页已经显示，等待最后超时 | 核对 `bridgeEnabled = false`。使用自定义引擎时，检查它是否把这一次主文档的完成事件送回 SDK |
| 编辑器已经显示，`awaitReady()` 仍在等 | 核对 H5 脚本、页面来源、`connect()` 和设备桥能力。作品是否加载完成要再看业务回执 |
| 打开搜索页后，百度又加载了一次 | 查点击事件是否调用了 `load(baidu)`。同一轮预加载只需挂载 |
| 普通页调用 `callJs()` 失败 | 页面意图是浏览时用 `bridgeEnabled = false`。确实需要通信时，要由受信任的 H5 接入握手协议 |
| 一个等待者先超时，其他调用仍在等待 | 单次等待有自己的超时；`PageRequest.startupTimeoutMs` 管整轮启动。文档终态失败后可重新加载；渲染器退出时要创建新的 Hybrid |

可以自己做两个预测再运行 Demo。把“打开搜索页”里的 `attach` 后面再加一次 `load(baidu)`，观察 Logcat 中的 `SearchDemo` 加载记录会增加几次。再想一想，如果想从百度跳到 Bing 后还能原样保留百度的 JS 内存，该持有几台 WebView？前者会多出一次加载；后者需要两个独立的 Hybrid。
