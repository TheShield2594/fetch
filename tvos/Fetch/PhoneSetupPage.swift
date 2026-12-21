// The page a phone opens from the Apple TV's Configure from phone screen (#1631). Its API is the
// Android TV phone hub's for the same jobs (/api/addons, /api/addons/status, /api/backup,
// /api/backup/locked, /api/backup/restore), and its backup is the Android TV's file. English only,
// as the messages the kit sends it are. Text from addons and the TV goes in with textContent only.
enum PhoneSetupPage {
    static let html = #"""
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Fetch on Apple TV</title>
<style>
  :root { color-scheme: dark; }
  body { margin: 0; font: 16px/1.45 -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif; background: #0d0f14; color: #e8eaf0; }
  main { max-width: 640px; margin: 0 auto; padding: 20px 16px 48px; }
  h1 { font-size: 24px; margin: 8px 0 4px; }
  h2 { font-size: 19px; margin: 0 0 8px; }
  .sub { color: #9aa3b5; margin: 0 0 20px; }
  section { background: #171a22; border-radius: 14px; padding: 16px; margin-bottom: 18px; }
  p { margin: 6px 0 12px; }
  .hint { color: #9aa3b5; font-size: 14px; }
  ul { list-style: none; padding: 0; margin: 0 0 12px; }
  li { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 10px 0; border-bottom: 1px solid #262b36; }
  li:last-child { border-bottom: 0; }
  input[type=text], input[type=password], input[type=url] { width: 100%; box-sizing: border-box; padding: 12px; border-radius: 10px; border: 1px solid #343a48; background: #0d0f14; color: inherit; font: inherit; margin-bottom: 10px; }
  button { font: inherit; padding: 11px 16px; border-radius: 10px; border: 0; background: #4f7cff; color: #fff; cursor: pointer; }
  button.quiet { background: #2a2f3b; }
  button:disabled { opacity: .5; }
  label.check { display: flex; gap: 10px; align-items: flex-start; margin: 8px 0; }
  .status { margin-top: 10px; min-height: 1.4em; }
  .error { color: #ff7a7a; }
  .ok { color: #7ddc9b; }
  .blocked { color: #ffcf6b; }
</style>
</head>
<body>
<main>
  <h1>Fetch on Apple TV</h1>
  <p class="sub" id="profile"></p>

  <section id="configure" hidden>
    <h2 id="configureTitle"></h2>
    <p>Set the addon up on its own page first.</p>
    <p><a id="configureLink" target="_blank" rel="noopener noreferrer">Open configuration page</a></p>
    <p class="hint">When it shows an install link (or a manifest.json address), copy it and paste it below. The Apple TV puts it in place of the addon once you confirm there.</p>
  </section>

  <section>
    <h2>Addons</h2>
    <p class="blocked" id="blocked" hidden></p>
    <ul id="addons"></ul>
    <form id="add">
      <input type="url" id="link" placeholder="Addon link (https://…/manifest.json)" autocomplete="off" autocapitalize="off" spellcheck="false">
      <button type="submit" id="addButton">Send to Apple TV</button>
    </form>
    <p class="hint">The Apple TV asks before it installs an addon. Addons are run by whoever made them. Install only ones you trust.</p>
    <div class="status" id="addStatus"></div>
  </section>

  <section>
    <h2>Back up this Apple TV</h2>
    <p class="hint">A backup holds every profile’s settings, watch progress and watched titles, in the same file as the Android TV app’s, so it restores on either. Sign-ins, API keys and PINs stay on this Apple TV, and a profile with a PIN is left out unless you type its PIN below.</p>
    <label class="check"><input type="checkbox" id="withAddons"><span>Include each profile’s addons<br><span class="hint">A configured addon’s link can hold your debrid or other account key, so keep a backup with addons somewhere private.</span></span></label>
    <div id="locked"></div>
    <button id="save">Save backup as a file</button>
    <div class="status" id="saveStatus"></div>
  </section>

  <section>
    <h2>Restore a backup</h2>
    <p class="hint">The main profile restores into this Apple TV’s main profile, and the others into the profile of the same name. Their settings and addons are replaced and their watch history is added to what’s here. Profiles come from your Fetch website, so one this Apple TV doesn’t have is left out.</p>
    <input type="file" id="file" accept="application/json,.json">
    <p><button id="restore">Restore</button></p>
    <div class="status" id="restoreStatus"></div>
  </section>
</main>
<script>
(function () {
  function $(id) { return document.getElementById(id); }
  function say(id, text, kind) { var el = $(id); el.textContent = text || ""; el.className = "status" + (kind ? " " + kind : ""); }
  async function call(method, path, body) {
    var options = { method: method, headers: {}, credentials: "same-origin" };
    if (body !== undefined) { options.headers["Content-Type"] = "application/json"; options.body = typeof body === "string" ? body : JSON.stringify(body); }
    var response = await fetch(path, options);
    var type = response.headers.get("Content-Type") || "";
    var data = type.indexOf("json") >= 0 ? await response.json() : { error: await response.text() };
    if (!response.ok) throw new Error(data.error || ("Error " + response.status));
    return data;
  }

  async function loadAddons() {
    try {
      var data = await call("GET", "/api/addons");
      $("profile").textContent = data.profile ? "Profile: " + data.profile : "";
      var configure = data.configure;
      var configureUrl = configure && /^https?:\/\//i.test(configure.url) ? configure.url : "";
      $("configure").hidden = !configureUrl;
      if (configureUrl) {
        $("configureTitle").textContent = "Configure " + configure.name;
        $("configureLink").href = configureUrl;
      }
      var blocked = $("blocked");
      blocked.hidden = !data.blocked;
      blocked.textContent = data.blocked || "";
      var list = $("addons");
      list.textContent = "";
      if (!data.installed.length) {
        var empty = document.createElement("li");
        empty.textContent = "No addons on this profile yet.";
        list.appendChild(empty);
      }
      data.installed.forEach(function (addon) {
        var item = document.createElement("li");
        var name = document.createElement("span");
        name.textContent = addon.name;
        var remove = document.createElement("button");
        remove.className = "quiet";
        remove.textContent = "Remove";
        remove.disabled = !!data.blocked;
        remove.onclick = async function () {
          if (!confirm("Remove " + addon.name + "?")) return;
          remove.disabled = true;
          try { var done = await call("POST", "/api/addons/remove", { id: addon.id }); say("addStatus", done.message, "ok"); }
          catch (e) { say("addStatus", e.message, "error"); }
          loadAddons();
        };
        item.appendChild(name);
        item.appendChild(remove);
        list.appendChild(item);
      });
    } catch (e) { say("addStatus", e.message, "error"); }
  }

  function wait(ms) { return new Promise(function (done) { setTimeout(done, ms); }); }

  $("add").onsubmit = async function (event) {
    event.preventDefault();
    var link = $("link").value.trim();
    if (!link) { say("addStatus", "Paste an addon link first.", "error"); return; }
    $("addButton").disabled = true;
    try {
      var proposal = await call("POST", "/api/addons", { url: link });
      say("addStatus", "Look at your Apple TV: choose Install to add it.");
      while (proposal.status === "pending") {
        await wait(1500);
        proposal = await call("GET", "/api/addons/status?id=" + encodeURIComponent(proposal.id));
      }
      if (proposal.status === "installed") { say("addStatus", "Installed " + (proposal.name || "the addon") + ".", "ok"); $("link").value = ""; }
      else say("addStatus", proposal.message || "Not installed.", "error");
    } catch (e) { say("addStatus", e.message, "error"); }
    $("addButton").disabled = false;
    loadAddons();
  };

  async function loadLocked() {
    try {
      var data = await call("GET", "/api/backup/locked");
      var box = $("locked");
      box.textContent = "";
      if (!data.profiles.length) return;
      var heading = document.createElement("p");
      heading.className = "hint";
      heading.textContent = "Profiles with a PIN are left out unless you type their PIN. The main profile’s PIN includes them all. PINs aren’t saved in the backup.";
      box.appendChild(heading);
      data.profiles.forEach(function (profile) {
        var input = document.createElement("input");
        input.type = "password";
        input.inputMode = "numeric";
        input.autocomplete = "off";
        input.placeholder = "PIN for " + profile.name + (profile.main ? " (main profile)" : "");
        input.dataset.slot = String(profile.id);
        box.appendChild(input);
      });
    } catch (e) { say("saveStatus", e.message, "error"); }
  }

  $("save").onclick = async function () {
    var pins = {};
    Array.prototype.forEach.call($("locked").querySelectorAll("input"), function (input) {
      if (input.value.trim()) pins[input.dataset.slot] = input.value.trim();
    });
    $("save").disabled = true;
    say("saveStatus", "Saving…");
    try {
      var response = await fetch("/api/backup", {
        method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ addons: $("withAddons").checked, pins: pins })
      });
      if (!response.ok) {
        var problem = await response.json().catch(function () { return {}; });
        throw new Error(problem.error || "Couldn’t save the backup to a file.");
      }
      var text = await response.text();
      var leftOut = (JSON.parse(text).leftOut || []);
      var name = "fetch-backup.json";
      var match = /filename="([^"]+)"/.exec(response.headers.get("Content-Disposition") || "");
      if (match) name = match[1];
      var url = URL.createObjectURL(new Blob([text], { type: "application/json" }));
      var link = document.createElement("a");
      link.href = url;
      link.download = name;
      document.body.appendChild(link);
      link.click();
      link.remove();
      setTimeout(function () { URL.revokeObjectURL(url); }, 60000);
      say("saveStatus", leftOut.length ? "Saved. Left out because no PIN was given: " + leftOut.join(", ") + "." : "Saved.", "ok");
    } catch (e) { say("saveStatus", e.message, "error"); }
    $("save").disabled = false;
  };

  $("restore").onclick = async function () {
    var file = $("file").files[0];
    if (!file) { say("restoreStatus", "Choose a backup file first.", "error"); return; }
    $("restore").disabled = true;
    say("restoreStatus", "Restoring…");
    try {
      var text = await file.text();
      var done = await call("POST", "/api/backup/restore", text);
      say("restoreStatus", done.message, "ok");
    } catch (e) { say("restoreStatus", e.message, "error"); }
    $("restore").disabled = false;
    loadAddons();
  };

  loadAddons();
  loadLocked();
})();
</script>
</body>
</html>
"""#
}
