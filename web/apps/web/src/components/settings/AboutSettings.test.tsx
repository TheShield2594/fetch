import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AboutSettings } from "./AboutSettings";

const answer = (body: string, type: string) =>
  vi.stubGlobal("fetch", vi.fn(async () => new Response(body, { headers: { "Content-Type": type } })));

afterEach(() => vi.unstubAllGlobals());

describe("AboutSettings", () => {
  it("links the website's privacy policy and carries TMDB's notice", () => {
    render(<AboutSettings />);
    expect(screen.getByRole("link", { name: /^Privacy/ })).toHaveAttribute("href", expect.stringMatching(/web\/PRIVACY\.md$/));
    expect(screen.getByText(/not endorsed or certified by TMDB/)).toBeInTheDocument();
  });

  it("shows the bundled packages' licenses", async () => {
    answer("react - 19 (MIT)", "text/plain");
    render(<AboutSettings />);
    await userEvent.click(screen.getByRole("button", { name: "Show open-source licenses" }));
    expect(await screen.findByRole("region", { name: "Open-source licenses" })).toHaveTextContent("react - 19 (MIT)");
  });

  it("says so when the server has no license file and answers with the app", async () => {
    answer("<!doctype html>", "text/html; charset=utf-8");
    render(<AboutSettings />);
    await userEvent.click(screen.getByRole("button", { name: "Show open-source licenses" }));
    expect(await screen.findByText(/Couldn't load the licenses/)).toBeInTheDocument();
  });
});
