// Runs the test Worker in workerd through `wrangler dev`, with throwaway local state.
import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { createSocket } from "node:dgram";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { connect, createServer } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { TLSSocket } from "node:tls";
import { setTimeout as sleep } from "node:timers/promises";
import WebSocket, { WebSocketServer } from "ws";

const cwd = join(import.meta.dirname, "..");
const wrangler = join(cwd, "node_modules/.bin/wrangler");
const state = mkdtempSync(join(tmpdir(), "worker-kt-"));
const [key, cert] = [join(state, "key.pem"), join(state, "cert.pem")];

/** A TCP server on a free port. */
const listen = async (onConnection) => {
  const listener = createServer(onConnection);
  await new Promise((resolve) => listener.listen(0, resolve));
  listener.unref();
  return listener.address().port;
};
const database = await listen((socket) => socket.on("data", (data) => socket.write(`result of ${data}`)));

const env = {
  ...process.env,
  CI: "true",
  WRANGLER_SEND_METRICS: "false",
  NODE_EXTRA_CA_CERTS: cert,
  CLOUDFLARE_HYPERDRIVE_LOCAL_CONNECTION_STRING_HYPERDRIVE: `postgres://user:pass@localhost:${database}/shop?sslmode=disable`,
};
let server;
let base;
let log = "";

before(async () => {
  execFileSync(
    "openssl",
    ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost", "-addext", "extendedKeyUsage=serverAuth", "-addext", "basicConstraints=critical,CA:FALSE", "-keyout", key, "-out", cert],
    { stdio: "ignore" },
  );
  execFileSync(
    wrangler,
    ["secrets-store", "secret", "create", "store", "--name", "secret", "--value", "stored", "--scopes", "workers", "--persist-to", state],
    { cwd, env },
  );
  server = spawn(wrangler, ["dev", "--port", "0", "--persist-to", state], { cwd, env });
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

const text = async (path, init) => (await fetch(base + path, init)).text();

/** Waits for something that happens in the background to leave its mark in KV. */
const kv = async (key) => {
  for (let i = 0; i < 100; i++) {
    const value = await (await fetch(`${base}/kv/${key}`)).json();
    if (value !== null) return value;
    await sleep(100);
  }
  assert.fail(`'${key}' was never written`);
};

const open = async (path) => {
  const socket = new WebSocket(base.replace("http", "ws") + path);
  const received = [];
  const waiting = [];
  socket.on("message", (data, isBinary) => {
    const message = isBinary ? data : data.toString();
    waiting.length ? waiting.shift()(message) : received.push(message);
  });
  await new Promise((resolve, reject) => socket.once("open", resolve).once("error", reject));
  socket.next = () => (received.length ? received.shift() : new Promise((resolve) => waiting.push(resolve)));
  return socket;
};

const source = readFileSync(join(cwd, "src/jsMain/kotlin/Tests.kt"), "utf8");
const [inWorker, inObject] = source.split("val durableObjectTests");
const names = (part) => [...part.matchAll(/^ {4}put\("([\w-]+)"\)/gm)].map((match) => match[1]);
for (const name of [...names(inWorker), ...names(inObject).map((name) => `durable-object-${name}`)]) {
  test(name, async () => assert.equal(await text(`/test/${name}`), "ok"));
}

test("durable object alarm fires", async () => {
  await text("/test/durable-object-alarm");
  for (let i = 0; i < 50; i++) {
    if ((await text("/alarm")) === "retries=0") return;
    await sleep(100);
  }
  assert.fail("The alarm did not fire");
});

test("streams a request through", async () => {
  const body = "x".repeat(300_000);
  assert.equal(await text("/echo", { method: "POST", body }), body);
});

test("form with a file", async () => {
  const form = new FormData();
  form.append("title", "T");
  form.append("tag", "a");
  form.append("tag", "b");
  form.append("file", new File(["content"], "f.txt", { type: "text/plain" }));
  assert.deepEqual(JSON.parse(await text("/form", { method: "POST", body: form })), ["T", "f.txt", "text/plain", "content", "2"]);
});

test("typed query", async () => {
  const query = await fetch(`${base}/query?author=X&limit=5&archived=true&tag=a&tag=b`);
  assert.deepEqual(await query.json(), { author: "X", limit: 5, archived: true, tag: ["a", "b"] });
  assert.equal((await fetch(`${base}/query?limit=5`)).status, 400);
  assert.equal((await fetch(`${base}/query?author=X&limit=five`)).status, 400);
});

test("cors", async () => {
  const from = async (origin) => (await fetch(`${base}/cors`, { headers: { origin } })).headers;
  const allowed = await from("https://b.example");
  assert.equal(allowed.get("access-control-allow-origin"), "https://b.example");
  assert.equal(allowed.get("access-control-allow-credentials"), "true");
  assert.equal(allowed.get("access-control-max-age"), "60");
  assert.equal(allowed.get("vary"), "origin");
  assert.equal((await from("https://c.example")).get("access-control-allow-origin"), null);
});

test("routing", async () => {
  assert.equal(await text("/any", { method: "PUT" }), "put wins");
  assert.equal(await text("/any", { method: "DELETE" }), "DELETE");
  assert.equal(await text("/files/a/b%20c"), "a/b c");
  assert.equal((await fetch(`${base}/nope`)).status, 404);
  const wrongMethod = await fetch(`${base}/query`, { method: "POST" });
  assert.equal(wrongMethod.status, 405);
  assert.equal(wrongMethod.headers.get("allow"), "GET");
});

test("exposes errors when asked to", async () => {
  const response = await fetch(`${base}/fails`);
  assert.equal(response.status, 500);
  assert.deepEqual(await response.json(), { error: "secret details" });
});

test("websocket", async () => {
  const socket = await open("/websocket");
  socket.send("hi");
  assert.equal(await socket.next(), "echo hi");
  socket.send(Buffer.from([1, 2, 3]));
  assert.deepEqual([...(await socket.next())], [3, 2, 1]);
  socket.close(4001, "bye");
  assert.equal(await kv("closed"), "4001 bye");
});

test("hibernatable websockets", async () => {
  const [a, b] = [await open("/chat/room?name=a"), await open("/chat/room?name=b")];
  a.send("hello");
  assert.equal(await a.next(), "a: hello");
  assert.equal(await b.next(), "a: hello");
  b.send(Buffer.from([1, 2]));
  assert.equal(await a.next(), "b: 2 bytes");
  a.send("ping");
  assert.equal(await a.next(), "pong");
  a.close(4002);
  assert.equal(await kv("chat-closed"), "4002");
  b.close();
});

test("queue", async () => {
  const body = JSON.stringify({ name: "sent", count: 3 });
  assert.equal((await fetch(`${base}/queue`, { method: "POST", body })).status, 204);
  assert.deepEqual(JSON.parse(await kv("queue-sent-1")), { name: "sent", count: 3, note: null });
  await kv("queue-batched-1");
  await kv("queue-retried-2");
});

test("cron trigger", async () => {
  await text(`/cdn-cgi/handler/scheduled?cron=${encodeURIComponent("*/5 * * * *")}`);
  assert.equal(await kv("cron"), "*/5 * * * * true");
});

test("incoming email", async () => {
  const body = "From: a@example.com\r\nTo: b@example.com\r\nMessage-ID: <1@example.com>\r\nSubject: Hello\r\n\r\nHi there\r\n";
  const response = await fetch(`${base}/cdn-cgi/handler/email?from=a@example.com&to=b@example.com`, { method: "POST", body });
  assert.equal(response.status, 200, await response.text());
  assert.equal(await kv("email"), "a@example.com b@example.com Hello true");
});

test("outgoing tcp", async () => {
  const echo = createServer((socket) => socket.on("data", (data) => socket.write(`echo ${data}`)));
  await new Promise((resolve) => echo.listen(0, resolve));
  try {
    assert.equal(await text(`/tcp/${echo.address().port}`), "echo hello");
  } finally {
    echo.close();
  }
});

test("outgoing websocket", async () => {
  const echo = new WebSocketServer({ port: 0 });
  await new Promise((resolve) => echo.once("listening", resolve));
  echo.on("connection", (socket) => socket.on("message", (data) => socket.send(`${socket.protocol} ${data}`)));
  try {
    assert.equal(await text(`/connect-websocket/${echo.address().port}`), "chat hello");
  } finally {
    echo.close();
  }
});

test("incoming tcp", async () => {
  const socket = connect(8791, "127.0.0.1");
  socket.write("hi");
  const [data] = await new Promise((resolve, reject) => socket.once("data", (...args) => resolve(args)).once("error", reject));
  assert.equal(data.toString(), "tcp hi");
  socket.destroy();
});

test("incoming udp", async () => {
  const socket = createSocket("udp4");
  try {
    socket.send("hi", 8792, "127.0.0.1");
    const [data] = await new Promise((resolve, reject) => {
      socket.once("message", (...args) => resolve(args)).once("error", reject);
      sleep(5000).then(() => reject(new Error("No answer")));
    });
    assert.equal(data.toString(), "udp hi");
  } finally {
    socket.close();
  }
});

test("tcp upgraded to tls", async () => {
  const port = await listen((socket) =>
    socket.once("data", (command) => {
      assert.equal(command.toString(), "STARTTLS");
      socket.write("go");
      const secure = new TLSSocket(socket, { isServer: true, key: readFileSync(key), cert: readFileSync(cert) });
      secure.on("data", (data) => secure.write(`tls ${data}`));
    }),
  );
  assert.equal(await text(`/starttls/${port}`), "tls secret");
});

test("hyperdrive connection", async () => assert.equal(await text("/hyperdrive"), "result of query"));

test("incoming tcp handled by node:net", async () => {
  const socket = connect(8793, "127.0.0.1");
  socket.write("hi");
  const data = await new Promise((resolve, reject) => socket.once("data", resolve).once("error", reject));
  assert.equal(data.toString(), "node hi");
  socket.destroy();
});

test("answers to incoming email", async () => {
  const deliver = async (to) => {
    const body = `From: a@example.com\r\nTo: ${to}\r\nMessage-ID: <1@example.com>\r\nSubject: Hello\r\n\r\nHi\r\n`;
    const url = `${base}/cdn-cgi/handler/email?format=json&from=a@example.com&to=${to}`;
    return (await fetch(url, { method: "POST", body })).json();
  };
  const seen = JSON.stringify;
  assert.match(seen(await deliver("reject@example.com")), /No thanks/);
  const forwarded = seen(await deliver("forward@example.com"));
  assert.match(forwarded, /other@example\.com/);
  assert.match(forwarded, /x-a/);
  assert.match(seen(await deliver("reply@example.com")), /Thank you/);
  assert.match(seen(await deliver("reply-mime@example.com")), /Raw/);
});

// Only that spans nest. What gets recorded cannot be seen locally: `wrangler dev` calls a streaming
// tail Worker, but leaves out custom spans, also those of a Worker written in JavaScript.
test("trace spans", async () => assert.equal(await text("/spans"), "ok"));
