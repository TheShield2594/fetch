import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ActivitySettings } from "./ActivitySettings";

const getActivity = vi.fn();

vi.mock("../../api", () => ({ api: { getActivity: (before?: string) => getActivity(before) } }));

beforeEach(() => {
  getActivity.mockReset().mockResolvedValue({ events: [] });
});

describe("ActivitySettings", () => {
  it("says so when nothing is recorded", async () => {
    render(<ActivitySettings />);

    expect(await screen.findByText("Nothing recorded yet.")).toBeInTheDocument();
  });

  it("lists the recorded events", async () => {
    getActivity.mockResolvedValue({
      events: [
        {
          id: "e1",
          kind: "access_token_created",
          detail: "Home Assistant",
          ipAddress: "10.0.0.9",
          userAgent: "HomeAssistant/2026.1",
          createdAt: "2026-12-04T12:00:00.000Z",
        },
      ],
    });

    render(<ActivitySettings />);

    const list = await screen.findByRole("list", { name: "Recent activity" });
    expect(within(list).getByText("Access token made")).toBeInTheDocument();
  });

  it("reaches past the first page, so a flood of attempts can't push the rest out of sight", async () => {
    const user = userEvent.setup();
    const event = (id: string, kind: string) => ({
      id,
      kind,
      detail: null,
      ipAddress: null,
      userAgent: null,
      createdAt: "2026-12-04T12:00:00.000Z",
    });
    getActivity
      .mockResolvedValueOnce({ events: Array.from({ length: 50 }, (_, i) => event(`a${i}`, "password_check_failed")), more: true })
      .mockRejectedValueOnce(new Error("offline"))
      .mockResolvedValueOnce({ events: [event("b1", "password_changed")], more: false });
    render(<ActivitySettings />);

    await user.click(await screen.findByRole("button", { name: "Show the last 50" }));
    await user.click(screen.getByRole("button", { name: "Show older" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't load older activity.");

    await user.click(screen.getByRole("button", { name: "Show older" }));
    expect(await screen.findByText("Password changed")).toBeInTheDocument();
    expect(getActivity).toHaveBeenLastCalledWith("a49");
    expect(screen.queryByRole("button", { name: "Show older" })).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("shows the shared retry card when activity can't be read, and recovers (#1161)", async () => {
    const user = userEvent.setup();
    getActivity
      .mockRejectedValueOnce(new Error("Network request failed"))
      .mockResolvedValue({
        events: [
          {
            id: "e1",
            kind: "access_token_created",
            detail: null,
            ipAddress: null,
            userAgent: null,
            createdAt: "2026-12-04T12:00:00.000Z",
          },
        ],
      });

    render(<ActivitySettings />);

    // #1161: the shared retry card — quiet, without role="alert", because
    // the rest of the page still works.
    expect(await screen.findByText("Network request failed")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByText("Access token made")).toBeInTheDocument();
    expect(getActivity).toHaveBeenCalledTimes(2);
  });
});
