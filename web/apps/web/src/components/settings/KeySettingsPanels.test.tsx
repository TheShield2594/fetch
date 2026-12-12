import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ComponentType } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { OmdbSettings } from "./OmdbSettings";
import { RpdbSettings } from "./RpdbSettings";

const getStatus = vi.fn();
const setKey = vi.fn();

vi.mock("../../api", () => ({
  api: {
    getOmdbStatus: () => getStatus(),
    setOmdbKey: (apiKey: string) => setKey(apiKey),
    removeOmdbKey: vi.fn(),
    getRpdbStatus: () => getStatus(),
    setRpdbKey: (apiKey: string) => setKey(apiKey),
    removeRpdbKey: vi.fn(),
  },
}));

beforeEach(() => {
  getStatus.mockReset().mockResolvedValue({ configured: false });
  setKey.mockReset().mockResolvedValue({ configured: true });
});

// The OMDb and RPDB panels read their status through useResource (#1438).
describe.each<[string, ComponentType]>([
  ["OMDB", OmdbSettings],
  ["RPDB", RpdbSettings],
])("%s key panel", (service, Panel) => {
  const field = () => screen.findByLabelText(`${service} API key`);

  it("says it is checking, then shows the status it read", async () => {
    getStatus.mockResolvedValue({ configured: true });
    render(<Panel />);

    expect(screen.getByText(`Checking ${service} status…`)).toBeInTheDocument();
    expect(await screen.findByText("Active")).toBeInTheDocument();
  });

  it("saves a key and reports it active", async () => {
    render(<Panel />);

    await userEvent.type(await field(), "  a-key  ");
    await userEvent.click(screen.getByRole("button", { name: new RegExp(`save ${service} key`, "i") }));

    await waitFor(() => expect(setKey).toHaveBeenCalledWith("a-key"));
    expect(await screen.findByText("Active")).toBeInTheDocument();
  });

  it("says why the status couldn't be read, keeps the form, and drops the message once a save is tried", async () => {
    getStatus.mockRejectedValue(new Error("Server unreachable"));
    render(<Panel />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Server unreachable");
    await userEvent.type(await field(), "a-key");
    await userEvent.click(screen.getByRole("button", { name: new RegExp(`save ${service} key`, "i") }));

    expect(await screen.findByText("Active")).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });
});
