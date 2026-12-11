// Settings › "Sync status" (admin, /settings?section=job-status): the
// server's scheduled jobs, the last time each ran and how long it took, with
// "Run now"; then "Refresh stalest metadata" (which needs TMDB). Runs the
// sign-in record cleanup by hand and checks its time in
// /settings/job-status moves on. Records what the metadata refresh says
// without TMDB.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
module.exports = async ({ page, must, proof, step, expect }) => {
  const runs = async () => (await must("GET", "/settings/job-status")).body;
  const JOB = "auth-cleanup";
  const LABEL = "Sign-in record cleanup";
  const job = (b, name) => (b.runs ?? []).find((r) => r.job === name);
  // A job is listed only after its first run, which the scheduler defers 2 min
  // after start-up (DEFERRED_FIRST_RUN_MS). On a younger stack, start ours.
  if (!job(await runs(), JOB)) {
    const kick = await must("POST", `/settings/jobs/${JOB}/run`);
    for (let i = 0; i < 20 && !job(await runs(), JOB); i++) await new Promise((ok) => setTimeout(ok, 1000));
    step(`precondition (API): ${JOB} hadn't run yet (stack under 2 min old); POST /settings/jobs/${JOB}/run → HTTP ${kick.status}`);
  }
  const before = await runs();
  step(`API /settings/job-status: failures ${before.failures?.length ?? 0}; runs ${JSON.stringify((before.runs ?? []).map((r) => ({ job: r.job, at: r.at, runnable: r.runnable })))}`);
  if (!job(before, JOB)?.runnable) throw new Error(`precondition: ${JOB} isn't listed as runnable (even after starting it)`);

  await page.goto("/settings");
  await page.getByRole("navigation", { name: "Settings sections" }).getByRole("link", { name: /^Sync status/ }).click();
  const region = page.getByRole("region", { name: "Sync status" });
  await expect(region.getByRole("heading", { name: "Sync status" })).toBeVisible();
  const label = (await region.locator("dt").allInnerTexts()).map((t) => t.trim());
  step(`Settings › "This server (admin)" › "Sync status": "${(await region.innerText()).split("\n").slice(1, 4).join(" · ")}"; jobs ${JSON.stringify(label)}`);
  await proof("sync-status");

  // Run now, on one named job (the list is ordered by last run, so not "the first").
  const row = region.locator(`dt:text-is("${LABEL}") + dd`);
  const btnName = `Run ${LABEL} now`;
  // The page reads the times again 5 s after the click (REFRESH_AFTER_RUN_MS):
  // wait for that read itself, not for text that may already say "just now".
  const clickedAt = Date.now();
  const reread = page.waitForResponse((r) => /\/settings\/job-status$/.test(new URL(r.url()).pathname) && r.request().method() === "GET" && Date.now() - clickedAt > 3000, { timeout: 30000 });
  await region.getByRole("button", { name: btnName }).click();
  await expect(region.getByRole("status").filter({ hasText: "Started. It runs with the others in its group." })).toBeVisible();
  let after = null;
  for (let i = 0; i < 20; i++) {
    await page.waitForTimeout(1000);
    const mine = job(await runs(), JOB);
    if (mine && mine.at > job(before, JOB).at) { after = mine; break; }
  }
  step(`"${btnName}" → "Started. It runs with the others in its group."; API: ${JOB} ${after ? `last ran ${after.at} (was ${job(before, JOB).at})` : "time didn't move in 20 s"}`);
  if (!after) throw new Error("Run now didn't run the job");
  const seen = job(await (await reread).json(), JOB);
  // formatDuration: under a second reads "<n> ms".
  const want = seen && seen.durationMs < 1000 ? `${seen.durationMs} ms` : null;
  if (!seen || seen.at <= job(before, JOB).at) throw new Error("the page's reread didn't carry the new run");
  if (want) await expect(row).toContainText(want, { timeout: 5000 });
  await expect(row).toContainText(/just now|\d+s ago/);
  step(`about 5 s later the page reads the times again (GET /settings/job-status: ${JOB} at ${seen.at}, ${seen.durationMs} ms): the row reads "${(await row.innerText()).replace(/\s+/g, " ").trim()}"`);
  await proof("ran");

  // Refresh stalest metadata (needs TMDB once the library has titles).
  await region.getByRole("button", { name: "Refresh stalest metadata" }).click();
  // Scoped to the confirm: the page has another button named "Refresh now…".
  const confirm = region.getByRole("alertdialog", { name: "Refresh stalest metadata" });
  const go = confirm.getByRole("button", { name: "Refresh now", exact: true });
  await expect(go).toBeVisible();
  await proof("metadata-confirm");
  await go.click();
  // Two right answers: the result line (an empty library needs no TMDB), or the
  // missing-TMDB alert. Any other alert is a failure.
  const ok = region.getByText(/Refreshed \d+ of the \d+ stalest items \(\d+ in library\)/);
  const alert = region.getByRole("alert");
  await expect(ok.or(alert).first()).toBeVisible({ timeout: 30000 });
  const said = (await (await ok.count() ? ok : alert).first().innerText()).trim();
  step(`"Refresh stalest metadata" → confirm "Refresh now" → "${said}"`);
  if (!(await ok.count()) && said !== "Add a TMDB API key in Settings to load movie and show details.") throw new Error(`unexpected metadata refresh error: "${said}"`);
  await proof("metadata-refresh");
};
