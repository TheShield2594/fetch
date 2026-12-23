#!/usr/bin/env node
// The `web` container's HTTP server: the built bundle, plus the API and the
// add-on on the same origin at /api and /addon (#790).
//
// It replaced `serve -s dist`. With nothing configured, the page finds the API
// at <its own origin>/api — the only address the Content-Security-Policy's
// `'self'` already covers. Behind a reverse proxy that path was always the
// proxy's; on the plain LAN layout (website on :7002) nothing answered it, so
// the page had to call :7000 and :7001 directly, which the CSP rendered at
// container start could not name unless FETCH_PUBLIC_URL said what the LAN
// address was. Answering /api and /addon here makes every layout same-origin,
// so a LAN install works with no URL configured and `connect-src` stays narrow.
//
// No dependencies on purpose: the runtime image has no node_modules, and the
// two jobs — static files with an SPA fallback, and a streaming pass-through —
// are what node:http already does.
//
// Static behaviour mirrors what `serve@14 -s` did, so nothing a browser or the
// service worker relied on moves:
//
//  - the response headers come from the same rendered serve.json (CSP and the
//    other security headers), on every static response — files, the SPA
//    fallback and errors alike — plus Strict-Transport-Security when the
//    request came over https (#1163);
//  - any request that isn't an existing file with an extension gets index.html
//    (`-s`), and `/x.html` or `/x/index` redirect to `/x` (serve's cleanUrls);
//  - an ETag computed the way serve computed it, so a browser's cached copies
//    revalidate rather than re-download after the upgrade, and gzip above 1 KB
//    for compressible types, as serve's compression did. A file under /assets/
//    goes out as Brotli instead when the build left a copy (precompress.mjs)
//    and the browser takes it, which browsers offer over https only;
//  - no Cache-Control, except a year immutable on Vite's content-hashed files
//    under /assets/: serve sent none, and the service worker's update check
//    is what keeps index.html and the worker fresh (#1163).
//
// Proxied responses get none of those headers — they are the API's and the
// add-on's own, exactly as a reverse proxy in front of the stack passes them.

import { createHash } from "node:crypto";
import { lstat, readFile, realpath } from "node:fs/promises";
import http from "node:http";
import https from "node:https";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { gzipSync } from "node:zlib";

/** Where the compose stack's api and addon services answer on its network. */
export const DEFAULT_API_UPSTREAM = "http://api:7000";
export const DEFAULT_ADDON_UPSTREAM = "http://addon:7001";

// What `compression` (serve's gzip) skipped: anything under 1 KB.
const GZIP_THRESHOLD_BYTES = 1024;

// HSTS is for https requests only (#1163): over plain http a browser ignores
// it, so at worst a spoofed x-forwarded-proto sends a header nobody acts on.
const HSTS_VALUE = "max-age=31536000";

// Vite names every /assets/ file after its contents, so a year immutable is
// safe there and nowhere else: the shell, sw.js and the manifest have to
// revalidate to pick up a release (#1163).
const ASSET_CACHE_CONTROL = "public, max-age=31536000, immutable";

// Content types for what a Vite build emits, as serve's mime-types reported
// them. An extension not listed gets no Content-Type, as it did under serve.
const CONTENT_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".map": "application/json; charset=utf-8",
  ".webmanifest": "application/manifest+json",
  ".txt": "text/plain; charset=utf-8",
  ".xml": "application/xml",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".gif": "image/gif",
  ".webp": "image/webp",
  ".avif": "image/avif",
  ".ico": "image/x-icon",
  ".woff": "font/woff",
  ".woff2": "font/woff2",
  ".wasm": "application/wasm",
};

// A shared list's page (#1261), as src/utils/shareLinks.ts spells it.
const SHARED_LIST_PAGE_PATH = /^\/shared\/list\/([0-9a-f-]{36})\/([A-Za-z0-9_-]{43})\/?$/i;
// How long a link preview waits on the API before the generic card goes out,
// how long one answer is kept, and how many are kept: a crawler opening the
// same link a few times must not spend the route's 60 a minute.
const PREVIEW_TIMEOUT_MS = 1500;
const PREVIEW_TTL_MS = 60_000;
const PREVIEW_CACHE_MAX = 500;

const escapeHtml = (text) =>
  text.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);

/**
 * The app shell with a shared list's link preview (#1261): its name in the
 * title tags, its count in the description tags. The image and everything
 * else stay the app's.
 *
 * @param {string} html index.html
 * @param {{ name: string, itemCount: number }} summary
 * @returns {string}
 */
export const templateSharedListHtml = (html, { name, itemCount }) => {
  const title = escapeHtml(name);
  const description = `${itemCount} ${itemCount === 1 ? "title" : "titles"} · A list shared on Fetch`;
  const setMeta = (doc, attr, key, value) =>
    doc.replace(
      new RegExp(`(<meta\\s+${attr}="${key}"\\s+content=")[^"]*(")`, "i"),
      (_match, before, after) => `${before}${value}${after}`
    );
  let out = html;
  out = setMeta(out, "property", "og:title", title);
  out = setMeta(out, "name", "twitter:title", title);
  out = setMeta(out, "property", "og:description", description);
  out = setMeta(out, "name", "twitter:description", description);
  out = out.replace(/<title>[^<]*<\/title>/i, () => `<title>${title} · Fetch</title>`);
  return out;
};

const COMPRESSIBLE = /^(text\/|application\/(javascript|json|manifest\+json|xml)|image\/(svg\+xml|x-icon))/;

// Hop-by-hop headers (RFC 9110 §7.6.1) belong to one connection and are never
// forwarded. `expect` too: this server has already answered any 100-continue.
const HOP_BY_HOP = new Set([
  "connection",
  "keep-alive",
  "proxy-connection",
  "proxy-authenticate",
  "proxy-authorization",
  "te",
  "trailer",
  "transfer-encoding",
  "upgrade",
  "expect",
]);

/**
 * The headers serve.json applies to every static response.
 *
 * Only `"source": "**"` is understood, because that is all the template has
 * ever used. Anything narrower throws rather than being silently applied
 * everywhere or nowhere — a CSP that quietly stopped being sent is the failure
 * this file must not have.
 *
 * @param {string} raw contents of the rendered serve.json
 * @returns {[string, string][]}
 */
export const parseHeaderConfig = (raw) => {
  const config = JSON.parse(raw);
  const headers = [];
  for (const rule of config.headers ?? []) {
    if (rule.source !== "**") {
      throw new Error(`serve.json: only "source": "**" is supported, got ${JSON.stringify(rule.source)}`);
    }
    for (const { key, value } of rule.headers ?? []) headers.push([key, String(value)]);
  }
  return headers;
};

/**
 * An upstream base URL from the environment, or the compose default when unset.
 *
 * @param {string | undefined} raw
 * @param {string} fallback
 * @param {string} name the variable, for the error message
 * @returns {URL}
 */
export const parseUpstream = (raw, fallback, name) => {
  const value = raw?.trim() || fallback;
  let url;
  try {
    url = new URL(value);
  } catch {
    throw new Error(`${name}=${JSON.stringify(value)} is not a URL; use e.g. ${fallback}`);
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new Error(`${name}=${JSON.stringify(value)} must be an http:// or https:// URL`);
  }
  if (url.search || url.hash || url.username || url.password) {
    throw new Error(`${name}=${JSON.stringify(value)} must be a plain base URL, without a query, fragment or credentials`);
  }
  return url;
};

/** `/api` matches `/api`, `/api/…` and `/api?…`, never `/apiary`. */
const underPrefix = (pathname, prefix) => pathname === prefix || pathname.startsWith(`${prefix}/`);

const isInside = (child, parent) => {
  const relative = path.relative(parent, child);
  return relative === "" || (!relative.startsWith("..") && !path.isAbsolute(relative));
};

const accepts = (header, wanted) => {
  if (typeof header !== "string") return false;
  const weights = new Map(
    header.split(",").map((part) => {
      const [coding, ...params] = part.trim().toLowerCase().split(";");
      const q = params.map((p) => p.trim()).find((p) => p.startsWith("q="));
      return [coding.trim(), q ? Number(q.slice(2)) : 1];
    })
  );
  // `*` speaks only for codings the header doesn't name.
  return (weights.get(wanted) ?? weights.get("*") ?? 0) > 0;
};

/**
 * What a static response needs to know about a body: serve's ETag (sha1 over
 * the extension, a dash and the contents), its type, and a gzipped copy when
 * it is worth one.
 *
 * @param {Buffer} body
 * @param {string} ext lower-case, with the dot
 */
const fileEntry = (body, ext) => {
  const contentType = CONTENT_TYPES[ext];
  const compressible = Boolean(contentType && COMPRESSIBLE.test(contentType));
  return {
    body,
    etag: `"${createHash("sha1").update(ext).update("-").update(body).digest("hex")}"`,
    contentType,
    compressible,
    gzipped: compressible && body.length >= GZIP_THRESHOLD_BYTES ? gzipSync(body) : null,
  };
};

/**
 * @param {{
 *   root: string,
 *   headers?: [string, string][],
 *   upstreams?: { prefix: string, target: URL }[],
 *   log?: (message: string) => void,
 * }} options
 * @returns {http.Server}
 */
export const createWebServer = ({ root, headers = [], upstreams = [], log = (m) => console.error(m) }) => {
  const rootDir = path.resolve(root);
  const assetsDir = path.join(rootDir, "assets");
  let realRoot = null;
  /** absolute path → { mtimeMs, size, body, etag, gzipped, brotli } */
  const files = new Map();
  const agents = { "http:": new http.Agent({ keepAlive: true }), "https:": new https.Agent({ keepAlive: true }) };
  const lastErrorLog = new Map();

  // Whether the browser reached this server over https: a direct TLS
  // connection, or a reverse proxy that said so in x-forwarded-proto — the
  // first value only, because a chain of proxies lists the client-facing
  // proto first (#1163).
  const isHttps = (req) =>
    Boolean(req.socket.encrypted) ||
    String(req.headers["x-forwarded-proto"] ?? "")
      .split(",")[0]
      .trim()
      .toLowerCase() === "https";

  const withConfiguredHeaders = (req, base) => {
    const out = { ...base };
    for (const [key, value] of headers) out[key] = value;
    if (isHttps(req)) out["Strict-Transport-Security"] = HSTS_VALUE;
    return out;
  };

  const sendText = (res, status, message, extra = {}) => {
    const body = Buffer.from(`${message}\n`);
    res.writeHead(
      status,
      withConfiguredHeaders(res.req, {
        "Content-Type": "text/plain; charset=utf-8",
        "Content-Length": body.length,
        ...extra,
      })
    );
    res.end(res.req.method === "HEAD" ? undefined : body);
  };

  /** The file at `absolutePath` if it is a regular file inside the root, else null. */
  const loadFile = async (absolutePath) => {
    let stats;
    try {
      stats = await lstat(absolutePath);
    } catch (error) {
      if (error.code === "ENOENT" || error.code === "ENOTDIR") return null;
      throw error;
    }
    // Symlinks are not followed (serve's default), and a directory is not a file.
    if (!stats.isFile()) return null;
    realRoot ??= await realpath(rootDir);
    // A symlinked *parent* directory would pass the lstat above; the real path
    // still has to be under the root.
    if (!isInside(await realpath(absolutePath), realRoot)) return null;

    const cached = files.get(absolutePath);
    if (cached && cached.mtimeMs === stats.mtimeMs && cached.size === stats.size) return cached;

    const entry = {
      mtimeMs: stats.mtimeMs,
      size: stats.size,
      ...fileEntry(await readFile(absolutePath), path.extname(absolutePath).toLowerCase()),
    };
    // Only under /assets/, whose files never change once built: the container
    // rewrites index.html and config.js at start, and a copy compressed before
    // that would be the old one.
    if (entry.gzipped && isInside(absolutePath, assetsDir)) {
      entry.brotli = (await loadFile(`${absolutePath}.br`))?.body ?? null;
    }
    files.set(absolutePath, entry);
    return entry;
  };

  // ─── Link previews for shared lists (#1261) ───
  //
  // A crawler doesn't run the app, so the page's own og: tags are all a
  // Slack or iMessage card can show. For a shared list's page the shell goes
  // out with the list's name and count in them, read from the API's public
  // route the page itself reads. Anything short of a clean answer serves the
  // shell as it is: the generic card, which says nothing about whether the
  // list exists.
  const apiUpstream = upstreams.find(({ prefix }) => prefix === "/api")?.target ?? null;
  /** path → { at, indexEtag, file | null } */
  const previews = new Map();

  const fetchSharedListSummary = (req, listId, key) =>
    new Promise((resolve) => {
      const transport = apiUpstream.protocol === "https:" ? https : http;
      // The same per-client accounting as the proxy: the API's rate limit
      // counts the crawler, not this server.
      const remote = (req.socket.remoteAddress ?? "").replace(/^::ffff:/, "");
      const priorFor = req.headers["x-forwarded-for"];
      const upstreamRequest = transport.request(
        {
          protocol: apiUpstream.protocol,
          hostname: apiUpstream.hostname.replace(/^\[|\]$/g, ""),
          port: apiUpstream.port || undefined,
          method: "GET",
          path: `${apiUpstream.pathname.replace(/\/+$/, "")}/api/shared/lists/${listId}/${key}?fields=summary`,
          headers: {
            accept: "application/json",
            "x-forwarded-for": priorFor ? `${priorFor}, ${remote}` : remote,
            ...(req.headers.host ? { host: req.headers.host } : {}),
          },
          agent: agents[apiUpstream.protocol],
          timeout: PREVIEW_TIMEOUT_MS,
        },
        (response) => {
          if (response.statusCode !== 200) {
            response.resume();
            resolve(null);
            return;
          }
          const chunks = [];
          let length = 0;
          response.on("data", (chunk) => {
            length += chunk.length;
            // A summary is a name and a number; anything much bigger isn't one.
            if (length > 64 * 1024) upstreamRequest.destroy();
            else chunks.push(chunk);
          });
          response.on("error", () => resolve(null));
          response.on("end", () => {
            try {
              const list = JSON.parse(Buffer.concat(chunks).toString("utf8"))?.list;
              const valid =
                typeof list?.name === "string" &&
                list.name.trim() !== "" &&
                Number.isInteger(list.itemCount) &&
                list.itemCount >= 0;
              resolve(valid ? { name: list.name, itemCount: list.itemCount } : null);
            } catch {
              resolve(null);
            }
          });
        }
      );
      // The whole answer, not just the connection, within the budget.
      const timer = setTimeout(() => upstreamRequest.destroy(), PREVIEW_TIMEOUT_MS);
      upstreamRequest.on("timeout", () => upstreamRequest.destroy());
      upstreamRequest.on("error", () => resolve(null));
      upstreamRequest.on("close", () => {
        clearTimeout(timer);
        resolve(null);
      });
      upstreamRequest.end();
    });

  /** The shell with this shared list's preview in it, or null to serve the shell as it is. */
  const sharedListShell = async (req, decoded, index) => {
    if (!apiUpstream) return null;
    const match = SHARED_LIST_PAGE_PATH.exec(decoded);
    if (!match) return null;
    // Exactly as asked: the API checks the key against the id as spelled, so
    // two spellings of one id are two links, one of which may not work.
    const cacheKey = `${match[1]}/${match[2]}`;
    const cached = previews.get(cacheKey);
    if (cached && cached.indexEtag === index.etag && Date.now() - cached.at < PREVIEW_TTL_MS) return cached.file;

    const summary = await fetchSharedListSummary(req, match[1], match[2]);
    const file = summary
      ? fileEntry(Buffer.from(templateSharedListHtml(index.body.toString("utf8"), summary)), ".html")
      : null;
    previews.delete(cacheKey);
    previews.set(cacheKey, { at: Date.now(), indexEtag: index.etag, file });
    // Oldest first out: a Map iterates in insertion order.
    while (previews.size > PREVIEW_CACHE_MAX) previews.delete(previews.keys().next().value);
    return file;
  };

  const sendFile = (req, res, file, servedPath) => {
    // A 304 carries nothing else, as serve's did.
    if (req.headers.range === undefined && req.headers["if-none-match"] === file.etag) {
      res.writeHead(304);
      res.end();
      return;
    }
    const base = { ETag: file.etag };
    if (file.contentType) base["Content-Type"] = file.contentType;
    if (file.compressible) base.Vary = "Accept-Encoding";
    // Immutable belongs to the file's location, not to the request's spelling
    // of it: `/assets/..%2fsw.js` resolves to the root sw.js, which has to
    // revalidate to pick up a release (#1163).
    if (isInside(servedPath, assetsDir)) base["Cache-Control"] = ASSET_CACHE_CONTROL;
    let body = file.body;
    const accepted = req.method === "HEAD" ? undefined : req.headers["accept-encoding"];
    if (file.brotli && accepts(accepted, "br")) {
      body = file.brotli;
      base["Content-Encoding"] = "br";
    } else if (file.gzipped && accepts(accepted, "gzip")) {
      body = file.gzipped;
      base["Content-Encoding"] = "gzip";
    }
    base["Content-Length"] = body.length;
    res.writeHead(200, withConfiguredHeaders(req, base));
    res.end(req.method === "HEAD" ? undefined : body);
  };

  const serveStatic = async (req, res, pathname) => {
    if (req.method !== "GET" && req.method !== "HEAD") {
      sendText(res, 405, "Method Not Allowed", { Allow: "GET, HEAD" });
      return;
    }

    let decoded;
    try {
      decoded = decodeURIComponent(pathname);
    } catch {
      sendText(res, 400, "Bad Request");
      return;
    }
    if (decoded.includes("\0")) {
      sendText(res, 400, "Bad Request");
      return;
    }

    const absolutePath = path.join(rootDir, decoded);
    if (!isInside(absolutePath, rootDir)) {
      sendText(res, 400, "Bad Request");
      return;
    }

    // serve's cleanUrls: `/settings.html` and `/settings/index` are `/settings`.
    // Stripped until nothing is left to strip, so `/index.html` goes straight to
    // `/` (serve took two hops: `/index`, then `/`). Repeated slashes are
    // collapsed so the target can't become `//host`.
    const CLEAN_URL_SUFFIX = /(\.html|\/index)$/;
    if (CLEAN_URL_SUFFIX.test(decoded)) {
      let target = decoded;
      while (CLEAN_URL_SUFFIX.test(target)) target = target.replace(CLEAN_URL_SUFFIX, "");
      target = target.replace(/\/+/g, "/");
      res.writeHead(301, { Location: encodeURI(target.startsWith("/") ? target : `/${target}`) });
      res.end();
      return;
    }

    // `-s`: only something that looks like a file is looked up; everything else,
    // and any file that isn't there, is the app shell.
    let servedPath = path.extname(decoded) !== "" ? absolutePath : null;
    let file = servedPath === null ? null : await loadFile(servedPath);
    // Except under /assets/, which only Vite's build writes to and no route
    // lives under: a chunk missing there is a page left open across an
    // upgrade asking for a file the new build renamed. The shell in its place
    // came back as 200 text/html, which the browser reports as a MIME error;
    // a 404 says what happened, to the app's chunk retry and to anyone
    // reading the network log (#1060).
    if (!file && decoded.startsWith("/assets/")) {
      sendText(res, 404, "Not Found");
      return;
    }
    if (!file) {
      servedPath = path.join(rootDir, "index.html");
      file = await loadFile(servedPath);
      if (file) file = (await sharedListShell(req, decoded, file)) ?? file;
    }
    if (!file) {
      sendText(res, 404, "Not Found");
      return;
    }
    sendFile(req, res, file, servedPath);
  };

  const logUpstreamError = (prefix, target, error) => {
    // One line per upstream per ten seconds: a stopped add-on and a page that
    // keeps asking would otherwise fill the 30 MB of logs compose keeps.
    const now = Date.now();
    if (now - (lastErrorLog.get(prefix) ?? 0) < 10_000) return;
    lastErrorLog.set(prefix, now);
    log(`${prefix}: could not reach ${target.origin} (${error.code ?? error.message})`);
  };

  const proxy = (req, res, { prefix, target }) => {
    const outgoing = {};
    const connectionTokens = new Set(
      String(req.headers.connection ?? "")
        .split(",")
        .map((token) => token.trim().toLowerCase())
        .filter(Boolean)
    );
    for (const [name, value] of Object.entries(req.headers)) {
      if (HOP_BY_HOP.has(name) || connectionTokens.has(name) || value === undefined) continue;
      outgoing[name] = value;
    }

    // `Host` goes through unchanged, as Caddy and Nginx Proxy Manager pass it:
    // the API's CSRF check accepts a write whose `Origin` names the host it was
    // sent to, which is what makes this same-origin layout need no
    // FETCH_ALLOWED_ORIGINS entry.
    //
    // X-Forwarded-For is appended to; the API and add-on only believe it from
    // an address in TRUST_PROXY. X-Forwarded-Proto and -Host keep what a proxy
    // in front of this one said, so an https site behind one still gets
    // `Secure` cookies; both services already read those two headers from any
    // client that reaches them directly, so passing them on grants nothing new.
    const remote = (req.socket.remoteAddress ?? "").replace(/^::ffff:/, "");
    const priorFor = req.headers["x-forwarded-for"];
    outgoing["x-forwarded-for"] = priorFor ? `${priorFor}, ${remote}` : remote;
    outgoing["x-forwarded-proto"] ??= req.socket.encrypted ? "https" : "http";
    if (req.headers.host) outgoing["x-forwarded-host"] ??= req.headers.host;

    const transport = target.protocol === "https:" ? https : http;
    const upstreamRequest = transport.request({
      protocol: target.protocol,
      hostname: target.hostname.replace(/^\[|\]$/g, ""),
      port: target.port || undefined,
      method: req.method,
      // The path goes on unchanged, prefix included, as the README's reverse
      // proxy layout forwards it: the services strip /api and /addon
      // themselves (API_PROXY_PATH_PREFIXES, ADDON_PROXY_PATH_PREFIXES).
      path: `${target.pathname.replace(/\/+$/, "")}${req.url}`,
      headers: outgoing,
      agent: agents[target.protocol],
    });

    upstreamRequest.on("response", (upstreamResponse) => {
      const responseTokens = new Set(
        String(upstreamResponse.headers.connection ?? "")
          .split(",")
          .map((token) => token.trim().toLowerCase())
          .filter(Boolean)
      );
      // Raw pairs rather than the parsed object, so repeated headers —
      // several Set-Cookie lines above all — arrive as they were sent.
      const raw = upstreamResponse.rawHeaders;
      const forwarded = [];
      for (let i = 0; i < raw.length; i += 2) {
        const name = raw[i].toLowerCase();
        if (HOP_BY_HOP.has(name) || responseTokens.has(name)) continue;
        forwarded.push(raw[i], raw[i + 1]);
      }
      res.writeHead(upstreamResponse.statusCode ?? 502, upstreamResponse.statusMessage, forwarded);
      upstreamResponse.pipe(res);
      // An upstream that dies mid-body: the status has already gone out, so
      // the browser has to see a cut connection, not a short body that looks
      // complete.
      upstreamResponse.on("error", () => res.destroy());
      upstreamResponse.on("close", () => {
        if (!upstreamResponse.complete) res.destroy();
      });
    });

    upstreamRequest.on("error", (error) => {
      req.unpipe(upstreamRequest);
      if (res.headersSent) {
        // Mid-body: the status is gone, so the honest signal is a cut connection.
        res.destroy();
        return;
      }
      if (res.destroyed) return;
      logUpstreamError(prefix, target, error);
      const body = Buffer.from(
        JSON.stringify({
          error: `The website could not reach the ${prefix === "/addon" ? "add-on" : "API"} service`,
          code: "bad_gateway",
        })
      );
      res.writeHead(502, {
        "Content-Type": "application/json; charset=utf-8",
        "Content-Length": body.length,
        "Cache-Control": "no-store",
        "X-Content-Type-Options": "nosniff",
      });
      res.end(req.method === "HEAD" ? undefined : body);
    });

    // The browser went away (or the request body broke off): stop the upstream
    // work rather than finishing a response nobody will read.
    res.on("close", () => {
      if (!res.writableFinished) upstreamRequest.destroy();
    });
    req.on("error", () => upstreamRequest.destroy());

    req.pipe(upstreamRequest);
  };

  const server = http.createServer((req, res) => {
    const url = req.url ?? "/";
    if (!url.startsWith("/")) {
      sendText(res, 400, "Bad Request");
      return;
    }
    const pathname = url.split(/[?#]/, 1)[0];
    const upstream = upstreams.find(({ prefix }) => underPrefix(pathname, prefix));
    if (upstream) {
      proxy(req, res, upstream);
      return;
    }
    serveStatic(req, res, pathname).catch((error) => {
      log(`static: ${error.stack ?? error}`);
      if (!res.headersSent) sendText(res, 500, "Internal Server Error");
      else res.destroy();
    });
  });

  server.on("close", () => {
    agents["http:"].destroy();
    agents["https:"].destroy();
  });

  return server;
};

const parseArgs = (argv) => {
  const options = { root: "dist", port: 7002, headers: null };
  for (let i = 0; i < argv.length; i += 2) {
    const [flag, value] = [argv[i], argv[i + 1]];
    if (value === undefined) throw new Error(`${flag} needs a value`);
    if (flag === "--root") options.root = value;
    else if (flag === "--port") options.port = Number(value);
    else if (flag === "--headers") options.headers = value;
    else throw new Error(`Unknown option ${flag}`);
  }
  return options;
};

const main = async () => {
  const options = parseArgs(process.argv.slice(2));
  const headers = options.headers ? parseHeaderConfig(await readFile(options.headers, "utf8")) : [];
  const upstreams = [
    {
      prefix: "/api",
      target: parseUpstream(process.env.FETCH_API_UPSTREAM, DEFAULT_API_UPSTREAM, "FETCH_API_UPSTREAM"),
    },
    {
      prefix: "/addon",
      target: parseUpstream(process.env.FETCH_ADDON_UPSTREAM, DEFAULT_ADDON_UPSTREAM, "FETCH_ADDON_UPSTREAM"),
    },
  ];

  const server = createWebServer({ root: options.root, headers, upstreams });
  server.listen(options.port, () => {
    console.log(
      `Serving ${path.resolve(options.root)} on :${options.port}; ` +
        upstreams.map(({ prefix, target }) => `${prefix} → ${target.href.replace(/\/$/, "")}`).join(", ")
    );
  });

  // PID 1 in the container: Node installs no default SIGTERM handler there, so
  // without this `docker compose stop` waits out its ten seconds and kills.
  const shutdown = () => {
    server.close(() => process.exit(0));
    server.closeIdleConnections();
    setTimeout(() => process.exit(0), 5000).unref();
  };
  process.on("SIGTERM", shutdown);
  process.on("SIGINT", shutdown);
};

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  main().catch((error) => {
    console.error(error instanceof Error ? error.message : error);
    process.exit(1);
  });
}
