const {test} = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const fs = require("node:fs");
const source = fs.readFileSync(require.resolve("../../androidMain/assets/jdcr-hybrid.js"), "utf8");
const tick = () => new Promise(resolve => setImmediate(resolve));

function fixture(mode, autoReady = true) {
  const sent = [];
  const frame = data => window.JdcrNative.onmessage({data: JSON.stringify({v: 1, session: "s", ...data})});
  const endpoint = {
    postMessage(raw) {
      const message = JSON.parse(raw);
      sent.push(message);
      if (autoReady && message.type === "hello") frame({type: "ready"});
    }
  };
  const listeners = new Map();
  const window = {
    addEventListener: (event, fn) => listeners.set(event, fn),
    removeEventListener: (event, fn) => {
      if (listeners.get(event) === fn) listeners.delete(event);
    }
  };
  window.top = window;
  if (mode === "JSInterface") {
    window.JdcrInterface = {...endpoint, sessionId: () => "s"};
  } else {
    window.JdcrNative = endpoint;
  }
  vm.runInNewContext(source, {window, setTimeout, clearTimeout, AbortController, console});
  return {api: window.JdcrHybrid, sent, frame, hide: () => listeners.get("pagehide")?.()};
}

for (const mode of ["JSInterface", "WebMessage"]) {
  test(mode + " shares handshake and correlates out-of-order responses", async () => {
    const {api, sent, frame} = fixture(mode, false);
    assert.equal(api.transport, mode);
    const first = api.callNative("work.a");
    const second = api.callNative("work.b");
    assert.equal(sent.length, 1);
    frame({type: "ready"});
    await tick();
    assert.equal(sent[1].session, "s");
    frame({type: "result", session: "stale", id: "1", value: 5});
    frame({type: "result", id: "2", value: 2});
    frame({type: "result", id: "1", value: 1});
    assert.deepEqual(await Promise.all([first, second]), [1, 2]);
    await api.notify("editor.ready");
    assert.equal(sent.at(-1).type, "notify");
    api.close();
  });

  test(mode + " explicit close releases both directions once", async () => {
    const {api, sent, frame, hide} = fixture(mode);
    const request = api.callNative("slow");
    await tick();
    let finish, signal;
    api.register("slow", (_, token) => {
      signal = token;
      return new Promise(resolve => { finish = resolve; });
    });
    frame({type: "call", method: "slow", id: "native-1"});
    api.close();
    api.close();
    hide();
    await assert.rejects(request, {code: "BRIDGE_CLOSED"});
    assert.equal(signal.aborted, true);
    finish("late");
    await tick();
    assert.deepEqual(sent.slice(2), [
      {v: 1, session: "s", type: "close"},
      {v: 1, session: "s", type: "cancel", id: "1"},
      {v: 1, session: "s", type: "result", id: "native-1", error: "BRIDGE_CLOSED"}
    ]);
  });

  test(mode + " pagehide leaves navigation decisions to the native document", async () => {
    const {api, sent, frame, hide} = fixture(mode);
    const request = api.callNative("slow");
    await tick();
    api.register("slow", () => new Promise(() => {}));
    frame({type: "call", method: "slow", id: "native-1"});
    hide();
    await assert.rejects(request, {code: "BRIDGE_CLOSED"});
    assert.deepEqual(sent.map(m => m.type), ["hello", "call", "cancel"]);
  });

  test(mode + " cancels both ways and drops late completions", async () => {
    const {api, sent, frame} = fixture(mode);
    const control = new AbortController();
    const request = api.callNative("wait", {}, {signal: control.signal});
    await tick();
    control.abort();
    await assert.rejects(request, {code: "CALL_CANCELLED"});
    assert.equal(sent.at(-1).type, "cancel");
    let complete, signal;
    api.register("slow", (_, token) => {
      signal = token;
      return new Promise(resolve => { complete = resolve; });
    });
    frame({type: "call", method: "slow", id: "native-1"});
    frame({type: "cancel", id: "native-1"});
    assert.equal(signal.aborted, true);
    complete("late");
    await tick();
    assert.equal(sent.filter(m => m.type === "result").length, 0);
    api.close();
  });
}

test("timeouts, errors and close release pending requests", async () => {
  const {api, sent, frame} = fixture("WebMessage");
  await assert.rejects(api.callNative("slow", {}, {timeoutMs: 10}), {code: "NATIVE_TIMEOUT"});
  assert.equal(sent.at(-1).type, "cancel");
  const denied = api.callNative("private");
  await tick();
  frame({type: "result", id: "2", error: "METHOD_DENIED", message: "no access"});
  await assert.rejects(denied, {code: "METHOD_DENIED", message: "no access"});
  const pending = api.callNative("work");
  api.close();
  await assert.rejects(pending, {code: "BRIDGE_CLOSED"});
});

test("event removal, duplicate registration and result serialization", async () => {
  const {api, sent, frame} = fixture("WebMessage");
  await api.connect();
  let received = 0;
  const off = api.onEvent("tick", () => received++);
  api.onEvent("tick", () => received++);
  off();
  frame({type: "event", name: "tick"});
  await tick();
  assert.equal(received, 1);
  const unregister = api.register("work", () => ({name: "作品"}));
  assert.throws(() => api.register("work", () => {}), {code: "DUPLICATE_HANDLER"});
  frame({type: "call", method: "work", id: "native-1"});
  await tick();
  assert.equal(sent.at(-1).value.name, "作品");
  unregister();
  frame({type: "call", method: "work", id: "native-2"});
  assert.equal(sent.at(-1).error, "NO_SUCH_METHOD");
  api.close();
});
