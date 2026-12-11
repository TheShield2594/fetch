// Settings › "Sync status" (admin, /settings?section=job-status): the
// server's scheduled jobs, the last time each ran and how long it took, with
// "Run now"; then "Refresh stalest metadata" (which needs TMDB). Runs the
// sign-in record cleanup by hand and checks its time in
// /settings/job-status moves on. Records what the metadata refresh says
// without TMDB.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
module.exports = async ({ page, api, proof, step, expect }) => {
  const runs = async () => (await api("GET", "/settings/job-status")).body;
  // A job is listed only after its first run, which the scheduler defers 2 min
  // after start-up (DEFERRED_FIRST_RUN_MS). On a younger stack, start one.
  if (!((await runs()).runs ?? []).length) {
    const kick = await api("POST", "/settings/jobs/auth-cleanup/run");
    for (let i = 0; i < 20 && !((await runs()).runs ?? []).length; i++) await new Promise((ok) => setTimeout(ok, 1000));
    step(`precondition (API): no job had run yet (stack under 2 min old); POST /settings/jobs/auth-cleanup/run → HTTP ${kick.status}`);
  }
  const before = await runs();
  const job = (b, name) => (b.runs ?? []).find((r) => r.job === name);
  step(`API /settings/job-status: failures ${before.failures?.length ?? 0}; runs ${JSON.stringify((before.runs ?? []).map((r) => ({ job: r.job, at: r.at, runnable: r.runnable })))}`);
  if (!(before.runs ?? []).some((r) => r.runnable)) throw new Error("precondition: no runnable job has run yet (even after starting auth-cleanup)");

  await page.goto("/settings");
  await page.getByRole("navigation", { name: "Settings sections" }).getByRole("link", { name: /^Sync status/ }).click();
  const region = page.getByRole("region", { name: "Sync status" });
  await expect(region.getByRole("heading", { name: "Sync status" })).toBeVisible();
  const label = (await region.locator("dt").allInnerTexts()).map((t) => t.trim());
  step(`Settings › "This server (admin)" › "Sync status": "${(await region.innerText()).split("\n").slice(1, 4).join(" · ")}"; jobs ${JSON.stringify(label)}`);
  await proof("sync-status");

  // Run now.
  const btn = region.getByRole("button", { name: /^Run .* now$/ }).first();
  const btnName = await btn.getAttribute("aria-label");
  await btn.click();
  await expect(region.getByRole("status").filter({ hasText: "Started. It runs with the others in its group." })).toBeVisible();
  let after = null;
  for (let i = 0; i < 20; i++) {
    await page.waitForTimeout(1000);
    const all = (await runs()).runs ?? [];
    // The first button is the first job listed; the one whose time moved is the one that ran.
    after = all.find((r) => r.at > (job(before, r.job)?.at ?? ""));
    if (after) break;
  }
  step(`"${btnName}" → "Started. It runs with the others in its group."; API: ${after ? `${after.job} last ran ${after.at} (was ${job(before, after.job)?.at})` : "no job's time moved in 20 s"}`);
  if (!after) throw new Error("Run now didn't run the job");
  await expect(region).toContainText(/just now|\d+s ago/, { timeout: 15000 });
  step(`about 5 s later the page reads the times again: "${(await region.locator("dd").first().innerText()).replace(/\s+/g, " ").trim()}"`);
  await proof("ran");

  // Refresh stalest metadata (needs TMDB).
  await region.getByRole("button", { name: "Refresh stalest metadata" }).click();
  // Scoped to the confirm: the page has another button named "Refresh now…".
  const confirm = region.getByRole("alertdialog", { name: "Refresh stalest metadata" });
  const go = confirm.getByRole("button", { name: "Refresh now", exact: true });
  await expect(go).toBeVisible();
  await go.click();
  const said = region.getByRole("alert").or(region.getByText(/Refreshed \d+ of/));
  await expect(said.first()).toBeVisible({ timeout: 30000 });
  step(`"Refresh stalest metadata" → confirm "Refresh now" → "${(await said.first().innerText()).trim()}"`);
  await proof("metadata-refresh");
};
