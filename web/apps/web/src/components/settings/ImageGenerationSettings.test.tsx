import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ImageGenerationSettings } from "./ImageGenerationSettings";

vi.mock("../../hooks/useAccount", () => ({ useAccount: () => ({ account: null, isAdmin: false, refresh: () => {} }) }));
vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getImageConfig: vi.fn(), saveImageConfig: vi.fn(), deleteImageConfig: vi.fn() } };
});

const { api } = await import("../../api");
const getImageConfig = vi.mocked(api.getImageConfig);
const saveImageConfig = vi.mocked(api.saveImageConfig);
const deleteImageConfig = vi.mocked(api.deleteImageConfig);

const stored = {
  configured: true,
  imagesPerRequest: 2,
  dailyLimit: 20,
  // As GET /ai/image-config returns it: the key redacted.
  config: { url: "https://api.openai.com/v1/images/generations", headers: { Authorization: "Bearer ****" }, payload: { model: "gpt-image-1", quality: "medium" } },
};

const renderSettings = async () => {
  render(<ImageGenerationSettings />);
  await waitFor(() => expect(screen.queryByText("Loading…")).not.toBeInTheDocument());
};

beforeEach(() => {
  vi.clearAllMocks();
  getImageConfig.mockResolvedValue({ configured: false, config: null, imagesPerRequest: 2, dailyLimit: 20 });
  saveImageConfig.mockResolvedValue({ configured: true });
  deleteImageConfig.mockResolvedValue({ configured: false });
});

describe("ImageGenerationSettings (#1647)", () => {
  it("says what each request costs and the daily cap", async () => {
    await renderSettings();
    expect(screen.getByText(/makes 2 images billed to your key/)).toBeInTheDocument();
    expect(screen.getByText(/at most 20 a day/)).toBeInTheDocument();
    expect(screen.getByText("Not configured")).toBeInTheDocument();
  });

  it("saves a new provider with the cheapest quality by default", async () => {
    await renderSettings();
    const user = userEvent.setup();
    await user.type(screen.getByLabelText("Image API key"), "sk-new");
    await user.click(screen.getByRole("button", { name: "Save image provider" }));
    expect(saveImageConfig).toHaveBeenCalledWith({
      url: "https://api.openai.com/v1/images/generations",
      headers: { Authorization: "Bearer sk-new" },
      payload: { model: "gpt-image-1-mini", quality: "low" },
    });
  });

  it("keeps the saved key when only the model changes, but not for another address", async () => {
    getImageConfig.mockResolvedValue(stored);
    await renderSettings();
    expect(screen.getByLabelText("Image model")).toHaveValue("gpt-image-1");
    expect(screen.getByLabelText("Quality")).toHaveValue("medium");
    const user = userEvent.setup();
    await user.clear(screen.getByLabelText("Image model"));
    await user.type(screen.getByLabelText("Image model"), "dall-e-3");
    await user.selectOptions(screen.getByLabelText("Quality"), "");
    await user.click(screen.getByRole("button", { name: "Save image provider" }));
    expect(saveImageConfig).toHaveBeenLastCalledWith({
      url: stored.config.url,
      headers: { Authorization: "Bearer ****" },
      payload: { model: "dall-e-3" },
    });

    await user.clear(screen.getByLabelText("Image endpoint URL"));
    await user.type(screen.getByLabelText("Image endpoint URL"), "https://images.example.net/v1/images/generations");
    await user.click(screen.getByRole("button", { name: "Save image provider" }));
    expect(saveImageConfig.mock.lastCall![0].headers).toEqual({});
  });

  it("needs an address and a model", async () => {
    await renderSettings();
    const user = userEvent.setup();
    await user.clear(screen.getByLabelText("Image model"));
    await user.click(screen.getByRole("button", { name: "Save image provider" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Enter the model");
    expect(saveImageConfig).not.toHaveBeenCalled();
  });

  it("removes it after asking", async () => {
    getImageConfig.mockResolvedValue(stored);
    await renderSettings();
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: "Remove" }));
    expect(deleteImageConfig).not.toHaveBeenCalled();
    const confirm = screen.getAllByRole("button", { name: "Remove" }).at(-1)!;
    await user.click(confirm);
    await waitFor(() => expect(deleteImageConfig).toHaveBeenCalled());
    expect(await screen.findByText("Not configured")).toBeInTheDocument();
  });
});
