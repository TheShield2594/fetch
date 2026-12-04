import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { FinishSetupCard } from "./FinishSetupCard";
import { RESUME_SETUP_EVENT, readSetupProgress } from "../../utils/setupProgress";
import { ProfileContext } from "../../hooks/useProfile";
import type { Profile } from "../../api";

const account = vi.hoisted(() => ({ isAdmin: true }));
vi.mock("../../hooks/useAccount", () => ({
  useAccount: () => ({ account: null, isAdmin: account.isAdmin, refresh: () => {} }),
}));

const GROWN_UP = { id: "p1", name: "Owner", hasPin: false } as Profile;
const KID = { id: "p2", name: "Kid", hasPin: false, parental: { isKidsProfile: true } } as unknown as Profile;

/** The card inside a profile context, as the Shelf has it. */
function renderCard(profile: Profile | null = GROWN_UP) {
  const value = {
    profile,
    setProfile: () => {},
    patchProfile: () => {},
    setProfileLoadFailed: () => {},
    switcherOpen: false,
    openSwitcher: () => {},
    closeSwitcher: () => {},
  };
  return render(
    <ProfileContext.Provider value={value}>
      <FinishSetupCard />
    </ProfileContext.Provider>
  );
}

const store = (progress: object) => {
  window.localStorage.setItem("fetch_session_id", "s1");
  window.localStorage.setItem("fetch_setup_progress", JSON.stringify({ session: "s1", ...progress }));
};

afterEach(() => {
  account.isAdmin = true;
  window.localStorage.removeItem("fetch_session_id");
  window.localStorage.removeItem("fetch_setup_progress");
});

describe("FinishSetupCard", () => {
  it("is absent without a run that was put off", () => {
    const { container } = renderCard();
    expect(container).toBeEmptyDOMElement();
  });

  it("names the step it picks up at and asks the app for the wizard", async () => {
    store({ step: "history", dismissed: true });
    const onResume = vi.fn();
    window.addEventListener(RESUME_SETUP_EVENT, onResume);
    const user = userEvent.setup();
    renderCard();

    expect(screen.getByText(/pick up at your history/i)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /finish setting up/i }));

    expect(onResume).toHaveBeenCalledTimes(1);
    window.removeEventListener(RESUME_SETUP_EVENT, onResume);
  });

  // The wizard holds the server's keys and TV pairing, kept from a kids
  // profile everywhere else by KidsGate.
  it("is not offered to a kids profile, a profile not read yet, or someone who isn't the admin", () => {
    store({ step: "tmdb", dismissed: true });
    expect(renderCard(KID).container).toBeEmptyDOMElement();
    expect(renderCard(null).container).toBeEmptyDOMElement();
    account.isAdmin = false;
    expect(renderCard().container).toBeEmptyDOMElement();
  });

  it("can be dismissed for good", async () => {
    store({ step: "tv", dismissed: true });
    const user = userEvent.setup();
    renderCard();

    await user.click(screen.getByRole("button", { name: "Don't remind me" }));

    expect(screen.queryByRole("region", { name: /finish setting up/i })).not.toBeInTheDocument();
    expect(readSetupProgress()).toBeNull();
  });
});
