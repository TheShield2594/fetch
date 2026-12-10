import { type FormEvent, useEffect, useId, useState } from "react";
import { Link, useParams } from "react-router";
import { AlertCircle, ArrowRight, Download, Puzzle, SlidersHorizontal, FolderTree } from "lucide-react";
import { runtimeConfig } from "../api";
import { getSharedSetup, type SharedSetup } from "../api/setupShares";
import { CopyLinkField } from "../components/CopyLinkField";
import { DotSpinner } from "../components/DotSpinner";
import { PAGE_TITLE, SECTION_TITLE } from "../components/typography";
import { formatShareExpiry, goToWebsite } from "../utils/setupShare";

type State = { status: "loading" } | { status: "ready"; setup: SharedSetup } | { status: "missing" } | { status: "failed" };

/**
 * A Fetch website's address as typed: "fetch.example.com", "http://192.168.1.5:7002/".
 * Just its origin, or null when it isn't a web address at all.
 */
export function websiteOrigin(raw: string): string | null {
  const text = raw.trim();
  if (!text) return null;
  try {
    const url = new URL(/^[a-z][a-z0-9+.-]*:\/\//i.test(text) ? text : `https://${text}`);
    if (url.protocol !== "https:" && url.protocol !== "http:") return null;
    if (!url.hostname.includes(".") && url.hostname !== "localhost" && !url.port) return null;
    return url.origin;
  } catch {
    return null;
  }
}

const dim = { color: "var(--text-dim)" } as const;
const hint = { color: "var(--text-mute)" } as const;

/**
 * `/shared/setup/:code`: someone's addons and TV settings, for whoever they
 * sent the link to. Reachable signed out (App.tsx renders it before the sign-in
 * screen), and it shows only names: an addon's address can carry the sharer's
 * own key, and this page is public.
 *
 * Adding it happens on the visitor's own Fetch website, which may be another
 * install: they paste the link into its Import a setup page, or type its
 * address here to be taken there.
 */
export function SharedSetupPage() {
  const { code = "" } = useParams();
  const [state, setState] = useState<State>({ status: "loading" });
  const [address, setAddress] = useState("");
  const [addressError, setAddressError] = useState<string | null>(null);
  const addressId = useId();
  const addressErrorId = useId();
  const pageUrl = window.location.href;
  const importPath = `/import-setup?link=${encodeURIComponent(pageUrl)}`;
  const signedInHere = runtimeConfig.hasSession();

  useEffect(() => {
    const controller = new AbortController();
    getSharedSetup(code, controller.signal).then(
      (setup) => setState(setup ? { status: "ready", setup } : { status: "missing" }),
      () => {
        if (!controller.signal.aborted) setState({ status: "failed" });
      }
    );
    return () => controller.abort();
  }, [code]);

  const goToTheirWebsite = (event: FormEvent) => {
    event.preventDefault();
    const origin = websiteOrigin(address);
    if (!origin) {
      setAddressError("Type your Fetch website's address, like fetch.example.com.");
      return;
    }
    goToWebsite(`${origin}${importPath}`);
  };

  return (
    <main className="mx-auto min-h-dvh w-full max-w-3xl px-5 py-8 sm:px-8" style={{ color: "var(--text)" }}>
      {state.status === "loading" && (
        <p className="flex items-center gap-2 text-sm" style={dim}>
          <DotSpinner size={16} /> Loading the shared setup…
        </p>
      )}

      {state.status === "missing" && (
        <div className="mx-auto max-w-prose py-16 text-center">
          <h1 className={PAGE_TITLE}>This link doesn&apos;t work any more</h1>
          <p className="mt-3 text-sm" style={dim}>
            Whoever shared it turned it off, or its week ran out. Ask them for a new link.
          </p>
        </div>
      )}

      {state.status === "failed" && (
        <div className="mx-auto max-w-prose py-16 text-center">
          <h1 className={PAGE_TITLE}>The shared setup couldn&apos;t be loaded</h1>
          <p className="mt-3 text-sm" style={dim}>
            Check your connection and reload the page.
          </p>
        </div>
      )}

      {state.status === "ready" && (
        <div className="space-y-8">
          <header>
            <p className="text-xs font-medium" style={hint}>
              Shared setup
            </p>
            <h1 className={`mt-1 ${PAGE_TITLE}`}>{state.setup.label || "Someone"} shared their Fetch setup with you</h1>
            <p className="mt-2 text-sm" style={dim}>
              The link works until {formatShareExpiry(state.setup.expiresAt)}.
            </p>
          </header>

          <section aria-labelledby="shared-whats-in" className="space-y-3">
            <h2 id="shared-whats-in" className={SECTION_TITLE}>
              What&apos;s in it
            </h2>
            {state.setup.addons.length > 0 ? (
              <ul className="space-y-1.5" aria-label="Addons">
                {state.setup.addons.map((addon, index) => (
                  <li
                    key={`${index}-${addon.name}`}
                    className="flex items-center gap-2 rounded-xl border px-3 py-2 text-sm"
                    style={{ borderColor: "var(--border)" }}
                  >
                    <Puzzle size={16} aria-hidden="true" style={hint} /> {addon.name}
                  </li>
                ))}
              </ul>
            ) : (
              <p className="text-sm" style={dim}>
                No addons.
              </p>
            )}
            {(state.setup.homeFolders?.length ?? 0) > 0 && (
              <ul className="space-y-1.5" aria-label="Home folder rows">
                {state.setup.homeFolders!.map((row, index) => (
                  <li
                    key={`${index}-${row.id}`}
                    className="flex items-center gap-2 rounded-xl border px-3 py-2 text-sm"
                    style={{ borderColor: "var(--border)" }}
                  >
                    <FolderTree size={16} aria-hidden="true" style={hint} /> {row.title || "Untitled row"}
                    <span className="ml-auto text-xs" style={hint}>
                      {row.folders.length} {row.folders.length === 1 ? "folder" : "folders"}
                    </span>
                  </li>
                ))}
              </ul>
            )}
            <p className="flex items-center gap-2 text-sm" style={dim}>
              <SlidersHorizontal size={16} aria-hidden="true" />
              {state.setup.settings ? "Their TV settings are included." : "Their TV settings aren't included."}
            </p>
          </section>

          <section aria-labelledby="shared-add" className="space-y-4">
            <h2 id="shared-add" className={SECTION_TITLE}>
              Add it on your own Fetch website
            </h2>
            {signedInHere && (
              <Link to={importPath} className="btn-primary inline-flex">
                <Download size={16} aria-hidden="true" /> Add it to my profiles here
              </Link>
            )}
            <p className="max-w-prose text-sm leading-relaxed" style={dim}>
              Open your Fetch website and go to <strong>Import a setup</strong> (on the TV page), then paste this link.
            </p>
            <div className="max-w-xl">
              <CopyLinkField label="This link" url={pageUrl} />
            </div>
            <form onSubmit={goToTheirWebsite} className="flex max-w-xl flex-col gap-2" noValidate>
              <label htmlFor={addressId} className="text-sm font-semibold">
                Or type your Fetch website&apos;s address
              </label>
              <div className="flex flex-wrap gap-2">
                <input
                  id={addressId}
                  type="text"
                  inputMode="url"
                  autoComplete="url"
                  autoCapitalize="off"
                  autoCorrect="off"
                  spellCheck={false}
                  value={address}
                  onChange={(event) => {
                    setAddress(event.target.value);
                    if (addressError) setAddressError(null);
                  }}
                  placeholder="fetch.example.com"
                  aria-invalid={addressError ? true : undefined}
                  aria-describedby={addressError ? addressErrorId : undefined}
                  className="field-control min-w-0 flex-1 basis-56 rounded-xl border px-4 py-2.5 text-sm"
                  style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
                />
                <button type="submit" className="btn-secondary">
                  Go there <ArrowRight size={16} aria-hidden="true" />
                </button>
              </div>
              {addressError && (
                <p id={addressErrorId} role="alert" className="flex items-center gap-1.5 text-sm text-danger">
                  <AlertCircle size={15} aria-hidden="true" /> {addressError}
                </p>
              )}
              <p className="text-xs" style={hint}>
                You&apos;ll sign in there if you need to, then choose what to add.
              </p>
            </form>
          </section>
        </div>
      )}
    </main>
  );
}
