import { userMessage } from "../utils/userMessage";
import { type FormEvent, useEffect, useId, useMemo, useRef, useState } from "react";
import { X } from "lucide-react";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useScrollLock } from "../hooks/useScrollLock";
import { useVisualViewport } from "../hooks/useVisualViewport";
import { SECTION_TITLE } from "./typography";
import type { CollectionSource, ListArtChoices, SmartListRules } from "../api";
import { ListArtPicker, type ListArtSelection } from "./ListArtPicker";
import { SegmentedControl } from "./SegmentedControl";
import { DiscoverFilterEditor, type DiscoverRules } from "./DiscoverFilterEditor";
import { SourcePreview } from "./tv/SourcePreview";

/** What the API keeps of a description; the field stops there rather than the save failing. */
const LIST_DESCRIPTION_MAX = 280;

/** The same cap the API enforces on create and rename, so the field stops first. */
export const LIST_NAME_MAX = 100;

const KINDS: { value: "custom" | "smart"; label: string }[] = [
  { value: "custom", label: "List" },
  { value: "smart", label: "Smart list" },
];

const MEDIA: { value: "MOVIE" | "TV"; label: string }[] = [
  { value: "MOVIE", label: "Films" },
  { value: "TV", label: "Shows" },
];

/** How long the rules sit still before the preview asks again. */
const PREVIEW_SETTLE_MS = 400;

/**
 * A smart list's rules (#1277): Films or Shows, the Discover filters Home
 * folders use, and a preview of the first titles they give.
 */
function SmartRulesEditor({ initial, onChange }: { initial?: SmartListRules | undefined; onChange: (rules: SmartListRules) => void }) {
  const [mediaType, setMediaType] = useState<"MOVIE" | "TV">(initial?.mediaType ?? "MOVIE");
  const [discover, setDiscover] = useState<DiscoverRules>(() => ({
    sortBy: initial?.sortBy ?? "popularity.desc",
    filters: initial?.filters ?? {},
  }));
  const rules = useMemo<SmartListRules>(
    () => ({ mediaType, sortBy: discover.sortBy, filters: discover.filters }),
    [mediaType, discover]
  );
  const rulesKey = JSON.stringify(rules);
  useEffect(() => {
    onChange(rules);
    // `rulesKey` stands for `rules`; a new `onChange` each render is not a change.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [rulesKey]);

  // The preview follows the rules once they have settled, not on every click.
  const [previewed, setPreviewed] = useState<SmartListRules>(rules);
  useEffect(() => {
    const timer = window.setTimeout(() => setPreviewed(JSON.parse(rulesKey) as SmartListRules), PREVIEW_SETTLE_MS);
    return () => window.clearTimeout(timer);
  }, [rulesKey]);
  const source: CollectionSource = {
    provider: "tmdb",
    tmdbSourceType: "DISCOVER",
    title: "Smart list",
    mediaType: previewed.mediaType,
    sortBy: previewed.sortBy ?? "popularity.desc",
    filters: previewed.filters ?? {},
  };

  return (
    <div className="space-y-3">
      <SegmentedControl label="Type" options={MEDIA} value={mediaType} onChange={setMediaType} className="max-w-[12rem]" />
      <DiscoverFilterEditor mediaType={mediaType} initial={initial} onChange={setDiscover} />
      <div>
        <p className="mb-1.5 text-xs font-medium" style={{ color: "var(--text-dim)" }}>Preview</p>
        <div className="rounded-lg p-2" style={{ background: "var(--surface)" }}>
          <SourcePreview key={JSON.stringify(source)} source={source} />
        </div>
        <p className="meta mt-1" style={{ color: "var(--text-mute)" }}>
          The first 100 titles TMDB gives for these filters, refreshed daily.
        </p>
      </div>
    </div>
  );
}

/**
 * A list's name and description, in a small dialog: "New list" on the lists
 * index, and "Edit details" inside a list.
 *
 * Creating a list used to be a text field and a button that sat on the Lists
 * page permanently, a whole row of a phone's first screen spent on something
 * done once in a while. It is a button now, and this is what the button opens.
 * The chrome — scrim, focus trap, Escape, exit animation, the keyboard-aware
 * viewport — is the same set every other dialog in the app is built from.
 */
export function ListDetailsDialog({
  title,
  submitLabel,
  initialName = "",
  initialDescription = "",
  otherNames,
  art,
  initialRanked,
  offerSmart = false,
  initialRules,
  onSubmit,
  onClose,
}: {
  title: string;
  submitLabel: string;
  initialName?: string | undefined;
  initialDescription?: string | undefined;
  /**
   * The rest of the profile's lists, by stored name, for the duplicate hint
   * (#1000) — the dialog only knows what it is handed. The API allows
   * duplicates; a match is said out loud and the save still goes through,
   * so the caller does not need to know which id is being renamed.
   */
  otherNames?: readonly string[] | undefined;
  /**
   * The cover and backdrop pickers (#1006), when editing a list that has
   * titles to pick from: what it has now, and how to read the choices. With
   * them, `onSubmit` also gets the art as chosen.
   */
  art?: (ListArtSelection & { load: (signal: AbortSignal) => Promise<ListArtChoices> }) | undefined;
  /**
   * Whether the list is numbered in its own order (#1268), when editing one:
   * with it, the dialog offers the checkbox and `onSubmit` also gets `ranked`.
   */
  initialRanked?: boolean | undefined;
  /** Creating: offer "List / Smart list" (#1277). A smart list's rules then reach `onSubmit`. */
  offerSmart?: boolean | undefined;
  /** Editing a smart list: its saved rules, to edit; `onSubmit` gets the rules as left. */
  initialRules?: SmartListRules | undefined;
  /** Rejects with the reason to show; the dialog stays open for another try. Resolves → it closes. */
  onSubmit: (
    details: { name: string; description: string; ranked?: boolean; rules?: SmartListRules } & Partial<ListArtSelection>
  ) => Promise<void>;
  onClose: () => void;
}) {
  const [name, setName] = useState(initialName);
  const [description, setDescription] = useState(initialDescription);
  const [artChoice, setArtChoice] = useState<ListArtSelection | null>(() =>
    art ? { coverUrl: art.coverUrl, backdropUrl: art.backdropUrl } : null
  );
  const [ranked, setRanked] = useState(initialRanked ?? false);
  const [kind, setKind] = useState<"custom" | "smart">(initialRules ? "smart" : "custom");
  const [rules, setRules] = useState<SmartListRules | null>(initialRules ?? null);
  const smart = kind === "smart";
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const nameRef = useRef<HTMLInputElement>(null);
  const dialogRef = useFocusTrap<HTMLDivElement>();
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(onClose);
  const viewportStyle = useVisualViewport();
  const titleId = useId();
  const nameId = useId();
  const descriptionId = useId();

  useScrollLock();
  useEscapeKey(requestClose);

  // #1000: the API allows duplicate names; the cost of one is picking the
  // right list later. A match is named — in its own casing — and the save
  // stays allowed, so this is a note, not an error.
  const duplicateOf = (() => {
    const trimmed = name.trim();
    if (!trimmed) return null;
    const match = (otherNames ?? []).find(
      (other) => other.trim().toLowerCase() === trimmed.toLowerCase()
    );
    return match !== undefined ? match : null;
  })();

  useEffect(() => {
    nameRef.current?.focus();
    nameRef.current?.select();
  }, []);

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const trimmed = name.trim();
    if (!trimmed || saving) return;
    setSaving(true);
    setError(null);
    try {
      await onSubmit({
        name: trimmed,
        description: description.trim(),
        ...(initialRanked !== undefined ? { ranked } : {}),
        ...(artChoice ?? {}),
        ...(smart && rules ? { rules } : {}),
      });
      requestClose();
    } catch (err) {
      setError(userMessage(err, "Couldn't save the list"));
      setSaving(false);
    }
  };

  const fieldStyle = { borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" };

  return (
    <div
      className={`overlay-scrim overlay-fade fixed inset-0 z-overlay flex items-start justify-center overflow-y-auto p-4 sm:items-center ${exiting ? "overlay-exit" : ""}`}
      style={viewportStyle}
      onClick={requestClose}
    >
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        tabIndex={-1}
        inert={exiting}
        className={`glass-surface overlay-dialog w-full ${smart ? "max-w-2xl" : art ? "max-w-md" : "max-w-sm"} rounded-3xl border p-6 shadow-e3 ${exiting ? "overlay-exit" : ""}`}
        style={{ borderColor: "var(--border)", background: "var(--bg-0)" }}
        onClick={(e) => e.stopPropagation()}
        onAnimationEnd={onExitAnimationEnd}
      >
        <div className="mb-5 flex items-center justify-between">
          <h3 id={titleId} className={SECTION_TITLE} style={{ color: "var(--text)" }}>{title}</h3>
          <button
            type="button"
            onClick={requestClose}
            aria-label="Close"
            className="rounded-lg p-1 hover:opacity-80"
            style={{ color: "var(--text-mute)" }}
          >
            <X className="h-4 w-4" />
          </button>
        </div>
        <form onSubmit={(e) => void submit(e)} className="space-y-4">
          {offerSmart && (
            <SegmentedControl label="Kind of list" options={KINDS} value={kind} onChange={setKind} className="max-w-[16rem]" />
          )}
          <div>
            <label htmlFor={nameId} className="mb-1 block text-xs font-medium" style={{ color: "var(--text-dim)" }}>
              Name
            </label>
            <input
              ref={nameRef}
              id={nameId}
              value={name}
              onChange={(e) => setName(e.target.value)}
              maxLength={LIST_NAME_MAX}
              className="w-full rounded-xl border px-3.5 py-2.5 text-sm field-control"
              style={fieldStyle}
            />
            {duplicateOf !== null && (
              <p className="meta mt-1" style={{ color: "var(--text-mute)" }}>
                You already have a list called "{duplicateOf}".
              </p>
            )}
          </div>
          <div>
            <label htmlFor={descriptionId} className="mb-1 block text-xs font-medium" style={{ color: "var(--text-dim)" }}>
              Description <span style={{ color: "var(--text-mute)" }}>(optional)</span>
            </label>
            <textarea
              id={descriptionId}
              value={description}
              onChange={(e) => setDescription(e.target.value)}
              maxLength={LIST_DESCRIPTION_MAX}
              rows={3}
              className="w-full resize-none rounded-xl border px-3.5 py-2.5 text-sm field-control"
              style={fieldStyle}
            />
            <p className="meta mt-1 text-right" style={{ color: "var(--text-mute)" }} aria-live="polite">
              {description.length > LIST_DESCRIPTION_MAX - 40 ? `${LIST_DESCRIPTION_MAX - description.length} left` : ""}
            </p>
          </div>
          {initialRanked !== undefined && (
            <label className="flex items-start gap-2.5 text-sm" style={{ color: "var(--text-dim)" }}>
              <input
                type="checkbox"
                checked={ranked}
                onChange={(e) => setRanked(e.target.checked)}
                className="mt-0.5 h-4 w-4 flex-none cursor-pointer accent-accent-500"
              />
              <span>
                Ranked list <span style={{ color: "var(--text-mute)" }}>(number the titles in My order)</span>
              </span>
            </label>
          )}
          {smart && <SmartRulesEditor initial={initialRules} onChange={setRules} />}
          {art && artChoice && <ListArtPicker load={art.load} value={artChoice} onChange={setArtChoice} />}
          {error && (
            <p role="alert" className="rounded-lg border border-danger/20 bg-danger/10 px-3 py-2 text-xs text-danger">{error}</p>
          )}
          <div className="flex justify-end gap-2">
            <button type="button" onClick={requestClose} className="btn-secondary">Cancel</button>
            <button type="submit" disabled={!name.trim() || saving || (smart && !rules)} className="btn-primary">
              {saving ? "Saving…" : submitLabel}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
