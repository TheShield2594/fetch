import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, resolve } from "node:path";
import { afterEach, describe, expect, it } from "vitest";

/*
 * Reduce motion (#1327) has two halves that must agree: script asks
 * prefersReducedMotion(), and CSS keys off `html[data-motion]`. Each
 * check here fails the moment a new reduced-motion check is written the old
 * way, which would quietly ignore Settings → Appearance. The helper is
 * prefersReducedMotion() in utils/viewTransition.ts.
 */

const SRC = __dirname;
const HELPER = "utils/viewTransition.ts";

function walk(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name);
    return statSync(path).isDirectory() ? walk(path) : [path];
  });
}

const files = walk(SRC);
const read = (path: string) => readFileSync(path, "utf8");

describe("reduced-motion checks (#1327)", () => {
  it("asks prefers-reduced-motion from script only in the helper", () => {
    const offenders = files
      .filter((path) => /\.(ts|tsx)$/.test(path) && !/\.test\.(ts|tsx)$/.test(path))
      .filter((path) => relative(SRC, path) !== HELPER)
      .filter((path) => /prefers-reduced-motion\s*:/.test(read(path).replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, "")))
      .map((path) => relative(SRC, path));
    expect(offenders).toEqual([]);
  });

  it("guards every reduced-motion media block with data-motion, so Settings can override the device", () => {
    const unguarded: string[] = [];
    for (const path of files.filter((p) => p.endsWith(".css"))) {
      const css = read(path).replace(/\/\*[\s\S]*?\*\//g, "");
      for (const match of css.matchAll(/@media \(prefers-reduced-motion: (reduce|no-preference)\)\s*\{/g)) {
        // The block's body, to its matching brace.
        let depth = 1;
        let end = (match.index ?? 0) + match[0].length;
        while (depth > 0 && end < css.length) {
          if (css[end] === "{") depth++;
          else if (css[end] === "}") depth--;
          end++;
        }
        const body = css.slice((match.index ?? 0) + match[0].length, end - 1);
        const guard = match[1] === "reduce" ? 'html:not([data-motion="full"])' : 'html:not([data-motion="reduce"])';
        // Every selector in the block carries the guard.
        for (const rule of body.matchAll(/([^{}]+)\{/g)) {
          for (const selector of (rule[1] ?? "").split(",")) {
            if (selector.trim() && !selector.includes(guard)) unguarded.push(`${relative(SRC, path)}: ${selector.trim()}`);
          }
        }
        // And has its unconditional twin for the setting.
        const twin = match[1] === "reduce" ? 'html[data-motion="reduce"]' : 'html[data-motion="full"]';
        if (!css.includes(twin)) unguarded.push(`${relative(SRC, path)}: no ${twin} rules`);
      }
    }
    expect(unguarded).toEqual([]);
  });
});

describe("public/theme-init.js reduce motion (#1327)", () => {
  const source = readFileSync(resolve(__dirname, "../public/theme-init.js"), "utf8");
  const html = document.documentElement;
  // Runs the pre-paint script as the page does, inline and synchronous.
  const run = () => new Function(source)() as void;

  afterEach(() => {
    window.localStorage.removeItem("fetch:motion");
    html.removeAttribute("data-motion");
    html.removeAttribute("data-theme");
    html.removeAttribute("data-contrast");
  });

  it.each(["reduce", "full"])("sets a saved %s before the app mounts", (choice) => {
    window.localStorage.setItem("fetch:motion", choice);
    run();
    expect(html).toHaveAttribute("data-motion", choice);
  });

  it.each([null, "system", "nonsense"])("leaves the device in charge for %s", (stored) => {
    if (stored) window.localStorage.setItem("fetch:motion", stored);
    run();
    expect(html).not.toHaveAttribute("data-motion");
  });
});
