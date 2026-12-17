/* JdcrHybrid v1. Load once in the main document before calling connect(). */
(() => {
  "use strict";
  if (window !== window.top || window.JdcrHybrid) return;
  const endpoint = window.JdcrInterface;
  const port = endpoint ? {
    sessionId: endpoint.sessionId(),
    postMessage: raw => endpoint.postMessage(raw)
  } : window.JdcrNative;
  if (endpoint) window.JdcrNative = port;
  const handlers = new Map();
  const events = new Map();
  const pending = new Map();
  const running = new Map();
  const limit = 32;
  const maxChars = 256 * 1024;
  const timeoutMs = 17000;
  let session;
  let handshake;
  let nextId = 0;
  let closed = false;

  function error(code, message) {
    return Object.assign(new Error(message || code), {code});
  }

  function valid(value) {
    return typeof value === "string" && value.trim().length > 0 && value.length <= 128;
  }

  function send(frame) {
    if (closed) throw error("BRIDGE_CLOSED");
    const raw = JSON.stringify({v: 1, session, ...frame});
    if (raw.length > maxChars) throw error("MESSAGE_TOO_LARGE");
    port.postMessage(raw);
  }

  function trySend(frame) {
    try { send(frame); return true; } catch (_) { return false; }
  }

  function connect() {
    if (closed) return Promise.reject(error("BRIDGE_CLOSED"));
    if (session) return Promise.resolve();
    if (!port) return Promise.reject(error("BRIDGE_UNAVAILABLE"));
    if (handshake) return handshake.promise;
    let resolve, reject;
    const promise = new Promise((ok, fail) => { resolve = ok; reject = fail; });
    handshake = {promise, resolve, reject};
    handshake.timer = setTimeout(() => finishHandshake(error("HANDSHAKE_TIMEOUT")), timeoutMs);
    try {
      port.onmessage = receive;
      send({type: "hello"});
    } catch (e) {
      finishHandshake(e);
    }
    return promise;
  }

  function finishHandshake(reason) {
    if (!handshake) return;
    const current = handshake;
    handshake = null;
    clearTimeout(current.timer);
    if (reason) current.reject(reason);
    else current.resolve();
  }

  function settle(id, reason, value, cancel = false) {
    const request = pending.get(id);
    if (!request) return;
    pending.delete(id);
    clearTimeout(request.timer);
    if (request.signal) request.signal.removeEventListener("abort", request.abort);
    if (cancel && request.sent) trySend({type: "cancel", id});
    if (reason) request.reject(reason);
    else request.resolve(value);
  }

  async function callNative(method, args = {}, options = {}) {
    if (!valid(method)) throw error("INVALID_METHOD");
    const {signal, timeoutMs: deadline = timeoutMs} = options;
    if (!Number.isInteger(deadline) || deadline <= 0 || deadline > 2147483647) throw error("INVALID_TIMEOUT");
    if (signal && signal.aborted) throw error("CALL_CANCELLED");
    if (pending.size >= limit) throw error("BRIDGE_BUSY");
    const id = String(++nextId);
    return new Promise((resolve, reject) => {
      const abort = () => settle(id, error("CALL_CANCELLED"), null, true);
      if (signal) signal.addEventListener("abort", abort, {once: true});
      const timer = setTimeout(() => settle(id, error("NATIVE_TIMEOUT"), null, true), deadline);
      const request = {resolve, reject, signal, abort, timer, sent: false};
      pending.set(id, request);
      connect().then(() => {
        if (!pending.has(id)) return;
        request.sent = true;
        send({type: "call", method, id, args});
      }).catch(e => settle(id, e));
    });
  }

  function stop(id) {
    const task = running.get(id);
    if (!task) return;
    running.delete(id);
    clearTimeout(task.timer);
    if (task.controller) task.controller.abort();
  }

  async function invoke({id, method, args}) {
    if (running.has(id)) return;
    const handler = handlers.get(method);
    if (!handler || running.size >= limit) {
      trySend({type: "result", id, error: handler ? "BRIDGE_BUSY" : "NO_SUCH_METHOD"});
      return;
    }
    const controller = typeof AbortController === "function" ? new AbortController() : null;
    const timer = setTimeout(() => {
      stop(id);
      trySend({type: "result", id, error: "JS_TIMEOUT"});
    }, timeoutMs);
    const task = {controller, timer};
    running.set(id, task);
    try {
      const value = await handler(args, controller && controller.signal);
      if (running.get(id) !== task) return;
      if (!trySend({type: "result", id, value: value === undefined ? null : value})) {
        trySend({type: "result", id, error: "INVALID_JS_RESULT"});
      }
    } catch (_) {
      if (running.get(id) === task) trySend({type: "result", id, error: "JS_CALL_FAILED"});
    } finally {
      clearTimeout(timer);
      if (running.get(id) === task) running.delete(id);
    }
  }

  function receive(event) {
    if (closed || typeof event.data !== "string" || event.data.length > maxChars) return;
    let frame;
    try { frame = JSON.parse(event.data); } catch (_) { return; }
    if (!frame || frame.v !== 1 || !valid(frame.session)) return;
    if (frame.type === "ready" && handshake) {
      if (endpoint && port.sessionId !== frame.session) return;
      session = frame.session;
      finishHandshake();
      return;
    }
    if (!session || frame.session !== session) return;
    if (frame.type === "event") {
      const listeners = events.get(frame.name);
      if (listeners) for (const listener of Array.from(listeners)) {
        Promise.resolve().then(() => listener(frame.value)).catch(() => console.warn("JdcrHybrid event handler failed"));
      }
      return;
    }
    if (!valid(frame.id)) return;
    if (frame.type === "result") {
      const failure = valid(frame.error) ? error(frame.error, frame.message) :
        ("error" in frame || !("value" in frame) ? error("INVALID_NATIVE_RESULT") : null);
      settle(frame.id, failure, frame.value);
    } else if (frame.type === "cancel") stop(frame.id);
    else if (frame.type === "call" && valid(frame.method)) invoke(frame);
  }

  function close() { shutdown(true); }
  function onPageHide() { shutdown(false); }

  function shutdown(explicit) {
    if (closed) return;
    // 主动关闭先通知新端，逐项回包兼容旧端。页面导航仍由原生文档生命周期处理。
    if (explicit && session) trySend({type: "close"});
    for (const [id, request] of pending) {
      if (request.sent) trySend({type: "cancel", id});
    }
    if (explicit) {
      for (const id of running.keys()) trySend({type: "result", id, error: "BRIDGE_CLOSED"});
    }
    closed = true;
    const reason = error("BRIDGE_CLOSED");
    finishHandshake(reason);
    for (const id of pending.keys()) settle(id, reason);
    for (const id of running.keys()) stop(id);
    events.clear();
    handlers.clear();
    if (port) port.onmessage = null;
    window.removeEventListener("pagehide", onPageHide);
  }

  window.addEventListener("pagehide", onPageHide);
  window.JdcrHybrid = Object.freeze({
    transport: !port ? null : endpoint ? "JSInterface" : "WebMessage",
    connect, callNative, close,
    async notify(method, args = {}) {
      if (!valid(method)) throw error("INVALID_METHOD");
      await connect();
      send({type: "notify", method, args});
    },
    onEvent(name, handler) {
      if (closed || !valid(name) || typeof handler !== "function") throw error("INVALID_LISTENER");
      if (!events.has(name)) events.set(name, new Set());
      const listeners = events.get(name);
      listeners.add(handler);
      return () => {
        listeners.delete(handler);
        if (!listeners.size && events.get(name) === listeners) events.delete(name);
      };
    },
    register(method, handler) {
      if (closed || !valid(method) || typeof handler !== "function") throw error("INVALID_HANDLER");
      if (handlers.has(method)) throw error("DUPLICATE_HANDLER");
      handlers.set(method, handler);
      return () => { if (handlers.get(method) === handler) handlers.delete(method); };
    }
  });
})();
