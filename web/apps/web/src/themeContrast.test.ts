import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { THEMES } from "./hooks/useTheme";
import { contrastIsMore } from "./hooks/useContrast";

/*
 * Higher contrast (#1326), measured from index.css itself: each theme's tokens,
 * with and without its [data-contrast="more"] block, checked against the
 * targets the option promises. Colours are WCAG relative-luminance ratios;
 * rgba tokens are composited over the ground they are drawn on.
 */

const css = readFileSync(resolve(__dirname, "index.css"), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");

const rules = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((match) => ({
  selectors: (match[1] ?? "").split(",").map((s) => s.trim()),
  decls: Object.fromEntries(
    [...(match[2] ?? "").matchAll(/(--[\w-]+)\s*:\s*([^;]+);/g)].map((d) => [d[1] ?? "", (d[2] ?? "").trim()])
  ),
}));

/** The custom properties a rule with exactly this selector (in its list) declares, in source order. */
function declared(selector: string): Record<string, string> {
  return Object.assign({}, ...rules.filter((rule) => rule.selectors.includes(selector)).map((rule) => rule.decls));
}

const base = (id: string) => declared(`[data-theme="${id}"]`);
const overrides = (id: string) => declared(`[data-theme="${id}"][data-contrast="more"]`);
const withContrast = (id: string) => ({ ...base(id), ...overrides(id) });

type Rgba = [number, number, number, number];

function parse(value: string): Rgba {
  const hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(value)?.[1];
  if (hex) {
    const full = hex.length === 3 ? [...hex].map((c) => c + c).join("") : hex;
    return [0, 2, 4].map((i) => parseInt(full.slice(i, i + 2), 16)).concat(1) as Rgba;
  }
  const parts = /^rgba?\(([^)]+)\)$/.exec(value)?.[1]?.split(",").map((p) => parseFloat(p));
  if (parts && parts.length >= 3) return [parts[0] ?? 0, parts[1] ?? 0, parts[2] ?? 0, parts[3] ?? 1];
  throw new Error(`unparsed colour: ${value}`);
}

/** `fg` laid over an opaque `bg`. */
const over = (fg: Rgba, bg: Rgba): Rgba => [0, 1, 2].map((i) => fg[i]! * fg[3] + bg[i]! * (1 - fg[3])).concat(1) as Rgba;

function luminance([r, g, b]: Rgba): number {
  const [lr, lg, lb] = [r, g, b].map((v) => {
    const c = v / 255;
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * lr! + 0.7152 * lg! + 0.0722 * lb!;
}

function ratio(a: Rgba, b: Rgba): number {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi! + 0.05) / (lo! + 0.05);
}

/**
 * The page, the raised ground, the two card fills on the page, and a strong
 * fill nested in a card (a hovered row inside a Settings panel).
 */
function grounds(tokens: Record<string, string>): Record<string, Rgba> {
  const bg0 = parse(tokens["--bg-0"]!);
  const surface = over(parse(tokens["--surface"]!), bg0);
  return {
    "--bg-0": bg0,
    "--bg-1": parse(tokens["--bg-1"]!),
    "--surface over --bg-0": surface,
    "--surface-strong over --bg-0": over(parse(tokens["--surface-strong"]!), bg0),
    "--surface-strong over --surface": over(parse(tokens["--surface-strong"]!), surface),
  };
}

const TARGETS: Record<string, number> = {
  "--text-dim": 7,
  "--text-mute": 4.5,
  "--border": 3,
  "--border-strong": 3,
  "--border-field": 3,
  "--focus-ring": 3,
};

const CHANGED = ["--text-dim", "--text-mute", "--border", "--border-strong", "--border-field"];

// The tokens as they are with the option off, which it must not disturb.
const TODAY: Record<string, Record<string, string>> = {
  fetch: {
    "--text-dim": "#b4b7bd",
    "--text-mute": "#9a9ea6",
    "--border": "rgba(255,255,255,0.09)",
    "--border-strong": "rgba(255,255,255,0.18)",
    "--border-field": "#6e6e74",
    "--focus-ring": "#f5f5f5",
  },
  light: {
    "--text-dim": "rgba(60,60,67,0.85)",
    "--text-mute": "rgba(60,60,67,0.8)",
    "--border": "rgba(60,60,67,0.18)",
    "--border-strong": "rgba(60,60,67,0.3)",
    "--border-field": "#838388",
    "--focus-ring": "#b3141d",
  },
  glass: {
    "--text-dim": "#b7bcc6",
    "--text-mute": "#8e94a5",
    "--border": "rgba(255,255,255,0.10)",
    "--border-strong": "rgba(255,255,255,0.20)",
    "--border-field": "#6b717e",
    "--focus-ring": "#5e9eff",
  },
  midnight: {
    "--text-dim": "#a3a6b8",
    "--text-mute": "#878a9c",
    "--border": "rgba(244,241,234,0.08)",
    "--border-strong": "rgba(244,241,234,0.16)",
    "--border-field": "#6c6f7a",
    "--focus-ring": "#ffd95a",
  },
  matinee: {
    "--text-dim": "#9ab",
    "--text-mute": "#909eac",
    "--border": "rgba(255,255,255,0.08)",
    "--border-strong": "rgba(255,255,255,0.16)",
    "--border-field": "#6e7b89",
    "--focus-ring": "#ffa040",
  },
};

describe("higher contrast tokens (#1326)", () => {
  it("covers every theme", () => {
    expect(Object.keys(TODAY).sort()).toEqual(THEMES.map((t) => t.id).sort());
  });

  describe.each(THEMES.map((t) => t.id))("%s", (id) => {
    it("clears every target against the page, the raised ground and the cards", () => {
      const tokens = withContrast(id);
      const failures: string[] = [];
      for (const [token, target] of Object.entries(TARGETS)) {
        for (const [name, ground] of Object.entries(grounds(tokens))) {
          const measured = ratio(over(parse(tokens[token]!), ground), ground);
          if (measured < target) failures.push(`${token} on ${name}: ${measured.toFixed(2)}:1 < ${target}:1`);
        }
      }
      expect(failures).toEqual([]);
    });

    it("steps up only text and border tokens, opaque, and leaves the accents alone", () => {
      const more = overrides(id);
      expect(Object.keys(more).sort()).toEqual([...CHANGED].sort());
      for (const value of Object.values(more)) expect(value).toMatch(/^#[0-9a-f]{6}$/i);
      const accents = (tokens: Record<string, string>) =>
        Object.fromEntries(Object.entries(tokens).filter(([name]) => name.startsWith("--accent") || name.startsWith("--on-accent")));
      expect(accents(withContrast(id))).toEqual(accents(base(id)));
      expect(Object.keys(accents(base(id))).length).toBeGreaterThan(0);
    });

    it("changes nothing with the option off", () => {
      const tokens = base(id);
      for (const [token, value] of Object.entries(TODAY[id]!)) expect(tokens[token]).toBe(value);
    });
  });
});

describe("contrastIsMore", () => {
  it("is on for On, and for Match system only while the device asks", () => {
    expect(contrastIsMore("off", true)).toBe(false);
    expect(contrastIsMore("on", false)).toBe(true);
    expect(contrastIsMore("system", true)).toBe(true);
    expect(contrastIsMore("system", false)).toBe(false);
  });
});

describe("public/theme-init.js contrast", () => {
  const source = readFileSync(resolve(__dirname, "../public/theme-init.js"), "utf8");
  const html = document.documentElement;
  const MORE = "(prefers-contrast: more)";

  function mockMedia(matches: boolean) {
    const state = { matches };
    const listeners = new Set<() => void>();
    vi.stubGlobal("matchMedia", (query: string) => ({
      get matches() {
        return query === MORE && state.matches;
      },
      media: query,
      addEventListener: (_type: string, fn: () => void) => {
        if (query === MORE) listeners.add(fn);
      },
      removeEventListener: () => {},
    }));
    return (next: boolean) => {
      state.matches = next;
      for (const fn of listeners) fn();
    };
  }

  // Runs the pre-paint script as the page does, inline and synchronous.
  const run = () => new Function(source)() as void;

  afterEach(() => {
    vi.unstubAllGlobals();
    html.removeAttribute("data-contrast");
    html.removeAttribute("data-theme");
    delete (window as Window & { __fetchContrast?: string }).__fetchContrast;
  });

  it("paints nothing extra by default", () => {
    mockMedia(true);
    run();
    expect(html).not.toHaveAttribute("data-contrast");
  });

  it("paints On before the app mounts", () => {
    mockMedia(false);
    window.localStorage.setItem("fetch:contrast", "on");
    run();
    expect(html).toHaveAttribute("data-contrast", "more");
  });

  it("follows the device for Match system, on any page", () => {
    const setDevice = mockMedia(true);
    window.localStorage.setItem("fetch:contrast", "system");
    run();
    expect(html).toHaveAttribute("data-contrast", "more");

    setDevice(false);
    expect(html).not.toHaveAttribute("data-contrast");
    setDevice(true);
    expect(html).toHaveAttribute("data-contrast", "more");
  });

  it("keeps this visit's choice through a device change when it couldn't be saved", () => {
    const setDevice = mockMedia(false);
    run();
    expect(html).not.toHaveAttribute("data-contrast");

    // Appearance chose On, but the browser refused to store it.
    (window as Window & { __fetchContrast?: string }).__fetchContrast = "on";
    html.setAttribute("data-contrast", "more");
    setDevice(true);
    setDevice(false);
    expect(html).toHaveAttribute("data-contrast", "more");
  });
});
