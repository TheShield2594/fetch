// Settings › Notifications: a profile's channels for episode alerts (ntfy,
// Gotify, Discord, Webhook, Apprise). Every channel is "a single POST to
// something you already run", so a stand-in HTTP server on loopback plays it.
// As the admin (whose server-side requests may reach private and loopback
// addresses): add a Webhook with a bearer token and an ntfy topic, send each a
// test (the stand-in records what arrived), a test that fails (the stand-in
// answers 500), Disable, "Also send server alerts here", Remove. Then a member,
// whose requests may reach only public addresses, adds the same loopback
// webhook: the test is refused, and nothing reaches the stand-in.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
const http = require("http");

const SUFFIX = Date.now().toString(36).slice(-5);
const MEMBER = `notify_${SUFFIX}`;
const PASS = "notify-pass-123";
// A made-up token for the stand-in to check; never printed.
const TOKEN = `tok-${SUFFIX}-verify`;

module.exports = async ({ page, ctx, env, api, must, tidy, proof, step, expect }) => {
  const got = [];
  const server = http.createServer((req, res) => {
    let body = "";
    req.on("data", (c) => (body += c));
    req.on("end", () => {
      got.push({ method: req.method, path: req.url, auth: req.headers.authorization ?? null, type: req.headers["content-type"] ?? null, title: req.headers.title ?? req.headers["x-title"] ?? null, body });
      const fail = req.url.startsWith("/fail");
      res.writeHead(fail ? 500 : 200, { "content-type": "application/json" });
      res.end(fail ? '{"error":"stand-in says no"}' : "{}");
    });
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const BASE = `http://127.0.0.1:${server.address().port}`;
  const channels = async () => {
    const c = (await must("GET", "/notifications/channels")).body?.channels;
    if (!Array.isArray(c)) throw new Error("GET /notifications/channels has no channels list");
    return c;
  };
  if ((await channels()).length) throw new Error("precondition: Default already has notification channels");
  const brief = (g) => ({ method: g.method, path: g.path, auth: g.auth === `Bearer ${TOKEN}` ? "Bearer <the token>" : g.auth, type: g.type, title: g.title, body: g.body.slice(0, 160) });
  // The token box is a secret: blank it before a proof.
  const shot = async (p, name) => {
    await p.evaluate((t) => document.querySelectorAll("input").forEach((el) => { if (el.value === t) el.value = "[masked]"; }), TOKEN);
    await proof(name, p);
  };

  const open = async (p) => {
    await p.goto("/settings?section=notifications");
    const r = p.getByRole("region", { name: "Notifications" });
    await expect(r.getByRole("heading", { name: "Notifications" })).toBeVisible();
    return r;
  };
  const add = async (r, kind, url, token, name) => {
    await r.getByRole("combobox", { name: "Channel" }).selectOption({ label: kind });
    const urlLabel = { Webhook: "URL", ntfy: "Topic URL", Gotify: "Server URL" }[kind];
    await r.getByRole("textbox", { name: urlLabel, exact: true }).fill(url);
    if (token) await r.getByRole("textbox", { name: kind === "Webhook" ? "Bearer token (optional)" : kind === "Gotify" ? "Application token" : "Access token (optional)" }).fill(token);
    await r.getByRole("textbox", { name: "Name (optional)" }).fill(name);
    await r.getByRole("button", { name: "Add channel" }).click();
    await expect(r.getByRole("button", { name: `Send a test notification to ${name}` })).toBeVisible({ timeout: 15000 });
  };
  const test = async (r, name) => {
    const before = got.length;
    await r.getByRole("button", { name: `Send a test notification to ${name}` }).click();
    // `has` takes a locator from the page, matched inside each item.
    const item = r.getByRole("listitem").filter({ has: r.page().getByRole("button", { name: `Remove ${name}`, exact: true }) });
    const status = item.getByRole("status").filter({ hasNotText: "Sending…" });
    await expect(status).toBeVisible({ timeout: 20000 });
    return { said: (await status.innerText()).trim(), arrived: got.slice(before) };
  };

  let memberMade = false;
  let mctx = null;
  try {
    // 1. The admin: a webhook with a token.
    const r = await open(page);
    await expect(r.getByText("No channels yet.")).toBeVisible();
    await proof("no-channels");
    await add(r, "Webhook", `${BASE}/hook`, TOKEN, "Home hook");
    const hook = (await channels()).find((c) => c.name === "Home hook");
    step(`Settings › Notifications: Channel "Webhook", URL ${BASE}/hook (the stand-in), "Bearer token (optional)" (made up, masked), Name "Home hook" → "Add channel": listed; API ${JSON.stringify({ kind: hook?.kind ?? hook?.type, enabled: hook?.enabled, url: hook?.url })}`);
    const t1 = await test(r, "Home hook");
    step(`"Send a test notification to Home hook" → "${t1.said}"; the stand-in got ${JSON.stringify(t1.arrived.map(brief))}`);
    if (t1.said !== "Sent — check the device." || t1.arrived.length !== 1 || t1.arrived[0].auth !== `Bearer ${TOKEN}`) throw new Error("the webhook test didn't arrive with its token");
    await shot(page, "webhook-tested");

    // 2. ntfy.
    await add(r, "ntfy", `${BASE}/fetch-alerts`, null, "Phone");
    const t2 = await test(r, "Phone");
    step(`Channel "ntfy", "Topic URL" ${BASE}/fetch-alerts, Name "Phone" → test → "${t2.said}"; the stand-in got ${JSON.stringify(t2.arrived.map(brief))}`);
    if (t2.arrived.length !== 1 || t2.arrived[0].path !== "/fetch-alerts") throw new Error("the ntfy test didn't arrive at the topic");

    // 3. A test that fails.
    await add(r, "Webhook", `${BASE}/fail`, null, "Broken hook");
    const t3 = await test(r, "Broken hook");
    step(`a Webhook at ${BASE}/fail (the stand-in answers 500), Name "Broken hook" → test → "${t3.said}" (it arrived: ${t3.arrived.length})`);
    if (!t3.said.startsWith("Reached it, but it did not accept the request") || t3.arrived.length !== 1 || t3.arrived[0].path !== "/fail") throw new Error("the failing test didn't reach /fail once, or wasn't reported as refused");
    await shot(page, "failed-test");

    // 4. Disable, server alerts, Remove.
    await r.getByRole("button", { name: "Disable Home hook" }).click();
    await expect(r.getByRole("button", { name: "Enable Home hook" })).toBeVisible();
    const hookItem = r.getByRole("listitem").filter({ has: page.getByRole("button", { name: "Remove Home hook", exact: true }) });
    // Ticks once the server answers, so click and wait rather than check().
    await hookItem.getByRole("checkbox", { name: /Also send server alerts here/ }).click();
    await expect(hookItem.getByRole("checkbox", { name: /Also send server alerts here/ })).toBeChecked({ timeout: 15000 });
    const h2 = (await channels()).find((c) => c.name === "Home hook");
    step(`"Disable Home hook" → the button becomes "Enable Home hook"; "Also send server alerts here: …" ticked; API enabled ${h2?.enabled}, adminAlerts ${h2?.adminAlerts}`);
    if (h2?.enabled !== false || h2?.adminAlerts !== true) throw new Error("Disable or server alerts didn't reach the API");
    await r.getByRole("button", { name: "Remove Broken hook", exact: true }).click();
    const confirm = r.getByRole("group", { name: "Remove Broken hook?" }).or(r.getByRole("alertdialog", { name: "Remove Broken hook?" }));
    await confirm.getByRole("button", { name: "Remove channel" }).click();
    await expect(r.getByRole("button", { name: "Remove Broken hook", exact: true })).toHaveCount(0);
    const names = (await channels()).map((c) => c.name);
    step(`"Remove Broken hook" → confirm "Remove Broken hook?" → "Remove channel": API channels ${JSON.stringify(names)}`);
    if (names.includes("Broken hook")) throw new Error("Remove didn't reach the API");
    await shot(page, "admin-channels");

    // 5. A member may not reach loopback.
    const inv = await api("POST", "/auth/invites", { expiresInDays: 1 });
    const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inv.body.invite?.code, username: MEMBER, password: PASS }) });
    memberMade = reg.status < 300;
    if (!memberMade) throw new Error(`precondition: member register HTTP ${reg.status}`);
    mctx = await ctx.browser().newContext({ baseURL: env.BASE_URL, viewport: { width: 1280, height: 860 } });
    const m = await mctx.newPage();
    await m.goto("/signin");
    await m.getByRole("textbox", { name: "Username" }).fill(MEMBER);
    await m.getByRole("textbox", { name: "Password", exact: true }).fill(PASS);
    await m.getByRole("button", { name: "Sign in", exact: true }).click();
    const shell = m.getByRole("navigation", { name: "Primary" });
    for (let i = 0; i < 6 && !(await shell.isVisible()); i++) {
      const next = m.getByRole("button", { name: /^(Continue|Skip for now|Go on without artwork|Skip, I.ll do it later|Open my shelf|Finish later)$/ });
      const pick = m.getByRole("button", { name: MEMBER, exact: true });
      await expect(shell.or(next.first()).or(pick)).toBeVisible({ timeout: 15000 });
      if (await shell.isVisible()) break;
      await ((await pick.isVisible()) ? pick : next.first()).click();
    }
    const mr = await open(m);
    const before = got.length;
    let refusedAt = "add";
    await mr.getByRole("combobox", { name: "Channel" }).selectOption({ label: "Webhook" });
    await mr.getByRole("textbox", { name: "URL", exact: true }).fill(`${BASE}/member`);
    await mr.getByRole("textbox", { name: "Name (optional)" }).fill("Member hook");
    await proof("member-form", m);
    await mr.getByRole("button", { name: "Add channel" }).click();
    const testBtn = mr.getByRole("button", { name: "Send a test notification to Member hook" });
    const addErr = mr.getByRole("alert");
    await expect(testBtn.or(addErr).first()).toBeVisible({ timeout: 15000 });
    let said;
    if (await testBtn.isVisible()) {
      refusedAt = "test";
      said = (await test(mr, "Member hook")).said;
    } else said = (await addErr.innerText()).trim();
    await m.waitForTimeout(1000);
    step(`member "${MEMBER}" (fresh browser): Webhook ${BASE}/member → refused at ${refusedAt}: "${said}"; requests that reached the stand-in: ${got.length - before}`);
    if (got.length !== before) throw new Error("a member's channel reached a loopback address");
    // Refused for the right reason, not some other error.
    if (!/public address/i.test(said)) throw new Error(`the member was refused, but not for the address: "${said}"`);
    await proof("member-refused", m);
  } catch (e) {
    // The run's own failure proof is of this page: blank the secret first.
    await page.evaluate((k) => document.querySelectorAll("input,textarea").forEach((el) => { if (el.value.includes(k)) el.value = "[masked]"; }), TOKEN).catch(() => {});
    throw e;
  } finally {
    server.close();
    if (mctx) await mctx.close();
    let memberGone = !memberMade;
    if (memberMade) await tidy(`delete member ${MEMBER}`, async () => {
      const accs = (await must("GET", "/auth/accounts")).body?.accounts;
      if (!Array.isArray(accs)) throw new Error("GET /auth/accounts has no accounts list");
      const acc = accs.find((a) => a.username === MEMBER);
      if (acc) await must("DELETE", `/auth/accounts/${acc.id}`);
      memberGone = true;
      return acc ? "deleted" : "already gone";
    });
    // Only after the member's account is gone: while a second account's profile
    // exists, the API token's profile routes answer 400 "x-profile-id header is required".
    if (memberGone) await tidy("delete Default's channels", async () => {
      const left = await channels();
      for (const c of left) await must("DELETE", `/notifications/channels/${c.id}`);
      if ((await channels()).length) throw new Error("channels still listed");
      return `${left.length} deleted`;
    });
    else await tidy("delete Default's channels", async () => { throw new Error("skipped: the member account is still there"); });
  }
};
