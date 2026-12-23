import { describe, expect, it } from "vitest";
import { BUILTIN_AVATARS, profileColor } from "./builtinAvatars";

const luminance = (hex: string) => {
  const [r = 0, g = 0, b = 0] = [1, 3, 5].map((i) => {
    const c = parseInt(hex.slice(i, i + 2), 16) / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};

describe("built-in avatars", () => {
  // The pictures are plain white. WCAG 1.4.11 asks 3:1 of a graphic.
  it.each(BUILTIN_AVATARS)("$name's white picture shows on its background", ({ bgColor }) => {
    expect(1.05 / (luminance(bgColor) + 0.05)).toBeGreaterThanOrEqual(3);
  });

  it("draws a background saved before the pictures were white in its darker shade", () => {
    expect(profileColor("#F9A825")).toBe("#C25E00");
    expect(profileColor("#7cb342")).toBe("#558B2F");
  });

  it("keeps the old palette's muted shades and any other colour", () => {
    expect(profileColor("#e53935")).toBe("#9A3F36");
    expect(profileColor("#123456")).toBe("#123456");
  });
});
