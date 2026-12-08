import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { TagsSettings } from "./TagsSettings";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: { getTags: vi.fn(), renameTag: vi.fn(), deleteTag: vi.fn() },
  };
});

const { api, ApiError } = await import("../../api");
const getTags = vi.mocked(api.getTags);
const renameTag = vi.mocked(api.renameTag);
const deleteTag = vi.mocked(api.deleteTag);

const COMFORT = "22222222-2222-4222-8222-222222222222";
const NOIR = "33333333-3333-4333-8333-333333333333";
const createdAt = "2026-01-01T00:00:00.000Z";

const renderTags = () =>
  render(
    <MemoryRouter>
      <TagsSettings />
    </MemoryRouter>
  );

beforeEach(() => {
  vi.clearAllMocks();
  getTags.mockResolvedValue({
    tags: [
      { id: COMFORT, name: "comfort", createdAt, itemCount: 3 },
      { id: NOIR, name: "noir", createdAt, itemCount: 1 },
    ],
  });
  deleteTag.mockResolvedValue(undefined);
});

describe("TagsSettings", () => {
  it("lists each tag with its count and a link to the Shelf narrowed to it", async () => {
    renderTags();

    expect(await screen.findByRole("link", { name: "comfort" })).toHaveAttribute("href", `/?tag=${COMFORT}`);
    expect(screen.getByText("3 titles")).toBeInTheDocument();
    expect(screen.getByText("1 title")).toBeInTheDocument();
  });

  it("says how to make one when there are none", async () => {
    getTags.mockResolvedValue({ tags: [] });
    renderTags();

    expect(await screen.findByText(/No tags yet/)).toBeInTheDocument();
  });

  it("renames a tag in place", async () => {
    const user = userEvent.setup();
    renameTag.mockResolvedValue({ tag: { id: NOIR, name: "neo-noir", createdAt } });
    renderTags();

    await user.click(await screen.findByRole("button", { name: "Rename noir" }));
    const field = screen.getByRole("textbox", { name: "New name for noir" });
    await user.clear(field);
    await user.type(field, "  neo-noir {Enter}");

    expect(renameTag).toHaveBeenCalledWith(NOIR, "neo-noir");
    expect(await screen.findByRole("link", { name: "neo-noir" })).toHaveAttribute("href", `/?tag=${NOIR}`);
    expect(screen.queryByRole("textbox")).toBeNull();
  });

  it("refuses a name another tag has, and says so", async () => {
    const user = userEvent.setup();
    renameTag.mockRejectedValue(new ApiError("A tag with that name already exists", 409));
    renderTags();

    await user.click(await screen.findByRole("button", { name: "Rename noir" }));
    const field = screen.getByRole("textbox", { name: "New name for noir" });
    await user.clear(field);
    await user.type(field, "comfort{Enter}");

    expect(await screen.findByRole("alert")).toHaveTextContent("There's already a tag called “comfort”.");
    // Still editing, so the name can be changed and tried again.
    expect(screen.getByRole("textbox", { name: "New name for noir" })).toHaveValue("comfort");
  });

  it("deletes a tag after a confirm that says how many titles lose it", async () => {
    const user = userEvent.setup();
    renderTags();

    await user.click(await screen.findByRole("button", { name: "Delete comfort" }));
    expect(screen.getByText(/3 titles will lose it/)).toBeInTheDocument();
    expect(deleteTag).not.toHaveBeenCalled();

    await user.click(screen.getByRole("button", { name: "Delete" }));

    expect(deleteTag).toHaveBeenCalledWith(COMFORT);
    await screen.findByRole("link", { name: "noir" });
    expect(screen.queryByRole("link", { name: "comfort" })).toBeNull();
  });
});
