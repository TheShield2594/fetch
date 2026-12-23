import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { TagsSection } from "./TagsSection";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: { getTags: vi.fn(), getItemTags: vi.fn(), assignTag: vi.fn(), removeTag: vi.fn() },
  };
});

const { api } = await import("../../api");
const getTags = vi.mocked(api.getTags);
const getItemTags = vi.mocked(api.getItemTags);
const assignTag = vi.mocked(api.assignTag);

const createdAt = "2026-01-01T00:00:00.000Z";
const tag = (id: string, name: string) => ({ id, name, createdAt });

/** The suggestions the field offers, by the `<datalist>` it names. */
const suggestions = () => {
  const field = screen.getByRole("combobox", { name: "Add tag" });
  const list = document.getElementById(field.getAttribute("list")!);
  return [...(list?.querySelectorAll("option") ?? [])].map((o) => o.value);
};

beforeEach(() => {
  vi.clearAllMocks();
  getTags.mockResolvedValue({
    tags: [
      { ...tag("a", "comfort"), itemCount: 3 },
      { ...tag("b", "noir"), itemCount: 1 },
      { ...tag("c", "rewatch"), itemCount: 2 },
    ],
  });
  getItemTags.mockResolvedValue({ tags: [tag("b", "noir")] });
});

describe("TagsSection", () => {
  it("suggests the profile's tags, leaving out the ones the title already has", async () => {
    render(<TagsSection imdbId="tt1" type="movie" />);

    await screen.findByText("noir");
    await waitFor(() => expect(suggestions()).toEqual(["comfort", "rewatch"]));
  });

  it("still makes a new tag from a name nobody has used, and suggests it afterwards", async () => {
    const user = userEvent.setup();
    assignTag.mockResolvedValue({ tag: tag("d", "cosy") });
    const { rerender } = render(<TagsSection imdbId="tt1" type="movie" />);
    await waitFor(() => expect(suggestions()).toEqual(["comfort", "rewatch"]));

    getItemTags.mockResolvedValue({ tags: [tag("b", "noir"), tag("d", "cosy")] });
    await user.type(screen.getByRole("combobox", { name: "Add tag" }), "cosy{Enter}");

    expect(assignTag).toHaveBeenCalledWith("cosy", "movie", "tt1");
    expect(await screen.findByText("cosy")).toBeInTheDocument();
    expect(suggestions()).toEqual(["comfort", "rewatch"]);

    // The panel moves to another title without remounting (#1086).
    getItemTags.mockResolvedValue({ tags: [] });
    rerender(<TagsSection imdbId="tt2" type="movie" />);
    await waitFor(() => expect(suggestions()).toEqual(["comfort", "noir", "rewatch", "cosy"]));
    expect(getTags).toHaveBeenCalledTimes(1);
  });

  it("says when the tags couldn't be loaded, rather than showing none, and retries", async () => {
    const user = userEvent.setup();
    getItemTags.mockRejectedValueOnce(new Error("offline"));
    render(<TagsSection imdbId="tt1" type="movie" />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't load this title's tags.");
    await user.type(screen.getByRole("combobox", { name: "Add tag" }), "half");
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByText("noir")).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    // What was being typed is kept.
    expect(screen.getByRole("combobox", { name: "Add tag" })).toHaveValue("half");
  });

  it("keeps another title's error when an add for the last one finishes", async () => {
    const user = userEvent.setup();
    let added!: () => void;
    assignTag.mockReturnValue(new Promise((resolve) => (added = () => resolve({ tag: tag("d", "cosy") }))));
    const { rerender } = render(<TagsSection imdbId="tt1" type="movie" />);
    await screen.findByText("noir");
    await user.type(screen.getByRole("combobox", { name: "Add tag" }), "cosy{Enter}");

    getItemTags.mockRejectedValueOnce(new Error("offline"));
    rerender(<TagsSection imdbId="tt2" type="movie" />);
    await screen.findByRole("alert");
    await act(async () => added());

    expect(screen.getByRole("alert")).toBeInTheDocument();
    expect(screen.queryByText("noir")).not.toBeInTheDocument();
  });

  it("ignores a retry's answer from before a tag was saved", async () => {
    const user = userEvent.setup();
    assignTag.mockResolvedValue({ tag: tag("d", "cosy") });
    getItemTags.mockRejectedValueOnce(new Error("offline"));
    render(<TagsSection imdbId="tt1" type="movie" />);
    await screen.findByRole("alert");

    let answerLate!: () => void;
    getItemTags.mockReturnValueOnce(new Promise((resolve) => (answerLate = () => resolve({ tags: [] }))));
    await user.click(screen.getByRole("button", { name: "Retry" }));
    getItemTags.mockResolvedValue({ tags: [tag("d", "cosy")] });
    await user.type(screen.getByRole("combobox", { name: "Add tag" }), "cosy{Enter}");
    await screen.findByText("cosy");
    await act(async () => answerLate());

    expect(screen.getByText("cosy")).toBeInTheDocument();
  });
});
