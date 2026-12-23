// The web container's server (#790): the static half has to behave as
// `serve -s` did — same headers on every response, the SPA fallback, nothing
// outside dist/ — and the proxy half has to pass /api and /addon through as a
// reverse proxy would. Plain node:http on both sides — the suite's jsdom
// environment (which src/test/setup.ts needs) doesn't get in its way.
import { createHash } from "node:crypto";
import { mkdtemp, mkdir, rm, symlink, writeFile } from "node:fs/promises";
import http from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { brotliDecompressSync, gunzipSync } from "node:zlib";
import { afterAll, afterEach, beforeAll, describe, expect, it } from "vitest";
import { buildImgSrc, renderServeConfig } from "./csp.mjs";
import { precompress } from "./precompress.mjs";
import { createWebServer, parseHeaderConfig, parseUpstream } from "./server.mjs";

const INDEX_HTML = "<!doctype html><html><head><title>Fetch</title></head><body><div id=root></div></body></html>";
const BIG_JS = `console.log(${JSON.stringify("x".repeat(4000))});`;

let root;
let outside;

beforeAll(async () => {
  const base = await mkdtemp(join(tmpdir(), "fetch-web-server-"));
  root = join(base, "dist");
  outside = join(base, "secret.txt");
  await mkdir(join(root, "assets"), { recursive: true });
  await mkdir(join(root, "icons"), { recursive: true });
  await writeFile(join(root, "index.html"), INDEX_HTML);
  await writeFile(join(root, "assets", "app-abc123.js"), BIG_JS);
  await writeFile(join(root, "assets", "tiny-def456.css"), "a{}");
  await writeFile(join(root, "icons", "icon-192.png"), Buffer.from([0x89, 0x50, 0x4e, 0x47]));
  await writeFile(join(root, "manifest.webmanifest"), '{"name":"Fetch"}');
  await writeFile(join(root, "sw.js"), "/* the service worker, which must revalidate to update */");
  await writeFile(join(root, "LICENSE"), "not served under -s");
  await writeFile(outside, "outside dist");
  await symlink(outside, join(root, "linked.txt"));
});

afterAll(async () => {
  await rm(join(root, ".."), { recursive: true, force: true });
});

const template = `{
  "headers": [
    {
      "source": "**",
      "headers": [
        { "key": "X-Content-Type-Options", "value": "nosniff" },
        { "key": "X-Frame-Options", "value": "DENY" },
        { "key": "Referrer-Policy", "value": "same-origin" },
        { "key": "Permissions-Policy", "value": "camera=(), microphone=(), geolocation=(), payment=(), usb=()" },
        { "key": "Content-Security-Policy", "value": "default-src 'self'; script-src __SCRIPT_SRC__; img-src __IMG_SRC__; connect-src __CONNECT_SRC__" }
      ]
    }
  ]
}`;
const HEADERS = parseHeaderConfig(renderServeConfig(template, "'self'", "'self'"));
const CSP = `default-src 'self'; script-src 'self'; img-src ${buildImgSrc()}; connect-src 'self'`;

const servers = [];

const listen = (server) =>
  new Promise((resolve) => {
    servers.push(server);
    server.listen(0, "127.0.0.1", () => resolve(`http://127.0.0.1:${server.address().port}`));
  });

afterEach(async () => {
  await Promise.all(servers.splice(0).map((server) => new Promise((resolve) => server.close(resolve))));
});

/**
 * One request with node:http rather than fetch, which normalises `..` out of
 * a path before sending it and decompresses bodies — both things these tests
 * need to see as they arrive.
 */
const request = (base, path, { method = "GET", headers = {}, body } = {}) =>
  new Promise((resolve, reject) => {
    const url = new URL(base);
    const req = http.request(
      { hostname: url.hostname, port: url.port, path, method, headers, agent: false },
      (res) => {
        const chunks = [];
        res.on("data", (chunk) => chunks.push(chunk));
        res.on("error", reject);
        res.on("close", () => {
          if (!res.complete) reject(new Error("response cut off"));
        });
        res.on("end", () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
      }
    );
    req.on("error", reject);
    if (body !== undefined) req.write(body);
    req.end();
  });

const startWeb = (upstreams = []) => listen(createWebServer({ root, headers: HEADERS, upstreams, log: () => {} }));

const expectSecurityHeaders = (response) => {
  expect(response.headers["content-security-policy"]).toBe(CSP);
  expect(response.headers["x-frame-options"]).toBe("DENY");
  expect(response.headers["x-content-type-options"]).toBe("nosniff");
  expect(response.headers["referrer-policy"]).toBe("same-origin");
  expect(response.headers["permissions-policy"]).toBe("camera=(), microphone=(), geolocation=(), payment=(), usb=()");
};

describe("static files", () => {
  it("serves a file from dist with its type and the configured headers", async () => {
    const base = await startWeb();
    const response = await request(base, "/manifest.webmanifest");

    expect(response.status).toBe(200);
    expect(response.headers["content-type"]).toBe("application/manifest+json");
    expect(response.body.toString()).toBe('{"name":"Fetch"}');
    expectSecurityHeaders(response);
  });

  // The question docs/reviews/2026-09-11-runtime-security-verification.md
  // asked of `serve`, asked again of its replacement.
  it("sends the same security headers on the index, the SPA fallback and hashed assets", async () => {
    const base = await startWeb();
    for (const path of ["/", "/settings", "/nope/deep/path", "/assets/app-abc123.js", "/manifest.webmanifest"]) {
      expectSecurityHeaders(await request(base, path));
    }
  });

  // Hashed assets are named after their contents, so they can cache for a
  // year immutable; the shell, the worker, the manifest and the icons must
  // revalidate, as serve's no-Cache-Control behaviour had it (#1163).
  it("caches /assets/ for a year immutable and sends no Cache-Control anywhere else", async () => {
    const base = await startWeb();
    for (const path of ["/assets/app-abc123.js", "/assets/tiny-def456.css"]) {
      expect((await request(base, path)).headers["cache-control"]).toBe("public, max-age=31536000, immutable");
    }
    for (const path of ["/", "/index.html", "/sw.js", "/manifest.webmanifest", "/icons/icon-192.png"]) {
      expect((await request(base, path)).headers["cache-control"]).toBeUndefined();
    }
  });

  it("sends HSTS when the request came over https and not otherwise", async () => {
    const base = await startWeb();

    for (const path of ["/", "/index.html", "/sw.js", "/manifest.webmanifest", "/icons/icon-192.png"]) {
      expect((await request(base, path)).headers["strict-transport-security"]).toBeUndefined();
    }
    const proxy = await request(base, "/", { headers: { "x-forwarded-proto": "https" } });
    expect(proxy.headers["strict-transport-security"]).toBe("max-age=31536000");
    // A chain of proxies lists the client-facing proto first.
    const chain = await request(base, "/", { headers: { "x-forwarded-proto": "https, http" } });
    expect(chain.headers["strict-transport-security"]).toBe("max-age=31536000");
    const httpProto = await request(base, "/", { headers: { "x-forwarded-proto": "http" } });
    expect(httpProto.headers["strict-transport-security"]).toBeUndefined();
  });

  it("answers HEAD with the headers and no body", async () => {
    const base = await startWeb();
    const response = await request(base, "/manifest.webmanifest", { method: "HEAD" });

    expect(response.status).toBe(200);
    expect(response.headers["content-length"]).toBe(String('{"name":"Fetch"}'.length));
    expect(response.body.length).toBe(0);
  });

  it("refuses other methods", async () => {
    const base = await startWeb();
    const response = await request(base, "/", { method: "POST", body: "x" });

    expect(response.status).toBe(405);
    expect(response.headers.allow).toBe("GET, HEAD");
  });
});

describe("SPA fallback", () => {
  it("answers any route without a file behind it with index.html", async () => {
    const base = await startWeb();
    for (const path of ["/", "/settings", "/lists/abc?tab=1", "/icons/", "/icons"]) {
      const response = await request(base, path);
      expect(response.status).toBe(200);
      expect(response.headers["content-type"]).toBe("text/html; charset=utf-8");
      expect(response.body.toString()).toBe(INDEX_HTML);
    }
  });

  it("answers a missing file outside /assets/ with index.html too, as `serve -s` did", async () => {
    const base = await startWeb();
    const response = await request(base, "/icons/gone-512.png");

    expect(response.status).toBe(200);
    expect(response.body.toString()).toBe(INDEX_HTML);
  });

  // #1060: a page open across an upgrade asks for a chunk the new build
  // renamed. The shell in its place was a 200 the browser could only report
  // as a MIME error.
  it("answers a missing build file under /assets/ with a 404, not the shell", async () => {
    const base = await startWeb();
    for (const path of ["/assets/gone-000000.js", "/assets/gone-000000.css", "/assets/nested/gone.js", "/assets/"]) {
      const response = await request(base, path);
      expect(response.status).toBe(404);
      expect(response.headers["content-type"]).toBe("text/plain; charset=utf-8");
      expect(response.body.toString()).not.toContain("<html");
      expectSecurityHeaders(response);
    }
    // The ones that are there are still served.
    expect((await request(base, "/assets/app-abc123.js")).status).toBe(200);
  });

  it("only looks up paths with an extension, as `serve -s` did", async () => {
    const base = await startWeb();
    expect((await request(base, "/LICENSE")).body.toString()).toBe(INDEX_HTML);
  });

  it("redirects .html and /index paths to the clean URL", async () => {
    const base = await startWeb();

    const index = await request(base, "/index.html");
    expect(index.status).toBe(301);
    expect(index.headers.location).toBe("/");

    const nested = await request(base, "/settings/index");
    expect(nested.status).toBe(301);
    expect(nested.headers.location).toBe("/settings");

    // Never to another host: repeated slashes collapse.
    const sneaky = await request(base, "//evil.example/index.html");
    expect(sneaky.headers.location).toBe("/evil.example");
  });
});

describe("caching validators and compression", () => {
  it("sends serve's ETag and answers a matching If-None-Match with a bare 304", async () => {
    const base = await startWeb();
    const etag = `"${createHash("sha1").update(".js").update("-").update(BIG_JS).digest("hex")}"`;

    const first = await request(base, "/assets/app-abc123.js");
    expect(first.headers.etag).toBe(etag);

    const second = await request(base, "/assets/app-abc123.js", { headers: { "If-None-Match": etag } });
    expect(second.status).toBe(304);
    expect(second.body.length).toBe(0);
  });

  it("gzips compressible files over 1 KB when the browser accepts it", async () => {
    const base = await startWeb();
    const response = await request(base, "/assets/app-abc123.js", { headers: { "Accept-Encoding": "gzip, br" } });

    expect(response.headers["content-encoding"]).toBe("gzip");
    expect(response.headers.vary).toBe("Accept-Encoding");
    expect(gunzipSync(response.body).toString()).toBe(BIG_JS);
    expectSecurityHeaders(response);
  });

  it("sends the build's Brotli copy to a browser that takes it, and gzip to one that doesn't", async () => {
    const dist = await mkdtemp(join(tmpdir(), "fetch-web-br-"));
    try {
      await mkdir(join(dist, "assets"));
      await writeFile(join(dist, "assets", "app-abc123.js"), BIG_JS);
      await writeFile(join(dist, "assets", "tiny-def456.css"), "a{}");
      await writeFile(join(dist, "index.html"), INDEX_HTML.padEnd(4000));
      // A copy outside /assets/ is never used: the container rewrites these files.
      await writeFile(join(dist, "index.html.br"), "stale");
      expect((await precompress(dist)).files).toBe(1);
      const base = await listen(createWebServer({ root: dist, headers: HEADERS, log: () => {} }));
      const get = (path, encoding) => request(base, path, { headers: { "Accept-Encoding": encoding } });

      const br = await get("/assets/app-abc123.js", "gzip, deflate, br");
      expect(br.headers["content-encoding"]).toBe("br");
      expect(br.headers.vary).toBe("Accept-Encoding");
      expect(br.headers["cache-control"]).toContain("immutable");
      expect(br.headers["content-type"]).toBe("application/javascript; charset=utf-8");
      expect(Number(br.headers["content-length"])).toBe(br.body.length);
      expect(brotliDecompressSync(br.body).toString()).toBe(BIG_JS);
      expectSecurityHeaders(br);

      expect((await get("/assets/app-abc123.js", "gzip")).headers["content-encoding"]).toBe("gzip");
      expect((await get("/assets/app-abc123.js", "gzip, br;q=0")).headers["content-encoding"]).toBe("gzip");
      expect((await get("/assets/app-abc123.js", "gzip, br;q=0, *;q=0.5")).headers["content-encoding"]).toBe("gzip");
      expect((await get("/assets/app-abc123.js", "*")).headers["content-encoding"]).toBe("br");
      expect((await get("/assets/tiny-def456.css", "br")).headers["content-encoding"]).toBeUndefined();
      expect((await get("/", "gzip, br")).headers["content-encoding"]).toBe("gzip");
    } finally {
      await rm(dist, { recursive: true, force: true });
    }
  });

  it("sends small files, images and clients that don't ask for gzip uncompressed", async () => {
    const base = await startWeb();

    expect((await request(base, "/assets/tiny-def456.css", { headers: { "Accept-Encoding": "gzip" } })).headers["content-encoding"]).toBeUndefined();
    expect((await request(base, "/icons/icon-192.png", { headers: { "Accept-Encoding": "gzip" } })).headers["content-encoding"]).toBeUndefined();
    const plain = await request(base, "/assets/app-abc123.js");
    expect(plain.headers["content-encoding"]).toBeUndefined();
    expect(plain.body.toString()).toBe(BIG_JS);
    expect((await request(base, "/assets/app-abc123.js", { headers: { "Accept-Encoding": "gzip;q=0" } })).headers["content-encoding"]).toBeUndefined();
  });
});

describe("path traversal", () => {
  it.each(["/../secret.txt", "/assets/../../secret.txt", "/%2e%2e/secret.txt", "/..%2fsecret.txt", "/assets/..%2F..%2Fsecret.txt"])(
    "refuses %s",
    async (path) => {
      const base = await startWeb();
      const response = await request(base, path);

      expect(response.status).toBe(400);
      expect(response.body.toString()).not.toContain("outside dist");
      expectSecurityHeaders(response);
    }
  );

  // An alias that stays inside dist/ serves the file it resolves to, and the
  // immutable year belongs to that resolved location, not to the /assets/
  // spelling of the request: the worker, the manifest and the icons must
  // revalidate even when asked for as `/assets/..%2fsw.js` (#1163).
  it("serves a traversal alias of the worker, the manifest or an icon without the immutable year", async () => {
    const base = await startWeb();

    for (const path of ["/assets/..%2fsw.js", "/assets/..%2fmanifest.webmanifest", "/assets/..%2ficons%2ficon-192.png"]) {
      const response = await request(base, path);
      expect(response.status).toBe(200);
      expect(response.headers["cache-control"]).toBeUndefined();
    }
    // The alias really served the worker, and a real asset keeps its year.
    expect((await request(base, "/assets/..%2fsw.js")).body.toString()).toContain("service worker");
    expect((await request(base, "/assets/app-abc123.js")).headers["cache-control"]).toBe("public, max-age=31536000, immutable");
  });

  it("does not follow a symlink out of dist", async () => {
    const base = await startWeb();
    const response = await request(base, "/linked.txt");

    expect(response.body.toString()).not.toContain("outside dist");
    expect(response.body.toString()).toBe(INDEX_HTML);
  });

  it("rejects malformed escapes and NUL bytes", async () => {
    const base = await startWeb();
    expect((await request(base, "/%E0%A4%A.js")).status).toBe(400);
    expect((await request(base, "/a%00.js")).status).toBe(400);
  });
});

describe("proxying /api and /addon", () => {
  /** An upstream that echoes what it was sent, so a test can see what arrived. */
  const startEcho = (name, respond) =>
    listen(
      http.createServer((req, res) => {
        const chunks = [];
        req.on("data", (chunk) => chunks.push(chunk));
        req.on("end", () => {
          if (respond) return respond(req, res, Buffer.concat(chunks));
          res.writeHead(200, { "Content-Type": "application/json" });
          res.end(
            JSON.stringify({
              name,
              method: req.method,
              url: req.url,
              headers: req.headers,
              body: Buffer.concat(chunks).toString(),
            })
          );
        });
      })
    );

  const startStack = async (apiRespond, addonRespond) => {
    const api = await startEcho("api", apiRespond);
    const addon = await startEcho("addon", addonRespond);
    const base = await startWeb([
      { prefix: "/api", target: new URL(api) },
      { prefix: "/addon", target: new URL(addon) },
    ]);
    return base;
  };

  const json = (response) => JSON.parse(response.body.toString());

  it("sends /api to the API and /addon to the add-on with the path unchanged, prefix and query included", async () => {
    // The services strip their own prefix (PROXY_PATH_PREFIXES), as they do
    // behind the README's reverse proxy, which forwards the path unchanged.
    const base = await startStack();

    expect(json(await request(base, "/api/health?deep=1"))).toMatchObject({ name: "api", url: "/api/health?deep=1" });
    expect(json(await request(base, "/api"))).toMatchObject({ name: "api", url: "/api" });
    expect(json(await request(base, "/api?x=1"))).toMatchObject({ name: "api", url: "/api?x=1" });
    expect(json(await request(base, "/addon/u/p1/key/manifest.json"))).toMatchObject({
      name: "addon",
      url: "/addon/u/p1/key/manifest.json",
    });
  });

  it("leaves paths that only start with the same letters to the app", async () => {
    const base = await startStack();

    expect((await request(base, "/apiary")).body.toString()).toBe(INDEX_HTML);
    expect((await request(base, "/addons")).body.toString()).toBe(INDEX_HTML);
  });

  it("forwards the method, body, cookies and Host, and adds X-Forwarded-*", async () => {
    const base = await startStack();
    const host = new URL(base).host;
    const response = await request(base, "/api/auth/login", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Cookie: "fetch_session=abc; fetch_profile=def",
        Origin: base,
        "X-Fetch-Client": "web",
        Connection: "keep-alive, X-Drop-Me",
        "X-Drop-Me": "hop-by-hop",
      },
      body: '{"username":"a"}',
    });
    const echoed = json(response);

    expect(echoed.method).toBe("POST");
    expect(echoed.body).toBe('{"username":"a"}');
    expect(echoed.headers.cookie).toBe("fetch_session=abc; fetch_profile=def");
    // Host unchanged: the API's CSRF check compares it with Origin.
    expect(echoed.headers.host).toBe(host);
    expect(echoed.headers.origin).toBe(base);
    expect(echoed.headers["x-fetch-client"]).toBe("web");
    expect(echoed.headers["x-forwarded-for"]).toBe("127.0.0.1");
    expect(echoed.headers["x-forwarded-proto"]).toBe("http");
    expect(echoed.headers["x-forwarded-host"]).toBe(host);
    expect(echoed.headers["x-drop-me"]).toBeUndefined();
  });

  it("appends to an X-Forwarded-For chain and keeps a proxy's proto and host in front of it", async () => {
    const base = await startStack();
    const echoed = json(
      await request(base, "/api/me", {
        headers: {
          "X-Forwarded-For": "203.0.113.7",
          "X-Forwarded-Proto": "https",
          "X-Forwarded-Host": "fetch.example.com",
        },
      })
    );

    expect(echoed.headers["x-forwarded-for"]).toBe("203.0.113.7, 127.0.0.1");
    expect(echoed.headers["x-forwarded-proto"]).toBe("https");
    expect(echoed.headers["x-forwarded-host"]).toBe("fetch.example.com");
  });

  it("passes the upstream's status and headers back untouched, every Set-Cookie included", async () => {
    const base = await startStack((req, res) => {
      res.writeHead(401, {
        "Content-Type": "application/json",
        "Set-Cookie": ["fetch_session=; Path=/; Max-Age=0", "fetch_profile=; Path=/; Max-Age=0"],
        "Cache-Control": "no-store",
      });
      res.end('{"error":"nope"}');
    });
    const response = await request(base, "/api/auth/me");

    expect(response.status).toBe(401);
    expect(response.headers["set-cookie"]).toEqual(["fetch_session=; Path=/; Max-Age=0", "fetch_profile=; Path=/; Max-Age=0"]);
    expect(response.headers["cache-control"]).toBe("no-store");
    expect(response.body.toString()).toBe('{"error":"nope"}');
    // The page's own headers are for the page; an API response carries the API's.
    expect(response.headers["content-security-policy"]).toBeUndefined();
  });

  it("streams a response body as the upstream sends it", async () => {
    let finish;
    const base = await startStack((req, res) => {
      res.writeHead(200, { "Content-Type": "text/plain" });
      res.write("first ");
      finish = () => res.end("second");
    });

    const firstChunk = await new Promise((resolve, reject) => {
      const url = new URL(base);
      const req = http.get({ hostname: url.hostname, port: url.port, path: "/api/export", agent: false }, (res) => {
        let seen = "";
        res.on("data", (chunk) => {
          seen += chunk;
          if (seen === "first ") {
            resolve(seen);
            finish();
          }
        });
      });
      req.on("error", reject);
    });

    // Arrived before the upstream had finished: nothing buffered the body.
    expect(firstChunk).toBe("first ");
  });

  it("streams a large request body through", async () => {
    const base = await startStack((req, res, body) => {
      res.writeHead(200, { "Content-Type": "text/plain" });
      res.end(String(body.length));
    });
    const payload = Buffer.alloc(5 * 1024 * 1024, 7);
    const response = await request(base, "/api/backup/restore", {
      method: "POST",
      headers: { "Content-Type": "application/octet-stream", "Content-Length": payload.length },
      body: payload,
    });

    expect(response.body.toString()).toBe(String(payload.length));
  });

  it("answers 502 when the upstream can't be reached", async () => {
    // A port nothing listens on: bind one, note it, close it.
    const closed = http.createServer();
    await new Promise((resolve) => closed.listen(0, "127.0.0.1", resolve));
    const { port } = closed.address();
    await new Promise((resolve) => closed.close(resolve));

    const base = await startWeb([{ prefix: "/addon", target: new URL(`http://127.0.0.1:${port}`) }]);
    const response = await request(base, "/addon/manifest.json");

    expect(response.status).toBe(502);
    expect(response.headers["content-type"]).toBe("application/json; charset=utf-8");
    expect(response.headers["cache-control"]).toBe("no-store");
    expect(json(response)).toEqual({ error: "The website could not reach the add-on service", code: "bad_gateway" });
  });

  it("cuts the connection when the upstream dies mid-response, rather than passing off a partial body", async () => {
    const base = await startStack((req, res) => {
      res.writeHead(200, { "Content-Type": "text/plain", "Content-Length": "100" });
      res.write("partial");
      setTimeout(() => res.socket.destroy(), 20);
    });

    await expect(request(base, "/api/slow")).rejects.toThrow();
  });
});

describe("configuration", () => {
  it("falls back to the compose defaults when the upstream variables are unset or empty", () => {
    expect(parseUpstream(undefined, "http://api:7000", "FETCH_API_UPSTREAM").href).toBe("http://api:7000/");
    expect(parseUpstream("  ", "http://addon:7001", "FETCH_ADDON_UPSTREAM").href).toBe("http://addon:7001/");
    expect(parseUpstream("https://api.internal:8443", "http://api:7000", "X").origin).toBe("https://api.internal:8443");
  });

  it("refuses an upstream that isn't a plain http(s) base URL", () => {
    expect(() => parseUpstream("api:7000", "http://api:7000", "FETCH_API_UPSTREAM")).toThrow(/FETCH_API_UPSTREAM/);
    expect(() => parseUpstream("ftp://api", "http://api:7000", "FETCH_API_UPSTREAM")).toThrow(/http/);
    expect(() => parseUpstream("http://u:p@api:7000", "http://api:7000", "FETCH_API_UPSTREAM")).toThrow(/credentials/);
    expect(() => parseUpstream("not a url", "http://api:7000", "FETCH_API_UPSTREAM")).toThrow(/not a URL/);
  });

  it("reads the headers the real template renders", async () => {
    const { readFileSync } = await import("node:fs");
    const { resolve } = await import("node:path");
    const real = readFileSync(resolve(process.cwd(), "serve.template.json"), "utf8");
    const headers = parseHeaderConfig(renderServeConfig(real, "'self'", "'self'"));

    expect(headers.map(([key]) => key)).toEqual([
      "X-Content-Type-Options",
      "X-Frame-Options",
      "Referrer-Policy",
      "Permissions-Policy",
      "Content-Security-Policy",
    ]);
  });

  it("refuses a header rule it would not know how to scope", () => {
    expect(() => parseHeaderConfig('{"headers":[{"source":"/assets/**","headers":[]}]}')).toThrow(/source/);
  });
});

// #1261: a crawler doesn't run the app, so a shared list's link preview has to
// be in the HTML the server sends.
describe("shared-list link previews", () => {
  const LIST_ID = "22222222-2222-4222-8222-222222222222";
  const KEY = "A".repeat(43);
  const PAGE = `/shared/list/${LIST_ID}/${KEY}`;
  const SHELL = [
    "<!doctype html><html><head>",
    '<meta property="og:title" content="Fetch: movies &amp; shows, on your TV" />',
    '<meta property="og:description" content="Press Play and it plays." />',
    '<meta property="og:image" content="https://fetch.example/og.png" />',
    '<meta name="twitter:title" content="Fetch: movies &amp; shows, on your TV" />',
    '<meta name="twitter:description" content="Press Play and it plays." />',
    "<title>Fetch</title>",
    "</head><body><div id=root></div></body></html>",
  ].join("\n");

  let previewRoot;
  beforeAll(async () => {
    previewRoot = await mkdtemp(join(tmpdir(), "fetch-web-preview-"));
    await writeFile(join(previewRoot, "index.html"), SHELL);
  });
  afterAll(async () => {
    await rm(previewRoot, { recursive: true, force: true });
  });

  /** A stub API that records what it was asked and answers with `respond`. */
  const startPreviewStack = async (respond) => {
    const calls = [];
    const api = await listen(
      http.createServer((req, res) => {
        calls.push({ url: req.url, headers: req.headers });
        respond(req, res);
      })
    );
    const base = await listen(
      createWebServer({ root: previewRoot, headers: HEADERS, upstreams: [{ prefix: "/api", target: new URL(api) }], log: () => {} })
    );
    return { base, calls };
  };

  const summary = (list) => (req, res) => {
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ list }));
  };

  it("puts the list's name and count in the og: and twitter: tags, escaped, and leaves the image alone", async () => {
    const { base, calls } = await startPreviewStack(summary({ name: 'Films <b>"we"</b> & co', itemCount: 12 }));
    const response = await request(base, PAGE);
    const html = response.body.toString();

    expect(response.status).toBe(200);
    expect(html).toContain('<meta property="og:title" content="Films &lt;b&gt;&quot;we&quot;&lt;/b&gt; &amp; co" />');
    expect(html).toContain('<meta name="twitter:title" content="Films &lt;b&gt;&quot;we&quot;&lt;/b&gt; &amp; co" />');
    expect(html).toContain('<meta property="og:description" content="12 titles · A list shared on Fetch" />');
    expect(html).toContain('<meta name="twitter:description" content="12 titles · A list shared on Fetch" />');
    expect(html).toContain("<title>Films &lt;b&gt;&quot;we&quot;&lt;/b&gt; &amp; co · Fetch</title>");
    expect(html).toContain('<meta property="og:image" content="https://fetch.example/og.png" />');
    expect(html).not.toContain("<b>");
    expectSecurityHeaders(response);
    expect(calls).toHaveLength(1);
    expect(calls[0].url).toBe(`/api/shared/lists/${LIST_ID}/${KEY}?fields=summary`);
    expect(calls[0].headers.accept).toBe("application/json");
  });

  it("says 1 title for a list of one", async () => {
    const { base } = await startPreviewStack(summary({ name: "One", itemCount: 1 }));
    expect((await request(base, `${PAGE}/`)).body.toString()).toContain('content="1 title · A list shared on Fetch"');
  });

  it("gives the templated page its own ETag, and answers it with a 304", async () => {
    const { base, calls } = await startPreviewStack(summary({ name: "Dune night", itemCount: 3 }));
    const first = await request(base, PAGE);
    const plainEtag = `"${createHash("sha1").update(".html").update("-").update(SHELL).digest("hex")}"`;

    expect(first.headers.etag).toBe(`"${createHash("sha1").update(".html").update("-").update(first.body).digest("hex")}"`);
    expect(first.headers.etag).not.toBe(plainEtag);
    const second = await request(base, PAGE, { headers: { "If-None-Match": first.headers.etag } });
    expect(second.status).toBe(304);
    // Kept for a minute: the second request didn't reach the API.
    expect(calls).toHaveLength(1);
  });

  it("serves the generic page when the link is wrong or the API fails", async () => {
    for (const respond of [
      (req, res) => {
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end('{"error":"nope"}');
      },
      (req, res) => {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end("not json");
      },
      summary({ name: 42, itemCount: "many" }),
    ]) {
      const { base } = await startPreviewStack(respond);
      const response = await request(base, PAGE);
      expect(response.status).toBe(200);
      expect(response.body.toString()).toBe(SHELL);
    }
  });

  it("serves the generic page quickly when the API is slow", async () => {
    const { base } = await startPreviewStack(() => {
      // Never answers.
    });
    const started = Date.now();
    const response = await request(base, PAGE);

    expect(response.body.toString()).toBe(SHELL);
    expect(Date.now() - started).toBeLessThan(3000);
  });

  // The API checks the key against the id as spelled, so two spellings are two links.
  it("keeps differently cased spellings of one id apart", async () => {
    const lower = "abcdef12-2222-4222-8222-222222222222";
    const upper = lower.toUpperCase();
    for (const order of [[upper, lower], [lower, upper]]) {
      const { base, calls } = await startPreviewStack((req, res) => {
        if (req.url.includes(lower)) return summary({ name: "Real list", itemCount: 2 })(req, res);
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end("{}");
      });
      for (const id of order) {
        const html = (await request(base, `/shared/list/${id}/${KEY}`)).body.toString();
        if (id === lower) expect(html).toContain('content="Real list"');
        else expect(html).toBe(SHELL);
      }
      expect(calls).toHaveLength(2);
    }
  });

  it("never asks the API about any other page", async () => {
    const { base, calls } = await startPreviewStack(summary({ name: "x", itemCount: 1 }));
    for (const path of ["/", "/lists", `/shared/list/${LIST_ID}`, `/shared/list/not-a-uuid/${KEY}`, `/shared/list/${LIST_ID}/short`]) {
      expect((await request(base, path)).body.toString()).toBe(SHELL);
    }
    expect(calls).toHaveLength(0);
  });
});
