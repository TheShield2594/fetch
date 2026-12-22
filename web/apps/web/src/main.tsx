import "./sentry";
// Before anything renders: the shell's words come from here (#1175).
import "./i18n";
import React, { Suspense } from "react";
import ReactDOM from "react-dom/client";
import { BrowserRouter } from "react-router";
import { installNavigationGuard } from "./utils/navigationGuard";
import { App } from "./App";
import { ErrorBoundary } from "./components/ErrorBoundary";
import { lazyWithRetry } from "./utils/lazyWithRetry";
import { UpdatePrompt } from "./components/UpdatePrompt";
import { watchDisplayMode } from "./utils/displayMode";
import { preconnectToApi } from "./utils/preconnect";
import { migrateLegacySession, runtimeConfig } from "./api";
import { sharedListFromPath } from "./utils/shareLinks";
import "./index.css";
// The front page's styles ship with the app's own: index.html paints the front
// page's first screen from these classes before any JavaScript (bootLanding.ts).
import "./pages/landing.css";

// Before the first paint, so an installed app never renders a frame without its own
// overscroll and long-press rules (index.css).
watchDisplayMode();

// Ahead of the first render, so the handshake with a remote API host overlaps
// React's startup instead of delaying Discover's opening requests.
preconnectToApi(runtimeConfig.getApiBase());

// A shared list's link is for someone with no account here, so it gets its own
// page instead of the app: nothing that asks who is signed in, picks a profile
// or sends them to the sign-in screen.
const sharedList = sharedListFromPath(window.location.pathname);
// Its own chunk: only a shared list's link draws it, so the app's cold start doesn't carry it.
const SharedListPage = lazyWithRetry(() => import("./pages/SharedListPage").then((m) => ({ default: m.SharedListPage })));

// Ahead of the router's own listener, so a Back away from unsaved edits can be
// held for "Discard changes?" (UnsavedChangesGuard).
installNavigationGuard();

const render = () =>
  ReactDOM.createRoot(document.getElementById("root")!).render(
    <React.StrictMode>
      <ErrorBoundary>
        {sharedList ? (
          <Suspense fallback={null}>
            <SharedListPage listId={sharedList.listId} shareKey={sharedList.key} />
          </Suspense>
        ) : (
          <>
            <BrowserRouter>
              <App />
            </BrowserRouter>
            <UpdatePrompt />
          </>
        )}
      </ErrorBoundary>
    </React.StrictMode>
  );

// A browser signed in before sessions moved into cookies still has its token in
// localStorage; it is exchanged for the cookie before the app decides whether to
// show the sign-in screen. Instant for everyone else: there is nothing to read.
if (sharedList) {
  render();
} else {
  void migrateLegacySession()
    .catch(() => {})
    // Back from signing in with the single sign-on provider: the session is
    // already a cookie, and only needs recording here. Loaded only then, so
    // every other page load doesn't pay for it.
    .then(() =>
      window.location.hash.includes("sso=signed-in")
        ? import("./api/sso").then(({ finishSsoSignIn }) => finishSsoSignIn())
        : undefined
    )
    .catch(() => {})
    .finally(render);
}
