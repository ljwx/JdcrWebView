package com.jdcr.jdcrwebview.bridge

/**
 * 注入到 H5 的 JS glue。H5 侧无需引入任何文件,加载页面时由 native 自动注入,
 * 页面即可使用 window.NativeBridge。
 *
 * 分两段:
 *  - [CORE]           : 与传输无关的协议层(invoke/on/off、回执匹配、超时清理)。
 *  - transport 注入段 : 由各 transport 提供 window.__jdcrBridgeSend 和接收管线。
 */
internal object BridgeScripts {

    /** native → JS 派发入口函数名。 */
    const val DISPATCH_FN = "__nativeBridgeDispatch"

    /** transport 注入的 JS 对象名(JsInterface 名 / WebMessage jsObjectName)。 */
    const val NATIVE_OBJECT = "__jdcrNativeBridge"

    /** 与传输无关的协议层脚本。 */
    val CORE: String = """
;(function () {
  if (window.NativeBridge && window.NativeBridge.__installed) return;
  var callbacks = {};
  var listeners = {};
  var seq = 0;

  function uid() {
    seq += 1;
    return Date.now().toString(36) + '_' + seq + '_' + Math.random().toString(36).slice(2, 8);
  }

  function send(message) {
    var raw = JSON.stringify(message);
    if (typeof window.__jdcrBridgeSend === 'function') {
      window.__jdcrBridgeSend(raw);
    } else {
      (window.__jdcrBridgeQueue = window.__jdcrBridgeQueue || []).push(raw);
    }
  }

  var NativeBridge = {
    __installed: true,
    /**
     * 调用 native 能力。
     * @param {string} method  形如 "device.getInfo"
     * @param {object} [params]
     * @param {object} [options] { timeout: ms }
     * @returns {Promise}
     */
    invoke: function (method, params, options) {
      options = options || {};
      var id = uid();
      var timeout = options.timeout || 0;
      return new Promise(function (resolve, reject) {
        var timer = null;
        if (timeout > 0) {
          timer = setTimeout(function () {
            if (callbacks[id]) {
              delete callbacks[id];
              reject({ status: 408, message: 'bridge invoke timeout: ' + method });
            }
          }, timeout);
        }
        callbacks[id] = { resolve: resolve, reject: reject, timer: timer };
        send({ id: id, type: 'request', method: method, params: (params == null ? null : params) });
      });
    },
    /** 监听 native 事件,返回取消函数。 */
    on: function (event, listener) {
      listeners[event] = listener;
      return function () { if (listeners[event] === listener) delete listeners[event]; };
    },
    off: function (event) { delete listeners[event]; }
  };

  window.NativeBridge = NativeBridge;

  window.$DISPATCH_FN = function (raw) {
    var message;
    try { message = (typeof raw === 'string') ? JSON.parse(raw) : raw; }
    catch (e) { return; }
    if (!message) return;

    if (message.type === 'response') {
      var cb = callbacks[message.id];
      if (!cb) return;
      delete callbacks[message.id];
      if (cb.timer) clearTimeout(cb.timer);
      if (message.status === 0) cb.resolve(message.body);
      else cb.reject(message);
      return;
    }
    if (message.type === 'event') {
      var l = listeners[message.event];
      if (typeof l === 'function') { try { l(message.payload); } catch (e) {} }
    }
  };
})();
""".trimIndent()

    /**
     * JsInterface 传输的注入段:
     *  - 通过注入的 Java 对象 postMessage 发送到 native;
     *  - 接收由 native evaluateJavascript 调用 [DISPATCH_FN] 完成。
     */
    val JS_INTERFACE_BINDING: String = """
;(function () {
  window.__jdcrBridgeSend = function (m) { $NATIVE_OBJECT.postMessage(m); };
  if (window.__jdcrBridgeQueue && window.__jdcrBridgeQueue.length) {
    var q = window.__jdcrBridgeQueue; window.__jdcrBridgeQueue = [];
    for (var i = 0; i < q.length; i++) window.__jdcrBridgeSend(q[i]);
  }
})();
""".trimIndent()

    /**
     * WebMessage 传输的注入段:
     *  - 通过 jsObject.postMessage 发送到 native;
     *  - 通过 jsObject.onmessage 接收 native 消息并交给 [DISPATCH_FN]。
     */
    val WEB_MESSAGE_BINDING: String = """
;(function () {
  window.__jdcrBridgeSend = function (m) { $NATIVE_OBJECT.postMessage(m); };
  $NATIVE_OBJECT.onmessage = function (e) { window.$DISPATCH_FN(e.data); };
  if (window.__jdcrBridgeQueue && window.__jdcrBridgeQueue.length) {
    var q = window.__jdcrBridgeQueue; window.__jdcrBridgeQueue = [];
    for (var i = 0; i < q.length; i++) window.__jdcrBridgeSend(q[i]);
  }
})();
""".trimIndent()
}
