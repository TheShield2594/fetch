// Settings › "Media servers" (`/settings?section=media-servers`): a
// profile's Jellyfin sign-in, its libraries, the import of what was watched
// there, a play marked played there, and Remove. The server address is one the
// user types, so a stand-in Jellyfin on loopback plays the server (the admin's
// profiles may reach loopback). It speaks the few endpoints Fetch calls:
// /System/Info/Public, /Users/AuthenticateByName, /UserViews, /Items,
// /UserPlayedItems/<id> and /Sessions/Logout. The stand-in proves the app's
// side (what it sends, how it shows the answer), never a real Jellyfin's.
// Plex signs in through plex.tv (a code), which no stand-in may play: not here.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin; Default's history
// empty and no media server signed in).
const http = require("http");

const SUFFIX = Date.now().toString(36).slice(-5);
// Made up for the stand-in to check; never printed.
const PASSWORD = `jf-verify-${SUFFIX}`;
const TOKEN = `jftoken${SUFFIX}0000000000`;
const USER = "verify-viewer";
const SERVER_NAME = "Verify Jellyfin";
const LABEL = `${SERVER_NAME} (Jellyfin)`;
const USER_ID = "user-verify-1";

// What the stand-in's user has: one film watched (dated), one stopped part way,
// one not watched yet (marked played later from Fetch), and one episode watched.
const FILMS = [
  { Id: "item-paprika", Name: "Paprika", ProviderIds: { Imdb: "tt0851578" }, RunTimeTicks: 54_000_000_000, UserData: { Played: true, PlayCount: 1, LastPlayedDate: "2026-12-01T20:00:00.0000000Z" } },
  { Id: "item-perfect-blue", Name: "Perfect Blue", ProviderIds: { Imdb: "tt0156887" }, RunTimeTicks: 48_600_000_000, UserData: { Played: false, PlaybackPositionTicks: 12_000_000_000, LastPlayedDate: "2026-12-02T21:00:00.0000000Z" } },
  { Id: "item-tokyo-godfathers", Name: "Tokyo Godfathers", ProviderIds: { Imdb: "tt0388473" }, RunTimeTicks: 55_800_000_000, UserData: { Played: false } },
];
const SERIES = [{ Id: "item-mushishi", Name: "Mushi-shi", ProviderIds: { Imdb: "tt0807832" } }];
const EPISODES = [
  { Id: "item-mushishi-s1e1", Name: "The Green Seat", SeriesId: "item-mushishi", SeriesName: "Mushi-shi", ParentIndexNumber: 1, IndexNumber: 1, RunTimeTicks: 14_400_000_000, UserData: { Played: true, PlayCount: 1, LastPlayedDate: "2026-12-03T19:00:00.0000000Z" } },
];
const VIEWS = [
  { Id: "lib-films", Name: "Films", CollectionType: "movies" },
  { Id: "lib-shows", Name: "Shows", CollectionType: "tvshows" },
  // Not a film or series library: Fetch leaves it out.
  { Id: "lib-music", Name: "Music", CollectionType: "music" },
];

module.exports = async ({ page, must, tidy, proof, step, expect }) => {
  const got = [];
  const server = http.createServer((req, res) => {
    let body = "";
    req.on("data", (c) => (body += c));
    req.on("end", () => {
      const url = new URL(req.url, "http://stand-in");
      const auth = req.headers.authorization ?? "";
      const tokenOk = auth.includes(`Token="${TOKEN}"`);
      got.push({ method: req.method, path: url.pathname, query: Object.fromEntries(url.searchParams), client: /Client="Fetch"/.test(auth), token: tokenOk });
      const send = (status, json) => {
        res.writeHead(status, { "content-type": "application/json" });
        res.end(json === undefined ? "" : JSON.stringify(json));
      };
      if (url.pathname === "/System/Info/Public") return send(200, { ServerName: SERVER_NAME, Version: "10.10.3", Id: "srv-verify", ProductName: "Jellyfin Server" });
      if (url.pathname === "/Users/AuthenticateByName" && req.method === "POST") {
        let j = {};
        try { j = JSON.parse(body); } catch {}
        if (j.Username !== USER || j.Pw !== PASSWORD) return send(401, { error: "bad password" });
        return send(200, { AccessToken: TOKEN, ServerId: "srv-verify", User: { Id: USER_ID, Name: USER } });
      }
      if (!tokenOk) return send(401, { error: "no token" });
      if (url.pathname === "/UserViews") return send(200, { Items: VIEWS });
      if (url.pathname === "/Items") {
        const type = url.searchParams.get("includeItemTypes");
        const parent = url.searchParams.get("parentId");
        let items = type === "Movie" ? FILMS : type === "Series" ? SERIES : type === "Episode" ? EPISODES : [];
        if (parent === "lib-films" && type !== "Movie") items = [];
        if (parent === "lib-shows" && type === "Movie") items = [];
        return send(200, { Items: items, TotalRecordCount: items.length });
      }
      if (url.pathname.startsWith("/UserPlayedItems/") && req.method === "POST") return send(200, { Played: true });
      if (url.pathname === "/Sessions/Logout" && req.method === "POST") return send(204);
      return send(404, { error: "not in the stand-in" });
    });
  });
  await new Promise((ok) => server.listen(0, "127.0.0.1", ok));
  const ADDRESS = `http://127.0.0.1:${server.address().port}`;
  const brief = (g) => `${g.method} ${g.path}${g.token ? " (token)" : ""}`;
  const servers = async () => (await must("GET", "/media-servers")).body?.servers ?? [];
  const history = async () => {
    const h = (await must("GET", "/watch/history?limit=200")).body?.history;
    if (!Array.isArray(h)) throw new Error("GET /watch/history has no history list");
    return h;
  };
  if ((await servers()).length) throw new Error("precondition: a media server is already signed in on Default");
  if ((await history()).length) throw new Error("precondition: Default's watch history isn't empty");
  if (((await must("GET", "/playback")).body?.playback ?? []).length) throw new Error("precondition: Default has resume points");
  const shot = async (name) => {
    await page.evaluate((secret) => document.querySelectorAll("input").forEach((el) => { if (el.value.includes(secret)) el.value = "[masked]"; }), PASSWORD);
    await proof(name);
  };

  try {
    await page.goto("/settings?section=media-servers");
    const form = page.getByRole("form", { name: "Sign in to Jellyfin" });
    await expect(form).toBeVisible({ timeout: 15000 });
    await form.getByRole("textbox", { name: "Jellyfin server address" }).fill(ADDRESS);
    await form.getByRole("textbox", { name: "Jellyfin user name" }).fill(USER);

    // A wrong password first: the stand-in refuses it, and the page says so.
    await form.getByLabel("Jellyfin password").fill(`${PASSWORD}-wrong`);
    await form.getByRole("button", { name: "Sign in to Jellyfin" }).click();
    const refused = form.getByRole("alert");
    await expect(refused).toBeVisible({ timeout: 20000 });
    const refusedText = (await refused.innerText()).trim();
    step(`Settings › "Media servers" › "Sign in to Jellyfin": address ${ADDRESS} (the stand-in), user ${USER}, a wrong password (masked) → "Sign in to Jellyfin" → alert "${refusedText}"; the stand-in got ${JSON.stringify(got.map(brief))}`);
    if (!got.some((g) => g.path === "/Users/AuthenticateByName")) throw new Error("the sign-in didn't reach the stand-in");
    if ((await servers()).length) throw new Error("a refused sign-in was saved");
    await shot("refused");

    // The right password.
    const n0 = got.length;
    await form.getByLabel("Jellyfin password").fill(PASSWORD);
    await form.getByRole("button", { name: "Sign in to Jellyfin" }).click();
    const list = page.getByRole("list", { name: "Signed-in servers" });
    await expect(list.getByText(LABEL, { exact: true })).toBeVisible({ timeout: 20000 });
    await expect(list.getByText(`Signed in as ${USER}`, { exact: false })).toBeVisible();
    const libs = list.getByRole("group", { name: "Libraries to read" });
    await expect(libs.getByRole("checkbox", { name: /Films/ })).toBeChecked();
    await expect(libs.getByRole("checkbox", { name: /Shows/ })).toBeChecked();
    const music = await libs.getByRole("checkbox", { name: /Music/ }).count();
    // The sidebar's status for the section follows the sign-in without a reload.
    const railLink = page.getByRole("link", { name: /^Media servers ,/ });
    await expect(railLink).toHaveAccessibleName(/1 server/, { timeout: 15000 });
    const rail = await railLink.getAttribute("aria-label") ?? (await railLink.innerText());
    const s1 = (await servers())[0];
    const leaks = JSON.stringify(s1 ?? {}).includes(TOKEN);
    step(`the right password → "Sign in to Jellyfin": the list "Signed-in servers" shows "${LABEL}", "Signed in as ${USER} · Not synced yet", "Libraries to read" Films and Shows ticked, Music offered: ${music > 0}, sidebar link (no reload) "${rail.replace(/\s+/g, " ").trim()}"; the stand-in got ${JSON.stringify(got.slice(n0).map(brief))}; API GET /media-servers → ${JSON.stringify({ provider: s1?.provider, serverName: s1?.serverName, userName: s1?.userName, libraries: s1?.libraries })}, holds the server's token: ${leaks}`);
    if (music > 0) throw new Error("a music library was offered");
    if (!s1 || s1.provider !== "jellyfin" || s1.userName !== USER) throw new Error("the sign-in wasn't saved");
    if (leaks) throw new Error("GET /media-servers sends the server's token back");
    if (!got.slice(n0).some((g) => g.path === "/UserViews" && g.token)) throw new Error("the libraries weren't read with the token");
    if ((await form.getByLabel("Jellyfin password").inputValue()) !== "") throw new Error("the password box kept the password");
    await shot("signed-in");

    // Sync: what the user watched there comes in.
    const n1 = got.length;
    await list.getByRole("button", { name: `Sync ${LABEL}` }).click();
    const summary = list.getByRole("status");
    await expect(summary).toBeVisible({ timeout: 30000 });
    const summaryText = (await summary.innerText()).trim();
    await expect(list.getByText(/Synced /)).toBeVisible();
    const h = (await history()).map((e) => `${e.imdbId ?? e.seriesImdbId}${e.type === "episode" ? ` S${e.season}E${e.episode}` : ""} ${e.watchedAt}`).sort();
    const resume = (await must("GET", "/playback")).body?.playback ?? [];
    const resumeIds = resume.map((r) => `${r.imdbId} ${r.positionSeconds ?? r.position ?? "?"}s`);
    step(`"Sync ${LABEL}" → status "${summaryText}"; the stand-in got ${JSON.stringify(got.slice(n1).map((g) => `${brief(g)}${g.query.includeItemTypes ? ` ${g.query.includeItemTypes}` : ""}`))}; API GET /watch/history → ${JSON.stringify(h)}; GET /playback → ${JSON.stringify(resumeIds)}`);
    if (summaryText !== "Brought in 1 film, 1 episode, 1 to resume.") throw new Error(`unexpected sync summary: ${summaryText}`);
    if (!h.some((x) => x.startsWith("tt0851578 2026-12-01T20:00:00")) || !h.some((x) => x.startsWith("tt0807832 S1E1 2026-12-03T19:00:00"))) throw new Error("the watched film and episode weren't imported with their dates");
    if (h.length !== 2) throw new Error("the sync imported something not watched");
    if (!JSON.stringify(resumeIds).includes("tt0156887")) throw new Error("the resume point wasn't imported");
    await shot("synced");

    // A second sync adds nothing.
    await list.getByRole("button", { name: `Sync ${LABEL}` }).click();
    await expect(summary).toHaveText("Nothing new on the server.", { timeout: 30000 });
    step(`"Sync ${LABEL}" again → status "Nothing new on the server."; history still ${(await history()).length} watches`);
    if ((await history()).length !== 2) throw new Error("a second sync added plays");

    // A play recorded in Fetch is marked played there. The website marks a
    // title watched from its title page, which needs TMDB, so the play is
    // recorded through the API (as a TV would); what is verified is the push.
    const n2 = got.length;
    await must("POST", "/watch", { type: "movie", imdbId: "tt0388473", name: "Tokyo Godfathers" });
    let pushed = null;
    for (let i = 0; i < 20 && !pushed; i++) {
      pushed = got.slice(n2).find((g) => g.method === "POST" && g.path === "/UserPlayedItems/item-tokyo-godfathers");
      if (!pushed) await new Promise((ok) => setTimeout(ok, 250));
    }
    step(`API readback (no web button for this without TMDB): POST /watch tt0388473 → the stand-in got ${JSON.stringify(got.slice(n2).map((g) => `${brief(g)}${g.query.userId ? ` userId=${g.query.userId}` : ""}`))}`);
    if (!pushed || !pushed.token || pushed.query.userId !== USER_ID) throw new Error("the play wasn't marked played on the stand-in with the user's token");

    // Leave Shows out.
    // The box follows the saved list, so it flips once the website has taken the choice.
    await libs.getByRole("checkbox", { name: /Shows/ }).click();
    await expect(libs.getByRole("checkbox", { name: /Shows/ })).not.toBeChecked({ timeout: 15000 });
    const chosen = ((await servers())[0]?.libraries ?? []).map((l) => `${l.name}:${l.selected}`);
    step(`"Libraries to read": untick Shows; API GET /media-servers libraries → ${JSON.stringify(chosen)}`);
    if (JSON.stringify(chosen) !== '["Films:true","Shows:false"]') throw new Error("the library choice wasn't saved");
    await page.reload();
    await expect(page.getByRole("list", { name: "Signed-in servers" }).getByRole("checkbox", { name: /Shows/ })).not.toBeChecked({ timeout: 15000 });
    step("after a reload Shows is still unticked");
    await shot("shows-left-out");

    // Remove: signs out there and forgets the sign-in here.
    const n3 = got.length;
    await page.getByRole("button", { name: `Remove ${LABEL}` }).click();
    const confirm = page.getByRole("group", { name: `Remove ${LABEL}?` }).or(page.getByRole("alertdialog", { name: `Remove ${LABEL}?` }));
    await expect(confirm).toBeVisible();
    await proof("remove-confirm");
    await confirm.getByRole("button", { name: /^Remove/ }).last().click();
    await expect(page.getByRole("list", { name: "Signed-in servers" })).toHaveCount(0, { timeout: 15000 });
    await proof("removed");
    const left = await servers();
    step(`"Remove ${LABEL}" → confirm "Remove ${LABEL}?" → Remove: the list is gone; the stand-in got ${JSON.stringify(got.slice(n3).map(brief))}; API GET /media-servers → ${left.length} servers; the imported watches stay (${(await history()).length})`);
    if (left.length) throw new Error("Remove didn't forget the sign-in");
    if (!got.slice(n3).some((g) => g.path === "/Sessions/Logout" && g.token)) throw new Error("Remove didn't sign out on the server");
  } catch (e) {
    await page.evaluate((secret) => document.querySelectorAll("input").forEach((el) => { if (el.value.includes(secret)) el.value = "[masked]"; }), PASSWORD).catch(() => {});
    throw e;
  } finally {
    server.close();
    await tidy("media servers", async () => {
      const left = await servers();
      for (const s of left) await must("DELETE", `/media-servers/${s.id}`);
      return left.length ? `${left.length} removed` : undefined;
    });
    await tidy("imported watches", async () => {
      const left = await history();
      for (const e of left) await must("DELETE", `/watch/${e.id}`);
      if ((await history()).length) throw new Error("history still not empty");
      return `${left.length} deleted`;
    });
    await tidy("resume points", async () => {
      const left = (await must("GET", "/playback")).body?.playback ?? [];
      for (const r of left) await must("DELETE", `/playback/${r.id}`);
      return left.length ? `${left.length} cleared` : undefined;
    });
  }
};
