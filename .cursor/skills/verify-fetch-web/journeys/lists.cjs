// Create a custom list, share it, open the share link signed out, delete it.
// Needs a seeded run and `web.cjs RUN_ID signin` first.
const NAME = `Verify picks ${Date.now().toString(36)}`;
module.exports = async ({ page, ctx, env, proof, api, step, expect }) => {
  step("open /lists");
  await page.goto("/lists");
  await expect(page.getByRole("heading", { level: 1, name: "Lists" })).toBeVisible();

  step(`click "New list"; Name="${NAME}", Description="made by verify-fetch-web"; click "Create"`);
  await page.getByRole("button", { name: "New list" }).click();
  const dialog = page.getByRole("dialog", { name: "New list" });
  await dialog.getByRole("textbox", { name: "Name" }).fill(NAME);
  await dialog.getByRole("textbox", { name: "Description (optional)" }).fill("made by verify-fetch-web");
  await dialog.getByRole("button", { name: "Create" }).click();
  await expect(page.getByRole("heading", { level: 2, name: NAME })).toBeVisible();
  await expect(page).toHaveURL(/\/lists\?list=[0-9a-f-]{36}/);
  const listId = new URL(page.url()).searchParams.get("list");
  await proof("list-created");

  const stored = await api("GET", "/lists");
  const row = stored.body.lists?.find((l) => l.id === listId) ?? (Array.isArray(stored.body) ? stored.body.find((l) => l.id === listId) : undefined);
  step(`API GET /lists has ${listId}: ${JSON.stringify(row && { name: row.name, kind: row.kind, description: row.description })}`);
  if (!row || row.name !== NAME || row.kind !== "custom") throw new Error("list not stored as custom with that name");

  step('click "Make a share link"');
  await page.getByRole("button", { name: "Make a share link" }).click();
  const link = page.getByRole("region", { name: "Share this list" }).getByRole("textbox", { name: "Share link" });
  await expect(link).toHaveValue(new RegExp(`/shared/list/${listId}/`));
  const shareUrl = await link.inputValue();
  step(`share link: ${shareUrl}`);
  await proof("share-link");

  step("open the share link in a separate, signed-out browser context");
  const anon = await ctx.browser().newContext({ baseURL: env.BASE_URL });
  const anonPage = await anon.newPage();
  await anonPage.goto(shareUrl.replace(/^https?:\/\/[^/]+/, env.BASE_URL));
  await expect(anonPage.getByText(NAME).first()).toBeVisible({ timeout: 15000 });
  await proof("shared-page-signed-out", anonPage);
  await anon.close();

  step('click "More list actions" → "Delete list", then "Delete" in the inline confirmation');
  await page.getByRole("button", { name: "More list actions" }).click();
  await page.getByRole("button", { name: "Delete list" }).click();
  // The confirmation is inline: an alert `Delete "<name>"?` with "Delete" and "Cancel".
  await expect(page.getByRole("alert").filter({ hasText: `Delete "${NAME}"?` })).toBeVisible();
  await page.getByRole("button", { name: "Delete", exact: true }).click();
  await expect(page.getByRole("button", { name: new RegExp(`^${NAME}`) })).toHaveCount(0, { timeout: 10000 });
  await proof("list-deleted");

  const afterDelete = await api("GET", "/lists");
  const lists = afterDelete.body.lists ?? afterDelete.body;
  step(`API GET /lists after delete still has it: ${lists.some((l) => l.id === listId)}`);
  if (lists.some((l) => l.id === listId)) throw new Error("list still stored after delete");
  const shared = await fetch(`${env.API_URL}/shared/lists/${listId}/${shareUrl.split("/").pop()}`);
  step(`share URL API after delete: HTTP ${shared.status}`);
  if (shared.status !== 404) throw new Error("share link still answers after delete");
};
