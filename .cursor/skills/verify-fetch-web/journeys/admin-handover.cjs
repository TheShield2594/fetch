// The admin hands the admin role to a member. There is one admin at a time, so
// the old admin loses Settings › Invites & accounts at once and the member gains
// it. The member then hands it back through the same UI, which restores the
// baseline (`verify` the admin) that every other journey expects.
// Needs a seeded run and `web.cjs RUN_ID signin` first. Removes the member at the end.
const MEMBER = `member_${Date.now().toString(36).slice(-6)}`;
const PASS = "member-pass-123";

module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  const accounts = async () => (await api("GET", "/auth/accounts")).body.accounts;
  const admins = async () => (await accounts()).filter((a) => a.isAdmin).map((a) => a.username);
  if (JSON.stringify(await admins()) !== JSON.stringify([env.ADMIN_USER])) throw new Error(`precondition: ${env.ADMIN_USER} must be the only admin`);

  // Precondition: a member account (creating one through an invite in the UI is invites.cjs).
  const inv = await api("POST", "/auth/invites", { expiresInDays: 1 });
  if (inv.status !== 201) throw new Error(`precondition invite: ${inv.status}`);
  const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inv.body.invite.code, username: MEMBER, password: PASS }) });
  if (reg.status >= 300) throw new Error(`precondition register: ${reg.status}`);
  step(`precondition: member "${MEMBER}" via API (invite + register)`);

  // Restored even if a step fails: with the member as admin, API_TOKEN calls
  // without a profile header act on the member's profile, and `signin` loses Invites.
  try {
    step("admin opens /settings?section=invites");
    await page.goto("/settings?section=invites");
    const region = page.getByRole("region", { name: "Invites & accounts" });
    await expect(region.getByText(MEMBER, { exact: true })).toBeVisible();

    step(`click "Make ${MEMBER} the admin"; alertdialog "Make ${MEMBER} the admin?"; "Make admin" disabled until "Your password" is typed`);
    await region.getByRole("button", { name: `Make ${MEMBER} the admin` }).click();
    const confirm = region.getByRole("alertdialog", { name: `Make ${MEMBER} the admin?` });
    await expect(confirm).toBeVisible();
    await expect(confirm).toContainText("There is one admin at a time, so you stop being it");
    const go = confirm.getByRole("button", { name: "Make admin", exact: true });
    await expect(go).toBeDisabled();
    const pw = confirm.getByRole("textbox", { name: "Your password" });
    await expect(pw).toBeFocused();

    step('"Cancel" closes it and changes nothing');
    await confirm.getByRole("button", { name: "Cancel" }).click();
    await expect(confirm).toHaveCount(0);
    if (JSON.stringify(await admins()) !== JSON.stringify([env.ADMIN_USER])) throw new Error("cancel changed the admin");

    step(`open it again; "Your password" = admin password; click "Make admin" (password not recorded)`);
    await region.getByRole("button", { name: `Make ${MEMBER} the admin` }).click();
    await pw.fill(env.ADMIN_PASS);
    await expect(go).toBeEnabled();
    // The page snapshot records field values: mask the password for the proof, then put it back.
    await pw.evaluate((el) => { el.value = "[masked]"; });
    await proof("make-admin-confirm");
    await pw.fill(env.ADMIN_PASS);
    await go.click();

    step("the old admin loses Invites & accounts on the spot");
    await expect(region).toHaveCount(0, { timeout: 10000 });
    await proof("old-admin-section-gone");
    const after = await accounts();
    step(`API /auth/accounts: ${JSON.stringify(after.map((a) => ({ username: a.username, isAdmin: a.isAdmin })))}`);
    if (JSON.stringify(after.filter((a) => a.isAdmin).map((a) => a.username)) !== JSON.stringify([MEMBER])) throw new Error("the member is not the one admin");

    step("old admin reloads /settings?section=invites: the section is refused, not shown");
    await page.goto("/settings?section=invites");
    await expect(page.getByRole("heading", { level: 1, name: "Settings" })).toBeVisible();
    await page.waitForLoadState("networkidle");
    await expect(page.getByRole("region", { name: "Invites & accounts" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "Create invite link" })).toHaveCount(0);
    const blocked = page.getByText("This section is for the household's admin — ask them to open it, or pick another section from the list.");
    await expect(blocked).toBeVisible();
    step(`shown: "${(await blocked.textContent()).trim()}"`);
    await proof("old-admin-refused");

    step(`the new admin ${MEMBER} signs in on /signin in a separate browser and opens Invites & accounts`);
    const guest = await ctx.browser().newContext({ baseURL: env.BASE_URL });
    const g = await guest.newPage();
    await g.goto("/signin");
    await g.getByRole("textbox", { name: "Username" }).fill(MEMBER);
    await g.getByRole("textbox", { name: "Password", exact: true }).fill(PASS);
    await g.getByRole("button", { name: "Sign in", exact: true }).click();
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
    await g.goto("/settings?section=invites");
    const theirs = g.getByRole("region", { name: "Invites & accounts" });
    await expect(theirs.getByRole("button", { name: "Create invite link" })).toBeVisible();
    await expect(theirs.getByRole("button", { name: `Make ${env.ADMIN_USER} the admin` })).toBeVisible();
    await expect(theirs.getByRole("button", { name: `Make ${MEMBER} the admin` })).toHaveCount(0);
    await proof("new-admin-has-section", g);

    step(`new admin hands it back: "Make ${env.ADMIN_USER} the admin", their own password, "Make admin"`);
    await theirs.getByRole("button", { name: `Make ${env.ADMIN_USER} the admin` }).click();
    const back = theirs.getByRole("alertdialog", { name: `Make ${env.ADMIN_USER} the admin?` });
    await back.getByRole("textbox", { name: "Your password" }).fill(PASS);
    await back.getByRole("button", { name: "Make admin", exact: true }).click();
    await expect(theirs).toHaveCount(0, { timeout: 10000 });
    await proof("member-section-gone", g);
    await guest.close();

    step(`${env.ADMIN_USER} reloads Invites & accounts: back, with "Make ${MEMBER} the admin" on the member's row`);
    await page.goto("/settings?section=invites");
    await expect(region.getByRole("button", { name: `Make ${MEMBER} the admin` })).toBeVisible({ timeout: 10000 });
    await proof("admin-restored");
    const restored = await admins();
    step(`API admins: ${JSON.stringify(restored)}`);
    if (JSON.stringify(restored) !== JSON.stringify([env.ADMIN_USER])) throw new Error("admin not handed back");
  } finally {
    const list = await accounts();
    const verify = list.find((a) => a.username === env.ADMIN_USER);
    if (verify && !verify.isAdmin) {
      const r = await api("POST", `/auth/accounts/${verify.id}/make-admin`, {});
      step(`cleanup: admin back to ${env.ADMIN_USER} via API_TOKEN: HTTP ${r.status}`);
    }
    const id = list.find((a) => a.username === MEMBER)?.id;
    const del = id ? await api("DELETE", `/auth/accounts/${id}`) : { status: "no account" };
    step(`cleanup: DELETE /auth/accounts/<${MEMBER}>: HTTP ${del.status}`);
    if (del.status !== 204) throw new Error("could not remove the member");
  }
};
