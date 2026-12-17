package com.jdcr.hybrid.ios

import com.jdcr.hybrid.JdcrHybrid
import com.jdcr.hybrid.bridge.MessageTransport
import com.jdcr.hybrid.core.HybridBackend
import com.jdcr.hybrid.core.HybridFactory
import com.jdcr.hybrid.core.hybridResult
import com.jdcr.hybrid.router.JsRouter
import platform.Foundation.*

class IosHybridFactory(
    private val createBackend: () -> HybridBackend = { localBundleBackend() },
    private val createRouter: () -> JsRouter = { JsRouter() }
) : HybridFactory {
    override fun create(): Result<JdcrHybrid> = hybridResult {
        checkMain()
        val backend = createBackend()
        try {
            JdcrHybrid(backend, createRouter())
        } catch (failure: Throwable) {
            hybridResult { backend.engine.destroy() }.onFailure(failure::addSuppressed)
            throw failure
        }
    }
}

private const val ASSET_PREFIX = "https://appassets.androidplatform.net/assets/"
private val htmlPath = Regex("(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+[.]html")

/**
 * 使用与 Android 一致的逻辑 URL，例如 https://appassets.androidplatform.net/assets/index.html。
 * 在 Xcode 中以保留目录结构的方式复制 assets，仅放入可信文件。页面通过相对路径加载 jdcr-hybrid.js。
 * 实际页面为 file URL，无 HTTPS Cookie。只允许该目录内的资源，入口不支持参数和片段。
 */
fun localBundleBackend(
    bundle: NSBundle = NSBundle.mainBundle,
    userAgentSuffix: String = ""
): HybridBackend {
    checkMain()
    val root = requireNotNull(bundle.resourceURL?.URLByAppendingPathComponent("assets", isDirectory = true))
    return backend(userAgentSuffix, local = true) { url ->
        val path = url.removePrefix(ASSET_PREFIX)
        if (!url.startsWith(ASSET_PREFIX) || !htmlPath.matches(path)) return@backend null
        val file = root.URLByAppendingPathComponent(path) ?: return@backend null
        if (!NSFileManager.defaultManager.fileExistsAtPath(file.path ?: return@backend null)) return@backend null
        IosPage(file, root)
    }
}

/**
 * 仅用于受控的专用 HTTPS 单页。使用规范 ASCII 域名和完整路径，不支持凭据、片段和重定向。
 * 开启桥时须显式指定 allowedMethods。服务器还应设置 CSP，限制子资源和第三方脚本。
 */
fun httpsPageBackend(pageUrl: String, userAgentSuffix: String = ""): HybridBackend {
    checkMain()
    val url = requireNotNull(NSURL.URLWithString(pageUrl))
    val host = requireNotNull(url.host)
    val port = url.port?.intValue
    require(url.scheme == "https" && url.user == null && url.password == null && url.fragment == null)
    require(host.matches(Regex("[A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)*")) && (port == null || port in 1..65535))
    val origin = "https://" + host + (port?.let { ":$it" } ?: "")
    require(pageUrl.startsWith("$origin/") && url.absoluteString == pageUrl)
    val page = IosPage(url)
    return backend(userAgentSuffix, local = false) { requested -> page.takeIf { pageUrl == requested } }
}

private fun backend(suffix: String, local: Boolean, resolve: (String) -> IosPage?): HybridBackend {
    require(suffix.none { it.isISOControl() })
    val engine = IosWebEngine(suffix.trim(), resolve)
    return HybridBackend(
        engine = engine,
        createTransport = { MessageTransport(IosChannel(engine), NSUUID().UUIDString, 15_000) },
        allowRequest = { resolve(it.url) != null && (local || !it.bridgeEnable || it.allowedMethods != null) }
    )
}
