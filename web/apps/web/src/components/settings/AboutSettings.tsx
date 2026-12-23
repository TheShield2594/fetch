import { useState } from "react";
import { PRIVACY_URL } from "../../utils/projectLinks";
import { DotSpinner } from "../DotSpinner";

declare const __APP_VERSION__: string;
const APP_VERSION = typeof __APP_VERSION__ !== "undefined" ? __APP_VERSION__ : "unknown";

/** Written by the build (vite.config.ts): every bundled package with its licence. */
const LICENSES_FILE = "/licenses.txt";

const LINK = "text-accent-text underline underline-offset-2 hover:decoration-2";

type Licenses = { state: "closed" } | { state: "loading" } | { state: "failed" } | { state: "open"; text: string };

/**
 * Read in the page rather than linked to: the installed app's service worker
 * answers every navigation with the app itself.
 */
function OpenSourceLicenses() {
  const [licenses, setLicenses] = useState<Licenses>({ state: "closed" });

  const open = async () => {
    setLicenses({ state: "loading" });
    try {
      const response = await fetch(LICENSES_FILE);
      // A server without the file answers with the app's own page.
      if (!response.ok || response.headers.get("content-type")?.includes("html")) throw new Error("no licence file");
      setLicenses({ state: "open", text: await response.text() });
    } catch {
      setLicenses({ state: "failed" });
    }
  };

  if (licenses.state === "open") {
    return (
      <pre
        // Focusable so it scrolls from the keyboard.
        tabIndex={0}
        role="region"
        aria-label="Open-source licenses"
        className="max-h-96 overflow-auto whitespace-pre-wrap rounded-lg border border-line p-3 font-mono text-xs focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
      >
        {licenses.text}
      </pre>
    );
  }
  return (
    <div className="space-y-2">
      <button type="button" className={LINK} onClick={() => void open()} disabled={licenses.state === "loading"}>
        Show open-source licenses
      </button>
      {licenses.state === "loading" && <DotSpinner size={16} />}
      {licenses.state === "failed" && <p role="alert">Couldn&apos;t load the licenses. Try again.</p>}
    </div>
  );
}

export function AboutSettings() {
  return (
    <div className="space-y-4 text-sm text-ink-dim">
      <p className="text-base font-semibold text-ink">
        Fetch <span className="font-mono text-accent-text">v{APP_VERSION}</span>
      </p>
      <p>
        Fetch is a player for your TV and the website that runs it. This is where your account lives,
        where you manage the TV and its profiles, and where what you watch, your lists and your history
        are kept in step with the TV app and with Stremio.
      </p>
      <p>
        <a href={PRIVACY_URL} target="_blank" rel="noopener noreferrer" className={LINK}>
          Privacy: what this website keeps and who it talks to
        </a>
      </p>
      <p>
        This product uses the TMDB API but is not endorsed or certified by TMDB. Film and show details and
        artwork come from{" "}
        <a href="https://www.themoviedb.org" target="_blank" rel="noopener noreferrer" className={LINK}>
          TMDB
        </a>
        .
      </p>
      <OpenSourceLicenses />
    </div>
  );
}
