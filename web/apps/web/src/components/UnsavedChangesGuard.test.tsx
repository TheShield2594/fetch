import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { BrowserRouter, Link, Route, Routes, useLocation, useNavigate, type NavigateFunction } from "react-router";
import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import { installNavigationGuard } from "../utils/navigationGuard";
import { UnsavedChangesGuard } from "./UnsavedChangesGuard";

let navigate: NavigateFunction;
let location: ReturnType<typeof useLocation>;

let leaveCopy: Parameters<typeof UnsavedChangesGuard>[0]["copy"];

function Form() {
  const [value, setValue] = useState("");
  navigate = useNavigate();
  location = useLocation();
  return (
    <div>
      <input aria-label="Name" value={value} onChange={(e) => setValue(e.target.value)} />
      <UnsavedChangesGuard when={value !== ""} copy={leaveCopy} />
      <Link to="/elsewhere">Elsewhere</Link>
      <Link to="#main">Skip</Link>
    </div>
  );
}

const renderAt = (path = "/form") => {
  window.history.replaceState({ idx: 0 }, "", path);
  render(
    <BrowserRouter>
      <Routes>
        <Route path="/form" element={<Form />} />
        <Route path="/elsewhere" element={<p>Somewhere else</p>} />
      </Routes>
    </BrowserRouter>
  );
};

beforeAll(() => {
  // As main.tsx does, before any router listens.
  installNavigationGuard();
});

beforeEach(() => {
  window.history.replaceState({ idx: 0 }, "", "/form");
  leaveCopy = undefined;
});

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

    await screen.findByRole("alertdialog", { name: "Discard changes?" });
    expect(screen.getByRole("button", { name: "Keep editing" })).toHaveFocus();

    await userEvent.click(screen.getByRole("button", { name: "Keep editing" }));
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    expect(screen.getByLabelText("Name")).toHaveValue("Alex");
    expect(window.location.pathname).toBe("/form");
  });

  it("leaves on Discard changes", async () => {
    renderAt();
    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    await userEvent.click(screen.getByRole("link", { name: "Elsewhere" }));
    await userEvent.click(await screen.findByRole("button", { name: "Discard changes" }));

    expect(await screen.findByText("Somewhere else")).toBeInTheDocument();
  });

  it("holds Back too: the page stays, and Discard changes goes on back", async () => {
    renderAt();
    act(() => void navigate("/form?step=2"));
    await userEvent.type(screen.getByLabelText("Name"), "Alex");

    act(() => window.history.back());

    await userEvent.click(await screen.findByRole("button", { name: "Keep editing" }));
    await waitFor(() => expect(window.location.search).toBe("?step=2"));
    expect(location.search).toBe("?step=2");
    expect(screen.getByLabelText("Name")).toHaveValue("Alex");

    act(() => window.history.back());
    await userEvent.click(await screen.findByRole("button", { name: "Discard changes" }));
    await waitFor(() => expect(location.search).toBe(""));
    expect(window.location.search).toBe("");
  });

  it("doesn't ask for a link to a #hash on the same page", async () => {
    renderAt();
    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    await userEvent.click(screen.getByRole("link", { name: "Skip" }));

    await waitFor(() => expect(location.hash).toBe("#main"));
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

  it("asks in words of its own when given them", async () => {
    leaveCopy = { title: "Leave without your codes?", message: "Not shown again.", keepLabel: "Stay", leaveLabel: "Leave anyway" };
    renderAt();
    await userEvent.type(screen.getByLabelText("Name"), "Alex");
    await userEvent.click(screen.getByRole("link", { name: "Elsewhere" }));

    await screen.findByRole("alertdialog", { name: "Leave without your codes?" });
    expect(screen.getByRole("button", { name: "Stay" })).toHaveFocus();
    await userEvent.click(screen.getByRole("button", { name: "Leave anyway" }));
    expect(await screen.findByText("Somewhere else")).toBeInTheDocument();
  });
});
