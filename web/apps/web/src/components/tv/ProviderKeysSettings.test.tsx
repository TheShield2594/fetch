import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ProviderKeysSettings } from "./ProviderKeysSettings";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getProviderKeyNames: vi.fn(), updateProviderKeys: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getNames = vi.mocked(api.getProviderKeyNames);
const update = vi.mocked(api.updateProviderKeys);

const names = (list: string[], readable = true) => ({ names: list, readable, version: 1, updatedAt: null });

const row = (label: string) => screen.getByLabelText(label).closest("li")!;

describe("ProviderKeysSettings", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getNames.mockResolvedValue(names(["tmdb_api_key"]));
  });

  it("says which keys are set, without ever showing one", async () => {
    render(<ProviderKeysSettings />);

    expect(await within(row("TMDB API key")).findByText("Set")).toBeInTheDocument();
    expect(within(row("MDBList API key")).getByText("Not set")).toBeInTheDocument();
    expect(screen.getByLabelText("TMDB API key")).toHaveValue("");
    expect(screen.getByLabelText("TMDB API key")).toHaveAttribute("type", "password");
    expect(getNames).toHaveBeenCalledWith(PROFILE.id);
  });

  it("sends one key, and clears the field once it is saved", async () => {
    const user = userEvent.setup();
    update.mockResolvedValue(names(["mdblist_api_key", "tmdb_api_key"]));
    render(<ProviderKeysSettings />);
    await within(row("TMDB API key")).findByText("Set");

    await user.type(screen.getByLabelText("MDBList API key"), "  my-mdblist-key ");
    await user.click(within(row("MDBList API key")).getByRole("button", { name: /Save/ }));

    expect(update).toHaveBeenCalledWith(PROFILE.id, { set: { mdblist_api_key: "my-mdblist-key" } });
    expect(await within(row("MDBList API key")).findByText("Set")).toBeInTheDocument();
    expect(screen.getByLabelText("MDBList API key")).toHaveValue("");
  });

  it("removes a key by name", async () => {
    const user = userEvent.setup();
    update.mockResolvedValue(names([]));
    render(<ProviderKeysSettings />);
    await user.click(await screen.findByRole("button", { name: "Remove the TMDB API key" }));

    expect(update).toHaveBeenCalledWith(PROFILE.id, { remove: ["tmdb_api_key"] });
    expect(await within(row("TMDB API key")).findByText("Not set")).toBeInTheDocument();
  });

  it("says so, and stops, when the stored keys can't be read", async () => {
    getNames.mockResolvedValue(names([], false));
    render(<ProviderKeysSettings />);

    expect(await screen.findByText(/can't be read since the server's encryption key changed/)).toBeInTheDocument();
    expect(screen.getByLabelText("TMDB API key")).toBeDisabled();

    // A device saved them again: checking again turns the rows back on.
    getNames.mockResolvedValue({ ...names(["tmdb_api_key"]), version: 2 });
    await userEvent.click(screen.getByRole("button", { name: /Check again/ }));
    expect(await within(row("TMDB API key")).findByText("Set")).toBeInTheDocument();
    expect(screen.getByLabelText("TMDB API key")).toBeEnabled();
  });

  it("keeps a newer answer over an older one that arrives late", async () => {
    const user = userEvent.setup();
    let answerFirstRead: (value: ReturnType<typeof names>) => void = () => {};
    getNames.mockImplementation(() => new Promise((resolve) => (answerFirstRead = resolve)));
    update.mockResolvedValue({ ...names(["introdb_api_key"]), version: 3 });
    render(<ProviderKeysSettings />);

    await user.type(screen.getByLabelText("IntroDB API key"), "k");
    await user.click(within(row("IntroDB API key")).getByRole("button", { name: /Save/ }));
    expect(await within(row("IntroDB API key")).findByText("Set")).toBeInTheDocument();

    answerFirstRead({ ...names([]), version: 2 });
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(within(row("IntroDB API key")).getByText("Set")).toBeInTheDocument();
  });

  it("a save that finishes after the keys turned unreadable doesn't turn the rows back on", async () => {
    const user = userEvent.setup();
    let finishFirst: (value: ReturnType<typeof names>) => void = () => {};
    update
      .mockImplementationOnce(() => new Promise((resolve) => (finishFirst = resolve)))
      .mockRejectedValueOnce(new ApiError("unreadable", 409, "provider_keys_unreadable"));
    render(<ProviderKeysSettings />);
    await within(row("TMDB API key")).findByText("Set");

    await user.type(screen.getByLabelText("MDBList API key"), "a");
    await user.click(within(row("MDBList API key")).getByRole("button", { name: /Save/ }));
    await user.type(screen.getByLabelText("IntroDB API key"), "b");
    await user.click(within(row("IntroDB API key")).getByRole("button", { name: /Save/ }));
    expect(await screen.findByText(/can't be read since the server's encryption key changed/)).toBeInTheDocument();

    finishFirst({ ...names(["mdblist_api_key"]), version: 2 });
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(screen.getByLabelText("TMDB API key")).toBeDisabled();
  });

  it("an unreadable first read wins over a newer save", async () => {
    const user = userEvent.setup();
    let answerFirstRead: (value: ReturnType<typeof names>) => void = () => {};
    getNames.mockImplementation(() => new Promise((resolve) => (answerFirstRead = resolve)));
    update.mockResolvedValue({ ...names(["introdb_api_key"]), version: 5 });
    render(<ProviderKeysSettings />);
    await user.type(screen.getByLabelText("IntroDB API key"), "k");
    await user.click(within(row("IntroDB API key")).getByRole("button", { name: /Save/ }));
    await within(row("IntroDB API key")).findByText("Set");

    answerFirstRead({ ...names([], false), version: 1 });
    expect(await screen.findByText(/can't be read since the server's encryption key changed/)).toBeInTheDocument();
    expect(screen.getByLabelText("TMDB API key")).toBeDisabled();
  });

  it("an unreadable save before the first read arrives stops the rows, and that read doesn't restart them", async () => {
    const user = userEvent.setup();
    let answerFirstRead: (value: ReturnType<typeof names>) => void = () => {};
    getNames.mockImplementationOnce(() => new Promise((resolve) => (answerFirstRead = resolve)));
    update.mockRejectedValueOnce(new ApiError("unreadable", 409, "provider_keys_unreadable"));
    render(<ProviderKeysSettings />);

    await user.type(screen.getByLabelText("TMDB API key"), "k");
    await user.click(within(row("TMDB API key")).getByRole("button", { name: /Save/ }));
    expect(await screen.findByText(/can't be read since the server's encryption key changed/)).toBeInTheDocument();
    expect(screen.getByLabelText("MDBList API key")).toBeDisabled();

    // The read that was already out says readable: it started before the error, so it doesn't count.
    answerFirstRead({ ...names(["tmdb_api_key"]), version: 4 });
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(screen.getByLabelText("MDBList API key")).toBeDisabled();

    // "Check again" starts a read after it, and that one does.
    getNames.mockResolvedValue({ ...names(["tmdb_api_key"]), version: 5 });
    await user.click(screen.getByRole("button", { name: /Check again/ }));
    await waitFor(() => expect(screen.getByLabelText("MDBList API key")).toBeEnabled());
  });

  it("keeps a key typed while an earlier one was saving", async () => {
    const user = userEvent.setup();
    let finish: (value: ReturnType<typeof names>) => void = () => {};
    update.mockImplementation(() => new Promise((resolve) => (finish = resolve)));
    render(<ProviderKeysSettings />);
    await within(row("TMDB API key")).findByText("Set");

    const field = screen.getByLabelText("MDBList API key");
    await user.type(field, "first");
    await user.click(within(row("MDBList API key")).getByRole("button", { name: /Save/ }));
    await user.clear(field);
    await user.type(field, "second");
    finish(names(["mdblist_api_key", "tmdb_api_key"]));
    expect(await within(row("MDBList API key")).findByText("Set")).toBeInTheDocument();
    expect(field).toHaveValue("second");
  });

  it("shows why a save failed", async () => {
    const user = userEvent.setup();
    update.mockRejectedValue(new ApiError("keys must be shorter", 400));
    render(<ProviderKeysSettings />);
    await within(row("TMDB API key")).findByText("Set");

    await user.type(screen.getByLabelText("Anime-Skip client id"), "abc");
    await user.click(within(row("Anime-Skip client id")).getByRole("button", { name: /Save/ }));

    expect(await within(row("Anime-Skip client id")).findByRole("alert")).toHaveTextContent("keys must be shorter");
  });
});
