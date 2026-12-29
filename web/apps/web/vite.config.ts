import { existsSync, readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { defineConfig, type Plugin, type Rolldown } from "vite";
import react from "@vitejs/plugin-react";
import { VitePWA } from "vite-plugin-pwa";
import packageJson from "./package.json";
import { PWA_SHORTCUTS } from "./src/pwa-shortcuts";

const publicDir = join(dirname(fileURLToPath(import.meta.url)), "public");

// Android's rich install dialog — the one with a description and a preview —
// only appears when the manifest carries a screenshot for that form factor;
// without one Chrome falls back to the one-line mini-infobar, which converts far
// worse. They are the one manifest field that can't be written from the source
// tree, since they have to be captures of a real, populated instance.
//
// So they are opt-in by file: drop the two PNGs below into public/screenshots/
// and they are picked up on the next build, no config change. Sizes must match
// the images exactly or Chrome rejects the entry outright.
const SCREENSHOTS = [
  {
    src: "/screenshots/narrow.png",
    sizes: "1080x2340",
    type: "image/png",
    form_factor: "narrow" as const,
    label: "Your watchlist on a phone",
  },
  {
    src: "/screenshots/wide.png",
    sizes: "1920x1080",
    type: "image/png",
    form_factor: "wide" as const,
    label: "Your shelf on a wide screen",
  },
];

const screenshots = SCREENSHOTS.filter((shot) => existsSync(join(publicDir, shot.src)));

// Long-press targets on the installed icon, each with its own icon. The Shelf
// is deliberately not among them: it is start_url, so it would be a shortcut to
// the page the icon already opens.
const navShortcuts = () =>
  PWA_SHORTCUTS.map((item) => ({
    name: item.label,
    short_name: item.label,
    url: item.url,
    icons: [{ src: item.icon, sizes: "96x96", type: "image/png" }],
  }));

// Extra hostnames (beyond IPs/localhost, which Vite always allows) that may
// reach this dev/preview server. Comma-separated, set via the ALLOWED_HOSTS env
// var.
//
// Dev and preview only, and deliberately not documented as a deployment
// setting: the production `web` image serves the built bundle with
// scripts/server.mjs, which has no host allowlist to hand this to, so a
// variable plumbed through compose would have been a control that isn't there.
// Host filtering in a deployment belongs to whatever reverse proxy terminates
// the request.
const allowedHosts = (process.env.ALLOWED_HOSTS ?? "")
  .split(",")
  .map((host) => host.trim())
  .filter(Boolean);

// Unconfigured, the page calls /api and /addon on its own origin, which the
// production image's server passes to the api and addon services (#790). The
// dev and preview servers do the same, to a stack running on this machine
// unless told otherwise. `Host` is passed through (no changeOrigin), as the
// production server does, so the API's same-host CSRF check still holds.
//
// Anchored patterns rather than plain prefixes, which Vite matches with a bare
// startsWith: "/api" would also claim an app route such as /apiary.
const serviceProxy = {
  "^/api(?:[/?]|$)": { target: process.env.FETCH_API_UPSTREAM || "http://localhost:7000", xfwd: true },
  "^/addon(?:[/?]|$)": { target: process.env.FETCH_ADDON_UPSTREAM || "http://localhost:7001", xfwd: true },
};

/*
 * public/theme-init.js inlined into index.html. It has to run before the first
 * paint (it picks the page's background colour), and as its own file it was a
 * request the first paint waited on: on a phone, a round trip spent before
 * anything showed. Inlined, it costs nothing extra; the CSP allows it by hash
 * (scripts/csp.mjs hashes every inline script in the built page). The file
 * stays the one source.
 */
const inlineThemeInit = {
  name: "fetch-inline-theme-init",
  transformIndexHtml(html: string) {
    const tag = '<script src="/theme-init.js"></script>';
    if (!html.includes(tag)) return html;
    const source = readFileSync(join(dirname(fileURLToPath(import.meta.url)), "public/theme-init.js"), "utf8");
    return html.replace(tag, () => `<script>\n${source.trim()}\n</script>`);
  },
};

/** The pages index.html gives a head start, by route: the same modules App.tsx loads for them. */
const PAGE_MODULES: Record<string, string> = {
  "/": "ShelfPage",
  "/search": "SearchPage",
  "/discover": "DiscoverPage",
  "/lists": "ListsPage",
  "/calendar": "CalendarPage",
  "/history": "HistoryPage",
  "/stats": "StatsPage",
  "/settings": "SettingsPage",
  "/profile": "ProfilePage",
  "/tv": "TvPage",
};

/**
 * Tells index.html's head-start script which files each page is made of: its
 * chunk and everything that imports, less what the page preloads anyway. The
 * names are only known once the build has hashed them.
 */
const pageCode: Plugin = {
  name: "fetch-page-code",
  transformIndexHtml: {
    order: "post",
    handler(html, { bundle }) {
      const slot = "{/* page code */}";
      if (!bundle) return html;
      if (!html.includes(slot)) throw new Error("index.html has no slot for the pages' code");
      const chunks = Object.values(bundle).filter((file) => file.type === "chunk");
      const imports = new Map(chunks.map((chunk) => [chunk.fileName, chunk.imports]));
      const pages = Object.entries(PAGE_MODULES).map(([route, name]) => {
        const chunk = chunks.find((c) => c.facadeModuleId?.endsWith(`/src/pages/${name}.tsx`));
        if (!chunk) throw new Error(`no chunk for ${name}: ${route} would lose its head start`);
        const files = new Set([chunk.fileName]);
        // A Set visits what is added to it on the way.
        for (const file of files) for (const next of imports.get(file) ?? []) if (!html.includes(next)) files.add(next);
        return [route, [...files].map((file) => file.replace(/^assets\//, ""))];
      });
      return html.replace(slot, () => JSON.stringify(Object.fromEntries(pages)));
    },
  },
};

/**
 * The chunk for a module more than one page uses. Left to itself the bundler
 * makes a file for every different set of users, so a page was up to thirty
 * requests, most under 1 kB, and over HTTP/1.1 a browser makes six at a time.
 *
 * A module goes with the others used by the same page or two; from three pages
 * on, with everything that common. What a module imports is used by at least the
 * same pages, so these chunks never import each other in a circle. Left to the
 * bundler (undefined): what the app's entry loads, which is there before any
 * page, what one page alone uses, and what a page shares only with something
 * smaller, such as a menu, that would then download the page's parts too.
 */
const pageParts = (id: string, chunks: Rolldown.ChunkingContext): string | undefined => {
  const seen = new Set([id]);
  const roots: string[] = [];
  // A Set visits what is added to it on the way.
  for (const module of seen) {
    const info = chunks.getModuleInfo(module);
    if (!info) return undefined;
    if (info.isEntry) return undefined;
    if (info.dynamicImporters.length > 0) roots.push(module);
    for (const importer of info.importers) seen.add(importer);
  }
  if (roots.length < 2) return undefined;
  const pages = Object.values(PAGE_MODULES).filter((name) => roots.some((root) => root.endsWith(`/src/pages/${name}.tsx`)));
  if (pages.length >= 3) return "page-parts";
  if (pages.length === 0 || (pages.length === 1 && !roots.every((root) => root.includes("/src/pages/")))) return undefined;
  return `${pages.join("-")}-parts`;
};

const LICENSES_FILE = "licenses.txt";

/**
 * Vite lists the packages in the page's bundle (`build.license`). The service
 * worker is a build of its own that it doesn't see, so what it's made of, the
 * Workbox packages and what those need in turn, is added here.
 */
const serviceWorkerPackages = (): string[] => {
  const found = new Map<string, string>();
  const add = (name: string, from: string) => {
    const file = createRequire(from).resolve(`${name}/package.json`);
    if (found.has(file)) return;
    const { version, license, dependencies = {} } = JSON.parse(readFileSync(file, "utf8")) as {
      version: string;
      license: string;
      dependencies?: Record<string, string>;
    };
    const text = readFileSync(join(dirname(file), "LICENSE"), "utf8").trim();
    found.set(file, `## ${name} - ${version} (${license})\n\n${text}\n`);
    for (const dependency of Object.keys(dependencies)) add(dependency, file);
  };
  const here = fileURLToPath(import.meta.url);
  const worker = readFileSync(join(dirname(here), "src/sw.js"), "utf8");
  for (const [, name] of worker.matchAll(/from "(workbox-[a-z-]+)"/g)) if (name) add(name, here);
  return [...found.values()];
};


const serviceWorkerLicenses: Plugin = {
  name: "service-worker-licenses",
  enforce: "post",
  generateBundle: {
    order: "post",
    handler(_options, bundle) {
      const licenses = bundle[LICENSES_FILE];
      if (licenses?.type !== "asset") this.error(`${LICENSES_FILE} was not generated`);
      licenses.source = [licenses.source, ...serviceWorkerPackages()].join("\n");
    },
  },
};

export default defineConfig({
  define: {
    __APP_VERSION__: JSON.stringify(packageJson.version)
  },
  plugins: [
    inlineThemeInit,
    pageCode,
    react(),
    serviceWorkerLicenses,
    VitePWA({
      registerType: "prompt",
      strategies: "injectManifest",
      srcDir: "src",
      filename: "sw.js",
      injectManifest: {
        globPatterns: ["**/*.{js,css,html,ico,png,svg,woff2}"],
        // iOS launch screens are read by Safari straight from the network when
        // the app is added to the home screen, so precaching all 46 of them
        // would just push ~2.5 MB at every install for no benefit. The install
        // screenshots are the same bargain: Chrome fetches them while showing
        // the install dialog, which is before there is a service worker at all.
        // The share card's picture is for link crawlers, which never run the
        // app, and error reporting is opt-in and has nothing to send offline:
        // together they were a third of what every install downloaded.
        globIgnores: ["config.js", "splash/**", "screenshots/**", "og.png", "assets/sentry-sdk-*.js"]
      },
      includeAssets: [
        "favicon.ico",
        "icons/icon-192.png",
        "icons/icon-512.png",
        "icons/icon-512-full.png",
        "icons/icon-monochrome.png",
        ...PWA_SHORTCUTS.map((item) => item.icon.replace(/^\//, ""))
      ],
      manifest: {
        // Chrome warns without this, and the warning matters: app identity
        // otherwise derives from start_url, so changing start_url later would
        // install a *second* app rather than update the first — orphaning the
        // icon on every home screen that already has one. Pinned to "/" so the
        // identity survives any future change to where the app opens.
        id: "/",
        name: "Fetch",
        short_name: "Fetch",
        description:
          "The home of your Fetch TV: sign in your TVs, set up their Home screens and addons, and keep what you watch, your lists and your history in step.",
        start_url: "/",
        // Same value the start_url directory implies, written down so it stops
        // being an accident of the start_url.
        scope: "/",
        display: "standalone",
        // Both of these are what Android paints for an installed app — the
        // launch splash and the system bar — so they have to be a theme the app
        // actually has. They are the default Fetch theme's --bg-0, which is
        // what a first launch opens on and what index.html ships as its
        // <meta name="theme-color">; theme-init.js still overrides that meta
        // per theme wherever a browser honours it.
        // Keep in sync with THEME_BG.fetch in apps/web/src/hooks/useTheme.ts.
        background_color: "#0a0a0b",
        theme_color: "#0a0a0b",
        shortcuts: navShortcuts(),
        ...(screenshots.length > 0 ? { screenshots } : {}),
        icons: [
          {
            src: "/icons/icon-192.png",
            sizes: "192x192",
            type: "image/png"
          },
          // One file, two entries, because the two purposes want opposite
          // things. `maskable` is cropped by the launcher, so the mark is padded
          // to 62% (see scripts/generate-icons.mjs); a surface reading that same
          // padded file as `any` — the Chrome install dialog, some launchers —
          // draws it uncropped and the mark just looks small in a cream box.
          // icon-512-full.png is the same mark at the favicon's 86%.
          {
            src: "/icons/icon-512-full.png",
            sizes: "512x512",
            type: "image/png",
            purpose: "any"
          },
          {
            src: "/icons/icon-512.png",
            sizes: "512x512",
            type: "image/png",
            purpose: "maskable"
          },
          // A themed or monochrome launcher keeps only the alpha channel and
          // paints it its own colour, so this is the dog alone as a white
          // silhouette on transparent, padded like the maskable icon (#1079).
          {
            src: "/icons/icon-monochrome.png",
            sizes: "512x512",
            type: "image/png",
            purpose: "monochrome"
          }
        ]
      }
    })
  ],
  build: {
    license: { fileName: LICENSES_FILE },
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            // Left to itself the bundler gives every lucide icon that two
            // chunks share a file of its own, so pages fetched runs of
            // sub-kilobyte requests (`pencil`, `trash`, `heart`, …). Shared
            // icons go in one chunk instead; an icon only one chunk uses stays
            // in that chunk, so the cold start doesn't pay for icons that only
            // Settings draws. Tree-shaking still runs per icon.
            { name: "icons", test: /[\\/]node_modules[\\/]lucide-react[\\/]/, minShareCount: 2 },
            // React, React DOM and the router change only on a dependency bump,
            // so they get a chunk of their own: an app release no longer makes
            // every visitor download them again, and the browser fetches them
            // in parallel with the app's own code on a cold start.
            {
              name: "vendor",
              test: /[\\/]node_modules[\\/](react|react-dom|react-router|scheduler|cookie|set-cookie-parser)[\\/]/,
              priority: 10,
            },
            // What pages share, in a few files rather than one per component.
            // Without their dependencies: those can be what the entry loads.
            {
              name: pageParts,
              test: /[\\/](apps[\\/]web[\\/]src|packages[\\/]shared)[\\/]/,
              includeDependenciesRecursively: false,
            },
            // Named so the service worker's precache can leave it out (see
            // globIgnores above); src/sentry.ts loads it only with a DSN set.
            { name: "sentry-sdk", test: /[\\/]node_modules[\\/]@sentry(-internal)?[\\/]/, priority: 5 },
          ],
        },
      },
    },
  },
  server: {
    host: "0.0.0.0",
    port: 7002,
    proxy: serviceProxy,
    ...(allowedHosts.length > 0 ? { allowedHosts } : {})
  },
  preview: {
    host: "0.0.0.0",
    port: 7002,
    proxy: serviceProxy,
    ...(allowedHosts.length > 0 ? { allowedHosts } : {})
  }
});
