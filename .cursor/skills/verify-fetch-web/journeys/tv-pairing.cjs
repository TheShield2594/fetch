// TV pairing (/pair and TV › "Your TVs"), with a stand-in TV: the journey speaks
// the TV's side of the API itself (POST /devices/pair/start → a code and a poll
// secret; GET /devices/pair/poll until approved → the TV's own token; PUT
// /devices/me/report after a sync). The admin is driven in the browser: a
// wrong code, the TV's code typed on /pair with a name, the TV in "Your TVs"
// before and after its first sync, Rename, Revoke, a second TV signed in from
// the TV page's own form, and "Sign out all devices". Each sign-out is checked
// with the TV's token (401), and Recent activity is checked for "TV signed in".
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin, for the API token).
const SUFFIX = Date.now().toString(36).slice(-4);
const TV1 = `Bedroom ${SUFFIX}`;
const TV1B = `Den ${SUFFIX}`;
const TV2 = `Kitchen ${SUFFIX}`;
const TV3 = `Attic ${SUFFIX}`;

module.exports = async ({ page, env, tidy, proof, step, expect }) => {
  const j = async (m, p, b, h = {}) => {
    // No content-type without a body: Fastify answers 400 to an empty JSON body.
    const r = await fetch(env.API_URL + p, { method: m, headers: { ...(b ? { "content-type": "application/json" } : {}), ...h }, body: b ? JSON.stringify(b) : undefined });
    const t = await r.text();
    let v; try { v = JSON.parse(t); } catch { v = t; }
    return { status: r.status, body: v };
  };
  const ADMIN = { authorization: `Bearer ${env.API_TOKEN}` };
  // A failed read must not look like "no devices" (and let cleanup delete others').
  const devices = async () => {
    const r = await j("GET", "/devices", null, ADMIN);
    if (r.status !== 200 || !Array.isArray(r.body?.devices)) throw new Error(`GET /devices → HTTP ${r.status} ${JSON.stringify(r.body).slice(0, 120)}`);
    return r.body.devices;
  };
  // The TV: a code on screen, then poll with its secret until approved.
  const tvStart = async (name) => {
    const s = await j("POST", "/devices/pair/start", { name });
    if (s.status !== 201) throw new Error(`TV: pair/start → HTTP ${s.status} ${JSON.stringify(s.body)}`);
    return s.body;
  };
  const tvPoll = async (secret) => j("GET", "/devices/pair/poll", null, { "x-pairing-secret": secret });
  // After a browser confirm (an async request the click doesn't wait for):
  // poll until approved, accepting "pending" for a while.
  const tvPollApproved = async (secret) => {
    let pv;
    for (let i = 0; i < 20; i++) {
      pv = await tvPoll(secret);
      if (pv.body?.status !== "pending") break;
      await new Promise((ok) => setTimeout(ok, 500));
    }
    return pv;
  };
  const tvMe = async (token) => (await j("GET", "/devices/me", null, { authorization: `Bearer ${token}` })).status;
  // A pairing code shows only on the TV: blank it in a textbox before a proof.
  const mask = () => page.evaluate(() => document.querySelectorAll("input").forEach((el) => { if (/^[A-Z0-9]{4}(-?[A-Z0-9]{1,4}){0,2}$/i.test(el.value.trim()) && el.value.trim().length >= 4) el.value = "[masked]"; }));
  const shot = async (name) => { await mask(); await proof(name); };

  if ((await devices()).length) throw new Error(`precondition: a device is already signed in (${(await devices()).map((d) => d.name).join(", ")}); this journey needs none`);
  const tokens = [];

  try {
    // 1. /pair: a wrong code, then the TV's code.
    const t1 = await tvStart("Android TV");
    const pending = await tvPoll(t1.pollSecret);
    step(`TV "Android TV": POST /devices/pair/start → HTTP 201, an 8-character code (masked) and a poll secret; poll → HTTP ${pending.status} ${pending.body.status}`);
    if (pending.status !== 202 || pending.body.status !== "pending") throw new Error("the new pairing should be pending");

    await page.goto("/pair");
    await expect(page.getByRole("heading", { name: "Sign in a TV" })).toBeVisible();
    const codeBox = page.getByRole("textbox", { name: "Code on the device" });
    await codeBox.fill("ZZZZ");
    await proof("pair-short-code");
    await page.getByRole("button", { name: "Sign in device" }).click();
    await expect(page.getByRole("alert")).toHaveText(/The code has 12 characters \(8 on some devices\); this has 4\./);
    await proof("pair-short-code-refused");
    step(`/pair: a 4-character code → "The code has 12 characters (8 on some devices); this has 4."`);
    await codeBox.fill("ZZZZZZZZ");
    await page.getByRole("button", { name: "Sign in device" }).click();
    await expect(page.getByRole("alert")).toHaveText("Type your password.");
    step('/pair: without the password → "Type your password."');
    await page.getByLabel("Your password", { exact: true }).fill(env.ADMIN_PASS);
    await expect(codeBox).toHaveValue("ZZZZ-ZZZZ");
    await page.getByRole("button", { name: "Sign in device" }).click();
    const wrong = page.getByRole("alert");
    await expect(wrong).toBeVisible();
    const wrongText = (await wrong.innerText()).trim();
    step(`/pair: a code no TV is showing ("ZZZZZZZZ", shown as ZZZZ-ZZZZ) → "${wrongText}"`);
    // Not this server's code, so it is tried through the pairing hub; opened at a
    // loopback address, the website says the TV couldn't reach it.
    if (!/wrong or has expired|opened at localhost/.test(wrongText)) throw new Error(`unexpected answer to a wrong code: ${wrongText}`);
    if ((await tvPoll(t1.pollSecret)).body.status !== "pending") throw new Error("the wrong code changed the TV's pairing");
    await shot("pair-wrong-code");

    // Typed the way a person might: lower case, no dash.
    await codeBox.fill(t1.code.replace("-", "").toLowerCase());
    if ((await codeBox.inputValue()) !== t1.code) throw new Error("the code box didn't upper-case the code and put the dash back");
    await page.getByRole("textbox", { name: "Name (optional)" }).fill(TV1);
    await page.getByLabel("Your password", { exact: true }).fill("not-the-password");
    await page.getByRole("button", { name: "Sign in device" }).click();
    await expect(page.getByRole("alert")).toHaveText("That password is incorrect.");
    if ((await tvPoll(t1.pollSecret)).body.status !== "pending") throw new Error("a wrong password changed the TV's pairing");
    step('/pair: the TV\'s code with a wrong password → "That password is incorrect."; the TV still waits');
    await page.getByLabel("Your password", { exact: true }).fill(env.ADMIN_PASS);
    await shot("pair-filled");
    await page.getByRole("button", { name: "Sign in device" }).click();
    await expect(page.getByRole("status").filter({ hasText: `${TV1} is signed in.` })).toBeVisible();
    await expect(page.getByRole("link", { name: "Go to TV" })).toBeVisible();
    step(`/pair: the TV's code typed in lower case without the dash (the box shows it as XXXX-XXXX), name "${TV1}" → "Sign in device" → "${TV1} is signed in." with links "Set it up step by step" and "Go to TV"`);
    await shot("pair-signed-in");

    const ok1 = await tvPoll(t1.pollSecret);
    if (ok1.body.status !== "approved" || ok1.body.device?.name !== TV1) throw new Error(`TV poll: ${ok1.status} ${ok1.body.status} ${ok1.body.device?.name}`);
    tokens.push(ok1.body.token);
    step(`TV: poll → status "approved", its own token, device name "${ok1.body.device.name}" (the website's name over the TV's "Android TV"); GET /devices/me with it → HTTP ${await tvMe(ok1.body.token)}`);
    const again = await tvPoll(t1.pollSecret);
    step(`TV: a second poll with the same secret → HTTP ${again.status} (${again.body.status}): the token is handed out once`);
    if (again.status !== 404) throw new Error("the poll secret worked twice");

    // 2. TV › Your TVs: before and after the first sync.
    await page.getByRole("link", { name: "Go to TV" }).click();
    const yours = page.getByRole("region", { name: "Your TVs" });
    const list = yours.getByRole("list", { name: "Signed-in devices" });
    const row = (name) => list.getByRole("listitem").filter({ has: page.getByText(name, { exact: true }) });
    await expect(row(TV1)).toBeVisible();
    await expect(row(TV1)).toContainText(/Hasn't synced yet|Waiting for it to check in|syncing/);
    step(`TV page › "Your TVs": "${TV1}" — "${(await row(TV1).innerText()).replace(/\s+/g, " ").trim()}"`);
    await proof("tv-before-sync");

    const rep = await j("PUT", "/devices/me/report", { ok: true, appVersion: "9.9.9", flavor: "sideload" }, { authorization: `Bearer ${ok1.body.token}` });
    step(`TV: PUT /devices/me/report {ok: true, appVersion 9.9.9} → HTTP ${rep.status}`);
    if (rep.status >= 300) throw new Error("the TV's sync report was refused");
    await page.reload();
    await expect(row(TV1)).toContainText(/Seen and synced|Synced/, { timeout: 20000 });
    await expect(row(TV1)).toContainText("v9.9.9");
    step(`after the report: "${(await row(TV1).innerText()).replace(/\s+/g, " ").trim()}"`);
    await proof("tv-synced");

    // 3. Rename.
    await row(TV1).getByRole("button", { name: `Rename ${TV1}` }).click();
    await page.getByRole("textbox", { name: `New name for ${TV1}` }).fill(TV1B);
    await page.getByRole("button", { name: "Save name" }).click();
    await expect(row(TV1B)).toBeVisible();
    const named = (await devices()).map((d) => d.name);
    step(`"Rename ${TV1}" → "${TV1B}" → "Save name": the row and GET /devices say ${JSON.stringify(named)}`);
    if (!named.includes(TV1B)) throw new Error("the rename didn't reach the API");

    // 4. Revoke.
    await row(TV1B).getByRole("button", { name: `Revoke ${TV1B}` }).click();
    const confirm1 = page.getByRole("group", { name: `Sign out ${TV1B}?` }).or(page.getByRole("alertdialog", { name: `Sign out ${TV1B}?` }));
    await expect(confirm1).toBeVisible();
    await proof("revoke-confirm");
    await confirm1.getByRole("button", { name: "Sign out", exact: true }).click();
    await expect(row(TV1B)).toHaveCount(0);
    await expect(page.getByText("No TV or computer is signed in yet")).toBeVisible();
    const after1 = await tvMe(ok1.body.token);
    step(`"Revoke ${TV1B}" → confirm "Sign out ${TV1B}?" → "Sign out": the row is gone, the empty state "No TV or computer is signed in yet" shows, and the TV's token → HTTP ${after1}`);
    if (after1 !== 401) throw new Error("the revoked TV's token still works");
    await proof("revoked");

    // 5. Two TVs: one from the TV page's own form, one through the API; then sign out all.
    const t2 = await tvStart("Kitchen box");
    await yours.getByRole("textbox", { name: "Code on the device" }).fill(t2.code);
    await yours.getByRole("textbox", { name: "Name (optional)" }).fill(TV2);
    await yours.getByLabel("Your password", { exact: true }).fill(env.ADMIN_PASS);
    await yours.getByRole("button", { name: "Sign in device" }).click();
    const ok2 = await tvPollApproved(t2.pollSecret);
    if (ok2.body.status !== "approved") throw new Error(`second TV poll: ${ok2.body.status}`);
    tokens.push(ok2.body.token);
    await expect(row(TV2)).toBeVisible({ timeout: 20000 });
    step(`TV page's own form (the empty state): a second TV's code, name "${TV2}" → "Sign in device"; the TV's poll → approved; the row appears`);
    const t3 = await tvStart(TV3);
    const cf3 = await j("POST", "/devices/pair/confirm", { code: t3.code }, ADMIN);
    const ok3 = await tvPoll(t3.pollSecret);
    tokens.push(ok3.body.token);
    await page.reload();
    await expect(row(TV3)).toBeVisible();
    step(`a third TV "${TV3}" confirmed through POST /devices/pair/confirm (HTTP ${cf3.status}); after a reload "Your TVs" lists ${await list.getByRole("listitem").count()}`);
    await expect(yours.getByText("Sign in another TV or computer")).toBeVisible();
    await yours.getByRole("button", { name: "Sign out all devices" }).click();
    const confirmAll = page.getByRole("group", { name: "Sign out all devices?" }).or(page.getByRole("alertdialog", { name: "Sign out all devices?" }));
    await expect(confirmAll).toContainText("Sign out all 2 TVs and computers?");
    await proof("sign-out-all-confirm");
    await confirmAll.getByRole("button", { name: "Sign out all devices" }).click();
    await expect(page.getByText("No TV or computer is signed in yet")).toBeVisible();
    const s2 = await tvMe(ok2.body.token);
    const s3 = await tvMe(ok3.body.token);
    const left = await devices();
    step(`"Sign out all devices" → confirm "Sign out all 2 TVs and computers? …" → "Sign out all devices": the empty state again; the two TVs' tokens → HTTP ${s2}, ${s3}; GET /devices → ${left.length}`);
    if (s2 !== 401 || s3 !== 401 || left.length) throw new Error("Sign out all devices left a TV signed in");
    await proof("signed-out-all");

    // 6. Recent activity.
    await page.goto("/settings?section=account");
    const activity = page.getByRole("list", { name: "Recent activity" }).getByRole("listitem");
    await expect(activity.first()).toBeVisible();
    const lines = (await activity.allInnerTexts()).map((t) => t.replace(/\s+/g, " ").trim());
    const paired = lines.filter((l) => l.startsWith("TV signed in"));
    step(`Settings › Account › "Recent activity": ${JSON.stringify(paired.slice(0, 3))}`);
    for (const n of [TV1, TV2, TV3]) if (!paired.some((l) => l.includes(n))) throw new Error(`no "TV signed in · ${n}" in Recent activity`);
    await proof("recent-activity");
  } catch (e) {
    // The run's own failure proof is of this page: blank any code first.
    await mask().catch(() => {});
    throw e;
  } finally {
    // Only this run's TVs (the precondition saw none before).
    await tidy("sign out this run's TVs", async () => {
      const mine = (await devices()).filter((d) => d.name.endsWith(` ${SUFFIX}`));
      for (const d of mine) {
        const r = await j("DELETE", `/devices/${d.id}`, null, ADMIN);
        if (r.status >= 300 && r.status !== 404) throw new Error(`DELETE /devices/<id> → HTTP ${r.status}`);
      }
      return `${mine.length} removed`;
    });
  }
};
