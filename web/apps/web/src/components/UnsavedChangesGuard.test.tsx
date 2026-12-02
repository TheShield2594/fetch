import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { createMemoryRouter, Link, RouterProvider } from "react-router";
import { describe, expect, it } from "vitest";
import { UnsavedChangesGuard } from "./UnsavedChangesGuard";

function Form() {
  const [value, setValue] = useState("");
  return (
    <div>
      <input aria-label="Name" value={value} onChange={(e) => setValue(e.target.value)} />
      <button type="button" onClick={() => setValue("")}>
        Save
      </button>
      <UnsavedChangesGuard when={value !== ""} />
      <Link to="/elsewhere">Elsewhere</Link>
      <Link to="#main">Skip</Link>
    </div>
  );
}

const renderAt = () => {
  const router = createMemoryRouter(
    [
      { path: "/form", element: <Form /> },
      { path: "/elsewhere", element: <p>Somewhere else</p> },
    ],
    { initialEntries: ["/form"] }
  );
  render(<RouterProvider router={router} />);
  return router;
};

describe("UnsavedChangesGuard", () => {
  it("lets a clean form be left without asking", async () => {
    renderAt();
    await userEvent.click(screen.getByRole("link", { name: "Elsewhere" }));
    expect(await screen.findByText("Somewhere else")).toBeInTheDocument();
  });

  it("asks before leaving edits, and Keep editing stays with them", async () => {
    renderAt();
    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    await userEvent.click(screen.getByRole("link", { name: "Elsewhere" }));

    const dialog = await screen.findByRole("alertdialog", { name: "Discard changes?" });
    expect(screen.getByRole("button", { name: "Keep editing" })).toHaveFocus();
    expect(dialog).toBeInTheDocument();

    await userEvent.click(screen.getByRole("button", { name: "Keep editing" }));
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    expect(screen.getByLabelText("Name")).toHaveValue("Alex");
  });

  it("leaves on Discard changes", async () => {
    renderAt();
    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    await userEvent.click(screen.getByRole("link", { name: "Elsewhere" }));
    await userEvent.click(await screen.findByRole("button", { name: "Discard changes" }));

    expect(await screen.findByText("Somewhere else")).toBeInTheDocument();
  });

  it("asks on Back too", async () => {
    const router = renderAt();
    // A history entry to go back from.
    await router.navigate("/form?step=2");
    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    await router.navigate(-1);

    await userEvent.click(await screen.findByRole("button", { name: "Keep editing" }));
    expect(router.state.location.search).toBe("?step=2");
    expect(screen.getByLabelText("Name")).toHaveValue("Alex");
  });

  it("doesn't ask for a link to a #hash on the same page", async () => {
    const router = renderAt();
    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    await userEvent.click(screen.getByRole("link", { name: "Skip" }));

    await waitFor(() => expect(router.state.location.hash).toBe("#main"));
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
  });

  it("has the browser ask before closing the tab with edits", async () => {
    renderAt();
    const clean = new Event("beforeunload", { cancelable: true });
    window.dispatchEvent(clean);
    expect(clean.defaultPrevented).toBe(false);

    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    const dirty = new Event("beforeunload", { cancelable: true });
    window.dispatchEvent(dirty);
    expect(dirty.defaultPrevented).toBe(true);
  });
});
