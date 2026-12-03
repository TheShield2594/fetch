import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { ToastProvider } from "../hooks/useToast";
import { ProfileProvider } from "../hooks/useProfile";
import type { CatalogList } from "../api";
import { ShowOnTvMenu } from "./ShowOnTvMenu";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { getCollections: vi.fn(), saveCollections: vi.fn() } };
});

const { api } = await import("../api");

const LIST: CatalogList = { id: "44444444-4444-4444-8444-444444444444", name: "Family night", kind: "custom", itemCount: 3 };

const renderMenu = (list: CatalogList = LIST) =>
  render(
    <MemoryRouter>
      <ProfileProvider initialProfile={null}>
        <ToastProvider>
          <ShowOnTvMenu list={list} className="btn-secondary" onChanged={vi.fn()} />
        </ToastProvider>
      </ProfileProvider>
    </MemoryRouter>
  );

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(api.getCollections).mockResolvedValue({ collections: [], updatedAt: null, version: 0 });
});

describe("ShowOnTvMenu", () => {
  it("asks for nothing until it is opened, then offers both places", async () => {
    const user = userEvent.setup();
    renderMenu();

    const trigger = screen.getByRole("button", { name: "Show on TV" });
    expect(api.getCollections).not.toHaveBeenCalled();
    await user.click(trigger);

    expect(trigger).toHaveAttribute("aria-expanded", "true");
    expect(await screen.findByRole("switch", { name: "Home row on the TV" })).toBeInTheDocument();
    expect(screen.getByRole("switch", { name: "Stremio catalog" })).toBeInTheDocument();
    await waitFor(() => expect(api.getCollections).toHaveBeenCalledTimes(1));
  });

  it("closes on Escape, back to the button, and keeps what it loaded for the next open", async () => {
    const user = userEvent.setup();
    renderMenu();
    const trigger = screen.getByRole("button", { name: "Show on TV" });
    await user.click(trigger);
    await screen.findByRole("switch", { name: "Home row on the TV" });

    await user.keyboard("{Escape}");
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(trigger).toHaveFocus();
    expect(screen.queryByRole("switch", { name: "Home row on the TV" })).not.toBeInTheDocument();

    await user.click(trigger);
    expect(screen.getByRole("switch", { name: "Home row on the TV" })).toBeInTheDocument();
    expect(api.getCollections).toHaveBeenCalledTimes(1);
  });
});
