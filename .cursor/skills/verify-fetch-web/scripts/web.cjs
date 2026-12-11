#!/usr/bin/env node
// web.cjs — drive a fetchctl run's website with Playwright and record proof.
//
//   web.cjs RUN_ID signin                 sign in through /signin as the seeded admin;
//                                         saves the browser session for later commands
//   web.cjs RUN_ID shot PATH NAME         open PATH (e.g. /lists) signed in; save
//                                         NAME.aria.txt + NAME.png to the evidence dir
//   web.cjs RUN_ID run JOURNEY.cjs [--fresh]
//                                         run a journey module (see journeys/); --fresh
//                                         starts signed out with an empty browser
//
// A journey module exports `async ({ page, env, proof, api, step, expect }) => {}`:
//   proof(name, page?)  ARIA snapshot of <body> + full-page screenshot (of `page`, default
//                       the journey's page), saved as NN-name.* and logged in journal.md
//   step(text)          append a line to journal.md (what the user did)
//   api(method, path, body?, token?)  JSON call straight to this run's API with
//                       API_TOKEN (or `token`) — for reading side effects, not for driving
//   expect              Playwright's expect, for assertions that wait
//   outDir              this invocation's evidence directory, for files a journey keeps
// Console errors and failed requests are written to <evidence>/console.log.
const fs = require("fs");
const path = require("path");

let playwright;
try { playwright = require("playwright"); } catch {
  try { playwright = require("@playwright/test"); } catch {
    console.error("web.cjs: cannot require('playwright'). Install it globally (npm i -g playwright && npx playwright install chromium) or set NODE_PATH.");
    process.exit(2);
  }
}
const { chromium } = playwright;
const { expect } = (() => { try { return require("@playwright/test"); } catch { return require("playwright/test"); } })();

const [, , runId, cmd, ...args] = process.argv;
if (!runId || !cmd) { console.error(fs.readFileSync(__filename, "utf8").split("\n").slice(1, 19).join("\n")); process.exit(2); }

const root = process.env.FETCH_VERIFY_ROOT || "/tmp/fetch-verify";
const envFile = path.join(root, runId, "run.env");
if (!fs.existsSync(envFile)) { console.error(`web.cjs: no run ${runId} (${envFile})`); process.exit(2); }
const env = Object.fromEntries(fs.readFileSync(envFile, "utf8").split("\n").filter(Boolean).map((l) => [l.slice(0, l.indexOf("=")), l.slice(l.indexOf("=") + 1)]));
const statePath = path.join(env.RUN_DIR, "browser-state.json");
const journeyName = cmd === "run" ? path.basename(args[0] || "journey", ".cjs") : cmd;
// One directory per invocation, so a re-run never overwrites earlier proof.
let outDir = path.join(env.EVIDENCE_DIR, journeyName);
for (let i = 2; fs.existsSync(outDir); i++) outDir = path.join(env.EVIDENCE_DIR, `${journeyName}-${i}`);
fs.mkdirSync(outDir, { recursive: true });
const journal = path.join(outDir, "journal.md");
const log = (line) => { fs.appendFileSync(journal, line + "\n"); console.log(line); };

async function api(method, p, body, token = env.API_TOKEN) {
  const res = await fetch(env.API_URL + p, {
    method,
    headers: { authorization: `Bearer ${token}`, ...(body ? { "content-type": "application/json" } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  let json; try { json = JSON.parse(text); } catch { json = text; }
  return { status: res.status, body: json };
}
// api() that throws unless the answer is 2xx: for preconditions, readbacks and
// cleanup, where a 429 or 500 must not pass as "nothing there" or "done".
async function must(method, p, body, token) {
  const r = await api(method, p, body, token);
  if (r.status < 200 || r.status >= 300) throw new Error(`${method} ${p.replace(/\/[0-9a-f-]{20,}/gi, "/<id>")} → HTTP ${r.status} ${JSON.stringify(r.body).slice(0, 200)}`);
  return r;
}

async function withPage(fresh, fn) {
  const browser = await chromium.launch();
  const ctx = await browser.newContext({
    baseURL: env.BASE_URL,
    viewport: { width: 1280, height: 860 },
    deviceScaleFactor: Number(process.env.FETCH_VERIFY_DSF || 1),
    ...(!fresh && fs.existsSync(statePath) ? { storageState: statePath } : {}),
  });
  const page = await ctx.newPage();
  const consoleLog = path.join(outDir, "console.log");
  page.on("console", (m) => { if (m.type() === "error" || m.type() === "warning") fs.appendFileSync(consoleLog, `[${m.type()}] ${m.text()}\n`); });
  // ERR_ABORTED is the app cancelling a stale request or the page closing: not a failure.
  page.on("requestfailed", (r) => { const e = r.failure()?.errorText; if (e !== "net::ERR_ABORTED") fs.appendFileSync(consoleLog, `[requestfailed] ${r.method()} ${r.url()} ${e}\n`); });
  page.on("response", (r) => { if (r.status() >= 500) fs.appendFileSync(consoleLog, `[http ${r.status()}] ${r.request().method()} ${r.url()}\n`); });
  let n = 0;
  const proof = async (name, target = page) => {
    const base = path.join(outDir, `${String(++n).padStart(2, "0")}-${name}`);
    fs.writeFileSync(`${base}.aria.txt`, `# ${target.url()}\n` + (await target.locator("body").ariaSnapshot()));
    await target.screenshot({ path: `${base}.png`, fullPage: true });
    log(`- proof \`${path.basename(base)}\` at ${target.url()}`);
  };
  const step = (text) => log(`- ${text}`);
  // Cleanup: tidy(label, fn) runs one cleanup operation and records a failure
  // instead of throwing, so the other operations still run and the journey's
  // own error (if any) is the one reported. Any failure fails the run.
  const leftovers = [];
  const tidy = async (label, fn) => {
    try { const said = await fn(); step(`cleanup: ${label}${said ? ` — ${said}` : ""}`); }
    catch (e) { leftovers.push(label); step(`cleanup FAILED: ${label} — ${String(e.message || e).split("\n")[0]}`); }
  };
  log(`\n## ${journeyName} — run ${env.RUN_ID}, checkout ${env.GIT_SHA}, ${new Date().toISOString()}`);
  try {
    await fn({ page, ctx, env, proof, api, must, tidy, step, expect, outDir });
    if (leftovers.length) throw new Error(`cleanup incomplete: ${leftovers.join("; ")}`);
    // Only `signin` writes the saved session; journeys never replace it.
    if (cmd === "signin") await ctx.storageState({ path: statePath });
    log(`- RESULT: PASS`);
  } catch (e) {
    try { await proof("failure"); } catch {}
    log(`- RESULT: FAIL — ${String(e.message || e).split("\n")[0]}${leftovers.length && !/^cleanup incomplete/.test(e.message) ? ` (and cleanup incomplete: ${leftovers.join("; ")})` : ""}`);
    process.exitCode = 1;
  } finally {
    await browser.close();
  }
}

async function signin({ page, env, proof, step, expect }) {
  step(`open ${env.BASE_URL}/signin signed out`);
  await page.goto("/signin");
  await page.getByRole("textbox", { name: "Username" }).fill(env.ADMIN_USER);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(env.ADMIN_PASS);
  step(`fill Username=${env.ADMIN_USER}, Password; click "Sign in"`);
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  // A fresh install has one profile, "Default"; the picker asks which one is watching.
  const picker = page.getByRole("heading", { level: 1, name: "Who's watching?" });
  await expect(picker.or(page.getByRole("navigation", { name: "Primary" }))).toBeVisible({ timeout: 15000 });
  if (await picker.isVisible()) {
    step(`profile picker: click "${process.env.FETCH_VERIFY_PROFILE || "Default"}"`);
    await page.getByRole("button", { name: process.env.FETCH_VERIFY_PROFILE || "Default", exact: true }).click();
  }
  await expect(page.getByRole("navigation", { name: "Primary" })).toBeVisible({ timeout: 15000 });
  await expect(page.getByRole("heading", { level: 1, name: "Shelf" })).toBeVisible();
  await proof("signed-in-shelf");
}

(async () => {
  if (cmd === "signin") return withPage(true, signin);
  if (cmd === "shot") {
    const [p, name] = args;
    if (!p || !name) throw new Error("usage: shot PATH NAME");
    return withPage(false, async ({ page, proof }) => { await page.goto(p, { waitUntil: "networkidle" }); await proof(name); });
  }
  if (cmd === "run") {
    const file = path.resolve(args[0] || "");
    if (!fs.existsSync(file)) throw new Error(`no journey ${file}`);
    const journey = require(file);
    return withPage(args.includes("--fresh"), journey);
  }
  throw new Error(`unknown command ${cmd}`);
})()
  // Exit once the run is over, even if a journey left a stand-in server open
  // (one that throws before its own cleanup would otherwise hang here).
  // Exit after stdout drains, so a piped reader still gets the RESULT line.
  .then(() => process.stdout.write("", () => process.exit(process.exitCode ?? 0)))
  .catch((e) => { console.error(e); process.stdout.write("", () => process.exit(1)); });
