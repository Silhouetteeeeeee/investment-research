const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const code = fs.readFileSync(require.resolve("./boot.js"), "utf8");

function launch({ store = new Map(), reduced = false, blocked = false } = {}) {
  const nodes = {};
  const events = {};
  const timers = new Set();
  function element(id) {
    return (nodes[id] ??= {
      style: {}, classList: { add() {} },
      addEventListener(type, handler) { events[id + type] = handler; },
      removeEventListener(type) { delete events[id + type]; },
      remove() { this.removed = true; },
      play() {}, pause() {}, setAttribute() {}, removeAttribute() {},
    });
  }
  const timer = fn => { timers.add(fn); return fn; };
  const window = element("window");
  window.matchMedia = () => ({ matches: reduced });
  vm.runInNewContext(code, {
    window, document: { getElementById: element },
    localStorage: {
      getItem(key) { if (blocked) throw Error("blocked"); return store.get(key); },
      setItem(key, value) { if (blocked) throw Error("blocked"); store.set(key, value); },
    },
    performance: { now: () => 0 }, requestAnimationFrame() {},
    setInterval: timer, setTimeout: timer,
    clearInterval: fn => timers.delete(fn), clearTimeout: fn => timers.delete(fn),
  });
  return { nodes, events, timers };
}

test("reload skips the clip before assigning a video URL", () => {
  const store = new Map();
  assert.ok(launch({ store }).nodes["boot-video"].src);
  const { nodes } = launch({ store });
  assert.ok(nodes.boot.removed);
  assert.equal(nodes["boot-video"], undefined);
});

test("reduced motion skips playback without writing a preference", () => {
  const store = new Map();
  assert.ok(launch({ store, reduced: true }).nodes.boot.removed);
  assert.equal(store.size, 0);
});

test("skip still releases timers and listeners with storage disabled", () => {
  const { events, timers, nodes } = launch({ blocked: true });
  events["boot-dismissclick"]({ preventDefault() {} });
  assert.equal(events.windowkeydown, undefined);
  assert.equal(events["windowapp-ready"], undefined);
  assert.equal(timers.size, 1);
  [...timers][0]();
  assert.ok(nodes.boot.removed);
});

test("enter on the sound control does not dismiss the clip, Escape does", () => {
  const { events, nodes } = launch();
  const target = nodes["boot-sound"];
  events.windowkeydown({ key: "Enter", target });
  events.windowkeydown({ key: "Escape", target, preventDefault() {} });
  assert.equal(events.windowkeydown, undefined);
});
