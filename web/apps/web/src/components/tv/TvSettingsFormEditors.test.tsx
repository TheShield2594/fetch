import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { TvSettingsForm } from "./TvSettingsForm";

/*
 * The badge editor's code arrives after the form. When it doesn't, only the
 * editor's place says so: the form around it, and what was changed there, stay.
 */

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: { id: "p1", name: "Alex", hasPin: false } }) }));
vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getTvSettings: vi.fn(async () => ({ settings: {}, version: 1, updatedAt: null })),
      getTvAddons: vi.fn(async () => ({ addons: [] })),
      getDevices: vi.fn(async () => ({ devices: [] })),
    },
  };
});

let fail!: (error: Error) => void;
vi.mock("./StreamBadgesEditor", () => new Promise((_, reject) => { fail = reject; }));

it("keeps unsaved settings when an editor's code fails to load", async () => {
  vi.spyOn(console, "error").mockImplementation(() => {});
  render(
    <MemoryRouter>
      <TvSettingsForm section="streams" />
    </MemoryRouter>
  );
  const fileSize = await screen.findByRole("switch", { name: /File size badges/ });
  expect(fileSize).toBeChecked();
  await userEvent.click(fileSize);

  await vi.waitFor(() => expect(fail).toBeDefined());
  fail(new Error("Failed to fetch dynamically imported module"));

  expect(await screen.findByText(/Couldn't show the badge editor/)).toBeInTheDocument();
  expect(screen.getByRole("switch", { name: /File size badges/ })).not.toBeChecked();
  expect(screen.getByRole("button", { name: /Save settings/ })).toBeEnabled();
});
