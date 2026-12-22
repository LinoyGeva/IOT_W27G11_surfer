const { test } = require("node:test");
const assert = require("node:assert/strict");
const http = require("node:http");
const { createGateway } = require("../scripts/controller-wifi.cjs");

const path = "/demo-aerovision/europe-west1/api/api/v1/controller/sessions/00000000-0000-4000-8000-000000000901/samples";
async function listen(server) {
  await new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "127.0.0.1", resolve);
  });
  return server.address().port;
}
async function setup(t, kind = "api", peer = "127.0.0.1") {
  const seen = [];
  const backend = http.createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    seen.push({ method: req.method, path: req.url, authorization: req.headers.authorization, body: Buffer.concat(chunks).toString() });
    res.writeHead(200, { "Content-Type": "application/json", "Retry-After": "3" });
    res.end('{"accepted":true}');
  });
  const upstreamPort = await listen(backend);
  const gateway = createGateway({ kind, peer, upstreamPort });
  const port = await listen(gateway);
  t.after(() => {
    for (const server of [gateway, backend]) { server.close(); server.closeAllConnections(); }
  });
  return { seen, base: `http://127.0.0.1:${port}` };
}

test("Wi-Fi forwarding preserves authenticated request bytes and receipt headers", async (t) => {
  const { seen, base } = await setup(t);
  const body = '{"samples":[{"sample_id":"synthetic-only"}]}';
  const reply = await fetch(base + path, { method: "POST", headers: { Authorization: "Bearer synthetic-token", "Content-Type": "application/json" }, body });
  assert.equal(reply.status, 200);
  assert.equal(reply.headers.get("retry-after"), "3");
  assert.equal(reply.headers.get("cache-control"), "no-store");
  assert.deepEqual(await reply.json(), { accepted: true });
  assert.deepEqual(seen, [{ method: "POST", path, authorization: "Bearer synthetic-token", body }]);
});

test("Wi-Fi gateway denies another peer and never forwards its body", async (t) => {
  const { seen, base } = await setup(t, "api", "192.0.2.10");
  const reply = await fetch(base + path, { method: "POST", body: "synthetic-only" });
  assert.equal(reply.status, 403);
  assert.deepEqual(seen, []);
});

test("Wi-Fi auth exposes sign-in/refresh but blocks emulator administration and signup", async (t) => {
  const { seen, base } = await setup(t, "auth");
  for (const endpoint of ["/emulator/v1/projects/demo-aerovision/accounts", "/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-key", "/securetoken.googleapis.com/v1/token?key=other", "/../api/v1/me"]) {
    assert.equal((await fetch(base + endpoint, { method: "POST", body: "{}" })).status, 404);
  }
  assert.deepEqual(seen, []);
  for (const endpoint of ["/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", "/securetoken.googleapis.com/v1/token?key=demo-key"]) {
    assert.equal((await fetch(base + endpoint, { method: "POST", body: "synthetic-only" })).status, 200);
  }
  assert.equal(seen.length, 2);
});

test("Wi-Fi API blocks non-controller routes and oversized uploads before forwarding", async (t) => {
  const { seen, base } = await setup(t);
  assert.equal((await fetch(base + "/demo-aerovision/europe-west1/api/api/v1/groups")).status, 404);
  assert.equal((await fetch(base + path, { method: "POST", body: "x".repeat(131073) })).status, 413);
  assert.deepEqual(seen, []);
});

test("Wi-Fi gateway forwards only the bounded clock bootstrap query", async (t) => {
  const { seen, base } = await setup(t);
  const clock = "/demo-aerovision/europe-west1/api/api/v1/controller/time";
  const nonce = "00000000-0000-4000-8000-000000000901";
  assert.equal((await fetch(`${base}${clock}?nonce=${nonce}`)).status, 200);
  for (const query of ["", "?nonce=bad", `?nonce=${nonce}&other=1`])
    assert.equal((await fetch(base + clock + query)).status, 404);
  assert.equal(seen.length, 1);
  assert.equal(seen[0].authorization, undefined);
});
