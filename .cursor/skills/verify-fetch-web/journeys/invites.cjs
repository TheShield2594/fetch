// Admin makes an invite link; a new person redeems it signed out and gets an
// account; the link then no longer works. Needs a seeded run and `web.cjs RUN_ID signin`.
const MEMBER = `member_${Date.now().toString(36).slice(-6)}`;
const PASS = "member-pass-123";
module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  step("open /settings?section=invites as the admin");
  await page.goto("/settings?section=invites");
  const region = page.getByRole("region", { name: "Invites & accounts" });
  await expect(region.getByRole("button", { name: "Create invite link" })).toBeVisible();

  // Accounts and invites load after the section; wait for both before counting.
  await expect(region.getByText(env.ADMIN_USER, { exact: true })).toBeVisible();
  await page.waitForLoadState("networkidle");
  const revoke = region.getByRole("button", { name: "Revoke invite" });
  const openBefore = await revoke.count();
  step(`open invites before: ${openBefore}; select "Works for 1 day"; click "Create invite link"`);
  await region.getByRole("combobox", { name: "Invite link works for" }).selectOption({ label: "Works for 1 day" });
  await region.getByRole("button", { name: "Create invite link" }).click();
  const linkBox = region.getByRole("textbox", { name: "Invite link" });
  await expect(linkBox).toHaveValue(/\/invite\/[A-Za-z0-9_-]{20,}$/);
  const inviteUrl = (await linkBox.inputValue()).replace(/^https?:\/\/[^/]+/, env.BASE_URL);
  await expect(revoke).toHaveCount(openBefore + 1);
  step("invite link shown once (code not recorded)");
  // The code is a one-time credential: mask it before the screenshot.
  await page.evaluate(() => { const i = document.querySelector('input[aria-label="Invite link"]'); if (i) i.value = i.value.replace(/[^/]+$/, "[masked]"); });
  await proof("invite-created");

  step(`open the invite link in a separate, signed-out browser; Username=${MEMBER}, Password, Confirm password; "Create account"`);
  const guest = await ctx.browser().newContext({ baseURL: env.BASE_URL });
  const g = await guest.newPage();
  await g.goto(inviteUrl);
  await expect(g.getByRole("heading", { level: 1, name: "Join Fetch" })).toBeVisible();
  await proof("join-page", g);
  await g.getByRole("textbox", { name: "Username" }).fill(MEMBER);
  await g.getByRole("textbox", { name: "Password", exact: true }).fill(PASS);
  await g.getByRole("textbox", { name: "Confirm password" }).fill(PASS);
  await g.getByRole("button", { name: "Create account" }).click();
  // Signed in as the new member: either straight to the shell or via the wizard/picker.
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
  await proof("member-signed-in", g);
  await guest.close();

  const accounts = (await api("GET", "/auth/accounts")).body.accounts.map((a) => ({ username: a.username, isAdmin: a.isAdmin, profileCount: a.profileCount }));
  step(`API /auth/accounts: ${JSON.stringify(accounts)}`);
  const member = accounts.find((a) => a.username === MEMBER);
  if (!member || member.isAdmin) throw new Error("member account not stored as a non-admin");

  step("open the same invite link again in a new signed-out browser");
  const late = await ctx.browser().newContext({ baseURL: env.BASE_URL });
  const l = await late.newPage();
  await l.goto(inviteUrl);
  // A used code is refused before any form is shown.
  await expect(l.getByRole("heading", { level: 1, name: "This invite can't be used" })).toBeVisible({ timeout: 10000 });
  const refused = l.getByRole("alert");
  step(`refused: "${(await refused.textContent()).trim()}"`);
  await expect(l.getByRole("button", { name: "Create account" })).toHaveCount(0);
  await proof("invite-reuse-refused", l);
  await late.close();

  step("admin reloads Invites & accounts: the member is listed, the used invite is no longer open");
  await page.reload();
  await expect(region.getByText(MEMBER, { exact: true })).toBeVisible();
  await expect(region.getByRole("button", { name: `Remove ${MEMBER}` })).toBeVisible();
  await expect(revoke).toHaveCount(openBefore);
  await proof("admin-sees-member");
  const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inviteUrl.split("/").pop(), username: `${MEMBER}_2`, password: PASS }) });
  const regBody = await reg.json().catch(() => ({}));
  step(`API POST /auth/register with the used code: HTTP ${reg.status} ${regBody.code ?? ""}`);
  if (reg.status !== 400) throw new Error("used invite code was accepted by the API");

  step(`admin clicks "Remove ${MEMBER}", then "Remove account" in alertdialog "Remove ${MEMBER}?"; disabled until "Your password" is typed (not recorded)`);
  await region.getByRole("button", { name: `Remove ${MEMBER}` }).click();
  const confirm = region.getByRole("alertdialog", { name: `Remove ${MEMBER}?` });
  await expect(confirm.getByRole("button", { name: "Remove account" })).toBeDisabled();
  await proof("remove-confirm");
  await confirm.getByRole("textbox", { name: "Your password" }).fill(env.ADMIN_PASS);
  await confirm.getByRole("button", { name: "Remove account" }).click();
  await expect(region.getByText(MEMBER, { exact: true })).toHaveCount(0, { timeout: 10000 });
  await proof("member-removed");
  const left = (await api("GET", "/auth/accounts")).body.accounts.map((a) => a.username);
  step(`API /auth/accounts after removal: ${JSON.stringify(left)}`);
  if (left.includes(MEMBER)) throw new Error("member account still stored after removal");
};
