import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { setTimeout as sleep } from "node:timers/promises";

const cwd = join(import.meta.dirname, "..");
const state = mkdtempSync(join(tmpdir(), "ktor-"));
let server;
let base;
let log = "";

before(async () => {
  server = spawn(join(cwd, "node_modules/.bin/wrangler"), ["dev", "--port", "0", "--persist-to", state], {
    cwd,
    env: { ...process.env, CI: "true", WRANGLER_SEND_METRICS: "false" },
  });
  base = await new Promise((resolve, reject) => {
    const read = (chunk) => {
      log += chunk;
      const ready = log.match(/Ready on (http:\/\/[^\s]+)/);
      if (ready) resolve(ready[1]);
    };
    server.stdout.on("data", read);
    server.stderr.on("data", read);
    server.on("exit", (code) => reject(new Error(`wrangler exited with ${code}:\n${log}`)));
  });
});

after(async () => {
  if (server && server.exitCode === null) {
    const exited = new Promise((resolve) => server.once("exit", resolve));
    server.kill();
    await exited;
  }
  rmSync(state, { recursive: true, force: true });
});

// First, so that these requests also race for starting the application.
test("streams concurrent responses that use D1", async () => {
  const numbers = async (from) => (await fetch(`${base}/numbers/${from}`)).text();
  const starts = Array.from({ length: 40 }, (_, i) => i * 10);
  const expected = starts.map((from) => [0, 1, 2, 3, 4].map((i) => `${from + i}\n`).join(""));
  assert.deepEqual(await Promise.all(starts.map(numbers)), expected);
});

test("sends the first chunk before the last one is written", async () => {
  const response = await fetch(`${base}/numbers/1`);
  let chunks = 0;
  for await (const _ of response.body) chunks++;
  assert.ok(chunks > 1, `got ${chunks} chunk(s)`);
});

test("survives a client that stops reading", async () => {
  const controller = new AbortController();
  const response = await fetch(`${base}/numbers/1`, { signal: controller.signal });
  await response.body.getReader().read();
  controller.abort();
  assert.equal(await (await fetch(base)).text(), "Hello from Ktor");
});

test("json, status pages and missing routes", async () => {
  const post = (body) =>
    fetch(`${base}/greetings`, { method: "POST", body, headers: { "content-type": "application/json" } });
  const created = await post('{"name":"Ada"}');
  assert.equal(created.status, 201);
  assert.match(created.headers.get("content-type"), /^application\/json/);
  assert.equal((await created.json()).name, "Ada");
  const rejected = await post('{"name":" "}');
  assert.deepEqual([rejected.status, await rejected.text()], [400, "A name is required"]);
  assert.equal((await fetch(`${base}/nope`)).status, 404);
});

test("authentication", async () => {
  const denied = await fetch(`${base}/admin`);
  assert.equal(denied.status, 401);
  assert.match(denied.headers.get("www-authenticate"), /^Basic/);
  const authorization = `Basic ${btoa("ada:only-for-local-development")}`;
  assert.equal(await (await fetch(`${base}/admin`, { headers: { authorization } })).text(), "Hello, ada");
});

test("reads a large upload", async () => {
  const response = await fetch(`${base}/size`, { method: "POST", body: new Uint8Array(3_000_000) });
  assert.equal(await response.text(), "3000000");
});

test("websocket", async () => {
  const socket = new WebSocket(base.replace("http", "ws") + "/echo");
  socket.binaryType = "arraybuffer";
  const next = (type) => new Promise((resolve) => socket.addEventListener(type, resolve, { once: true }));
  await next("open");
  socket.send("hi");
  assert.equal((await next("message")).data, "You said: hi");
  socket.send(new Uint8Array([1, 2, 3]));
  assert.deepEqual([...new Uint8Array((await next("message")).data)], [3, 2, 1]);
  const long = "ä".repeat(100_000);
  socket.send(long);
  assert.equal((await next("message")).data, `You said: ${long}`);
  socket.send("bye");
  const closed = await next("close");
  assert.deepEqual([closed.code, closed.reason], [4000, "See you"]);
});

test("websocket closed by the client", async () => {
  const socket = new WebSocket(base.replace("http", "ws") + "/echo");
  await new Promise((resolve) => socket.addEventListener("open", resolve));
  socket.close(4001, "done");
  for (let i = 0; i < 50 && !log.includes("closed with 4001"); i++) await sleep(100);
  assert.match(log, /closed with 4001/);
});
