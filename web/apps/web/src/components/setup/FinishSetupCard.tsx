import { useContext, useState } from "react";
import { ArrowRight, X } from "lucide-react";
import { RESUME_SETUP_EVENT, clearSetupProgress, readSetupProgress } from "../../utils/setupProgress";
import { useAccount } from "../../hooks/useAccount";
import { ProfileContext } from "../../hooks/useProfile";

const STEP_NAMES = {
  profile: "who is watching",
  tmdb: "artwork and search",
  history: "your history",
  tv: "the TV",
  done: "the last step",
} as const;

/**
 * The way back into a first run that was put off with "Finish later" (#979):
 * shown on the Shelf until the wizard is finished or the card is dismissed.
 */
export function FinishSetupCard() {
  const [progress, setProgress] = useState(() => readSetupProgress());
  const { isAdmin } = useAccount();
  // The wizard holds the server's keys and TV pairing, which `KidsGate` keeps
  // from a kids profile: only a grown-up's profile, once it is known, is offered it.
  const profile = useContext(ProfileContext)?.profile ?? null;
  const grownUp = profile !== null && profile.parental?.isKidsProfile !== true;
  if (!progress?.dismissed || !isAdmin || !grownUp) return null;

  return (
    <section
      aria-label="Finish setting up"
      className="mt-4 flex flex-wrap items-center gap-3 rounded-xl border px-4 py-3"
      style={{ borderColor: "var(--border)", background: "var(--surface)" }}
    >
      <p className="min-w-0 flex-1 text-sm" style={{ color: "var(--text-dim)" }}>
        <strong style={{ color: "var(--text)" }}>Setup isn&apos;t finished.</strong> Pick up at {STEP_NAMES[progress.step]}.
      </p>
      <button
        type="button"
        className="btn-primary btn-sm"
        onClick={() => window.dispatchEvent(new Event(RESUME_SETUP_EVENT))}
      >
        Finish setting up <ArrowRight size={14} />
      </button>
      <button
        type="button"
        aria-label="Don't remind me"
        title="Don't remind me"
        className="btn-secondary btn-sm"
        onClick={() => {
          clearSetupProgress();
          setProgress(null);
        }}
      >
        <X size={14} />
      </button>
    </section>
  );
}
