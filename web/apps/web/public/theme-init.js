(function () {
  // Keep in sync with THEMES/THEME_BG in apps/web/src/hooks/useTheme.ts
  var themeBg = {
    fetch: "#0a0a0b",
    light: "#f2f2f7",
    glass: "#0b0d12",
    midnight: "#07080d",
    matinee: "#14181c",
  };

  // Each theme's --accent, for the pre-hydration loader in index.html. That
  // loader paints before the app's CSS exists, so it cannot read --accent and
  // used to be a hard-coded orange — which is the wrong brand colour on the
  // blue and red themes, on the one frame a visitor sees first. Keep in sync
  // with the --accent declarations in apps/web/src/index.css.
  var themeAccent = {
    fetch: "#dc2b33",
    light: "#dc2b33",
    glass: "#0a84ff",
    midnight: "#f0c419",
    matinee: "#ff8000",
  };

  // Retired ids and where a saved choice of one lands (RENAMED in useTheme.ts).
  var renamed = { letterboxd: "matinee", dark: "fetch" };

  var stored = null;
  try {
    stored = localStorage.getItem("fetch:theme");
  } catch (e) {
    // localStorage unavailable (private browsing, disabled storage, etc.) — fall back to default theme.
  }

  var picked = null;
  try {
    picked = localStorage.getItem("fetch:theme-picked");
  } catch (e) {
    // As above.
  }

  // Mirrors resolveInitialTheme() and appliedTheme() in useTheme.ts, so the
  // first paint matches what React mounts: no stored choice, or a light/dark
  // the app saved itself before anyone picked one, starts on Fetch; "Match
  // system" is Light on a device in light mode and Fetch otherwise.
  var autoSaved = (stored === "light" || stored === "dark") && picked !== "1";
  if (Object.prototype.hasOwnProperty.call(renamed, stored)) stored = renamed[stored];
  if (stored === "system") {
    var prefersLight = false;
    try {
      prefersLight = window.matchMedia("(prefers-color-scheme: light)").matches;
    } catch (e) {
      // No matchMedia: Fetch, as on a dark device.
    }
    stored = prefersLight ? "light" : "fetch";
  }
  var known = Object.prototype.hasOwnProperty.call(themeBg, stored);
  var theme = known && !autoSaved ? stored : "fetch";
  document.documentElement.setAttribute("data-theme", theme);
  document.documentElement.style.colorScheme = theme === "light" ? "light" : "dark";
  document.documentElement.style.backgroundColor = themeBg[theme];
  document.documentElement.style.setProperty("--loader-accent", themeAccent[theme]);

  var meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute("content", themeBg[theme]);

  // Higher contrast (#1326), per browser: "on", or "system" while the device
  // asks for more contrast. Mirrors contrastIsMore() in src/hooks/useContrast.ts.
  // Set here so the first paint already has the stronger tokens, and kept in
  // step here when the device setting changes: this script runs on every
  // page, so "Match system" follows it without the app shell carrying a hook
  // for it (Settings → Appearance has its own while it is open).
  var contrastQuery = "(prefers-contrast: more)";
  function applyContrast() {
    // Settings → Appearance also leaves this visit's choice here, so a device
    // change still follows it when the browser refused to save it.
    var choice = window.__fetchContrast || null;
    var more = false;
    try {
      if (!choice) choice = localStorage.getItem("fetch:contrast");
    } catch (e) {
      // As above: no saved choice, so Off.
    }
    try {
      more = choice === "on" || (choice === "system" && window.matchMedia(contrastQuery).matches);
    } catch (e) {
      more = false;
    }
    if (more) document.documentElement.setAttribute("data-contrast", "more");
    else document.documentElement.removeAttribute("data-contrast");
  }
  applyContrast();
  try {
    window.matchMedia(contrastQuery).addEventListener("change", applyContrast);
  } catch (e) {
    // No matchMedia (or no change events): the choice still applies on each load.
  }

  // Reduce motion (#1327), per browser: "reduce" or "full" as data-motion,
  // nothing for Match system (index.css then follows the device's setting).
  // Mirrors applyMotionChoice() in src/hooks/useMotionPreference.ts. Set before
  // the first paint, so a reload never shows one animated frame.
  var motion = null;
  try {
    motion = localStorage.getItem("fetch:motion");
  } catch (e) {
    // As above: Match system.
  }
  if (motion === "reduce" || motion === "full") document.documentElement.setAttribute("data-motion", motion);

  // Text size (#1328), per browser: "large" or "larger" as data-text-size,
  // nothing for Default. Mirrors applyTextSize() in src/hooks/useTextSize.ts.
  // Before the first paint, so a reload never flashes the old size.
  var textSize = null;
  try {
    textSize = localStorage.getItem("fetch:text-size");
  } catch (e) {
    // As above: Default.
  }
  if (textSize === "large" || textSize === "larger") {
    document.documentElement.setAttribute("data-text-size", textSize);
  }
})();
