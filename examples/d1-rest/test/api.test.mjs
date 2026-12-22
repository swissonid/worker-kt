// Runs the built Worker in workerd through `wrangler dev`, against a throwaway local D1 database.
import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { setTimeout } from "node:timers/promises";

const wrangler = join(import.meta.dirname, "../node_modules/.bin/wrangler");
const cwd = join(import.meta.dirname, "..");
const state = mkdtempSync(join(tmpdir(), "d1-rest-"));
const env = { ...process.env, CI: "true", WRANGLER_SEND_METRICS: "false" };
let server;
let base;
let log = "";

before(async () => {
  execFileSync(wrangler, ["d1", "migrations", "apply", "DB", "--local", "--persist-to", state], { cwd, env });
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

const call = async (method, path, body) => {
  const response = await fetch(base + path, { method, body: body && JSON.stringify(body) });
  const text = await response.text();
  return { status: response.status, headers: response.headers, body: text ? JSON.parse(text) : null };
};

const dune = { title: "Dune", author: "Frank Herbert", year: 1965 };

test("creates, reads, updates and deletes a book", async () => {
  const created = await call("POST", "/books", dune);
  assert.equal(created.status, 201);
  const { id } = created.body;
  assert.equal(created.headers.get("location"), `/books/${id}`);
  assert.deepEqual(created.body, { id, ...dune });
  assert.deepEqual((await call("GET", `/books/${id}`)).body, { id, ...dune });

  const updated = await call("PUT", `/books/${id}`, { ...dune, year: null });
  assert.deepEqual(updated.body, { id, ...dune, year: null });

  assert.equal((await call("DELETE", `/books/${id}`)).status, 204);
  assert.equal((await call("GET", `/books/${id}`)).status, 404);
  assert.equal((await call("DELETE", `/books/${id}`)).status, 404);
});

test("binds values instead of interpolating them", async () => {
  const author = "Robert'); DROP TABLE books;-- ünï";
  await call("POST", "/books", { title: "Injection", author });
  const { body } = await call("GET", `/books?author=${encodeURIComponent(author)}`);
  assert.deepEqual(body.map((b) => [b.title, b.author, b.year]), [["Injection", author, null]]);
});

test("imports in one transaction", async () => {
  const author = "Ursula K. Le Guin";
  const books = [{ title: "The Dispossessed", author }, { title: "The Lathe of Heaven", author }];
  const count = async () => (await call("GET", `/books?author=${encodeURIComponent(author)}`)).body.length;

  // The second row violates a CHECK constraint, so the first must be rolled back.
  assert.equal((await call("POST", "/books/import", [books[0], { title: "", author }])).status, 500);
  assert.equal(await count(), 0);

  assert.deepEqual((await call("POST", "/books/import", books)).body, { imported: 2 });
  assert.equal(await count(), 2);
});

test("answers bad requests with the right status", async () => {
  assert.equal((await call("POST", "/books", { title: "No author" })).status, 400);
  assert.equal((await call("GET", "/books/abc")).status, 400);
  assert.equal((await call("GET", "/books/%E0%A4%A")).status, 400);
  assert.equal((await call("GET", "/nope")).status, 404);
  const wrongMethod = await call("PATCH", "/books/1");
  assert.equal(wrongMethod.status, 405);
  assert.equal(wrongMethod.headers.get("allow"), "GET, PUT, DELETE");
});

test("does not leak internal errors, but logs them", async () => {
  const response = await call("POST", "/books", { title: "", author: "x" });
  assert.equal(response.status, 500);
  assert.deepEqual(response.body, { error: "Internal Server Error" });
  // Wrangler prints the Worker's logs asynchronously.
  for (let i = 0; i < 50 && !log.includes("CHECK constraint failed"); i++) await setTimeout(100);
  assert.match(log, /CHECK constraint failed/);
});

test("keeps concurrent requests apart", async () => {
  const results = await Promise.all(
    Array.from({ length: 100 }, (_, i) => call("POST", "/books", { title: `Book ${i}`, author: "Concurrent" })),
  );
  results.forEach((r, i) => assert.equal(r.body.title, `Book ${i}`));
  assert.equal((await call("GET", "/books?author=Concurrent")).body.length, 100);
  assert.doesNotMatch(log, /different request|hung/i);
});
