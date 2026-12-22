import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, describe, test } from "node:test";

const cwd = join(import.meta.dirname, "..");
const wrangler = join(cwd, "node_modules/.bin/wrangler");
const env = { ...process.env, CI: "true", WRANGLER_SEND_METRICS: "false" };
const state = mkdtempSync(join(tmpdir(), "petclinic-"));

// The same tests for both platforms.
const platforms = {
  "Cloudflare Workers": () => {
    execFileSync(wrangler, ["d1", "migrations", "apply", "DB", "--local", "--persist-to", state], { cwd, env });
    return spawn(wrangler, ["dev", "--port", "0", "--persist-to", state], { cwd, env });
  },
  JVM: () => {
    execFileSync("../../gradlew", ["-p", "..", "-q", ":petclinic:installJvmDist"], { cwd });
    return spawn("build/install/petclinic-jvm/bin/petclinic", [], { cwd, env: { ...env, PORT: "0" } });
  },
};

for (const [platform, start] of Object.entries(platforms)) describe(platform, () => {
  let server;
  let base;

  before(async () => {
    server = start();
    base = await new Promise((resolve, reject) => {
      let log = "";
      const read = (chunk) => {
        log += chunk;
        const ready = log.match(/(?:Ready on|Responding at) http:\/\/[^\s:]+:(\d+)/);
        if (ready) resolve(`http://localhost:${ready[1]}`);
      };
      server.stdout.on("data", read);
      server.stderr.on("data", read);
      server.on("exit", (code) => reject(new Error(`The server exited with ${code}:\n${log}`)));
    });
  });

  after(async () => {
    if (server && server.exitCode === null) {
      const exited = new Promise((resolve) => server.once("exit", resolve));
      server.kill();
      await exited;
    }
  });

  const get = async (path, init) => {
    const response = await fetch(base + path, { redirect: "manual", ...init });
    return { status: response.status, headers: response.headers, location: response.headers.get("location"), text: await response.text() };
  };
  const post = (path, form) => get(path, { method: "POST", body: new URLSearchParams(form) });
  const day = (offset) => new Date(Date.now() + offset * 86_400_000).toISOString().slice(0, 10);
  const ada = { firstName: "Ada", lastName: "Lovelace", address: "12 St James's Square", city: "London", telephone: "0123456789" };

  // First, so that these requests also race for starting the application.
  test("answers concurrent requests with their own data", async () => {
    const names = ["Franklin", "Betty", "Rodriquez", "Harold", "McTavish", "Coleman", "Black", "Escobito", "Schroeder", "Estaban"];
    await Promise.all(Array.from({ length: 50 }, async (_, i) => {
      const page = await get(`/owners/${(i % 10) + 1}`);
      assert.equal(page.status, 200);
      assert.ok(page.text.includes(names[i % 10]));
    }));
  });

  test("welcome page and stylesheet", async () => {
    const page = await get("/");
    assert.match(page.headers.get("content-type"), /^text\/html/);
    assert.match(page.text, /^<!DOCTYPE html>/);
    assert.match(page.text, /Welcome/);
    assert.match((await get("/petclinic.css")).headers.get("content-type"), /^text\/css/);
  });

  test("vets as a page and as JSON", async () => {
    const first = (await get("/vets.html")).text;
    assert.match(first, /James Carter<\/td>\s*<td>none/);
    assert.match(first, /Linda Douglas<\/td>\s*<td>dentistry, surgery/);
    assert.doesNotMatch(first, /Sharon/);
    assert.match((await get("/vets.html?page=2")).text, /Sharon Jenkins/);
    assert.equal((await get("/vets.html?page=3")).location, "/vets.html");
    const { vetList } = JSON.parse((await get("/vets")).text);
    assert.equal(vetList.length, 6);
    assert.deepEqual(vetList[1], { id: 2, firstName: "Helen", lastName: "Leary", specialties: [{ id: 1, name: "radiology" }] });
  });

  test("finds owners", async () => {
    const davis = (await get("/owners?lastName=davis")).text;
    assert.match(davis, /Betty Davis/);
    assert.match(davis, /Harold Davis/);
    assert.equal((await get("/owners?lastName=Frank")).location, "/owners/1");
    assert.match((await get("/owners?lastName=nobody")).text, /has not been found/);
    assert.match((await get("/owners?lastName=%25")).text, /has not been found/);
    const all = (await get("/owners?lastName=")).text;
    assert.match(all, /Eduardo Rodriquez/);
    assert.match(all, /Jewel, Rosy/);
    assert.doesNotMatch(all, /Jean Coleman/);
    assert.match((await get("/owners?page=2")).text, /Jean Coleman/);
    const beyond = await get("/owners?page=99&lastName=D");
    assert.equal(beyond.status, 302);
    assert.match(beyond.location, /\/owners\?lastName=D$/);
  });

  test("shows an owner with pets and visits", async () => {
    const page = (await get("/owners/6")).text;
    assert.match(page, /Jean Coleman/);
    assert.match(page, /Max[\s\S]*neutered[\s\S]*Samantha[\s\S]*spayed/);
  });

  test("adds and edits an owner, a pet and a visit", async () => {
    const created = await post("/owners/new", ada);
    assert.equal(created.status, 302);
    const owner = created.location;
    assert.match(owner, /^\/owners\/\d+$/);
    const cookie = created.headers.get("set-cookie").split(";")[0];
    const shown = await get(owner, { headers: { cookie } });
    assert.match(shown.text, /New Owner Created/);
    assert.match(shown.text, /12 St James's Square/);
    assert.match(shown.headers.get("set-cookie"), /Max-Age=0/i);
    assert.doesNotMatch((await get(owner)).text, /New Owner Created/);

    assert.match((await get(`${owner}/edit`)).text, /value="Lovelace"/);
    assert.equal((await post(`${owner}/edit`, { ...ada, city: "Paris" })).location, owner);
    assert.match((await get(owner)).text, /Paris/);

    assert.match((await get(`${owner}/pets/new`)).text, /hamster/);
    assert.equal((await post(`${owner}/pets/new`, { name: "Byron", birthDate: "2020-02-29", type: "2" })).location, owner);
    const pet = (await get(owner)).text.match(/\/owners\/\d+\/pets\/\d+/)[0];
    assert.match((await get(`${pet}/edit`)).text, /value="2020-02-29"[\s\S]*<option value="2" selected="selected">dog/);
    assert.equal((await post(`${pet}/edit`, { name: "byron", birthDate: "2020-02-29", type: "1" })).location, owner);
    assert.match((await get(owner)).text, /byron[\s\S]*cat/);

    assert.match((await get(`${pet}/visits/new`)).text, /Previous Visits/);
    assert.equal((await post(`${pet}/visits/new`, { date: day(2), description: "check-up" })).location, owner);
    assert.match((await get(owner)).text, new RegExp(`${day(2)}</td>\\s*<td>check-up`));
  });

  test("rejects invalid forms and keeps what was entered", async () => {
    const owner = await post("/owners/new", { ...ada, lastName: " ", telephone: "12" });
    assert.equal(owner.status, 422);
    assert.match(owner.text, /is required/);
    assert.match(owner.text, /must be a 10-digit number/);
    assert.match(owner.text, /value="Ada"/);
    const pet = (form) => post("/owners/1/pets/new", { name: "New", birthDate: "2020-01-01", type: "1", ...form });
    assert.match((await pet({ name: "LEO" })).text, /is already in use/);
    assert.match((await pet({ birthDate: day(2) })).text, /not in the future/);
    assert.match((await pet({ birthDate: "2021-02-30" })).text, /not in the future/);
    assert.match((await pet({ type: "77" })).text, /is required/);
    assert.match((await post("/owners/1/pets/1/visits/new", { date: day(0), description: "x" })).text, /in the future/);
  });

  test("escapes what users enter", async () => {
    const { location } = await post("/owners/new", { ...ada, address: "<script>alert(1)</script>", city: '"><b>' });
    assert.doesNotMatch((await get(location)).text, /<script>|"><b>/);
    assert.doesNotMatch((await get(`${location}/edit`)).text, /<script>|"><b>/);
  });

  test("missing pages and errors", async () => {
    // Pet 1 belongs to another owner.
    for (const path of ["/nope", "/owners/999", "/owners/abc", "/owners/2/pets/1/edit", "/owners/999/edit"]) {
      const page = await get(path);
      assert.equal(page.status, 404, path);
      assert.match(page.text, /was not found/);
    }
    assert.equal((await post("/owners/999/edit", ada)).status, 404);
    const oups = await get("/oups");
    assert.equal(oups.status, 500);
    assert.match(oups.text, /internal server error/);
    assert.doesNotMatch(oups.text, /Expected/);
  });
});

after(() => rmSync(state, { recursive: true, force: true }));
