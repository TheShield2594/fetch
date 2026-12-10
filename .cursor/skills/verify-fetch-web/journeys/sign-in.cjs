// Sign-in, wrong password, profile picker, sign-out. Needs a seeded run.
// Run with --fresh:  web.cjs RUN_ID run journeys/sign-in.cjs --fresh
module.exports = async ({ page, env, proof, step, expect }) => {
  step("open /signin signed out");
  await page.goto("/signin");
  await expect(page.getByRole("button", { name: "Sign in", exact: true })).toBeVisible();

  step('wrong password: Username=verify, Password="not-the-password"; click "Sign in"');
  await page.getByRole("textbox", { name: "Username" }).fill(env.ADMIN_USER);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill("not-the-password");
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  const err = page.getByRole("alert").filter({ hasText: /.+/ }).first();
  await expect(err).toBeVisible({ timeout: 10000 });
  step(`error shown: "${(await err.textContent()).trim()}"`);
  await expect(page.getByRole("navigation", { name: "Primary" })).toHaveCount(0);
  await proof("wrong-password");

  step("right password; click \"Sign in\"");
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(env.ADMIN_PASS);
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  await expect(page.getByRole("heading", { level: 1, name: "Who's watching?" })).toBeVisible({ timeout: 15000 });
  await proof("profile-picker");
  step('profile picker: click "Default"');
  await page.getByRole("button", { name: "Default", exact: true }).click();
  await expect(page.getByRole("heading", { level: 1, name: "Shelf" })).toBeVisible();
  await proof("shelf");

  step("reload: the session cookie keeps us signed in");
  await page.reload();
  await expect(page.getByRole("heading", { level: 1, name: "Shelf" })).toBeVisible();

  step('open "Profile menu, Default"; in dialog "Profile" click "Sign out", then "Sign out" in the inline "Sign out?" group');
  await page.getByRole("button", { name: /^Profile menu/ }).click();
  const menu = page.getByRole("dialog", { name: "Profile" });
  await menu.getByRole("button", { name: "Sign out", exact: true }).click();
  await menu.getByRole("group", { name: "Sign out?" }).getByRole("button", { name: "Sign out", exact: true }).click();
  await expect(page.getByRole("button", { name: "Sign in", exact: true })).toBeVisible({ timeout: 10000 });
  step("reload /lists after sign-out: still the sign-in page, no shell");
  await page.goto("/lists");
  await expect(page.getByRole("navigation", { name: "Primary" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Sign in", exact: true })).toBeVisible();
  await proof("signed-out");
};
