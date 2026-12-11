// Settings › Account, the rest of it (password and 2FA are account-security.cjs):
// change username, "Where you're signed in" (sign one browser out, then
// everywhere else), "Recent activity", and "Delete account". Driven on a member
// (the admin's own account can't be deleted while it runs the server, which the
// journey checks on the admin's page). Two browsers, A and B, signed in as the
// member. Passwords are masked in proof.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
const SUFFIX = Date.now().toString(36).slice(-5);
const MEMBER = `member_${SUFFIX}`;
const RENAMED = `renamed_${SUFFIX}`;
const PASS = "member-pass-123";

module.exports = async ({ page, ctx, env, proof, api, must, tidy, step, expect }) => {
  const browser = ctx.browser();
  const shell = (p) => p.getByRole("navigation", { name: "Primary" });
  const mask = (p) => p.evaluate(() => document.querySelectorAll('input[type="password"]').forEach((el) => { el.value = el.value ? "[masked]" : ""; }));
  const signIn = async (p, username, password = PASS) => {
    await p.goto("/signin");
    await p.getByRole("textbox", { name: "Username" }).fill(username);
    await p.getByRole("textbox", { name: "Password", exact: true }).fill(password);
    await p.getByRole("button", { name: "Sign in", exact: true }).click();
  };
  const onboard = async (p) => {
    for (let i = 0; i < 6 && !(await shell(p).isVisible()); i++) {
      const next = p.getByRole("button", { name: /^(Continue|Skip for now|Go on without artwork|Skip, I.ll do it later|Open my shelf|Finish later)$/ });
      const pick = p.getByRole("button", { name: new RegExp(`^(${MEMBER}|${RENAMED})$`) });
      await expect(shell(p).or(next.first()).or(pick)).toBeVisible({ timeout: 15000 });
      if (await shell(p).isVisible()) break;
      await ((await pick.isVisible()) ? pick : next.first()).click();
    }
    await expect(shell(p)).toBeVisible();
  };
  const fresh = async () => { const c = await browser.newContext({ baseURL: env.BASE_URL, viewport: { width: 1280, height: 860 } }); opened.push(c); return c.newPage(); };
  // A signed-out browser gets the sign-in form in place: the URL doesn't change.
  const signedOut = async (p) => {
    await p.goto("/settings?section=account");
    await expect(p.getByRole("heading", { name: "Sign in" })).toBeVisible({ timeout: 15000 });
    await expect(shell(p)).toHaveCount(0);
  };
  const opened = [];
  // must(): a 429 or 500 must not read as "no such account".
  const accountId = async (name) => {
    const r = await must("GET", "/auth/accounts");
    if (!Array.isArray(r.body?.accounts)) throw new Error("GET /auth/accounts has no accounts list");
    return r.body.accounts.find((x) => x.username === name)?.id;
  };

  // The admin's own Delete account section.
  step("admin /settings?section=account: \"Delete account\" says the admin's account can't be deleted");
  await page.goto("/settings?section=account");
  await expect(page.getByRole("region", { name: "Delete account" })).toContainText("You are the admin, so this account can't be deleted while it runs the server.");

  const inv = await api("POST", "/auth/invites", { expiresInDays: 1 });
  const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inv.body.invite?.code, username: MEMBER, password: PASS }) });
  if (inv.status !== 201 || reg.status >= 300) throw new Error(`precondition member: invite ${inv.status}, register ${reg.status}`);
  const memberId = await accountId(MEMBER);
  if (!memberId) throw new Error("precondition member: registered but not listed");
  step(`precondition: member "${MEMBER}" via API (invite + register)`);
  let deleted = false;

  try {
    step("member signs in in browsers A and B");
    const a = await fresh();
    const b = await fresh();
    for (const p of [a, b]) { await signIn(p, MEMBER); await onboard(p); }
    await a.goto("/settings?section=account");
    const acct = a.getByRole("region", { name: "Account" });
    await expect(acct.getByText(MEMBER, { exact: true })).toBeVisible({ timeout: 15000 });
    await proof("account-before", a);

    // 1. Change username.
    step(`A: "Change username" → "New username" ${RENAMED}, wrong "Current password" → "That password is incorrect."; right one → "Save username"`);
    await acct.getByRole("button", { name: "Change username" }).click();
    await acct.getByRole("textbox", { name: "New username" }).fill(RENAMED);
    const cur = acct.getByRole("textbox", { name: "Current password" }).first();
    await cur.fill("not-my-password");
    await acct.getByRole("button", { name: "Save username" }).click();
    await expect(acct.getByRole("alert").filter({ hasText: "That password is incorrect." })).toBeVisible();
    await cur.fill(PASS);
    await acct.getByRole("button", { name: "Save username" }).click();
    await expect(acct.getByText(RENAMED, { exact: true })).toBeVisible({ timeout: 10000 });
    await mask(a);
    await proof("username-changed", a);
    const ids = { old: await accountId(MEMBER), now: await accountId(RENAMED) };
    step(`API /auth/accounts: "${MEMBER}" ${ids.old ? "still there" : "gone"}, "${RENAMED}" ${ids.now ? "present" : "missing"}`);
    if (ids.old || !ids.now) throw new Error("username not changed on the server");
    const oldLogin = await fetch(`${env.API_URL}/auth/login`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username: MEMBER, password: PASS }) });
    step(`API /auth/login with the old username: HTTP ${oldLogin.status}`);
    if (oldLogin.status !== 401) throw new Error("the old username still signs in");

    // 2. Where you're signed in.
    const where = a.getByRole("region", { name: "Where you're signed in" });
    const items = where.getByRole("list", { name: "Where you're signed in" }).getByRole("listitem");
    // The member's register call from Node left a session too ("Unknown browser"):
    // B is the other "Chrome on Linux" row.
    await a.reload();
    await expect(items.filter({ hasText: "This browser" })).toHaveCount(1, { timeout: 10000 });
    const bRow = items.filter({ hasText: /^Chrome on Linux/ }).filter({ hasNotText: "This browser" });
    await expect(bRow).toHaveCount(1);
    const n0 = await items.count();
    await proof("signed-in-places-before", a);
    step(`A: "Where you're signed in" lists ${n0}: ${JSON.stringify((await items.allInnerTexts()).map((t) => t.split("\n")[0]))}; "Sign out" on B's row (the other "Chrome on Linux") → B is signed out`);
    await bRow.getByRole("button", { name: /^Sign out / }).click();
    const confirmOne = a.getByRole("alertdialog", { name: "Sign out Chrome on Linux?" }).or(a.getByRole("group", { name: "Sign out Chrome on Linux?" }));
    await expect(confirmOne).toContainText("Whoever is using it will have to sign in again.");
    await confirmOne.getByRole("button", { name: "Sign out", exact: true }).click();
    await expect(items).toHaveCount(n0 - 1, { timeout: 10000 });
    await signedOut(b);
    await proof("one-signed-out", a);
    await proof("b-signed-out", b);

    step(`B signs in again as ${RENAMED}; A: "Sign out everywhere else" → B signed out again, A still in`);
    await signIn(b, RENAMED);
    await onboard(b);
    await a.reload();
    await expect(bRow).toHaveCount(1, { timeout: 10000 });
    await where.getByRole("button", { name: "Sign out everywhere else" }).click();
    const confirmAll = a.getByRole("alertdialog", { name: "Sign out everywhere else?" }).or(a.getByRole("group", { name: "Sign out everywhere else?" }));
    await expect(confirmAll).toContainText("This browser stays signed in.");
    await proof("sign-out-everywhere-confirm", a);
    step(`  confirm: "${(await confirmAll.innerText()).split("\n").find((l) => l.startsWith("Sign out every other")) ?? ""}"`);
    await confirmAll.getByRole("button", { name: "Sign out everywhere else" }).click();
    await expect(items).toHaveCount(1, { timeout: 10000 });
    await signedOut(b);
    await a.goto("/settings?section=account");
    await expect(acct.getByText(RENAMED, { exact: true })).toBeVisible({ timeout: 10000 });
    await proof("signed-in-places", a);

    // 3. Recent activity.
    const activity = a.getByRole("list", { name: "Recent activity" }).getByRole("listitem");
    await expect(activity.first()).toBeVisible();
    const lines = (await activity.allInnerTexts()).map((t) => t.replace(/\s+/g, " ").trim());
    step(`A: "Recent activity" (${lines.length}): ${JSON.stringify(lines.slice(0, 8))}`);
    for (const want of [`Username changed · ${MEMBER} → ${RENAMED}`, "A browser was signed out", "Signed out everywhere else", "Signed in"]) {
      if (!lines.some((l) => l.startsWith(want))) throw new Error(`"${want}" missing from Recent activity`);
    }

    // 4. Delete account.
    step('A: "Delete my account" → "Delete your account?"; wrong "Your password" refused; right one → "Delete my account" → signed out');
    const del = a.getByRole("region", { name: "Delete account" });
    await del.getByRole("button", { name: "Delete my account" }).click();
    await expect(del).toContainText("This deletes your account and every profile in it");
    const pw = del.getByRole("textbox", { name: "Your password" });
    await pw.fill("not-my-password");
    await del.getByRole("button", { name: "Delete my account" }).last().click();
    await expect(del.getByRole("alert").filter({ hasText: "That password is incorrect." })).toBeVisible();
    await mask(a);
    await proof("delete-wrong-password", a);
    await pw.fill(PASS);
    await del.getByRole("button", { name: "Delete my account" }).last().click();
    await expect(a.getByRole("heading", { name: "Sign in" })).toBeVisible({ timeout: 15000 });
    await proof("deleted-signed-out", a);
    deleted = true;
    const gone = await accountId(RENAMED);
    const relog = await fetch(`${env.API_URL}/auth/login`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username: RENAMED, password: PASS }) });
    step(`API: account ${gone ? "still listed" : "gone from /auth/accounts"}; /auth/login as ${RENAMED}: HTTP ${relog.status}`);
    if (gone || relog.status !== 401) throw new Error("account not deleted");
  } finally {
    for (const c of opened) await c.close().catch(() => {});
    if (!deleted) {
      // The id from registration, so a failed lookup can't skip the delete.
      await tidy("DELETE /auth/accounts/<member>", async () => {
        const r = await api("DELETE", `/auth/accounts/${memberId}`);
        if (r.status >= 300 && r.status !== 404) throw new Error(`HTTP ${r.status}`);
        return `HTTP ${r.status}`;
      });
    }
  }
};
