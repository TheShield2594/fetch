// Admin makes an invite link, backs out of revoking it once, then revokes it;
// the link then refuses a signed-out visitor and the API refuses its code.
// Needs a seeded run and `web.cjs RUN_ID signin` first.
module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  const invites = async () => (await api("GET", "/auth/invites")).body.invites;
  const before = new Set((await invites()).map((i) => i.id));

  step("open /settings?section=invites as the admin");
  await page.goto("/settings?section=invites");
  const region = page.getByRole("region", { name: "Invites & accounts" });
  await expect(region.getByText(env.ADMIN_USER, { exact: true })).toBeVisible();
  await page.waitForLoadState("networkidle");
  const revoke = region.getByRole("button", { name: "Revoke invite" });
  const openBefore = await revoke.count();

  step(`open invites before: ${openBefore}; click "Create invite link"`);
  await region.getByRole("button", { name: "Create invite link" }).click();
  const linkBox = region.getByRole("textbox", { name: "Invite link" });
  await expect(linkBox).toHaveValue(/\/invite\/[A-Za-z0-9_-]{20,}$/);
  const inviteUrl = (await linkBox.inputValue()).replace(/^https?:\/\/[^/]+/, env.BASE_URL);
  const code = inviteUrl.split("/").pop();
  await expect(revoke).toHaveCount(openBefore + 1);
  const made = (await invites()).filter((i) => !before.has(i.id));
  if (made.length !== 1) throw new Error(`expected one new invite, API shows ${made.length}`);
  const inviteId = made[0].id;
  step(`API /auth/invites has the new invite ${inviteId} (usedAt ${made[0].usedAt})`);
  await page.evaluate(() => { const i = document.querySelector('input[aria-label="Invite link"]'); if (i) i.value = i.value.replace(/[^/]+$/, "[masked]"); });
  await proof("invite-created");

  // Invites are listed newest first, and rows made the same day read the same,
  // so the new one is the first row; the API checks below catch a wrong row.
  const confirm = region.getByRole("alertdialog", { name: "Revoke this invite?" });
  step('click the new invite\'s "Revoke invite"; in alertdialog "Revoke this invite?" click "Cancel"');
  await revoke.first().click();
  await expect(confirm).toContainText("The link stops working, so whoever has it can't make an account with it.");
  await proof("revoke-confirm");
  await confirm.getByRole("button", { name: "Cancel" }).click();
  await expect(confirm).toHaveCount(0);
  await expect(revoke).toHaveCount(openBefore + 1);
  if (!(await invites()).some((i) => i.id === inviteId)) throw new Error("Cancel revoked the invite");
  step("after Cancel: invite still listed and still in the API");

  step('"Revoke invite" again; "Revoke invite" in the alertdialog');
  await revoke.first().click();
  await confirm.getByRole("button", { name: "Revoke invite" }).click();
  await expect(revoke).toHaveCount(openBefore, { timeout: 10000 });
  await proof("invite-revoked");
  const stillThere = (await invites()).some((i) => i.id === inviteId);
  step(`API /auth/invites still has ${inviteId}: ${stillThere}`);
  if (stillThere) throw new Error("revoked invite still stored");

  step("open the revoked link in a separate, signed-out browser");
  const guest = await ctx.browser().newContext({ baseURL: env.BASE_URL });
  const g = await guest.newPage();
  await g.goto(inviteUrl);
  await expect(g.getByRole("heading", { level: 1, name: "This invite can't be used" })).toBeVisible({ timeout: 10000 });
  await expect(g.getByRole("button", { name: "Create account" })).toHaveCount(0);
  step(`refused: "${(await g.getByRole("alert").textContent()).trim()}"`);
  await proof("revoked-link-refused", g);
  await guest.close();

  const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: code, username: `revoked_${Date.now().toString(36).slice(-6)}`, password: "member-pass-123" }) });
  const regBody = await reg.json().catch(() => ({}));
  step(`API POST /auth/register with the revoked code: HTTP ${reg.status} ${regBody.code ?? ""}`);
  if (reg.status !== 400 || regBody.code !== "invite_invalid") throw new Error("revoked code was not refused");
};
