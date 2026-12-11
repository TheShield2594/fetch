// Settings › "Language & region" (saves on change) and Settings › "About".
// Changes the metadata language (the admin's, server-wide), the streaming
// region, two "Show on Discover" services, Spoiler Protection and "Ask when I
// watched" (this browser only), each checked in /settings/preferences or the
// browser's storage, and after a reload; then About's version against /version.
// Everything is put back at the end.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
module.exports = async ({ page, api, must, tidy, proof, step, expect }) => {
  const prefs = async () => (await must("GET", "/settings/preferences")).body;
  const p0 = await prefs();
  step(`API /settings/preferences: ${JSON.stringify({ language: p0.language, region: p0.region, spoilerProtection: p0.spoilerProtection, streamingProviders: p0.streamingProviders, availableProviders: p0.availableProviders?.length })}`);
  const r = page.getByRole("region", { name: "Language & region" });
  const saved = r.getByText("Saved", { exact: true });

  try {
    await page.goto("/settings?section=preferences");
    const lang = r.getByRole("combobox", { name: "Metadata language" });
    await expect(lang).toHaveValue(p0.language);
    await proof("before");

    // Language: the filter narrows the list, then pick German (Germany).
    await r.getByRole("searchbox", { name: "Filter languages" }).fill("german");
    const langOpts = await lang.locator("option").allTextContents();
    step(`"Filter languages" "german" leaves ${JSON.stringify(langOpts.slice(0, 8))}`);
    await lang.selectOption({ value: "de-DE" });
    await expect(saved).toBeVisible({ timeout: 10000 });
    // Region: by the filter too.
    await r.getByRole("searchbox", { name: "Filter regions" }).fill("germany");
    const region = r.getByRole("combobox", { name: "Streaming region" });
    await region.selectOption({ value: "DE" });
    await expect.poll(async () => (await prefs()).region).toBe("DE");
    // Show on Discover: two services.
    const discover = r.getByRole("group", { name: "Show on Discover" });
    for (const name of ["Netflix", "Max"]) await discover.getByRole("checkbox", { name, exact: true }).click();
    await expect.poll(async () => (await prefs()).streamingProviders?.length).toBe(2);
    // Spoiler Protection.
    await r.getByRole("switch", { name: /Spoiler Protection/ }).click();
    await expect.poll(async () => (await prefs()).spoilerProtection).toBe(true);
    const p1 = await prefs();
    step(`Metadata language → "de-DE", "Filter regions" "germany" → Streaming region DE, "Show on Discover" ticks Netflix and Max, "Spoiler Protection" on: each saved as it changed ("Saved"); API ${JSON.stringify({ language: p1.language, region: p1.region, streamingProviders: p1.streamingProviders, spoilerProtection: p1.spoilerProtection })}`);
    if (p1.language !== "de-DE" || p1.region !== "DE" || !p1.streamingProviders.includes("netflix") || !p1.streamingProviders.includes("max")) throw new Error("a preference didn't reach the API");

    // Ask when I watched: this browser's only.
    const ask = r.getByRole("switch", { name: /Ask when I watched/ });
    const askBefore = await ask.isChecked();
    await ask.click();
    await expect(ask).toBeChecked({ checked: !askBefore });
    const stored = await page.evaluate(() => Object.fromEntries(Object.entries(localStorage).filter(([k]) => /watch.?date/i.test(k))));
    step(`"Ask when I watched" ${askBefore ? "on → off" : "off → on"}: kept in this browser's localStorage ${JSON.stringify(stored)}, not in the API (keys: ${JSON.stringify(Object.keys(await prefs()))})`);
    await proof("changed");

    await page.reload();
    await expect(r.getByRole("combobox", { name: "Metadata language" })).toHaveValue("de-DE");
    await expect(r.getByRole("combobox", { name: "Streaming region" })).toHaveValue("DE");
    await expect(r.getByRole("switch", { name: /Spoiler Protection/ })).toBeChecked();
    await expect(r.getByRole("switch", { name: /Ask when I watched/ })).toBeChecked({ checked: !askBefore });
    step(`after a reload: de-DE, DE, Spoiler Protection on, "Ask when I watched" as set`);
    await proof("after-reload");
    await r.getByRole("switch", { name: /Ask when I watched/ }).click();

    // About.
    await page.getByRole("navigation", { name: "Settings sections" }).getByRole("link", { name: "About" }).click();
    const about = page.getByRole("region", { name: "About" });
    await expect(about.getByText(/^Fetch v/)).toBeVisible();
    const shown = (await about.getByText(/^Fetch v/).innerText()).trim();
    const ver = (await must("GET", "/version")).body;
    step(`Settings › About: "${shown}"; API /version ${JSON.stringify(ver)}`);
    if (!ver.server || shown !== `Fetch v${ver.server}`) throw new Error("About's version isn't the server's");
    await proof("about");
  } finally {
    // The language is server-wide: retry a 429, then read the values back.
    const want = { language: p0.language, region: p0.region, spoilerProtection: p0.spoilerProtection, streamingProviders: p0.streamingProviders };
    await tidy("preferences put back", async () => {
      let back;
      for (let i = 0; i < 3; i++) {
        back = await api("POST", "/settings/preferences", want);
        if (back.status !== 429) break;
        await new Promise((ok) => setTimeout(ok, 15000));
      }
      if (back.status >= 300) throw new Error(`POST /settings/preferences → HTTP ${back.status}`);
      const now = await prefs();
      const same = now.language === want.language && now.region === want.region && now.spoilerProtection === want.spoilerProtection
        && JSON.stringify([...(now.streamingProviders ?? [])].sort()) === JSON.stringify([...(want.streamingProviders ?? [])].sort());
      if (!same) throw new Error(`read back ${JSON.stringify({ language: now.language, region: now.region, spoilerProtection: now.spoilerProtection, streamingProviders: now.streamingProviders })}`);
      return `HTTP ${back.status}, read back as before`;
    });
  }
};
