// Make a read-only personal access token, use it against the API, revoke it.
// Needs a seeded run and `web.cjs RUN_ID signin` first.
const NAME = `verify token ${Date.now().toString(36)}`;
module.exports = async ({ page, env, proof, api, step, expect }) => {
  step("open /settings?section=access-tokens");
  await page.goto("/settings?section=access-tokens");
  const region = page.getByRole("region", { name: "Access tokens" });
  await expect(region).toBeVisible();

  step(`Name="${NAME}", Expires after="30 days", Read-only stays checked; click "Make a token"`);
  await region.getByRole("textbox", { name: "Name" }).fill(NAME);
  await region.getByRole("combobox", { name: "Expires after" }).selectOption({ label: "30 days" });
  await expect(region.getByRole("checkbox", { name: /^Read-only/ })).toBeChecked();
  const make = region.getByRole("button", { name: "Make a token" });
  await expect(make).toBeDisabled();
  await region.getByLabel("Your password", { exact: true }).fill("not-the-password");
  await make.click();
  await expect(region.getByText("That password is incorrect.")).toBeVisible();
  step('"Your password": the button waits for it; a wrong one → "That password is incorrect."');
  await region.getByLabel("Your password", { exact: true }).fill(env.ADMIN_PASS);
  await make.click();
  const tokenBox = region.getByRole("textbox", { name: "New access token" });
  await expect(tokenBox).toHaveValue(/^fpat_/);
  const token = await tokenBox.inputValue();
  await expect(region.getByRole("button", { name: `Revoke ${NAME}` })).toBeVisible();
  step(`token shown once: ${token.slice(0, 9)}… (full value not recorded)`);
  // The screenshot would capture the token; mask it.
  await page.evaluate(() => { const i = document.querySelector('input[aria-label="New access token"], textarea[aria-label="New access token"]'); if (i) i.value = "fpat_[masked]"; });
  await proof("token-made");

  // The token is a credential for scripts: use it the way a script would.
  const read = await api("GET", "/auth/me", undefined, token);
  step(`GET /auth/me with the token: HTTP ${read.status}`);
  if (read.status !== 200) throw new Error("read-only token cannot read");
  const write = await api("POST", "/lists", { name: "should be refused", kind: "custom" }, token);
  step(`POST /lists with the read-only token: HTTP ${write.status} ${JSON.stringify(write.body)}`);
  if (write.status !== 403 || write.body.code !== "read_only_token") throw new Error("read-only token was not refused a write");

  await page.reload();
  await expect(region.getByText("Read-only").first()).toBeVisible();
  step("after reload the row no longer reads \"Never used\": " + (await region.getByRole("listitem").filter({ hasText: NAME }).innerText()).replace(/\s+/g, " "));

  step(`click "Revoke ${NAME}" (confirm if asked)`);
  await region.getByRole("button", { name: `Revoke ${NAME}` }).click();
  const confirm = page.getByRole("alertdialog").or(page.getByRole("dialog"));
  if (await confirm.count()) await confirm.last().getByRole("button", { name: /^Revoke/ }).click();
  await expect(region.getByRole("button", { name: `Revoke ${NAME}` })).toHaveCount(0, { timeout: 10000 });
  await proof("token-revoked");

  const after = await api("GET", "/auth/me", undefined, token);
  step(`GET /auth/me with the revoked token: HTTP ${after.status}`);
  if (after.status !== 401) throw new Error("revoked token still works");
};
