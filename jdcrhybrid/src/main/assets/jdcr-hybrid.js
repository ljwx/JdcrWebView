/* Load on the approved main page. Register JS handlers before connect(). */
(() => {
  const endpoint = window.JdcrInterface;
  const port = endpoint ? {
    sessionId: endpoint.sessionId(),
    postMessage: raw => endpoint.postMessage(raw)
  } : window.JdcrNative;
  if (endpoint) window.JdcrNative = port;
  const events = new Map();
  const handlers = new Map();
  const pending = new Map();
  const limit = 32;
  const maxChars = 256 * 1024;
  const timeoutMs = 17000;
  let nextId = 0;
  let connecting;
  let connected = false;
  let ready;
  let activeCalls = 0;

  function send(frame) {
    const payload = JSON.stringify(frame);
    if (payload.length > maxChars) throw new Error("Bridge message is too large");
    port.postMessage(payload);
  }

  function result(id, value, error) {
    try {
      send({type: "result", id, value, error});
    } catch (_) {
      send({type: "result", id, error: "INVALID_JS_RESULT"});
    }
  }

  function validMethod(method) {
    return typeof method === "string" && method.trim().length > 0 && method.length <= 128;
  }

  async function receive(event) {
    if (typeof event.data !== "string" || event.data.length > maxChars) return;
    let frame;
    try { frame = JSON.parse(event.data); } catch (_) { return; }
    if (!frame || typeof frame !== "object") return;
    if (frame.type === "ready" && ready) {
      connected = true;
      ready();
      return;
    }
    if (connected && frame.type === "event") {
      const listener = events.get(frame.name);
      if (listener) listener(frame.value);
      return;
    }
    if (!connected || typeof frame.id !== "string" || frame.id.length > 128) return;
    if (frame.type === "result") {
      const request = pending.get(frame.id);
      if (!request) return;
      if (frame.error == null) request.resolve(frame.value);
      else request.reject(new Error(frame.message || frame.error));
      return;
    }
    if (frame.type !== "call" || !validMethod(frame.method)) return;
    const handler = handlers.get(frame.method);
    if (!handler || activeCalls >= limit) {
      result(frame.id, undefined, handler ? "BUSY" : "NO_SUCH_METHOD");
      return;
    }
    activeCalls++;
    try {
      result(frame.id, (await handler(frame.args)) ?? null);
    } catch (_) {
      result(frame.id, undefined, "JS_CALL_FAILED");
    } finally {
      activeCalls--;
    }
  }

  function connect() {
    if (!port) return Promise.reject(new Error("Android message bridge is unavailable"));
    if (connected) return Promise.resolve();
    if (connecting) return connecting;
    let timer;
    connecting = new Promise((resolve, reject) => {
      port.onmessage = receive;
      ready = resolve;
      timer = setTimeout(() => reject(new Error("Bridge handshake timed out")), timeoutMs);
      send({type: "hello"});
    }).finally(() => {
      clearTimeout(timer);
      ready = undefined;
      connecting = undefined;
    });
    return connecting;
  }

  window.JdcrHybrid = {
    connect,
    async notify(method, args = {}) {
      if (!validMethod(method)) throw new Error("Invalid notification");
      await connect();
      send({type: "notify", method, args});
    },
    onEvent(name, handler) {
      if (!validMethod(name) || typeof handler !== "function") throw new Error("Invalid event");
      events.set(name, handler);
      return () => { if (events.get(name) === handler) events.delete(name); };
    },
    register(method, handler) {
      if (!validMethod(method) || typeof handler !== "function") throw new Error("Invalid JS handler");
      handlers.set(method, handler);
    },
    async callNative(method, args = {}) {
      if (!validMethod(method) || args === null || typeof args !== "object" || Array.isArray(args)) {
        throw new Error("Expected a method and an object of arguments");
      }
      await connect();
      if (pending.size >= limit) throw new Error("Too many pending Native calls");
      const id = String(++nextId);
      let timer;
      try {
        return await new Promise((resolve, reject) => {
          pending.set(id, {resolve, reject});
          timer = setTimeout(() => reject(new Error("Native call timed out")), timeoutMs);
          send({type: "call", id, method, args});
        });
      } finally {
        clearTimeout(timer);
        pending.delete(id);
      }
    }
  };
})();
