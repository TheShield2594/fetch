import "./sentry";
import React, { lazy, Suspense } from "react";
import ReactDOM from "react-dom/client";
import { createBrowserRouter, RouterProvider } from "react-router";
import { App } from "./App";
import { ErrorBoundary } from "./components/ErrorBoundary";
import { UpdatePrompt } from "./components/UpdatePrompt";
import { watchDisplayMode } from "./utils/displayMode";
import { preconnectToApi } from "./utils/preconnect";
import { migrateLegacySession, runtimeConfig } from "./api";
import { sharedListFromPath } from "./utils/shareLinks";
import "./index.css";
// The front page's styles ship with the app's own: index.html paints the front
// page's first screen from these classes before any JavaScript (bootLanding.ts).
import "./pages/landing.css";

// Before the first paint, so an installed app never renders a frame in which
// pinch-zoom and double-tap-zoom are still live.
watchDisplayMode();

// Ahead of the first render, so the handshake with a remote API host overlaps
// React's startup instead of delaying Discover's opening requests.
preconnectToApi(runtimeConfig.getApiBase());

// A shared list's link is for someone with no account here, so it gets its own
// page instead of the app: nothing that asks who is signed in, picks a profile
// or sends them to the sign-in screen.
const sharedList = sharedListFromPath(window.location.pathname);
// Its own chunk: only a shared list's link draws it, so the app's cold start doesn't carry it.
const SharedListPage = lazy(() => import("./pages/SharedListPage").then((m) => ({ default: m.SharedListPage })));

// A data router, for what only one offers: `useBlocker`, which keeps a form with
// unsaved edits from being left without a word (UnsavedChangesGuard). The app
// still declares its pages with `<Routes>`; this one route hands it every path.
// The app's own boundary sits inside it, so a crash still shows Fetch's error
// screen rather than the router's.
const createRouter = () =>
  createBrowserRouter([
    {
      path: "*",
      element: (
        <ErrorBoundary>
          <App />
        </ErrorBoundary>
      ),
    },
  ]);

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
            <RouterProvider router={createRouter()} />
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
    .finally(render);
}
