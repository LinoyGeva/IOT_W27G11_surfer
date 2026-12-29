// Development-only Wi-Fi access to the loopback emulators. Never a production server.
const http = require("node:http");
const { isIPv4 } = require("node:net");
const { networkInterfaces } = require("node:os");

const api = "/demo-aerovision/europe-west1/api/api/v1";
const session = `${api}/controller/sessions/[0-9a-f-]{36}`;

function permitted(kind, method, path) {
  if (kind === "auth") return method === "POST" && [
    "/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key",
    "/securetoken.googleapis.com/v1/token?key=demo-key",
  ].includes(path);
  if (method === "GET") return path === `${api}/me` ||
    new RegExp(`^${api}/controller/time\\?nonce=[0-9a-f-]{36}$`).test(path);
  if (method === "PUT") return new RegExp(`^${session}(/end)?$`).test(path);
  return method === "POST" && new RegExp(`^${session}/samples$`).test(path);
}

function createGateway({ kind, peer, upstreamPort }) {
  return http.createServer((req, res) => {
    function reject(status) {
      res.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store" });
      res.end(JSON.stringify({ error: "WIFI_GATEWAY_REJECTED" }));
    }
    if (req.socket.remoteAddress?.replace(/^::ffff:/, "") !== peer) return reject(403);
    if (!permitted(kind, req.method, req.url)) return reject(404);
    const limit = kind === "auth" ? 16384 : 131072;
    if (Number(req.headers["content-length"]) > limit) return reject(413);
    const chunks = [];
    let length = 0;
    req.on("data", (chunk) => {
      length += chunk.length;
      if (length <= limit) chunks.push(chunk);
      else if (!res.writableEnded) reject(413);
    });
    req.on("end", () => {
      if (res.writableEnded) return;
      if (req.method === "GET" && length !== 0) return reject(400);
      const headers = { "Content-Length": length };
      for (const key of ["authorization", "content-type"])
        if (req.headers[key]) headers[key] = req.headers[key];
      const upstream = http.request({
        host: "127.0.0.1", port: upstreamPort, method: req.method, path: req.url, headers,
      }, (reply) => {
        const responseHeaders = { "Cache-Control": "no-store" };
        for (const key of ["content-type", "retry-after"])
          if (reply.headers[key]) responseHeaders[key] = reply.headers[key];
        res.writeHead(reply.statusCode, responseHeaders);
        reply.on("error", () => res.destroy());
        reply.pipe(res);
      });
      upstream.setTimeout(10000, () => upstream.destroy());
      upstream.on("error", () => {
        if (!res.headersSent) reject(502);
        else res.destroy();
      });
      res.on("close", () => upstream.destroy());
      upstream.end(Buffer.concat(chunks));
    });
    req.on("error", () => res.destroy());
  }).setTimeout(15000);
}

if (require.main === module) {
  const [host, peer, ...extra] = process.argv.slice(2);
  const local = Object.values(networkInterfaces()).flat().some((address) => address.address === host && !address.internal);
  if (extra.length || !isIPv4(host ?? "") || !isIPv4(peer ?? "") || !local || host === peer ||
      ![host, peer].every((ip) => Number(ip.split(".")[0]) > 0 && Number(ip.split(".")[0]) < 224 && !ip.startsWith("127."))) {
    console.error("Usage: node scripts/controller-wifi.cjs MAC_WIFI_IPV4 PI_WIFI_IPV4");
    process.exitCode = 1;
  } else {
    const servers = [["api", 5001], ["auth", 9099]].map(([kind, port]) => {
      const server = createGateway({ kind, peer, upstreamPort: port });
      server.on("error", () => {
        console.error("Wi-Fi gateway could not listen; check the interface address and ports.");
        servers.forEach((running) => running.close());
        process.exitCode = 1;
      });
      server.listen(port, host, () => console.log(`Emulator ${kind}: ${host}:${port}; Pi ${peer} only`));
      return server;
    });
    for (const signal of ["SIGINT", "SIGTERM"]) process.once(signal, () => {
      servers.forEach((server) => { server.close(); server.closeAllConnections(); });
    });
  }
}

module.exports = { createGateway };
