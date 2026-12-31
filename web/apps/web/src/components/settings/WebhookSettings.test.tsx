import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { WebhookSettings, webhookUrl } from "./WebhookSettings";
import { timeAgo } from "../../utils/timeAgo";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: { getWebhookKey: vi.fn(), createWebhookKey: vi.fn(), removeWebhookKey: vi.fn() },
  };
});

const { refreshHealth } = vi.hoisted(() => ({ refreshHealth: vi.fn() }));
vi.mock("../../hooks/useSettingsHealth", () => ({ useSettingsHealth: () => ({ sections: {}, refresh: refreshHealth }) }));

const { api, runtimeConfig } = await import("../../api");
const getWebhookKey = vi.mocked(api.getWebhookKey);
const createWebhookKey = vi.mocked(api.createWebhookKey);
const removeWebhookKey = vi.mocked(api.removeWebhookKey);

beforeEach(() => {
  vi.clearAllMocks();
  getWebhookKey.mockResolvedValue({ configured: false, createdAt: null });
  createWebhookKey.mockResolvedValue({ key: "fwh_abc", createdAt: "2026-10-27T00:00:00.000Z" });
  removeWebhookKey.mockResolvedValue(undefined);
});

/** Presses "Make a webhook link" and gives the password it asks for. */
const makeFirstLink = async (user: ReturnType<typeof userEvent.setup>, password = "correct-horse") => {
  await user.click(await screen.findByRole("button", { name: /make a webhook link/i }));
  await user.type(screen.getByLabelText("Current password"), password);
  await user.click(screen.getByRole("button", { name: "Make link" }));
};

describe("webhookUrl", () => {
  it("is absolute even when the API is a path on this origin", () => {
    vi.spyOn(runtimeConfig, "getApiBase").mockReturnValueOnce("/api");
    expect(webhookUrl("plex", "fwh_abc")).toBe(`${window.location.origin}/api/webhooks/plex?token=fwh_abc`);
  });

  it("keeps a full API address as it is", () => {
    vi.spyOn(runtimeConfig, "getApiBase").mockReturnValueOnce("https://watchfetch.tv/api/");
    expect(webhookUrl("jellyfin", "fwh_abc")).toBe("https://watchfetch.tv/api/webhooks/jellyfin?token=fwh_abc");
  });
});

describe("WebhookSettings", () => {
  it("makes a link and shows it for each media server, once", async () => {
    const user = userEvent.setup();
    render(<WebhookSettings />);

    await makeFirstLink(user);
    expect(createWebhookKey).toHaveBeenCalledWith("correct-horse");
    // The section's pill and sidebar dot hear of it, rather than waiting for a reload.
    expect(refreshHealth).toHaveBeenCalledTimes(1);

    for (const server of ["Plex", "Jellyfin", "Emby"]) {
      expect(screen.getByLabelText(`${server} webhook URL`)).toHaveValue(
        webhookUrl(server.toLowerCase(), "fwh_abc")
      );
    }
    expect(screen.getByRole("button", { name: /make a new link/i })).toBeInTheDocument();
  });

  it("says a link exists without showing it, and removes it", async () => {
    getWebhookKey.mockResolvedValue({ configured: true, createdAt: "2026-10-01T00:00:00.000Z" });
    const user = userEvent.setup();
    render(<WebhookSettings />);

    expect(await screen.findByRole("status")).toHaveTextContent(/you have a webhook link/i);
    expect(screen.queryByLabelText("Plex webhook URL")).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /remove link/i }));
    expect(removeWebhookKey).not.toHaveBeenCalled();
    await user.click(within(screen.getByRole("alertdialog", { name: "Remove the webhook link?" })).getByRole("button", { name: "Remove link" }));

    expect(removeWebhookKey).toHaveBeenCalled();
    expect(await screen.findByRole("button", { name: /make a webhook link/i })).toBeInTheDocument();
    expect(refreshHealth).toHaveBeenCalledTimes(1);
  });

  it("makes nothing on a wrong password, and lets it be typed again", async () => {
    createWebhookKey.mockRejectedValueOnce(new Error("Incorrect password"));
    const user = userEvent.setup();
    render(<WebhookSettings />);

    await makeFirstLink(user, "wrong");

    expect(await screen.findByRole("alert")).toHaveTextContent("Incorrect password");
    expect(screen.queryByLabelText("Plex webhook URL")).not.toBeInTheDocument();
    expect(screen.getByLabelText("Current password")).toBeInTheDocument();
  });

  it("asks for the password before replacing a link", async () => {
    getWebhookKey.mockResolvedValue({ configured: true, createdAt: "2026-10-01T00:00:00.000Z" });
    const user = userEvent.setup();
    render(<WebhookSettings />);

    await user.click(await screen.findByRole("button", { name: /make a new link/i }));
    const review = screen.getByRole("alertdialog", { name: "Make a new webhook link?" });
    expect(within(review).getByRole("button", { name: "Make a new link" })).toBeDisabled();
    await user.type(within(review).getByLabelText("Current password"), "correct-horse");
    await user.click(within(review).getByRole("button", { name: "Make a new link" }));

    expect(createWebhookKey).toHaveBeenCalledWith("correct-horse");
    expect(await screen.findByLabelText("Plex webhook URL")).toBeInTheDocument();
  });

  it("offers Retry, not a new link, when the current one couldn't be loaded", async () => {
    getWebhookKey
      .mockRejectedValueOnce(new Error("offline"))
      .mockResolvedValueOnce({ configured: true, createdAt: "2026-10-27T00:00:00.000Z", lastUsedAt: null });
    render(<WebhookSettings />);

    expect(screen.queryByRole("button", { name: /make a webhook link/i })).not.toBeInTheDocument();
    await userEvent.click(await screen.findByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("button", { name: /make a new link/i })).toBeInTheDocument();
    expect(createWebhookKey).not.toHaveBeenCalled();
  });

  describe("Check now (#1323)", () => {
    const made = "2026-10-01T00:00:00.000Z";
    const daysAgo = new Date(Date.now() - 3 * 86_400_000).toISOString();
    const minutesAgo = new Date(Date.now() - 5 * 60_000).toISOString();

    it("re-reads the link's status and shows a newer last delivery", async () => {
      getWebhookKey
        .mockResolvedValueOnce({ configured: true, createdAt: made, lastUsedAt: daysAgo })
        .mockResolvedValueOnce({ configured: true, createdAt: made, lastUsedAt: minutesAgo });
      const user = userEvent.setup();
      render(<WebhookSettings />);

      const status = await screen.findByRole("status");
      expect(status).toHaveTextContent(`Last delivery ${timeAgo(daysAgo)}.`);

      await user.click(screen.getByRole("button", { name: "Check now" }));

      expect(await screen.findByText(new RegExp(`Last delivery ${timeAgo(minutesAgo)}`))).toBeInTheDocument();
      expect(screen.getByRole("status")).not.toHaveTextContent(/checked just now/i);
      expect(getWebhookKey).toHaveBeenCalledTimes(2);
      expect(createWebhookKey).not.toHaveBeenCalled();
      expect(removeWebhookKey).not.toHaveBeenCalled();
    });

    it("says it checked when nothing new has arrived", async () => {
      getWebhookKey.mockResolvedValue({ configured: true, createdAt: made, lastUsedAt: null });
      const user = userEvent.setup();
      render(<WebhookSettings />);

      await user.click(await screen.findByRole("button", { name: "Check now" }));

      expect(await screen.findByText(/checked just now/i)).toBeInTheDocument();
      expect(screen.getByRole("status")).toHaveTextContent(/nothing has arrived through it yet/i);
    });

    it("keeps the old status on screen when the check fails", async () => {
      getWebhookKey
        .mockResolvedValueOnce({ configured: true, createdAt: made, lastUsedAt: daysAgo })
        .mockRejectedValueOnce(new Error("offline"));
      const user = userEvent.setup();
      render(<WebhookSettings />);

      await user.click(await screen.findByRole("button", { name: "Check now" }));

      expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't check for deliveries.");
      expect(screen.getByRole("status")).toHaveTextContent(`Last delivery ${timeAgo(daysAgo)}.`);
      expect(screen.getByRole("button", { name: "Check now" })).toBeEnabled();
    });

    it("doesn't let a check still in flight bring back a link removed meanwhile", async () => {
      let answer: (value: { configured: boolean; createdAt: string | null; lastUsedAt: string | null }) => void = () => {};
      getWebhookKey
        .mockResolvedValueOnce({ configured: true, createdAt: made, lastUsedAt: daysAgo })
        .mockImplementationOnce(() => new Promise((resolve) => { answer = resolve; }));
      const user = userEvent.setup();
      render(<WebhookSettings />);

      await user.click(await screen.findByRole("button", { name: "Check now" }));
      await user.click(screen.getByRole("button", { name: "Remove link" }));
      await user.click(within(screen.getByRole("alertdialog", { name: "Remove the webhook link?" })).getByRole("button", { name: "Remove link" }));
      expect(await screen.findByRole("button", { name: /make a webhook link/i })).toBeInTheDocument();

      answer({ configured: true, createdAt: made, lastUsedAt: minutesAgo });
      await new Promise((resolve) => setTimeout(resolve, 0));
      expect(screen.getByRole("button", { name: /make a webhook link/i })).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Remove link" })).not.toBeInTheDocument();
    });

    it("is not offered while a new link's URLs are being shown", async () => {
      const user = userEvent.setup();
      render(<WebhookSettings />);

      await makeFirstLink(user);
      expect(await screen.findByLabelText("Plex webhook URL")).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Check now" })).not.toBeInTheDocument();
    });

    it("is not offered when there is no link", async () => {
      render(<WebhookSettings />);
      expect(await screen.findByRole("button", { name: /make a webhook link/i })).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Check now" })).not.toBeInTheDocument();
    });
  });
});
