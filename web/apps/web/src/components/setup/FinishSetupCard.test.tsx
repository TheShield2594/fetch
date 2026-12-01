import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { FinishSetupCard } from "./FinishSetupCard";
import { RESUME_SETUP_EVENT, readSetupProgress } from "../../utils/setupProgress";

const store = (progress: object) => {
  window.localStorage.setItem("fetch_session_id", "s1");
  window.localStorage.setItem("fetch_setup_progress", JSON.stringify({ session: "s1", ...progress }));
};

afterEach(() => {
  window.localStorage.removeItem("fetch_session_id");
  window.localStorage.removeItem("fetch_setup_progress");
});

describe("FinishSetupCard", () => {
  it("is absent without a run that was put off", () => {
    const { container } = render(<FinishSetupCard />);
    expect(container).toBeEmptyDOMElement();
  });

  it("names the step it picks up at and asks the app for the wizard", async () => {
    store({ step: "history", dismissed: true });
    const onResume = vi.fn();
    window.addEventListener(RESUME_SETUP_EVENT, onResume);
    const user = userEvent.setup();
    render(<FinishSetupCard />);

    expect(screen.getByText(/pick up at your history/i)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /finish setting up/i }));

    expect(onResume).toHaveBeenCalledTimes(1);
    window.removeEventListener(RESUME_SETUP_EVENT, onResume);
  });

  it("can be dismissed for good", async () => {
    store({ step: "tv", dismissed: true });
    const user = userEvent.setup();
    render(<FinishSetupCard />);

    await user.click(screen.getByRole("button", { name: "Don't remind me" }));

    expect(screen.queryByRole("region", { name: /finish setting up/i })).not.toBeInTheDocument();
    expect(readSetupProgress()).toBeNull();
  });
});
