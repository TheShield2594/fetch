// A member forgot their password: the admin gives them a temporary one in
// Settings › Invites & accounts. The member's open browser is signed out, their
// old password stops working, and signing in with the temporary one leads to
// "Choose a new password" before anything else. The new password then works.
// Needs a seeded run and `web.cjs RUN_ID signin` first. Removes the member at the end.
const MEMBER = `member_${Date.now().toString(36).slice(-6)}`;
const OLD_PASS = "member-pass-123";
const NEW_PASS = "member-chosen-456";

// /auth/login allows 10 attempts a minute per client: wait out one 429 rather than fail on it.
async function login(env, username, password) {
  const go = () => fetch(`${env.API_URL}/auth/login`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username, password }) });
  const res = await go();
  if (res.status !== 429) return res;
  await new Promise((r) => setTimeout(r, (Number(res.headers.get("retry-after")) || 60) * 1000 + 500));
  return go();
}

// The member signs in on /signin and clicks through whatever onboarding follows.
async function signInAsMember(g, password, step, expect) {
  await g.getByRole("textbox", { name: "Username" }).fill(MEMBER);
  await g.getByRole("textbox", { name: "Password", exact: true }).fill(password);
  await g.getByRole("button", { name: "Sign in", exact: true }).click();
}
async function onboardToShell(g, step, expect) {
  const shell = g.getByRole("navigation", { name: "Primary" });
  for (let i = 0; i < 6 && !(await shell.isVisible()); i++) {
    const next = g.getByRole("button", { name: /^(Continue|Skip for now|Go on without artwork|Skip, I.ll do it later|Open my shelf|Finish later)$/ });
    const pick = g.getByRole("button", { name: MEMBER, exact: true });
    await expect(shell.or(next.first()).or(pick)).toBeVisible({ timeout: 15000 });
    if (await shell.isVisible()) break;
    const what = (await pick.isVisible()) ? pick : next.first();
    step(`member onboarding: click "${(await what.textContent()).trim()}"`);
    await what.click();
  }
  await expect(shell).toBeVisible();
}

module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  // Precondition: a member account (creating one through an invite in the UI is invites.cjs).
  const inv = await api("POST", "/auth/invites", { expiresInDays: 1 });
  if (inv.status !== 201) throw new Error(`precondition invite: ${inv.status}`);
  const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inv.body.invite.code, username: MEMBER, password: OLD_PASS }) });
  if (reg.status >= 300) throw new Error(`precondition register: ${reg.status}`);
  step(`precondition: member "${MEMBER}" via API (invite + register)`);
  // Removed even if a step fails: a stranded member's profile breaks journeys that
  // call the API without a profile header (it no longer resolves to Default).
  try {

    step(`member signs in on /signin in a separate browser with their own password`);
    const guest = await ctx.browser().newContext({ baseURL: env.BASE_URL });
    const g = await guest.newPage();
    await g.goto("/signin");
    await signInAsMember(g, OLD_PASS, step, expect);
    await onboardToShell(g, step, expect);
    await proof("member-signed-in", g);

    step("admin opens /settings?section=invites");
    await page.goto("/settings?section=invites");
    const region = page.getByRole("region", { name: "Invites & accounts" });
    await expect(region.getByText(MEMBER, { exact: true })).toBeVisible();
    step(`click "Set a temporary password for ${MEMBER}"; form "Temporary password for ${MEMBER}" opens`);
    await region.getByRole("button", { name: `Set a temporary password for ${MEMBER}` }).click();
    const form = region.getByRole("form", { name: `Temporary password for ${MEMBER}` });
    await expect(form).toBeVisible();
    const tempBox = form.getByRole("textbox", { name: "Temporary password", exact: true });
    await expect(tempBox).toBeFocused();
    step('click "Generate": a 16-character password from the look-alike-free alphabet fills the field');
    await form.getByRole("button", { name: "Generate" }).click();
    const temp = await tempBox.inputValue();
    if (!/^[ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789]{16}$/.test(temp)) throw new Error(`generated password has an unexpected shape (length ${temp.length})`);
    await expect(form.getByRole("button", { name: "Copy temporary password" })).toBeEnabled();
    step(`"Your password" = admin password; click "Set temporary password" (password not recorded)`);
    await form.getByRole("textbox", { name: "Your password" }).fill(env.ADMIN_PASS);
    // The page snapshot records field values: mask both credentials for the proof, then put them back.
    await form.evaluate((el) => el.querySelectorAll("input").forEach((i) => { i.value = "[masked]"; }));
    await proof("temp-password-form");
    await tempBox.fill(temp);
    await form.getByRole("textbox", { name: "Your password" }).fill(env.ADMIN_PASS);
    await form.getByRole("button", { name: "Set temporary password" }).click();
    const notice = region.getByRole("status").filter({ hasText: `${MEMBER} has a temporary password. Pass it on to them.` });
    await expect(notice).toBeVisible({ timeout: 10000 });
    await expect(form).toHaveCount(0);
    await proof("temp-password-set");

    step("member's open browser reloads: signed out, back at sign-in");
    await g.reload();
    await expect(g.getByRole("button", { name: "Sign in", exact: true })).toBeVisible({ timeout: 15000 });
    await expect(g.getByRole("navigation", { name: "Primary" })).toHaveCount(0);
    await proof("member-signed-out", g);
    await guest.close();

    const oldTry = await login(env, MEMBER, OLD_PASS);
    step(`API POST /auth/login with the old password: HTTP ${oldTry.status}`);
    if (oldTry.status !== 401) throw new Error("old password still signs in");

    step("member signs in on /signin in a new browser with the temporary password");
    const fresh = await ctx.browser().newContext({ baseURL: env.BASE_URL });
    const f = await fresh.newPage();
    await f.goto("/signin");
    await signInAsMember(f, temp, step, expect);
    await expect(f.getByRole("heading", { level: 1, name: "Choose a new password" })).toBeVisible({ timeout: 15000 });
    await expect(f.getByText(`You signed in as ${MEMBER} with a temporary password.`)).toBeVisible();
    await expect(f.getByRole("navigation", { name: "Primary" })).toHaveCount(0);
    await proof("choose-new-password", f);

    step('reusing the temporary password as the new one: "Choose a different password."');
    await f.getByRole("textbox", { name: "New password", exact: true }).fill(temp);
    await f.getByRole("textbox", { name: "Confirm new password" }).fill(temp);
    await f.getByRole("button", { name: /^Save and continue/ }).click();
    await expect(f.getByText("Choose a different password.")).toBeVisible();
    await expect(f.getByRole("heading", { level: 1, name: "Choose a new password" })).toBeVisible();
    await f.getByRole("textbox", { name: "New password", exact: true }).fill("");
    await f.getByRole("textbox", { name: "Confirm new password" }).fill("");
    await proof("same-password-refused", f);

    step(`new password "${NEW_PASS}" twice; click "Save and continue"`);
    await f.getByRole("textbox", { name: "New password", exact: true }).fill(NEW_PASS);
    await f.getByRole("textbox", { name: "Confirm new password" }).fill(NEW_PASS);
    await f.getByRole("button", { name: /^Save and continue/ }).click();
    await onboardToShell(f, step, expect);
    await proof("member-in-with-new-password", f);
    step("reload: still signed in, not asked for a new password again");
    await f.reload();
    await expect(f.getByRole("navigation", { name: "Primary" })).toBeVisible({ timeout: 15000 });
    await expect(f.getByRole("heading", { level: 1, name: "Choose a new password" })).toHaveCount(0);
    await fresh.close();

    const tempTry = await login(env, MEMBER, temp);
    const newTry = await login(env, MEMBER, NEW_PASS);
    const newBody = await newTry.json().catch(() => ({}));
    step(`API POST /auth/login: temporary password HTTP ${tempTry.status}; new password HTTP ${newTry.status}, mustChangePassword=${newBody.account?.mustChangePassword}`);
    if (tempTry.status !== 401) throw new Error("temporary password still signs in after the change");
    if (newTry.status !== 200 || newBody.account?.mustChangePassword !== false) throw new Error("new password does not sign in cleanly");

  } finally {
    const id = (await api("GET", "/auth/accounts")).body.accounts.find((a) => a.username === MEMBER)?.id;
    const del = id ? await api("DELETE", `/auth/accounts/${id}`) : { status: "no account" };
    step(`cleanup: DELETE /auth/accounts/<${MEMBER}>: HTTP ${del.status}`);
    if (del.status !== 204) throw new Error("could not remove the member");
  }
};
