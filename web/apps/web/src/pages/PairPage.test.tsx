import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router";
import { describe, expect, it, vi } from "vitest";
import { PairPage } from "./PairPage";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { confirmPairing: vi.fn() } };
});

const { api } = await import("../api");

describe("PairPage", () => {
  it("fills in the code from the TV's QR link and confirms it", async () => {
    const user = userEvent.setup();
    vi.mocked(api.confirmPairing).mockResolvedValue({ deviceName: "TV" });
    render(
      <MemoryRouter initialEntries={["/pair?code=wxyz-2345"]}>
        <PairPage />
      </MemoryRouter>
    );

    expect(screen.getByLabelText("Code on the device")).toHaveValue("WXYZ-2345");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: "Sign in device" }));

    await waitFor(() => expect(api.confirmPairing).toHaveBeenCalledWith({ code: "WXYZ-2345", name: undefined, currentPassword: "my-password" }));
    expect(await screen.findByText("TV is signed in.")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Go to TV" })).toHaveAttribute("href", "/tv");
    expect(screen.getByRole("link", { name: "Set it up step by step" })).toHaveAttribute("href", "/tv/setup?step=pair");
  });

  it("says what is left to do on the TV when it asks before signing in", async () => {
    const user = userEvent.setup();
    vi.mocked(api.confirmPairing).mockResolvedValue({ deviceName: "Den TV", acceptAddress: "https://fetch.example/api" });
    render(
      <MemoryRouter initialEntries={["/pair?code=wxyz-2345"]}>
        <PairPage />
      </MemoryRouter>
    );

    // The link brings the hub's eight; the TV's own four are typed.
    await user.type(screen.getByLabelText("Code on the device"), "jkmn");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: "Sign in device" }));

    await waitFor(() => expect(api.confirmPairing).toHaveBeenCalledWith({ code: "WXYZ-2345-JKMN", name: undefined, currentPassword: "my-password" }));
    expect(await screen.findByText("The code is confirmed.")).toBeInTheDocument();
    expect(screen.getByText("https://fetch.example/api")).toBeInTheDocument();
    expect(screen.queryByText("Den TV is signed in.")).not.toBeInTheDocument();
  });

  it("asks for the code when the link brought none, and says to check it when it did", () => {
    const { unmount } = render(
      <MemoryRouter initialEntries={["/pair"]}>
        <PairPage />
      </MemoryRouter>
    );
    expect(screen.getByText(/Type the code your TV shows\./)).toBeInTheDocument();
    expect(screen.queryByText(/Check that the code matches/)).not.toBeInTheDocument();
    unmount();

    render(
      <MemoryRouter initialEntries={["/pair?code=wxyz-2345"]}>
        <PairPage />
      </MemoryRouter>
    );
    expect(screen.getByText(/Check that the code matches the one on the TV/)).toBeInTheDocument();
  });

  it("stacks the code, the name and the button on a phone, and lays them in one row from sm up", () => {
    render(
      <MemoryRouter initialEntries={["/pair"]}>
        <PairPage />
      </MemoryRouter>
    );
    // On a phone the row dissolves into the form's column, so the hint can
    // sit straight under the code field; from sm it is one row.
    const controls = screen.getByTestId("pairing-controls");
    expect(controls).toHaveClass("contents", "sm:flex", "sm:flex-row");
    expect(controls.parentElement).toHaveClass("flex-col");
    // Nothing caps the code field's width on a phone, and the name field can't
    // be squeezed to nothing beside it.
    expect(screen.getByLabelText("Code on the device").className).not.toMatch(/max-w-/);
    expect(screen.getByLabelText(/^Name/i)).toHaveClass("w-full");
    expect(screen.getByLabelText(/^Name/i).closest("label")).toHaveClass("sm:min-w-[10rem]");
    expect(screen.getByLabelText("Your password").closest("label")).toHaveClass("sm:min-w-[10rem]");
    expect(screen.getByRole("button", { name: "Sign in device" })).toHaveClass("w-full", "sm:w-auto");
  });
});
