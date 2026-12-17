@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.jdcr.hybrid.ios

import com.jdcr.hybrid.document.UnexpectedNavigationException
import com.jdcr.hybrid.engine.NavigationListener
import kotlinx.cinterop.ObjCSignatureOverride
import platform.Foundation.*
import platform.UIKit.UIView
import platform.WebKit.*
import platform.darwin.NSObject

internal class IosPage(val url: NSURL, val assetRoot: NSURL? = null) {
    fun matches(candidate: NSURL?) = candidate?.absoluteString == url.absoluteString

    fun accepts(frame: WKFrameInfo): Boolean {
        if (!frame.isMainFrame() || !matches(frame.request.URL)) return false
        if (assetRoot != null) return true
        val origin = frame.securityOrigin
        val port = if (origin.port == 0L) 443L else origin.port
        return origin.protocol == "https" && origin.host.equals(url.host, ignoreCase = true) &&
            port == (url.port?.longLongValue ?: 443L)
    }
}

// 仅允许读取目录下的资源。网络过滤规则准备好之前不启动本地页面。
private const val LOCAL_RULES = """[
    {"trigger":{"url-filter":".*"},"action":{"type":"block"}},
    {"trigger":{"url-filter":"^file:"},"action":{"type":"ignore-previous-rules"}},
    {"trigger":{"url-filter":"^data:"},"action":{"type":"ignore-previous-rules"}}
]"""

/** 宿主转移复用容器。每个新文档独占 WebView，即使 URL 相同也不会接收前一轮回调。 */
internal class IosWebEngine(
    private val suffix: String,
    private val resolve: (String) -> IosPage?
) : IosViewEngine {
    override val view = UIView()
    var channel: IosChannel? = null
    lateinit var page: IosPage
        private set
    private var current: WKWebView? = null
    private var navigation: WKNavigation? = null
    private var listener: NavigationListener? = null
    private var invalidated: (() -> Unit)? = null
    private var destroyed = false
    private var accepted = false
    private var committed = false

    override fun loadUrl(url: String, listener: NavigationListener) {
        checkMain()
        check(!destroyed && current == null)
        page = requireNotNull(resolve(url))
        val config = WKWebViewConfiguration()
        if (suffix.isNotEmpty()) {
            config.applicationNameForUserAgent = listOfNotNull(config.applicationNameForUserAgent, suffix).joinToString(" ")
        }
        channel?.install(config.userContentController)
        val web = WKWebView(frame = view.bounds, configuration = config)
        current = web
        this.listener = listener
        web.navigationDelegate = delegate
        view.mount(web)
        if (current !== web) return
        val root = page.assetRoot
        if (root == null) {
            navigation = checkNotNull(web.loadRequest(NSURLRequest.requestWithURL(page.url)))
        } else {
            checkNotNull(WKContentRuleListStore.defaultStore()).compileContentRuleListForIdentifier(
                "jdcr-local-v1", LOCAL_RULES
            ) { rules, error ->
                if (web !== current) return@compileContentRuleListForIdentifier
                if (rules == null || error != null) {
                    fail("本地资源限制规则不可用")
                } else {
                    web.configuration.userContentController.addContentRuleList(rules)
                    navigation = web.loadFileURL(page.url, allowingReadAccessToURL = root)
                    if (navigation == null) fail("无法打开本地页面")
                }
            }
        }
    }

    fun committedView(): WKWebView? = current?.takeIf { committed && page.matches(it.URL) }

    override fun stopLoading() {
        checkMain()
        val previous = current
        current = null
        navigation = null
        listener = null
        accepted = false
        committed = false
        previous?.navigationDelegate = null
        previous?.stopLoading()
        previous?.removeFromSuperview()
    }

    override fun setActive(active: Boolean) {
        checkMain()
        // WKWebView 无对等的 onPause，停用时只禁用交互，不承诺暂停页面脚本。
        view.userInteractionEnabled = active
    }

    override fun setOnInvalidatedListener(listener: (() -> Unit)?) {
        checkMain()
        check(!destroyed || listener == null)
        invalidated = listener
    }

    override fun destroy() {
        checkMain()
        if (destroyed) return
        destroyed = true
        invalidated = null
        stopLoading()
        delegate = null
        channel?.close()
        view.removeFromSuperview()
    }

    private fun fail(reason: String) {
        committed = false
        listener?.onPageFailed(page.url.absoluteString.orEmpty(), IllegalStateException(reason))
    }

    // WKWebView 弱持有 delegate，随引擎销毁解除 Kotlin 与 Objective-C 的相互引用。
    private var delegate: WKNavigationDelegateProtocol? = object : NSObject(), WKNavigationDelegateProtocol {
        @ObjCSignatureOverride
        override fun webView(
            webView: WKWebView,
            decidePolicyForNavigationAction: WKNavigationAction,
            decisionHandler: (WKNavigationActionPolicy) -> Unit
        ) {
            val action = decidePolicyForNavigationAction
            val main = current === webView && action.targetFrame?.isMainFrame() == true
            val allow = main && !accepted && page.matches(action.request.URL)
            if (allow) accepted = true
            decisionHandler(if (allow) WKNavigationActionPolicy.WKNavigationActionPolicyAllow
                else WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
            if (main && !allow && current === webView) {
                committed = false
                listener?.onPageFailed(page.url.absoluteString.orEmpty(), UnexpectedNavigationException())
            }
        }

        @ObjCSignatureOverride
        override fun webView(
            webView: WKWebView,
            decidePolicyForNavigationResponse: WKNavigationResponse,
            decisionHandler: (WKNavigationResponsePolicy) -> Unit
        ) {
            val response = decidePolicyForNavigationResponse.response
            val http = response as? NSHTTPURLResponse
            val main = current === webView && decidePolicyForNavigationResponse.isForMainFrame()
            val allow = main && page.matches(response.URL) &&
                (page.assetRoot != null || http != null && http.statusCode in 200L..299L)
            decisionHandler(if (allow) WKNavigationResponsePolicy.WKNavigationResponsePolicyAllow
                else WKNavigationResponsePolicy.WKNavigationResponsePolicyCancel)
            if (main && !allow && current === webView) fail("拒绝主文档响应，HTTP ${http?.statusCode}")
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didStartProvisionalNavigation: WKNavigation?) {
            if (current !== webView) return
            if (navigation == null || didStartProvisionalNavigation !== navigation || committed) return fail("页面发生意外导航")
            listener?.onPageStarted(page.url.absoluteString.orEmpty())
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didReceiveServerRedirectForProvisionalNavigation: WKNavigation?) {
            if (webView === current) fail("页面不支持重定向")
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didCommitNavigation: WKNavigation?) {
            if (current !== webView) return
            if (navigation == null || didCommitNavigation !== navigation || !page.matches(webView.URL)) return fail("页面来源不匹配")
            committed = true
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
            if (current !== webView) return
            if (didFinishNavigation !== navigation || webView !== committedView()) return fail("页面已变更")
            listener?.onPageFinished(page.url.absoluteString.orEmpty())
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) {
            if (webView === current && didFailProvisionalNavigation === navigation) fail(withError.localizedDescription)
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) {
            if (webView === current && didFailNavigation === navigation) fail(withError.localizedDescription)
        }

        override fun webViewWebContentProcessDidTerminate(webView: WKWebView) {
            if (webView === current) {
                committed = false
                invalidated?.invoke()
            }
        }
    }
}
