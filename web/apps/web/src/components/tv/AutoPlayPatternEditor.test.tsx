import { useState } from "react";
import { describe, expect, it } from "vitest";
import { fireEvent, render, screen, within } from "@testing-library/react";
import { AutoPlayPatternEditor } from "./AutoPlayPatternEditor";
import { autoPlayPatternBlocksSave } from "./TvSettingsForm";

function Harness({ initial = "" }: { initial?: string }) {
  const [value, setValue] = useState(initial);
  return (
    <>
      <AutoPlayPatternEditor label="Pattern" value={value} onChange={setValue} />
      <output data-testid="value">{value}</output>
    </>
  );
}

describe("AutoPlayPatternEditor", () => {
  it("fills the pattern from a TV preset and marks which test names it picks", () => {
    render(<Harness />);
    fireEvent.change(screen.getByLabelText("Preset"), { target: { value: "(2160p|4k|remux)" } });
    expect(screen.getByTestId("value").textContent).toBe("(2160p|4k|remux)");
    expect(screen.getByText(/The TV can run this/)).toBeTruthy();
    const results = within(screen.getByRole("list", { name: "Test results" }));
    expect(results.getAllByLabelText("Matches")).toHaveLength(2);
    expect(screen.getByText("2160p").tagName).toBe("MARK");
  });

  it("says when the TV can't run a pattern, and tests nothing", () => {
    render(<Harness initial="1080p(?!.*cam)" />);
    expect(screen.getByRole("alert").textContent).toMatch(/can't run this pattern/);
    expect(screen.queryByRole("list", { name: "Test results" })).toBeNull();
    expect(screen.getByLabelText("Pattern").getAttribute("aria-invalid")).toBe("true");
  });

  it("tests your own release names and trims the pattern on blur", () => {
    render(<Harness initial="  x265 " />);
    fireEvent.change(screen.getByLabelText(/Try it on release names/), { target: { value: "A.x265\nB.x264" } });
    expect(screen.getByText(/1 of 2 would auto-play/)).toBeTruthy();
    fireEvent.blur(screen.getByLabelText("Pattern"));
    expect(screen.getByTestId("value").textContent).toBe("x265");
  });
});

describe("autoPlayPatternBlocksSave", () => {
  const doc = (mode: string, pattern: string) => ({
    features: {
      player_settings: { stream_auto_play_mode: { value: mode }, stream_auto_play_regex: { value: pattern } },
    },
  });

  it("blocks Regex match with a blank or unrunnable pattern, and nothing else", () => {
    expect(autoPlayPatternBlocksSave(doc("REGEX_MATCH", ""))).toBe(true);
    expect(autoPlayPatternBlocksSave(doc("REGEX_MATCH", "(a)\\1"))).toBe(true);
    expect(autoPlayPatternBlocksSave(doc("REGEX_MATCH", "1080p"))).toBe(false);
    expect(autoPlayPatternBlocksSave(doc("BEST_MATCH", ""))).toBe(false);
  });

  it("doesn't hold up other edits over a pattern that was already saved unusable", () => {
    const saved = doc("REGEX_MATCH", "(a)\\1");
    const edited = { ...saved, features: { ...saved.features, appearance: { theme: { value: "dark" } } } };
    expect(autoPlayPatternBlocksSave(edited, saved)).toBe(false);
    expect(autoPlayPatternBlocksSave(doc("REGEX_MATCH", "(b)\\1"), saved)).toBe(true);
    expect(autoPlayPatternBlocksSave(doc("REGEX_MATCH", ""), doc("BEST_MATCH", ""))).toBe(true);
  });
});
