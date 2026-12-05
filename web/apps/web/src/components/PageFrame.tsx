import type { ReactNode } from "react";
import { PAGE_TITLE } from "./typography";

/*
 * The frame every route sits in.
 *
 * Moving between pages at 1440px used to move the page title: the Shelf's sat
 * at the content column's left edge, Calendar and Stats were centred in a
 * 896px column, History in 768px, Settings narrower still, and Discover and
 * Search had no visible title at all. Each page had chosen its own width and
 * then centred it, so the one thing that should be fixed between routes — where
 * you look to see where you are — was the thing that changed most.
 *
 * One width, one left edge: the full content column, on every page. A page
 * of rows or forms (History, Stats, TV, Profile) used to cap itself at 896px
 * for line length, which at 1440 left a third of the screen empty beside it;
 * those pages lay their sections out in columns instead, and a paragraph that
 * needs a measure caps itself (`max-w-prose`), not the page.
 *
 * And one header: the title, an optional line under it that says what is on
 * the page, and optional actions on the trailing side.
 */

export function PageFrame({
  className = "",
  children,
}: {
  /** Vertical rhythm and the like, which belong to the page. */
  className?: string | undefined;
  children: ReactNode;
}) {
  return <div className={`w-full min-w-0 ${className}`.trim()}>{children}</div>;
}

export function PageHeader({
  title,
  summary,
  actions,
  className = "mb-4",
  titleId,
}: {
  title: ReactNode;
  /** One line describing the whole page — counts, a status, a date range. */
  summary?: ReactNode | undefined;
  /** Controls that act on the whole page, on the trailing side of the title. */
  actions?: ReactNode | undefined;
  /** Spacing below the header. `mb-4` unless the page's own rhythm (a `space-y-*`) spaces it. */
  className?: string | undefined;
  titleId?: string | undefined;
}) {
  return (
    <header className={`flex min-w-0 flex-wrap items-end justify-between gap-x-4 gap-y-3 ${className}`.trimEnd()}>
      <div className="min-w-0">
        {/* #1052: a page moves focus here programmatically (`tabIndex=-1`),
            so the heading carries no focus outline of its own. */}
        <h1 id={titleId} className={`${PAGE_TITLE} focus:outline-none`} style={{ color: "var(--text)" }}>
          {title}
        </h1>
        {/* 15px, not the 12px caption rank: this is the large title's own
            subtitle, and the only line on the screen that describes the whole
            of what is under it. */}
        {summary && (
          <div className="mt-0.5 text-callout" style={{ color: "var(--text-dim)" }}>
            {summary}
          </div>
        )}
      </div>
      {actions && <div className="flex flex-none flex-wrap items-center gap-2">{actions}</div>}
    </header>
  );
}
