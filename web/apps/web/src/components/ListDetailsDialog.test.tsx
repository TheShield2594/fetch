import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { ListDetailsDialog } from "./ListDetailsDialog";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      ...actual.api,
      previewCollectionSource: vi.fn().mockResolvedValue({ metas: [] }),
      getRegionWatchProviders: vi.fn().mockResolvedValue({ region: "US", providers: [] }),
      searchTmdbEntities: vi.fn().mockResolvedValue({ results: [{ id: 41077, name: "A24", image: null, detail: null }] }),
    },
  };
});

/*
 * The name field's cap and the duplicate hint (#1000). The API allows
 * duplicates and enforces the same cap, so the hint says the name out loud
 * and leaves the save alone — nothing here blocks a submit.
 */
describe("ListDetailsDialog", () => {
  it("stops the name at the cap, as the API does", () => {
    render(<ListDetailsDialog title="New list" submitLabel="Create" onSubmit={vi.fn()} onClose={vi.fn()} />);

    expect(screen.getByLabelText("Name")).toHaveAttribute("maxlength", "100");
  });

  it("names the list already called that, case and edges aside, without blocking the save", async () => {
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    render(
      <ListDetailsDialog
        title="New list"
        submitLabel="Create"
        otherNames={["Sci-Fi Night", "Weekend"]}
        onSubmit={onSubmit}
        onClose={vi.fn()}
      />
    );

    await userEvent.type(screen.getByLabelText("Name"), " sci-fi night ");
    expect(screen.getByText('You already have a list called "Sci-Fi Night".')).toBeInTheDocument();

    await userEvent.click(screen.getByRole("button", { name: "Create" }));
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith({ name: "sci-fi night", description: "" }));
  });

  it("says nothing when no other list has the name", async () => {
    render(
      <ListDetailsDialog
        title="New list"
        submitLabel="Create"
        otherNames={["Sci-Fi Night"]}
        onSubmit={vi.fn()}
        onClose={vi.fn()}
      />
    );

    await userEvent.type(screen.getByLabelText("Name"), "sci-fi nights");
    expect(screen.queryByText(/already have a list/)).not.toBeInTheDocument();
  });

  // #1398 review: the studio and keyword searches sit inside the dialog's form.
  it("doesn't save a smart list when Enter is pressed in a studio search", async () => {
    const user = userEvent.setup();
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    render(<ListDetailsDialog title="New list" submitLabel="Create" offerSmart onSubmit={onSubmit} onClose={vi.fn()} />);

    await user.click(screen.getByRole("button", { name: "Smart list" }));
    await user.type(screen.getByLabelText("Name"), "A24 films");
    await user.click(screen.getByText("More filters"));
    await user.type(screen.getByLabelText("Search for a studio: from studios"), "a24{Enter}");

    expect(await screen.findByRole("button", { name: /A24/ })).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
