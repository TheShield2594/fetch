// Settings › "AI recommendations": the account's own OpenAI-compatible model,
// which picks titles for Discover. A stand-in chat-completions server on
// loopback plays the provider (the admin's server-side requests may reach
// loopback). Provider "Custom": the endpoint, a made-up key, a model →
// "Test Connection" (the stand-in sees the key and the model, and answers
// "OK") → "Save Config". After a reload the key is not sent back to the page,
// and a second test still reaches the stand-in with it (the server fills in
// the saved key). The website has no picks-refresh button (Discover's AI row
// asks for picks, and it needs TMDB), so the refresh and the picks are read
// through the API: that shows what the app sends the model, not a web action.
// The stand-in proves the app's side only, never a real provider's. Last, "Remove" → confirm → "Not configured".
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
const http = require("http");

const SUFFIX = Date.now().toString(36).slice(-5);
// A made-up key for the stand-in to check; never printed.
const KEY = `sk-verify-${SUFFIX}-0000000000`;
const MODEL = "verify-model-1";

module.exports = async ({ page, api, must, tidy, proof, step, expect }) => {
  const got = [];
  const server = http.createServer((req, res) => {
    let body = "";
    req.on("data", (c) => (body += c));
    req.on("end", () => {
      let j = {};
      try { j = JSON.parse(body); } catch {}
      const prompt = (j.messages ?? []).map((m) => m.content).join("\n");
      got.push({ method: req.method, path: req.url, auth: req.headers.authorization ?? null, model: j.model ?? null, prompt });
      const isTest = /single word OK/.test(prompt);
      const content = isTest ? "OK" : JSON.stringify([{ title: "Paprika", year: 2006, type: "movie", reason: "Dreams again" }]);
      res.writeHead(200, { "content-type": "application/json" });
      res.end(JSON.stringify({ id: "x", object: "chat.completion", model: j.model, choices: [{ index: 0, message: { role: "assistant", content }, finish_reason: "stop" }] }));
    });
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const URL = `http://127.0.0.1:${server.address().port}/v1/chat/completions`;
  const brief = (g) => ({ path: g.path, auth: g.auth === `Bearer ${KEY}` ? "Bearer <the key>" : g.auth, model: g.model, prompt: g.prompt.replace(/\s+/g, " ").slice(0, 100) });
  const cfg0 = (await must("GET", "/ai/config")).body;
  if (cfg0?.config ?? cfg0?.url) throw new Error(`precondition: an AI provider is already configured (${JSON.stringify(cfg0).slice(0, 120)})`);
  const shot = async (name) => {
    await page.evaluate((k) => document.querySelectorAll("input,textarea").forEach((el) => { if (el.value.includes(k)) el.value = el.value.split(k).join("[masked]"); }), KEY);
    await proof(name);
  };

  try {
    await page.goto("/settings?section=ai");
    const r = page.getByRole("region", { name: "AI recommendations" });
    await expect(r.getByText("Not configured")).toBeVisible();
    await r.getByRole("combobox", { name: "Provider" }).selectOption({ label: "Custom" });
    await r.getByRole("textbox", { name: "Endpoint URL" }).fill(URL);
    await r.getByRole("textbox", { name: "API Key" }).fill(KEY);
    await r.getByRole("textbox", { name: "Model" }).fill(MODEL);
    await shot("form-filled");
    await r.getByRole("button", { name: "Test Connection" }).click();
    const said = r.getByText(/^Connected\.|Test failed|failed|not an allowed/i).first();
    await expect(said).toBeVisible({ timeout: 20000 });
    const t1 = (await said.innerText()).trim();
    step(`Settings › "AI recommendations": Provider "Custom", "Endpoint URL" ${URL} (the stand-in), "API Key" (made up, masked), "Model" ${MODEL} → "Test Connection" → "${t1}"; the stand-in got ${JSON.stringify(got.map(brief))}`);
    if (!t1.startsWith("Connected.") || got.length !== 1 || got[0].auth !== `Bearer ${KEY}` || got[0].model !== MODEL) throw new Error("the test didn't reach the stand-in with the key and model");
    await shot("tested");

    await r.getByRole("button", { name: "Save Config" }).click();
    await expect(r.getByText("Configured", { exact: true })).toBeVisible({ timeout: 15000 });
    const cfg = (await must("GET", "/ai/config")).body;
    const leaks = JSON.stringify(cfg).includes(KEY);
    step(`"Save Config" → "Configured"; API GET /ai/config holds the key in clear: ${leaks} (${JSON.stringify(cfg).replace(KEY, "<KEY>").slice(0, 220)})`);
    if (leaks) throw new Error("GET /ai/config sends the saved key back");

    await page.reload();
    await expect(r.getByText("Configured", { exact: true })).toBeVisible({ timeout: 15000 });
    const keyBox = await r.getByRole("textbox", { name: "API Key" }).inputValue();
    const n = got.length;
    await r.getByRole("button", { name: "Test Connection" }).click();
    await expect(r.getByText(/^Connected\./)).toBeVisible({ timeout: 20000 });
    step(`after a reload the "API Key" box holds ${keyBox === KEY ? "THE KEY" : JSON.stringify(keyBox)}; "Test Connection" again → connected, and the stand-in got the real key: ${got[n]?.auth === `Bearer ${KEY}`}`);
    if (keyBox === KEY || got[n]?.auth !== `Bearer ${KEY}`) throw new Error("the saved key was shown, or not used for the test");
    await shot("saved");

    // The picks: what the refresh sends and gives back (titles need TMDB to resolve).
    const m = got.length;
    const ref = await must("POST", "/recommendations/ai/refresh");
    await new Promise((ok) => setTimeout(ok, 2000));
    const recs = await must("GET", "/recommendations/ai?type=movie");
    step(`API readback (no web button for this): POST /recommendations/ai/refresh → HTTP ${ref.status} ${JSON.stringify(ref.body).slice(0, 160)}; the stand-in got ${got.length - m} request(s) ${JSON.stringify(got.slice(m).map(brief))}; GET /recommendations/ai?type=movie → HTTP ${recs.status} ${JSON.stringify(recs.body).slice(0, 200)}`);
    if (ref.body?.refreshed !== true) throw new Error("the refresh didn't answer {refreshed: true}");
    if (!Array.isArray(recs.body?.metas)) throw new Error("the picks read has no metas list");
    const asked = got.slice(m).filter((g) => /recommendation engine/i.test(g.prompt));
    if (asked.length < 1 || asked.some((g) => g.auth !== `Bearer ${KEY}` || g.model !== MODEL)) throw new Error("the picks request didn't reach the stand-in with the key, the model and the recommendation prompt");

    await r.getByRole("button", { name: "Remove", exact: true }).click();
    const confirm = r.getByRole("group", { name: "Remove the AI configuration?" }).or(r.getByRole("alertdialog", { name: "Remove the AI configuration?" }));
    await expect(confirm).toBeVisible();
    await proof("remove-confirm");
    await confirm.getByRole("button", { name: "Remove", exact: true }).click();
    await expect(r.getByText("Not configured")).toBeVisible({ timeout: 15000 });
    await proof("removed");
    const gone = (await must("GET", "/ai/config")).body;
    step(`"Remove" → confirm "Remove the AI configuration?" → "Remove": "Not configured"; API GET /ai/config → ${JSON.stringify(gone).slice(0, 120)}`);
    if (gone?.config ?? gone?.url) throw new Error("Remove didn't clear the config");
  } catch (e) {
    // The run's own failure proof is of this page: blank the secret first.
    await page.evaluate((k) => document.querySelectorAll("input,textarea").forEach((el) => { if (el.value.includes(k)) el.value = "[masked]"; }), KEY).catch(() => {});
    throw e;
  } finally {
    server.close();
    await tidy("AI config", async () => {
      const left = (await must("GET", "/ai/config")).body;
      if (left?.config ?? left?.url) { await must("DELETE", "/ai/config"); return "DELETE /ai/config"; }
    });
  }
};
