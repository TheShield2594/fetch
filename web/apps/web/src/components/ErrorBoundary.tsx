import { Component, type ErrorInfo, type ReactNode } from "react";
import { AlertTriangle } from "lucide-react";
import { captureException } from "../sentry";
import { isChunkLoadError, reloadForChunkOnce, retryFailedImports } from "../utils/lazyWithRetry";
import { SECTION_TITLE } from "./typography";

/**
 * Which of the two boundaries this is.
 *
 * `app` wraps the whole tree in main.tsx and is the last line of defence, so
 * its fallback owns the viewport — there is nothing left beside it to sit next
 * to. `page` wraps the routed page inside the shell: the header, sidebar and
 * tab bar are still rendered and still work, so the fallback is one panel in
 * the content column and the user can navigate away from the broken view.
 */
type ErrorBoundaryVariant = "app" | "page" | "section";

type ErrorBoundaryProps = {
  children: ReactNode;
  variant?: ErrorBoundaryVariant;
  /**
   * For `section`: what failed, in words ("notification settings"). A section
   * boundary wraps one pane of a page that otherwise works, so its fallback is
   * a line in that pane, not a page-sized panel — the menu beside it stays.
   */
  name?: string;
};
type ErrorBoundaryState = { hasError: boolean; error: Error | null };

export class ErrorBoundary extends Component<ErrorBoundaryProps, ErrorBoundaryState> {
  state: ErrorBoundaryState = { hasError: false, error: null };

  static getDerivedStateFromError(error: Error) {
    return { hasError: true, error };
  }

  componentDidCatch(error: Error, errorInfo: ErrorInfo) {
    console.error(error);
    captureException(error, { contexts: { react: { componentStack: errorInfo.componentStack } } });
  }

  /** How many times Try again has re-imported a chunk that failed to load. */
  private chunkRetries = 0;

  // The children unmounted when the fallback took their place, so clearing the
  // flag builds them again from scratch — component state, effects and requests
  // included. An error that is a deterministic function of the route will
  // throw again, which is why the page boundary keeps the shell's navigation
  // on screen behind this button rather than making Try again the only way out.
  //
  // A page whose code failed to arrive is imported again (#1060): `lazy()`
  // alone would throw the cached failure forever. If that fails too, the
  // chunk is most likely gone (the site was upgraded and the old file
  // removed), and only a reload learns the new build's name for it. It
  // reloads once, so a deploy that is truly broken can't spin.
  resetErrorBoundary = () => {
    if (isChunkLoadError(this.state.error)) {
      if (this.chunkRetries > 0 && reloadForChunkOnce()) return;
      this.chunkRetries += 1;
      retryFailedImports();
    }
    this.setState({ hasError: false, error: null });
  };

  render() {
    if (this.state.hasError && this.props.variant === "section") {
      return (
        <div role="alert" className="flex flex-wrap items-center gap-x-3 gap-y-2 text-sm">
          <AlertTriangle aria-hidden="true" className="h-4 w-4 flex-none text-danger" />
          <span style={{ color: "var(--text)" }}>Couldn&apos;t show {this.props.name ?? "this section"}.</span>
          <button type="button" onClick={this.resetErrorBoundary} className="btn-secondary btn-sm">
            Retry
          </button>
        </div>
      );
    }
    if (this.state.hasError) {
      const isPage = this.props.variant === "page";
      return (
        <div
          // The page fallback replaces one route, not the window, so it takes
          // the height it needs inside the content column instead of a
          // viewport's worth. Either way it is an error the user did not ask
          // for and did not see coming, so it announces itself.
          role="alert"
          className={
            isPage
              ? "flex w-full flex-col items-center justify-center gap-4 rounded-2xl px-6 py-20 text-center"
              : "flex min-h-screen w-full flex-col items-center justify-center gap-4 px-6 text-center"
          }
          style={isPage ? { border: "1px solid var(--border)", background: "var(--bg-1)" } : undefined}
        >
          {/* .status-chip--bad rather than a raw red ramp: text, fill and
              hairline all mix out of --status-bad, so this reads the same on
              all five themes. See the note above those tokens in index.css. */}
          <div
            className="status-chip status-chip--bad flex h-14 w-14 items-center justify-center rounded-full"
            aria-hidden="true"
          >
            <AlertTriangle className="h-7 w-7" />
          </div>
          <div className="space-y-1">
            <h1 className={SECTION_TITLE} style={{ color: "var(--text)" }}>
              Something went wrong
            </h1>
            <p style={{ color: "var(--text-mute)" }}>
              {isPage
                ? "This page failed to load. Try again, or pick another from the menu."
                : "An unexpected error occurred. Try again, or reload the page."}
            </p>
          </div>
          <div className="flex gap-3">
            <button
              type="button"
              onClick={this.resetErrorBoundary}
              className="btn-secondary"
            >
              Try again
            </button>
            <button
              type="button"
              onClick={() => window.location.reload()}
              className="btn-primary"
            >
              Reload
            </button>
          </div>
          {import.meta.env.DEV && this.state.error && (
            <pre
              className="mt-4 max-w-xl overflow-auto rounded-lg bg-black/5 p-4 text-left text-xs"
              style={{ color: "var(--text-mute)" }}
            >
              {this.state.error.message}
              {this.state.error.stack ? `\n\n${this.state.error.stack}` : ""}
            </pre>
          )}
        </div>
      );
    }
    return this.props.children;
  }
}
