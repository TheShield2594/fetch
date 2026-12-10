// Add a PIN-protected profile, switch to it (wrong PIN, then right), switch back,
// delete it. Needs a seeded run and `web.cjs RUN_ID signin` first.
const NAME = `Verify ${Date.now().toString(36).slice(-5)}`;
const PIN = "2468";
module.exports = async ({ page, env, proof, api, step, expect }) => {
  step("open /settings?section=profile");
  await page.goto("/settings?section=profile");
  const region = page.getByRole("region", { name: "Profiles" });
  await expect(region.getByRole("button", { name: "Edit Default" })).toBeVisible();

  step(`click "Add profile"; Profile name="${NAME}", Colour "Emerald", PIN and "Type the PIN again" = ${PIN}; click "Create"`);
  await region.getByRole("button", { name: "Add profile" }).click();
  await region.getByRole("textbox", { name: "Profile name" }).fill(NAME);
  await region.getByRole("group", { name: "Colour" }).getByRole("button", { name: "Emerald" }).click();
  await region.getByRole("textbox", { name: "PIN", exact: true }).fill(PIN);
  await region.getByRole("textbox", { name: "Type the PIN again" }).fill(PIN);
  await region.getByRole("button", { name: "Create", exact: true }).click();
  await expect(region.getByRole("heading", { level: 3, name: `${NAME} is ready` })).toBeVisible();
  await expect(region.getByRole("button", { name: `Edit ${NAME}` })).toBeVisible();
  await proof("profile-created");

  const stored = (await api("GET", "/profiles")).body.profiles.find((p) => p.name === NAME);
  step(`API /profiles: ${JSON.stringify(stored && { name: stored.name, hasPin: stored.hasPin, avatarColorHex: stored.avatarColorHex })}`);
  if (!stored || stored.hasPin !== true) throw new Error("profile not stored with a PIN");

  step('click "Stay as Default", then "Switch profile"');
  await region.getByRole("button", { name: "Stay as Default" }).click();
  await region.getByRole("button", { name: "Switch profile" }).click();
  const switcher = page.getByRole("dialog", { name: "Switch profile" });
  await switcher.getByRole("button", { name: `${NAME}, PIN protected` }).click();
  await expect(page.getByRole("heading", { level: 2, name: `Enter PIN for ${NAME}` })).toBeVisible();

  step('wrong PIN 9999 + Enter: alert "Incorrect PIN."');
  const pinBox = page.getByRole("textbox", { name: "PIN", exact: true });
  await pinBox.fill("9999");
  await pinBox.press("Enter");
  await expect(page.getByRole("alert").filter({ hasText: "Incorrect PIN." })).toBeVisible();
  await proof("wrong-pin");

  step(`right PIN ${PIN}; click "Unlock"`);
  await pinBox.fill(PIN);
  await page.getByRole("button", { name: "Unlock" }).click();
  await expect(page.getByRole("button", { name: `Profile menu, ${NAME}` })).toBeVisible({ timeout: 10000 });
  await page.goto("/settings?section=profile");
  await expect(region.getByText(`You're watching as ${NAME}`)).toBeVisible();
  await proof("switched-to-new-profile");

  step('"Switch profile" → "Default, …" (no PIN) to switch back');
  await region.getByRole("button", { name: "Switch profile" }).click();
  await switcher.getByRole("button", { name: /^Default\b/ }).click();
  await expect(page.getByRole("button", { name: "Profile menu, Default" })).toBeVisible({ timeout: 10000 });

  step(`click "Edit ${NAME}"; type "${NAME}'s PIN"; "Delete ${NAME}…"; "Delete permanently"`);
  await page.goto("/settings?section=profile");
  await region.getByRole("button", { name: `Edit ${NAME}` }).click();
  const edit = page.getByRole("dialog", { name: `Edit ${NAME}` });
  await edit.getByRole("textbox", { name: `${NAME}'s PIN` }).fill(PIN);
  await edit.getByRole("button", { name: `Delete ${NAME}…` }).click();
  await edit.getByRole("alertdialog", { name: `Delete ${NAME}?` }).getByRole("button", { name: "Delete permanently" }).click();
  await expect(region.getByRole("button", { name: `Edit ${NAME}` })).toHaveCount(0, { timeout: 10000 });
  await proof("profile-deleted");

  const after = (await api("GET", "/profiles")).body.profiles.map((p) => p.name);
  step(`API /profiles after delete: ${JSON.stringify(after)}`);
  if (after.includes(NAME)) throw new Error("profile still stored after delete");
};
