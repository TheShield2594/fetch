// The "Regex match" auto-play pattern, compiled the way the TV and desktop compile it
// (`AutoPlayPattern` in shared/…/core/player), so its tester matches what the TV would and the
// website accepts only patterns auto-play can run (#1024). The one difference is length: the
// website limits the whole pattern, the TV each expression, so a very long pattern is refused here.
//
// Both use RE2 (re2js here, RE2/J there): linear-time, so no pattern can stall the page or the
// TV, and with RE2's syntax: no lookaround and no backreferences, except that a lookahead at the
// very start (`^(?!.*\b(cam|ts)\b)`, after optional inline flags such as `(?is)`) is checked on
// its own, as in the TV's presets. Matching is case-insensitive, as on the TV.
import { RE2JS } from "re2js";

/**
 * Longer than any real pattern. Stricter than the TV, which applies `RegexGuard.MAX_PATTERN_LENGTH`
 * to each expression after splitting off leading lookaheads; the website limits the whole pattern.
 */
export const MAX_AUTO_PLAY_PATTERN_LENGTH = 1_000;

/** The TV's presets (`PlaybackAutoPlaySettings`), in its order and with its labels. */
export const AUTO_PLAY_PATTERN_PRESETS: ReadonlyArray<{ label: string; pattern: string }> = [
  { label: "Any 1080p or better", pattern: "(2160p|4k|1080p)" },
  { label: "4K or remux", pattern: "(2160p|4k|remux)" },
  { label: "1080p", pattern: "(1080p|full\\s*hd)" },
  { label: "720p and smaller files", pattern: "(720p|webrip|web-dl)" },
  { label: "Web sources", pattern: "(web[-\\s]?dl|webrip)" },
  { label: "Blu-ray quality", pattern: "(bluray|b[dr]rip|remux)" },
  { label: "HEVC / x265", pattern: "(hevc|x265|h\\.265)" },
  { label: "AVC / x264", pattern: "(x264|h\\.264|avc)" },
  { label: "HDR or Dolby Vision", pattern: "(hdr|hdr10\\+?|dv|dolby\\s*vision)" },
  { label: "Dolby Atmos or DTS", pattern: "(atmos|truehd|dts[-\\s]?hd|dtsx?)" },
  { label: "English", pattern: "(\\beng\\b|english)" },
  { label: "No cam or telesync", pattern: "^(?!.*\\b(cam|hdcam|ts|telesync)\\b).*$" },
  { label: "No remux, HDR or 4K", pattern: "(?is)^(?!.*\\b(hdr|hdr10|dv|dolby|vision|hevc|remux|2160p)\\b).+$" },
];

/** Release names to try a pattern on before typing your own. */
export const AUTO_PLAY_TEST_FIXTURES: readonly string[] = [
  "Movie.2024.2160p.UHD.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.Atmos.7.1-GROUP",
  "Movie.2024.1080p.BluRay.x264.DTS-HD.MA.5.1-GROUP",
  "Movie.2024.1080p.WEB-DL.DDP5.1.H.264-GROUP",
  "Movie.2024.720p.WEBRip.x265.AAC-GROUP",
  "Movie.2024.HDCAM.x264-GROUP",
  "Movie 2024 4K HDR English Multi",
];

export type AutoPlayPatternIssue =
  /** Nothing to match: blank, or no letter or digit. */
  | "empty"
  | "too-long"
  /** Doesn't compile in RE2: lookaround past the start, backreferences, possessive quantifiers… */
  | "unsupported";

export type AutoPlayMatch = { matched: boolean; start?: number; end?: number };

export type CompiledAutoPlayPattern = {
  /** Whether a stream named `text` would be picked, as the TV decides it. */
  matches: (text: string) => boolean;
  /** As `matches`, with where the pattern's main part matched, for highlighting. */
  test: (text: string) => AutoPlayMatch;
};

export type AutoPlayPatternCheck =
  | { ok: true; pattern: CompiledAutoPlayPattern }
  | { ok: false; issue: AutoPlayPatternIssue };

const INLINE_FLAGS = /^\(\?[a-zA-Z]+\)/;
/** A leading negative lookahead over a flat word group. Group 1 is the words. */
const LEADING_WORDS = /^\(\?![^()]*?\(([^()]+)\)/;
const LETTER_OR_DIGIT = /[\p{L}\p{N}]/u;

const compileRe2 = (pattern: string): RE2JS | null => {
  if (pattern.trim() === "" || pattern.length > MAX_AUTO_PLAY_PATTERN_LENGTH) return null;
  try {
    return RE2JS.compile(pattern, RE2JS.CASE_INSENSITIVE);
  } catch {
    return null;
  }
};

/** Index of the `)` closing the group that opens `text`, skipping escapes and classes. */
const closingParen = (text: string): number | null => {
  let depth = 0;
  let inClass = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (c === "\\") i++;
    else if (inClass) {
      if (c === "]") inClass = false;
    } else if (c === "[") inClass = true;
    else if (c === "(") depth++;
    else if (c === ")" && --depth === 0) return i;
  }
  return null;
};

/**
 * `raw` compiled as auto-play compiles it, or why it can't be. What this accepts the TV runs.
 * What it refuses for its syntax the TV would refuse too; a pattern refused only for its length
 * (see [MAX_AUTO_PLAY_PATTERN_LENGTH]) is the website's own limit.
 */
export const compileAutoPlayPattern = (raw: string): AutoPlayPatternCheck => {
  const trimmed = raw.trim();
  if (trimmed === "" || !LETTER_OR_DIGIT.test(trimmed)) return { ok: false, issue: "empty" };
  if (trimmed.length > MAX_AUTO_PLAY_PATTERN_LENGTH) return { ok: false, issue: "too-long" };
  const unsupported = { ok: false, issue: "unsupported" } as const;
  const flags = INLINE_FLAGS.exec(trimmed)?.[0] ?? "";
  let rest = trimmed.slice(flags.length);
  const lookaheads: Array<{ mustMatch: boolean; regex: RE2JS }> = [];
  const words: string[] = [];
  if (rest.startsWith("^")) {
    let tail = rest.slice(1);
    while (tail.startsWith("(?!") || tail.startsWith("(?=")) {
      const close = closingParen(tail);
      if (close === null) return unsupported;
      const mustMatch = tail.startsWith("(?=");
      if (!mustMatch) {
        const group = LEADING_WORDS.exec(tail)?.[1];
        if (group) words.push(...group.split("|").map((w) => w.trim()).filter((w) => w !== ""));
      }
      const regex = compileRe2(`${flags}^(?:${tail.slice(3, close)})`);
      if (!regex) return unsupported;
      lookaheads.push({ mustMatch, regex });
      tail = tail.slice(close + 1);
    }
    rest = `^${tail}`;
  }
  const include = compileRe2(flags + rest);
  if (!include) return unsupported;
  // Words are matched literally and whole, as the TV does: anything but a letter or digit is a boundary.
  let exclude: RE2JS | null = null;
  if (words.length > 0) {
    exclude = compileRe2(`(?:^|[^A-Za-z0-9])(?:${words.map((w) => RE2JS.quote(w)).join("|")})(?:[^A-Za-z0-9]|$)`);
    if (!exclude) return unsupported;
  }
  const test = (text: string): AutoPlayMatch => {
    if (!lookaheads.every(({ mustMatch, regex }) => regex.matcher(text).find() === mustMatch)) return { matched: false };
    if (exclude && exclude.matcher(text).find()) return { matched: false };
    const matcher = include.matcher(text);
    if (!matcher.find()) return { matched: false };
    return { matched: true, start: matcher.start(), end: matcher.end() };
  };
  return { ok: true, pattern: { test, matches: (text) => test(text).matched } };
};

/** What the settings say about a pattern the TV can't use. */
export const autoPlayPatternIssueText = (issue: AutoPlayPatternIssue): string => {
  switch (issue) {
    case "empty":
      return "Add a pattern: with none, nothing auto-plays.";
    case "too-long":
      return `Keep the pattern under ${MAX_AUTO_PLAY_PATTERN_LENGTH} characters, the most the website saves.`;
    case "unsupported":
      return (
        "The TV can't run this pattern, so nothing would auto-play. It matches with RE2: no lookbehind, " +
        "no backreferences, no possessive quantifiers or atomic groups, and a lookahead only at the very start."
      );
  }
};
