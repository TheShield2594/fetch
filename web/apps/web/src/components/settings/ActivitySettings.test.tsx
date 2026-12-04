import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ActivitySettings } from "./ActivitySettings";

const getActivity = vi.fn();

vi.mock("../../api", () => ({ api: { getActivity: () => getActivity() } }));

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
