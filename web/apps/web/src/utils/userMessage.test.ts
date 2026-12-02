import { describe, expect, it, vi } from "vitest";
import { userMessage } from "./userMessage";

describe("userMessage", () => {
  it("shows a message written for people", () => {
    expect(userMessage(new Error("That code is wrong or has expired."), "Couldn't sign in")).toBe(
      "That code is wrong or has expired.",
    );
  });

  it("never shows a programming error", () => {
    const quiet = vi.spyOn(console, "error").mockImplementation(() => {});
    expect(userMessage(new TypeError("Cannot read properties of null (reading 'rating')"), "Couldn't load your rating")).toBe(
      "Couldn't load your rating",
    );
    quiet.mockRestore();
  });

  it("falls back for anything that isn't an Error", () => {
    expect(userMessage("boom", "Something went wrong")).toBe("Something went wrong");
  });
});
