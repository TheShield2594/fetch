import { describe, expect, it } from "vitest";
import { AUTO_PLAY_PATTERN_PRESETS, AUTO_PLAY_TEST_FIXTURES, compileAutoPlayPattern } from "./auto-play-pattern";

const compiled = (pattern: string) => {
  const result = compileAutoPlayPattern(pattern);
  if (!result.ok) throw new Error(`refused: ${result.issue}`);
  return result.pattern;
};

describe("compileAutoPlayPattern", () => {
  it("accepts every TV preset", () => {
    for (const preset of AUTO_PLAY_PATTERN_PRESETS) expect(compileAutoPlayPattern(preset.pattern).ok).toBe(true);
  });

  it("matches case-insensitively and reports the matched span", () => {
    const result = compiled("2160p.*remux").test("Movie.2160P.BluRay.REMUX-X");
    expect(result).toEqual({ matched: true, start: 6, end: 24 });
  });

  it("applies a leading negative lookahead's words to the whole text", () => {
    const noCam = compiled("^(?!.*\\b(cam|hdcam|ts|telesync)\\b).*$");
    expect(noCam.matches("Movie.2024.HDCAM.x264")).toBe(false);
    expect(noCam.matches("Movie.2024.1080p.WEB-DL")).toBe(true);
    const flagged = compiled("(?is)^(?!.*\\b(hdr|remux|2160p)\\b).+$");
    expect(AUTO_PLAY_TEST_FIXTURES.filter(flagged.matches)).toEqual([
      "Movie.2024.1080p.BluRay.x264.DTS-HD.MA.5.1-GROUP",
      "Movie.2024.1080p.WEB-DL.DDP5.1.H.264-GROUP",
      "Movie.2024.720p.WEBRip.x265.AAC-GROUP",
      "Movie.2024.HDCAM.x264-GROUP",
    ]);
  });

  it("keeps a leading positive lookahead", () => {
    const pattern = compiled("^(?=.*1080p).*x264");
    expect(pattern.matches("Movie.1080p.x264")).toBe(true);
    expect(pattern.matches("Movie.720p.x264")).toBe(false);
  });

  it("refuses what the TV can't run", () => {
    expect(compileAutoPlayPattern("")).toEqual({ ok: false, issue: "empty" });
    expect(compileAutoPlayPattern("  .*  ")).toEqual({ ok: false, issue: "empty" });
    expect(compileAutoPlayPattern("a".repeat(1_001))).toEqual({ ok: false, issue: "too-long" });
    for (const pattern of ["1080p(?!.*cam)", "(?<=x)264", "(a)\\1", "a++", "(?>abc)", "^(?!unclosed"]) {
      expect(compileAutoPlayPattern(pattern)).toEqual({ ok: false, issue: "unsupported" });
    }
  });

  it("trims the pattern", () => {
    expect(compiled("  1080p  ").matches("x.1080p.y")).toBe(true);
  });
});
