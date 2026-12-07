import { userMessage } from "../../utils/userMessage";
import { useState } from "react";
import { Radio, X } from "lucide-react";
import { useFocusTrap } from "../../hooks/useFocusTrap";
import { useScrollLock } from "../../hooks/useScrollLock";
import { useEscapeKey } from "../../hooks/useEscapeKey";
import { useExitAnimation } from "../../hooks/useExitAnimation";
import { useVisualViewport } from "../../hooks/useVisualViewport";
import { SECTION_TITLE } from "../typography";
import { clampEpisode, EpisodePicker, type PickerSeason } from "./EpisodePicker";

const NO_SEASONS: readonly PickerSeason[] = [];

export function CheckInModal({
  seriesName,
  seasons = NO_SEASONS,
  defaultSeason,
  defaultEpisode,
  onCheckIn,
  onClose,
}: {
  seriesName: string;
  /** The show's seasons. Without them the pickers fall back to typed numbers. */
  seasons?: readonly PickerSeason[];
  defaultSeason: number;
  defaultEpisode: number;
  onCheckIn: (season: number, episode: number) => Promise<void>;
  onClose: () => void;
}) {
  const [chosen, setPicked] = useState({ season: defaultSeason, episode: defaultEpisode });
  // Clamped on every render rather than once in the initial state: the season
  // list can arrive after this dialog has opened, and a number typed (or
  // defaulted) before it did must not be submitted once the selects that
  // replace the number fields have no option for it.
  const picked = clampEpisode(seasons, chosen);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const dialogRef = useFocusTrap<HTMLDivElement>();
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(onClose);
  const viewportStyle = useVisualViewport();

  useScrollLock();
  useEscapeKey(requestClose);

  const submit = async () => {
    setSaving(true);
    setError(null);
    try {
      await onCheckIn(picked.season, picked.episode);
      requestClose();
    } catch (err) {
      setError(userMessage(err, "Failed to check in"));
      setSaving(false);
    }
  };

  /*
   * `viewportStyle` pins this to the part of the screen the keyboard leaves
   * behind — the season and episode fields open one when there is no season
   * data to pick from, and without it
   * this dialog is laid out against the full layout viewport and sits under
   * it. Same fix ef2e068 applied to the command palette and the three search
   * modals; these two were missed.
   *
   * `items-start` under `sm` for the same reason those four use it: once the
   * visible band is shorter than the dialog, centring puts the header above
   * the top of the scroll range, where nothing can reach it. Desktop, which
   * has the room, keeps the centring it had.
   */
  return (
    <div
      className={`overlay-scrim overlay-fade fixed inset-0 z-overlay-nested flex items-start justify-center overflow-y-auto p-4 sm:items-center ${exiting ? "overlay-exit" : ""}`}
      style={viewportStyle}
      onClick={requestClose}
    >
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="checkin-modal-title"
        tabIndex={-1}
        className={`glass-surface overlay-dialog w-full max-w-sm rounded-3xl border shadow-e3 ${exiting ? "overlay-exit" : ""}`}
        style={{ borderColor: "var(--border)", background: "var(--bg-0)" }}
        onClick={(e) => e.stopPropagation()}
        onAnimationEnd={onExitAnimationEnd}
      >
        <div className="flex items-center justify-between border-b px-5 py-4" style={{ borderColor: "var(--border)" }}>
          <div className="flex items-center gap-2">
            <Radio className="h-4 w-4 text-accent-text" />
            <h3 id="checkin-modal-title" className={SECTION_TITLE} style={{ color: "var(--text)" }}>Which episode are you watching?</h3>
          </div>
          <button onClick={requestClose} aria-label="Close" className="rounded-lg p-1.5 hover:bg-[var(--surface-strong)]" style={{ color: "var(--text-mute)" }}>
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="px-5 py-4 space-y-4">
          <p className="text-sm" style={{ color: "var(--text-dim)" }}>Which episode of <span className="font-semibold" style={{ color: "var(--text)" }}>{seriesName}</span> are you watching?</p>
          <EpisodePicker
            idPrefix="checkin"
            seasons={seasons}
            season={picked.season}
            episode={picked.episode}
            onChange={setPicked}
          />
          {error && <p role="alert" className="text-xs text-danger">{error}</p>}
          <div className="flex gap-3 pt-1">
            <button
              type="button" onClick={requestClose}
              className="btn-secondary flex-1"
            >
              Cancel
            </button>
            <button
              type="button" disabled={saving} onClick={() => void submit()}
              className="btn-primary flex-1"
            >
              <Radio className="h-3.5 w-3.5" />
              {saving ? "Starting…" : "Watching now"}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
