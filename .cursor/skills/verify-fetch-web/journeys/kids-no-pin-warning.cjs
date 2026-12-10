// With a kids profile and an unprotected grown-up profile, Settings › Profiles
// warns that the kid can switch into the grown-up one. Following the warning's
// button to set a PIN removes the warning, and the kid then meets a PIN prompt.
// Restores the baseline at the end (Default without a PIN, kids profile gone),
// because `web.cjs signin` and the other journeys expect an unprotected Default.
// Needs a seeded run and `web.cjs RUN_ID signin` first (signed in as Default).
const KID = `Kid ${Date.now().toString(36).slice(-5)}`;
const PIN = "1357";
module.exports = async ({ page, proof, api, step, expect }) => {
  const profiles = async () => (await api("GET", "/profiles")).body.profiles;
  if ((await profiles()).find((p) => p.name === "Default")?.hasPin) throw new Error("precondition: Default must have no PIN");

  // Precondition: a kids profile (creating one in the UI is kids-profiles.cjs).
  const made = await api("POST", "/profiles", { name: KID, parental: { isKidsProfile: true } });
  if (made.status !== 201) throw new Error(`precondition kids profile: ${made.status}`);
  step(`precondition: kids profile "${KID}" via API`);

  step("open /settings?section=profile as Default");
  await page.goto("/settings?section=profile");
  const region = page.getByRole("region", { name: "Profiles" });
  const warning = region.getByText("A kids profile can switch into");
  await expect(warning).toBeVisible();
  await expect(region).toContainText("A kids profile can switch into Default on this website, because it has no PIN.");
  await expect(region.getByRole("button", { name: "Set a PIN for Default" })).toBeVisible();
  await proof("warning-shown");

  step('click "Set a PIN for Default": dialog "Edit Default" opens; "Set a PIN"; PIN and "PIN, again" = 1357; "Save PIN"');
  await region.getByRole("button", { name: "Set a PIN for Default" }).click();
  const edit = page.getByRole("dialog", { name: "Edit Default" });
  const pinRegion = edit.getByRole("region", { name: "PIN" });
  await pinRegion.getByRole("button", { name: "Set a PIN" }).click();
  await pinRegion.getByRole("textbox", { name: "PIN", exact: true }).fill(PIN);
  await pinRegion.getByRole("textbox", { name: "PIN, again" }).fill(PIN);
  await proof("set-pin-form");
  await pinRegion.getByRole("button", { name: "Save PIN" }).click();
  await expect(edit).toHaveCount(0, { timeout: 10000 });
  const def = (await profiles()).find((p) => p.name === "Default");
  step(`API /profiles: Default hasPin = ${def.hasPin}`);
  if (!def.hasPin) throw new Error("PIN not stored");
  await expect(warning).toHaveCount(0);
  step("warning and its button are gone from Settings › Profiles");
  await proof("warning-gone");

  // A PIN set on the profile in use: the next page load asks who's watching.
  step("reload: the profile picker lists Default as PIN protected; pick the kids profile");
  await page.reload();
  await expect(page.getByRole("heading", { level: 1, name: "Who's watching?" })).toBeVisible({ timeout: 10000 });
  await expect(page.getByRole("button", { name: "Default, PIN protected" })).toBeVisible();
  await proof("picker-default-protected");
  await page.getByRole("button", { name: `${KID}, kids profile` }).click();
  await expect(page.getByRole("button", { name: `Profile menu, ${KID}` })).toBeVisible({ timeout: 10000 });

  step('as the kid: /settings gate → "Switch profile" → "Default, PIN protected": a PIN prompt, not Default');
  await page.goto("/settings");
  await page.getByRole("main").getByRole("button", { name: "Switch profile" }).click();
  await page.getByRole("dialog", { name: "Switch profile" }).getByRole("button", { name: "Default, PIN protected" }).click();
  await expect(page.getByRole("heading", { level: 2, name: "Enter PIN for Default" })).toBeVisible();
  await expect(page.getByRole("button", { name: `Profile menu, ${KID}` })).toBeVisible();
  await proof("kid-meets-pin-prompt");

  step(`enter ${PIN}, "Unlock": now Default`);
  await page.getByRole("textbox", { name: "PIN", exact: true }).fill(PIN);
  await page.getByRole("button", { name: "Unlock" }).click();
  await expect(page.getByRole("button", { name: "Profile menu, Default" })).toBeVisible({ timeout: 10000 });

  // Restore the baseline: remove Default's PIN, delete the kids profile.
  step(`restore: "Edit Default" → "Remove PIN" → "Current PIN" = ${PIN} → "Remove PIN"; delete "${KID}" via API`);
  await page.goto("/settings?section=profile");
  await region.getByRole("button", { name: "Edit Default" }).click();
  await pinRegion.getByRole("button", { name: "Remove PIN" }).click();
  await pinRegion.getByRole("textbox", { name: "Current PIN" }).fill(PIN);
  await proof("remove-pin");
  await pinRegion.getByRole("button", { name: "Remove PIN" }).click();
  await expect.poll(async () => (await profiles()).find((p) => p.name === "Default").hasPin, { timeout: 10000 }).toBe(false);
  if (await edit.count()) await edit.getByRole("button", { name: "Cancel" }).last().click();
  await api("DELETE", `/profiles/${made.body.profile.id}`);
  const after = await profiles();
  step(`API after restore: ${JSON.stringify(after.map((p) => [p.name, p.hasPin]))}`);
  if (after.some((p) => p.name === KID)) throw new Error("kids profile not removed");
};
