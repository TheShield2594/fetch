// First-run setup wizard, from an UNSEEDED run (`fetchctl up` without `seed`).
// Run with --fresh:  web.cjs RUN_ID run journeys/first-run.cjs --fresh
module.exports = async ({ page, env, proof, api, step, expect }) => {
  const status = await api("GET", "/auth/status");
  if (status.body.setupRequired !== true) throw new Error("precondition: run must be unseeded (setupRequired=true); start a new `fetchctl up` and skip `seed`");

  step("open / signed out: the wizard opens at the admin-account step");
  await page.goto("/signin");
  await expect(page.getByRole("heading", { level: 1, name: "Create the admin account" })).toBeVisible();
  await proof("admin-step");

  step(`fill API token, Username=${env.ADMIN_USER}, Password, Confirm password; click "Create account"`);
  await page.getByRole("textbox", { name: "API token" }).fill(env.API_TOKEN);
  await page.getByRole("textbox", { name: "Username" }).fill(env.ADMIN_USER);
  await page.getByRole("textbox", { name: "Password", exact: true }).fill(env.ADMIN_PASS);
  await page.getByRole("textbox", { name: "Confirm password" }).fill(env.ADMIN_PASS);
  await page.getByRole("button", { name: "Create account" }).click();

  await expect(page.getByRole("heading", { level: 1, name: "Who's watching?" })).toBeVisible({ timeout: 15000 });
  step('profile step: name "Verifier", picture "Fox", colour "Ocean"; click "Continue"');
  await page.getByRole("textbox", { name: "Your name" }).fill("Verifier");
  await page.getByRole("group", { name: "Picture" }).getByRole("button", { name: "Fox" }).click();
  await page.getByRole("group", { name: "Colour" }).getByRole("button", { name: "Ocean" }).click();
  await proof("profile-step");
  await page.getByRole("button", { name: "Continue" }).click();

  await expect(page.getByRole("heading", { level: 1, name: "Artwork and search" })).toBeVisible();
  step('TMDB step: "Skip for now", then confirm "Go on without artwork"');
  await page.getByRole("button", { name: "Skip for now" }).click();
  await page.getByRole("button", { name: "Go on without artwork" }).click();

  await expect(page.getByRole("heading", { level: 1, name: "Bring your history" })).toBeVisible();
  step('history step: "Continue" with nothing chosen');
  await page.getByRole("button", { name: "Continue" }).click();

  await expect(page.getByRole("heading", { level: 1, name: "Have a Fetch TV? Sign it in" })).toBeVisible();
  step('TV step: "Skip, I\'ll do it later"');
  await page.getByRole("button", { name: /^Skip, I.ll do it later$/ }).click();

  await expect(page.getByRole("heading", { level: 1, name: "You're all set" })).toBeVisible();
  await proof("all-set");
  step('click "Open my shelf"');
  await page.getByRole("button", { name: "Open my shelf" }).click();
  await expect(page.getByRole("heading", { level: 1, name: "Shelf" })).toBeVisible();
  await expect(page.getByRole("button", { name: "Profile menu, Verifier" })).toBeVisible();
  await proof("shelf");

  // Side effects, read from the API rather than the page.
  const after = await api("GET", "/auth/status");
  step(`API /auth/status after: ${JSON.stringify(after.body)}`);
  if (after.body.setupRequired !== false) throw new Error("setupRequired still true");
  const accounts = await api("GET", "/auth/accounts");
  step(`API /auth/accounts: ${JSON.stringify(accounts.body.accounts.map((a) => ({ username: a.username, isAdmin: a.isAdmin })))}`);
  if (!accounts.body.accounts.some((a) => a.username === env.ADMIN_USER && a.isAdmin)) throw new Error("admin account not stored");
  const profiles = await api("GET", "/profiles");
  step(`API /profiles: ${JSON.stringify(profiles.body.profiles.map((p) => ({ name: p.name, avatarId: p.avatarId, avatarColorHex: p.avatarColorHex })))}`);
  if (!profiles.body.profiles.some((p) => p.name === "Verifier")) throw new Error("profile rename not stored");
};
