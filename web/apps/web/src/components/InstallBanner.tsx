import { useState } from "react";
import { Download, ShieldAlert, X } from "lucide-react";
import { MANUAL_INSTALL_HINT, useInstallOffer } from "../hooks/useInstallOffer";
import { useBannerReveal } from "../hooks/useBannerReveal";
import { storageKeys } from "../utils/cacheKeys";

const DISMISSED_KEY = storageKeys.installBannerDismissed;

function wasDismissed(): boolean {
  try {
    return localStorage.getItem(DISMISSED_KEY) === "1";
  } catch {
    return false;
  }
}

/**
 * The offer to install Fetch as an app, once.
 *
 * It was a pair of round buttons in the header — Install and a dismiss "×" —
 * on every page of every visit, which made it two of the four controls a phone
 * saw at the top of the screen. Installing is something a person does at most
 * once per device, so it is asked once, here, in the page; dismissed, it is
 * gone for good from the page and stays a row in the profile menu and in
 * Settings → Appearance.
 *
 * The offer usually arrives after the page has drawn (Chrome fires
 * `beforeinstallprompt` when it decides to), so the banner opens by its height
 * rather than pushing the page down in one frame, and closes the same way
 * (#1080).
 */
export function InstallBanner() {
  const { state, install } = useInstallOffer();
  const [dismissed, setDismissed] = useState(wasDismissed);
  const [hint, setHint] = useState<string | null>(null);
  const reveal = useBannerReveal(!dismissed && state !== "installed" && state !== "unavailable");

  const dismiss = () => {
    try {
      localStorage.setItem(DISMISSED_KEY, "1");
    } catch {
      // Not persisted; it is still gone for this visit.
    }
    setDismissed(true);
  };

  const onInstall = async () => {
    if (!(await install())) setHint(state === "ios" ? MANUAL_INSTALL_HINT.ios : MANUAL_INSTALL_HINT.other);
  };

  const needsHttps = state === "needs-https";
  const Icon = needsHttps ? ShieldAlert : Download;

  return (
    <div
      className="banner-reveal"
      data-open={reveal.open}
      data-instant={reveal.instant || undefined}
      data-moving={reveal.moving || undefined}
      onTransitionEnd={reveal.onTransitionEnd}
    >
      {/* Inert while it closes: nothing in a banner on its way out is for
          pressing. */}
      <div inert={!reveal.open}>
        {reveal.rendered && (
          <aside
            aria-label="Install Fetch"
            className="mb-5 flex items-start gap-3 rounded-2xl px-4 py-3 text-sm"
            style={{ background: "var(--surface)", border: "1px solid var(--border)", color: "var(--text)" }}
          >
            <Icon className="mt-0.5 h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
            <div className="min-w-0 flex-1">
              {needsHttps ? (
                <p>
                  <span className="font-semibold">Fetch can’t be installed from this address.</span>{" "}
                  <span style={{ color: "var(--text-dim)" }}>
                    Browsers allow installing, offline use and notifications only from an https:// address or
                    localhost. Serve Fetch through a reverse proxy with a certificate to turn all three on.
                  </span>
                </p>
              ) : (
                <p>
                  <span className="font-semibold">Install Fetch as an app.</span>{" "}
                  <span style={{ color: "var(--text-dim)" }}>It opens full screen, works offline and can notify you.</span>
                </p>
              )}
              {hint && (
                <p role="status" className="mt-1 text-xs" style={{ color: "var(--text-dim)" }}>
                  {hint}
                </p>
              )}
              {!needsHttps && (
                <button type="button" onClick={() => void onInstall()} className="btn-primary btn-xs tap-target mt-2">
                  {state === "ios" ? "Add to Home Screen" : "Install"}
                </button>
              )}
            </div>
            <button
              type="button"
              onClick={dismiss}
              aria-label={needsHttps ? "Dismiss install notice" : "Dismiss install offer"}
              className="tap-target -mr-1 -mt-0.5 flex h-8 w-8 flex-none items-center justify-center rounded-full transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
              style={{ color: "var(--text-mute)" }}
            >
              <X className="h-4 w-4" />
            </button>
          </aside>
        )}
      </div>
    </div>
  );
}
