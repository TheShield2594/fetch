import type { Config } from "tailwindcss";

export default {
  content: ["./index.html", "./src/**/*.{ts,tsx}"],
  theme: {
    extend: {
      colors: {
        accent: {
          400: "rgb(var(--accent-2-rgb))",
          500: "rgb(var(--accent-rgb))",
          600: "rgb(var(--accent-strong-rgb))",
          // Contrast-safe pair for the accent — see the comment at the top of
          // src/index.css. `on` goes on top of an accent-500/600 fill; `text` is
          // the accent used as text on a page background.
          on: "rgb(var(--on-accent-rgb))",
          text: "rgb(var(--accent-text-rgb))",
        },
        // Status text, themed — the Tailwind-side names for the --status-*
        // trio, so `text-danger` and `style={{ color: "var(--status-bad)" }}`
        // are the same colour rather than two that drift. See the note above
        // those tokens in src/index.css for why a fixed `text-rose-600` can't
        // do this job across five themes.
        danger: "var(--status-bad)",
        success: "var(--status-ok)",
        warning: "var(--status-warn)",
        // The three text tokens (#1440): `text-ink`, `text-ink-dim` and
        // `text-ink-mute` are --text, --text-dim and --text-mute, so a theme
        // change is one edit in src/index.css rather than one per component,
        // and a hover or focus class can override them, which an inline style
        // never let it.
        ink: { DEFAULT: "var(--text)", dim: "var(--text-dim)", mute: "var(--text-mute)" },
        // The surfaces, page backgrounds and hairlines (#1440), the same way:
        // `bg-surface`, `bg-surface-strong`, `bg-page-0`, `bg-page-1`,
        // `border-line`, `border-line-strong` and `border-line-field`.
        surface: { DEFAULT: "var(--surface)", strong: "var(--surface-strong)" },
        page: { 0: "var(--bg-0)", 1: "var(--bg-1)" },
        line: { DEFAULT: "var(--border)", strong: "var(--border-strong)", field: "var(--border-field)" },
        // The focus indicator, which answers SC 1.4.11's 3:1 rather than
        // 1.4.3's 4.5:1 — `ring-focus` everywhere a control takes a ring.
        focus: "var(--focus-ring)",
        // Stats' two series (see --chart-* in src/index.css).
        chart: { film: "var(--chart-film)", episode: "var(--chart-episode)" },
      },
      // One interface face, and a mono face for content that is genuinely code.
      // Both point at the variable rather than restating a stack, so a utility
      // class and a component class can't end up on two different fonts — see
      // the --font-ui note in src/index.css.
      //
      fontFamily: {
        sans: "var(--font-ui)",
        mono: "var(--font-mono)",
      },
      fontSize: {
        // Supporting metadata (year, genre chips, episode counts) leans on this
        // token across nearly every card. Held at a 12px floor for legibility —
        // kept as a distinct token so dense metadata can carry tighter tracking
        // than body `xs` without dropping below the readable minimum.
        "2xs": ["0.75rem", { lineHeight: "1rem" }],
        // The rest of the scale by role, named as the platform names them, so a
        // size is a rank rather than a number someone typed. Size only: line
        // height stays with the caller (`leading-*`), as it did with the
        // arbitrary values these replace. Nothing goes below `2xs`'s 12px.
        footnote: "0.8125rem",
        callout: "0.9375rem",
        headline: "1.0625rem",
        title2: "1.375rem",
        title1: "1.75rem",
        "large-title": "2.125rem",
        // The display rank's cap where it shares a row (the Shelf's lead card).
        "display-cap": "2.75rem",
        // The display rank: fluid from 44px on a phone to 64px wide.
        display: "clamp(2.75rem, 1.9rem + 3.6vw, 4rem)",
      },
      aspectRatio: {
        poster: "2 / 3",
      },
      // The dashboard's repeating grid unit — see the --poster-card-w note in
      // src/index.css. Pointed at the variable rather than restating the value
      // so `w-poster-card` and the arbitrary grid templates that need the raw
      // var stay one definition.
      spacing: {
        "poster-card": "var(--poster-card-w)",
      },
      // Three ranks of surface, three radii — see the "Radius ranks" note in
      // src/index.css for which surface takes which. The values are the
      // platform's continuous-corner sizes: 10 for poster art, 14 for a
      // grouped list or a button that fills a row, 22 for anything over a
      // scrim.
      borderRadius: {
        xl: "0.625rem",
        "2xl": "0.875rem",
        "3xl": "1.375rem",
      },
      // Elevation. Three tiers, themed — the values live on :root in
      // src/index.css so the dark themes can trade warm-black for real black
      // instead of casting a shadow nobody can see.
      boxShadow: {
        e1: "var(--elevation-1)",
        e2: "var(--elevation-2)",
        e3: "var(--elevation-3)",
      },
      // Stacking. One named scale for everything fixed or sticky in the shell
      // and every overlay, lowest first, so where a surface sits is a word
      // rather than a number picked to beat its neighbour (#1070). Purely local
      // stacking — `z-10` inside a card, an absolute dropdown under its button —
      // stays numeric: it only competes with its own siblings.
      //
      //   sticky          in-page sticky bars (Search's query panel, the
      //                   offline banner): below the chrome, so a focus-opened
      //                   rail is never painted over by the page it covers
      //   header          the top bar, and the fade under the tab bar
      //   rail            the desktop rail and the phone's tab bar
      //   overlay         dialogs and sheets over a scrim, the detail panel
      //   overlay-nested  a dialog opened from one of those (watch date,
      //                   check-in, the shortcuts sheet, the profile menu)
      //   palette         the command palette, which opens over any of them
      //   update          the update prompt. Under the profile sheet, as it
      //                   always was: the sheet's focus trap makes everything
      //                   outside it inert, so a prompt drawn over the sheet
      //                   would be visible but dead, could cover its discard
      //                   confirmation, and its Reload would throw away an
      //                   unsaved profile draft. It sits beside the toasts
      //                   rather than under them: the stack lifts itself clear
      //                   of the prompt (--update-prompt-h), so they never meet
      //   sheet           the profile sheet
      //   toast           toasts: above every sheet, or one raised while a
      //                   sheet is open lands under its scrim
      //   blocking        what has to be answered before anything else (the
      //                   unsaved-changes guard, the profile switcher), and the
      //                   skip link, which must never be hidden
      zIndex: {
        sticky: "20",
        header: "30",
        rail: "40",
        overlay: "50",
        "overlay-nested": "60",
        palette: "100",
        update: "110",
        sheet: "150",
        toast: "160",
        blocking: "200",
      },
      // The one curve anything that travels a distance eases on: the
      // --ease-settle token in src/index.css.
      transitionTimingFunction: {
        settle: "var(--ease-settle)",
      },
      // Three tiers of motion, same source of truth as the CSS below. `base`
      // matches the 200ms the base layer gives every button, link and input,
      // so a control that opts into `transition-all` eases at the same rate as
      // the one beside it that didn't.
      transitionDuration: {
        fast: "var(--duration-fast)",
        base: "var(--duration-base)",
        slow: "var(--duration-slow)",
      },
    },
  },
  plugins: [],
} satisfies Config;
