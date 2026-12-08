import { useEffect, useId, useMemo, useRef, useState } from "react";
import { AlertTriangle, Check, ChevronDown, ChevronRight, Copy, Link2, Pencil, Plus, Trash2 } from "lucide-react";
import {
  CUSTOM_BADGE_PACK_URL,
  STREAM_BADGE_IMPORT_LIMIT,
  activeBadgePack,
  addBadgeFilter,
  badgeFilterError,
  copyBadgePackToCustom,
  customBadgePack,
  isCustomBadgePack,
  isReservedBadgePackUrl,
  removeBadgeFilter,
  updateBadgeFilter,
  badgeColor,
  compileActiveBadges,
  compileBadge,
  isBadgePackLimitReached,
  matchBadges,
  parseBadgePack,
  pastedBadgePackUrl,
  removeBadgePack,
  setActiveBadgePack,
  setBadgeEnabled,
  setBadgesEnabled,
  upsertBadgePack,
  type BadgeEdit,
  type BadgeFilterInput,
  type MatchedBadge,
  type StreamBadgeFilter,
  type StreamBadgeImport,
  type StreamBadgeRules,
} from "@fetch/shared/stream-badges";
import { api } from "../../api";
import { DotSpinner } from "../DotSpinner";
import { errorMessage, inputClass, inputStyle, labelClass, labelStyle } from "./reorder";

const subHeading = "text-sm font-semibold";

/** How a pack is named: its address, "Pasted pack N" for one pasted in, or "Custom badges" for the ones made here. */
export const packLabel = (pack: StreamBadgeImport): string => {
  if (isCustomBadgePack(pack)) return "Custom badges";
  const pasted = /^pasted:pack-(\d+)$/.exec(pack.sourceUrl);
  if (pasted) return `Pasted pack ${pasted[1]}`;
  try {
    const url = new URL(pack.sourceUrl);
    return `${url.host}${url.pathname}`;
  } catch {
    return pack.sourceUrl;
  }
};

/**
 * One badge as the TV's stream card draws it: its picture in a chip, filled
 * with the tag colour when its style is "filled", outlined in the border
 * colour. The site may only load pictures from its own origins and the
 * artwork CDNs, so a picture from anywhere else falls back to the badge's
 * name in the same chip.
 */
export function BadgeChip({ badge }: { badge: MatchedBadge }) {
  const [imageFailed, setImageFailed] = useState(false);
  const fill = badge.tagStyle.toLowerCase() === "filled" ? badgeColor(badge.tagColor) : null;
  const border = badgeColor(badge.borderColor);
  const text = badgeColor(badge.textColor);
  const showImage = badge.imageURL.trim() !== "" && !imageFailed;
  return (
    <span
      className="inline-flex h-6 min-w-[2.25rem] items-center justify-center rounded px-1.5 text-2xs font-semibold"
      style={{
        background: fill ?? (showImage ? "transparent" : "var(--surface-strong)"),
        border: `1px solid ${border ?? (showImage ? "transparent" : "var(--border-strong)")}`,
        color: text ?? "var(--text)",
      }}
    >
      {showImage ? (
        // onError is a load event, not a user interaction.
        // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions
        <img
          src={badge.imageURL}
          alt={badge.name}
          className="h-4 max-w-[5.75rem] object-contain"
          referrerPolicy="no-referrer"
          onError={() => setImageFailed(true)}
        />
      ) : (
        badge.name
      )}
    </span>
  );
}

const SAMPLE_RELEASE = "Film.Title.2024.2160p.UHD.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.Atmos.7.1-GROUP";

/** A source card as the TV's stream list shows it, with the badges the active pack puts on it. */
function BadgePreview({
  rules,
  placement,
  showFileSize,
  showAddon,
}: {
  rules: StreamBadgeRules;
  placement: string;
  showFileSize: boolean;
  showAddon: boolean;
}) {
  const id = useId();
  const [release, setRelease] = useState(SAMPLE_RELEASE);
  const compiled = useMemo(() => compileActiveBadges(rules), [rules]);
  const badges = useMemo(() => matchBadges(rules, release, compiled), [rules, release, compiled]);

  const badgeRow =
    badges.length > 0 || showFileSize ? (
      <div className="flex flex-wrap items-center gap-1.5">
        {showFileSize && (
          <span className="inline-flex h-6 items-center rounded px-1.5 text-2xs font-semibold" style={{ background: "#0a0a0a", color: "#fff" }}>
            42.1 GB
          </span>
        )}
        {badges.map((badge) => (
          <BadgeChip key={badge.imageURL.trim() || badge.name} badge={badge} />
        ))}
      </div>
    ) : null;

  return (
    <div className="space-y-2">
      <label htmlFor={id} className={labelClass} style={labelStyle}>
        Try a release name
      </label>
      <input
        id={id}
        type="text"
        value={release}
        spellCheck={false}
        autoCapitalize="off"
        onChange={(e) => setRelease(e.target.value)}
        className={`${inputClass} font-mono`}
        style={inputStyle}
      />
      <figure
        aria-label="Preview of a source on the TV"
        className="space-y-2 rounded-xl border p-3"
        style={{ borderColor: "var(--border-strong)", background: "var(--bg-1)" }}
      >
        {showAddon && (
          <p className="text-xs font-semibold" style={{ color: "var(--text-dim)" }}>
            Your addon
          </p>
        )}
        {placement === "TOP" && badgeRow}
        <p className="break-all font-mono text-xs" style={{ color: "var(--text)" }}>
          {release || "—"}
        </p>
        {placement !== "TOP" && badgeRow}
        <figcaption className="sr-only">
          {badges.length > 0 ? `Badges: ${badges.map((badge) => badge.name).join(", ")}` : "No badges match."}
        </figcaption>
      </figure>
      <p className="text-xs" style={{ color: "var(--text-mute)" }}>
        {badges.length === 0 ? "No badge of the pack in use matches that name. " : ""}
        Badge pictures from other sites may show as names here; the TV shows the pictures.
      </p>
    </div>
  );
}

const PAGE = 60;

/** One pack's badges, each with an on/off switch, grouped as the pack groups them. */
function PackBadges({
  pack,
  onToggle,
  onToggleAll,
}: {
  pack: StreamBadgeImport;
  onToggle: (index: number, enabled: boolean) => void;
  onToggleAll: (enabled: boolean, groupId?: string) => void;
}) {
  const searchId = useId();
  const [query, setQuery] = useState("");
  const [limit, setLimit] = useState(PAGE);
  const groupName = new Map(pack.groups.map((group) => [group.id, group.name]));
  const matches = pack.filters
    .map((filter, index) => ({ filter, index }))
    .filter(({ filter }) => query.trim() === "" || filter.name.toLowerCase().includes(query.trim().toLowerCase()));
  const shown = matches.slice(0, limit);
  const enabledCount = pack.filters.filter((filter) => filter.isEnabled).length;

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-end gap-2">
        <div className="min-w-[12rem] flex-1">
          <label htmlFor={searchId} className={labelClass} style={labelStyle}>
            Find a badge
          </label>
          <input
            id={searchId}
            type="search"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setLimit(PAGE);
            }}
            className={inputClass}
            style={inputStyle}
          />
        </div>
        <button type="button" className="btn-secondary disabled:opacity-50" disabled={enabledCount === pack.filters.length} onClick={() => onToggleAll(true)}>
          All on
        </button>
        <button type="button" className="btn-secondary disabled:opacity-50" disabled={enabledCount === 0} onClick={() => onToggleAll(false)}>
          All off
        </button>
      </div>
      <ul className="grid gap-1.5 sm:grid-cols-2">
        {shown.map(({ filter, index }) => {
          const issue = compileBadge(filter).issue;
          const group = groupName.get(filter.groupId);
          return (
            <li key={`${index}-${filter.name}`}>
              <label
                className="flex items-center justify-between gap-3 rounded-xl border px-3 py-2"
                style={{ borderColor: "var(--border)", background: "var(--surface)" }}
              >
                <span className="flex min-w-0 items-center gap-2">
                  <BadgeChip badge={filter} />
                  <span className="min-w-0">
                    <span className="block truncate text-sm" style={{ color: "var(--text)" }}>
                      {filter.name}
                    </span>
                    <span className="block truncate text-2xs" style={{ color: "var(--text-mute)" }}>
                      {issue === "tv-skips" ? (
                        <span className="inline-flex items-center gap-1 text-warning">
                          <AlertTriangle size={11} aria-hidden="true" /> The TV skips this one: its pattern needs syntax RE2 lacks (lookaround, backreferences) or is too long.
                        </span>
                      ) : (
                        (group ?? "")
                      )}
                    </span>
                  </span>
                </span>
                <input
                  type="checkbox"
                  role="switch"
                  className="switch-control flex-none"
                  aria-label={`Show the ${filter.name} badge`}
                  checked={filter.isEnabled}
                  onChange={(e) => onToggle(index, e.target.checked)}
                />
              </label>
            </li>
          );
        })}
      </ul>
      {matches.length > shown.length && (
        <button type="button" className="btn-secondary" onClick={() => setLimit(limit + PAGE * 4)}>
          Show more ({matches.length - shown.length} left)
        </button>
      )}
      {matches.length === 0 && (
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          No badge in this pack is called that.
        </p>
      )}
    </div>
  );
}

/** The badge form's fields as typed. */
type BadgeDraft = {
  name: string;
  pattern: string;
  imageURL: string;
  /** Empty: no fill. */
  tagColor: string;
  textColor: string;
  /** An existing group's id, "" for none, or NEW_GROUP to make one. */
  group: string;
  newGroupName: string;
};

const NEW_GROUP = "\u0000new";
const DEFAULT_TAG_COLOR = "#2563eb";
const DEFAULT_TEXT_COLOR = "#ffffff";

/**
 * A saved colour as the form keeps it: `#rrggbb` as before, and an ARGB one
 * (`#aarrggbb`) as saved, so an edit that leaves the colour alone keeps its
 * transparency. Only picking a colour replaces it, with an opaque one.
 */
const draftColor = (value: string): string => {
  const css = badgeColor(value);
  if (css === null) return "";
  return css.length === 9 ? value.trim() : css;
};

/** A draft colour for `<input type="color">`, which only takes `#rrggbb`. */
const pickerColor = (value: string): string => badgeColor(value)?.slice(0, 7) ?? value;

const draftFrom = (filter?: StreamBadgeFilter): BadgeDraft => ({
  name: filter?.name ?? "",
  pattern: filter?.pattern ?? "",
  imageURL: filter?.imageURL ?? "",
  tagColor: filter && filter.tagStyle.toLowerCase() === "filled" ? draftColor(filter.tagColor) : "",
  textColor: filter ? draftColor(filter.textColor) : "",
  group: filter?.groupId ?? "",
  newGroupName: "",
});

const inputOf = (draft: BadgeDraft): BadgeFilterInput => ({
  name: draft.name,
  pattern: draft.pattern,
  imageURL: draft.imageURL,
  tagColor: draft.tagColor,
  textColor: draft.textColor,
  ...(draft.group === NEW_GROUP ? { newGroupName: draft.newGroupName } : { groupId: draft.group }),
});

/**
 * Adding or editing one badge of your own (#1037): its name, the pattern a
 * stream's name has to match, a picture or a colour tag, and a group. The
 * pattern is checked as the TV compiles it, and tried on a release name as it
 * is typed, with the other badges of your own that match it.
 */
function BadgeForm({
  filter,
  pack,
  onSubmit,
  onCancel,
}: {
  /** The badge being edited; absent to add one. */
  filter?: StreamBadgeFilter;
  pack: StreamBadgeImport | null;
  /** Null when it went through, else why not. */
  onSubmit: (input: BadgeFilterInput) => string | null;
  onCancel?: () => void;
}) {
  const id = useId();
  const [draft, setDraft] = useState(() => draftFrom(filter));
  const [release, setRelease] = useState(SAMPLE_RELEASE);
  const [error, setError] = useState<string | null>(null);
  const set = (patch: Partial<BadgeDraft>) => {
    setDraft((current) => ({ ...current, ...patch }));
    setError(null);
  };
  const input = inputOf(draft);
  const patternError = draft.pattern.trim() === "" ? null : badgeFilterError({ ...input, name: input.name || "x" });
  const preview: MatchedBadge = {
    name: draft.name.trim() || "Badge",
    imageURL: draft.imageURL,
    tagColor: draft.tagColor,
    tagStyle: draft.tagColor ? "filled" : "",
    textColor: draft.textColor,
    borderColor: "",
  };
  const draftMatches = useMemo(() => {
    if (patternError || draft.pattern.trim() === "") return false;
    const { test } = compileBadge({
      id: "",
      groupId: "",
      name: "",
      pattern: draft.pattern.trim(),
      imageURL: "",
      isEnabled: true,
      tagColor: "",
      tagStyle: "",
      textColor: "",
      borderColor: "",
    });
    return Boolean(test?.(release));
  }, [draft.pattern, release, patternError]);
  const others = useMemo(
    () =>
      matchBadges(
        { imports: pack ? [{ ...pack, isActive: true, filters: pack.filters.filter((f) => f.id !== filter?.id) }] : [] },
        release
      ),
    [pack, filter?.id, release]
  );

  return (
    <form
      className="space-y-3 rounded-xl border p-3"
      style={{ borderColor: "var(--border)" }}
      aria-label={filter ? `Edit ${filter.name}` : "Add a badge"}
      onSubmit={(e) => {
        e.preventDefault();
        const problem = onSubmit(input);
        setError(problem);
        if (!problem && !filter) setDraft(draftFrom());
      }}
    >
      <div className="grid gap-3 sm:grid-cols-2">
        <div>
          <label htmlFor={`${id}-name`} className={labelClass} style={labelStyle}>
            Badge name
          </label>
          <input id={`${id}-name`} type="text" value={draft.name} onChange={(e) => set({ name: e.target.value })} className={inputClass} style={inputStyle} />
        </div>
        <div>
          <label htmlFor={`${id}-pattern`} className={labelClass} style={labelStyle}>
            Pattern
          </label>
          <input
            id={`${id}-pattern`}
            type="text"
            value={draft.pattern}
            spellCheck={false}
            autoCapitalize="off"
            placeholder="(?i)remux"
            aria-invalid={patternError ? true : undefined}
            aria-describedby={`${id}-pattern-help`}
            onChange={(e) => set({ pattern: e.target.value })}
            className={`${inputClass} font-mono`}
            style={inputStyle}
          />
          <p id={`${id}-pattern-help`} className={`mt-1 text-xs ${patternError ? "text-danger" : ""}`} style={patternError ? undefined : { color: "var(--text-mute)" }}>
            {patternError ?? "A regular expression matched against the stream's name. Case counts unless it starts with (?i)."}
          </p>
        </div>
        <div className="sm:col-span-2">
          <label htmlFor={`${id}-image`} className={labelClass} style={labelStyle}>
            Picture address (optional)
          </label>
          <input
            id={`${id}-image`}
            type="url"
            inputMode="url"
            value={draft.imageURL}
            spellCheck={false}
            autoCapitalize="off"
            placeholder="https://…/remux.png"
            onChange={(e) => set({ imageURL: e.target.value })}
            className={inputClass}
            style={inputStyle}
          />
        </div>
        <div className="flex flex-wrap items-center gap-4 text-xs" style={{ color: "var(--text-dim)" }}>
          <label className="flex items-center gap-2">
            <input type="checkbox" checked={draft.tagColor !== ""} onChange={(e) => set({ tagColor: e.target.checked ? DEFAULT_TAG_COLOR : "" })} />
            Colour tag
          </label>
          {draft.tagColor !== "" && (
            <input
              type="color"
              aria-label="Tag colour"
              value={pickerColor(draft.tagColor)}
              onChange={(e) => set({ tagColor: e.target.value })}
              className="h-8 w-12 cursor-pointer rounded-lg border"
              style={{ borderColor: "var(--border-strong)", background: "var(--bg-1)" }}
            />
          )}
          <label className="flex items-center gap-2">
            <input type="checkbox" checked={draft.textColor !== ""} onChange={(e) => set({ textColor: e.target.checked ? DEFAULT_TEXT_COLOR : "" })} />
            Text colour
          </label>
          {draft.textColor !== "" && (
            <input
              type="color"
              aria-label="Text colour"
              value={pickerColor(draft.textColor)}
              onChange={(e) => set({ textColor: e.target.value })}
              className="h-8 w-12 cursor-pointer rounded-lg border"
              style={{ borderColor: "var(--border-strong)", background: "var(--bg-1)" }}
            />
          )}
        </div>
        <div className="flex flex-wrap items-end gap-2">
          <div className="min-w-[8rem] flex-1">
            <label htmlFor={`${id}-group`} className={labelClass} style={labelStyle}>
              Group
            </label>
            <select id={`${id}-group`} value={draft.group} onChange={(e) => set({ group: e.target.value })} className={inputClass} style={inputStyle}>
              <option value="">None</option>
              {(pack?.groups ?? []).map((group) => (
                <option key={group.id} value={group.id}>
                  {group.name || "Unnamed group"}
                </option>
              ))}
              <option value={NEW_GROUP}>New group…</option>
            </select>
          </div>
          {draft.group === NEW_GROUP && (
            <div className="min-w-[8rem] flex-1">
              <label htmlFor={`${id}-new-group`} className={labelClass} style={labelStyle}>
                New group name
              </label>
              <input id={`${id}-new-group`} type="text" value={draft.newGroupName} onChange={(e) => set({ newGroupName: e.target.value })} className={inputClass} style={inputStyle} />
            </div>
          )}
        </div>
      </div>

      <div className="space-y-2 rounded-xl border p-3" style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}>
        <label htmlFor={`${id}-release`} className={labelClass} style={labelStyle}>
          Try it on a release name
        </label>
        <input
          id={`${id}-release`}
          type="text"
          value={release}
          spellCheck={false}
          autoCapitalize="off"
          onChange={(e) => setRelease(e.target.value)}
          className={`${inputClass} font-mono`}
          style={inputStyle}
        />
        <div className="flex flex-wrap items-center gap-1.5" aria-live="polite" data-testid="badge-form-matches">
          {/* Keyed by the picture, so a corrected address is tried afresh rather than kept as failed. */}
          {draftMatches && <BadgeChip key={preview.imageURL.trim() || "no-picture"} badge={preview} />}
          {others.map((badge) => (
            <BadgeChip key={badge.imageURL.trim() || badge.name} badge={badge} />
          ))}
          <span className="text-xs" style={{ color: "var(--text-mute)" }}>
            {draft.pattern.trim() === "" || patternError
              ? ""
              : draftMatches
                ? "This badge matches."
                : "This badge doesn't match that name."}
          </span>
        </div>
      </div>

      {error && (
        <p role="alert" className="text-xs text-danger">
          {error}
        </p>
      )}
      <div className="flex flex-wrap gap-2">
        <button type="submit" className="btn-primary btn-sm disabled:opacity-50" disabled={Boolean(patternError)}>
          {filter ? <Check size={14} /> : <Plus size={14} />} {filter ? "Keep changes" : "Add badge"}
        </button>
        {onCancel && (
          <button type="button" className="btn-secondary btn-sm" onClick={onCancel}>
            Cancel
          </button>
        )}
      </div>
    </form>
  );
}

/** Your own badges, each with its switch, Edit and Delete, and the form to add another (#1037). */
function CustomPackBadges({
  pack,
  apply,
  onToggle,
}: {
  pack: StreamBadgeImport;
  apply: (edit: (latest: StreamBadgeRules) => BadgeEdit | StreamBadgeRules) => string | null;
  onToggle: (index: number, enabled: boolean) => void;
}) {
  const [editing, setEditing] = useState<string | null>(null);
  const groupName = new Map(pack.groups.map((group) => [group.id, group.name]));
  return (
    <div className="space-y-2">
      <ul className="space-y-1.5" aria-label="Your badges">
        {pack.filters.map((filter, index) =>
          editing === filter.id ? (
            <li key={filter.id || index}>
              <BadgeForm
                filter={filter}
                pack={pack}
                onSubmit={(input) => {
                  const problem = apply((latest) => updateBadgeFilter(latest, filter.id, input));
                  if (!problem) setEditing(null);
                  return problem;
                }}
                onCancel={() => setEditing(null)}
              />
            </li>
          ) : (
            <li
              key={filter.id || index}
              className="flex flex-wrap items-center gap-2 rounded-xl border px-3 py-2"
              style={{ borderColor: "var(--border)", background: "var(--surface)" }}
            >
              <BadgeChip badge={filter} />
              <span className="min-w-0 flex-1">
                <span className="block truncate text-sm" style={{ color: "var(--text)" }}>
                  {filter.name}
                </span>
                <span className="block truncate font-mono text-2xs" style={{ color: "var(--text-mute)" }}>
                  {filter.pattern}
                  {groupName.get(filter.groupId) ? ` · ${groupName.get(filter.groupId)}` : ""}
                </span>
              </span>
              <input
                type="checkbox"
                role="switch"
                className="switch-control flex-none"
                aria-label={`Show the ${filter.name} badge`}
                checked={filter.isEnabled}
                onChange={(e) => onToggle(index, e.target.checked)}
              />
              <button type="button" className="btn-secondary btn-sm" aria-label={`Edit ${filter.name}`} onClick={() => setEditing(filter.id)}>
                <Pencil size={14} /> Edit
              </button>
              <button
                type="button"
                className="btn-secondary btn-sm"
                aria-label={`Delete ${filter.name}`}
                onClick={() => apply((latest) => removeBadgeFilter(latest, filter.id))}
              >
                <Trash2 size={14} /> Delete
              </button>
            </li>
          )
        )}
      </ul>
      <BadgeForm pack={pack} onSubmit={(input) => apply((latest) => addBadgeFilter(latest, input))} />
    </div>
  );
}

/**
 * Stream badge packs (#1036): import by address or pasted JSON, pick the one
 * in use, delete, switch single badges on and off, and see a source card with
 * the badges a release name gets. A pack is read with the TV's own rules
 * (`@fetch/shared/stream-badges`), so what is saved is what the TV would have
 * saved; the TV applies the result on its next sync. Nothing here saves on its
 * own: changes go through the form's Save button and its field-by-field merge.
 */
export function StreamBadgesEditor({
  rules,
  onChange,
  placement,
  showFileSize,
  showAddon,
}: {
  rules: StreamBadgeRules;
  /**
   * Applied to the latest packs, not the ones this render saw: an import that
   * waits on the network must not undo a badge switched off meanwhile.
   */
  onChange: (update: (latest: StreamBadgeRules) => StreamBadgeRules) => void;
  placement: string;
  showFileSize: boolean;
  showAddon: boolean;
}) {
  const urlId = useId();
  const pasteId = useId();
  const [url, setUrl] = useState("");
  const [pasted, setPasted] = useState("");
  const [mode, setMode] = useState<"url" | "paste">("url");
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ tone: "ok" | "error"; text: string } | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [making, setMaking] = useState(false);
  const active = activeBadgePack(rules);
  // The packs with every change made here applied, for a check made before
  // the change reaches state: after an import's request returns, or while
  // another change is still on its way to the form. Each change made here goes
  // through `update`, which applies it here at once, so a check and the update
  // after it see the same packs; a change from elsewhere arrives as `rules`.
  const latestRules = useRef(rules);
  useEffect(() => {
    latestRules.current = rules;
  }, [rules]);
  const update = (change: (latest: StreamBadgeRules) => StreamBadgeRules) => {
    latestRules.current = change(latestRules.current);
    onChange(change);
  };

  const add = (sourceUrl: string, payload: string) => {
    if (isBadgePackLimitReached(latestRules.current, sourceUrl)) {
      setMessage({ tone: "error", text: `The TV keeps ${STREAM_BADGE_IMPORT_LIMIT} packs. Delete one first.` });
      return false;
    }
    const result = parseBadgePack(sourceUrl, payload);
    if (!result.ok) {
      setMessage({ tone: "error", text: result.error });
      return false;
    }
    update((latest) => upsertBadgePack(latest, result.pack));
    setMessage({
      tone: "ok",
      text: `Added ${result.pack.filters.length} ${result.pack.filters.length === 1 ? "badge" : "badges"} and put the pack in use. Save to send it to the TV.`,
    });
    return true;
  };

  /**
   * An edit of your own badges: checked against the packs as they are, so a
   * refusal (a bad pattern, a fourth pack) is said here, then applied to the
   * latest. Null when it went through, else why not.
   */
  const applyCustom = (edit: (latest: StreamBadgeRules) => BadgeEdit | StreamBadgeRules): string | null => {
    const unwrap = (result: BadgeEdit | StreamBadgeRules) => ("ok" in result ? result : { ok: true as const, rules: result });
    const result = unwrap(edit(latestRules.current));
    if (!result.ok) return result.error;
    update((latest) => {
      const next = unwrap(edit(latest));
      return next.ok ? next.rules : latest;
    });
    setMessage(null);
    return null;
  };

  const startCustom = (input: BadgeFilterInput): string | null => {
    const problem = applyCustom((latest) => addBadgeFilter(latest, input));
    if (!problem) {
      setOpen(CUSTOM_BADGE_PACK_URL);
      setMaking(false);
    }
    return problem;
  };

  const custom = customBadgePack(rules);

  const importUrl = async () => {
    const trimmed = url.trim();
    if (!trimmed) return;
    if (isReservedBadgePackUrl(trimmed)) {
      setMessage({ tone: "error", text: "Addresses starting with fetch:// are kept for the badges made here." });
      return;
    }
    if (isBadgePackLimitReached(rules, trimmed)) {
      setMessage({ tone: "error", text: `The TV keeps ${STREAM_BADGE_IMPORT_LIMIT} packs. Delete one first.` });
      return;
    }
    setBusy(true);
    setMessage(null);
    try {
      const result = await api.readBadgePack(trimmed);
      if (add(result.url, result.body)) setUrl("");
    } catch (error) {
      setMessage({ tone: "error", text: errorMessage(error, "Couldn't fetch that badge pack.") });
    } finally {
      setBusy(false);
    }
  };

  const importPasted = () => {
    if (add(pastedBadgePackUrl(latestRules.current), pasted)) setPasted("");
  };

  return (
    <div className="space-y-4">
      <section className="space-y-3 rounded-2xl border p-4" style={{ borderColor: "var(--border)" }} aria-label="Badge packs">
        <div>
          <h5 className={subHeading} style={{ color: "var(--text)" }}>
            Packs ({rules.imports.length} of {STREAM_BADGE_IMPORT_LIMIT})
          </h5>
          <p className="mt-0.5 text-xs" style={{ color: "var(--text-mute)" }}>
            A pack is a list of badges, each shown on streams whose name matches its pattern. The TV uses one pack at a time,
            so badges you make here show only while Custom badges is the pack in use.
          </p>
        </div>

        {rules.imports.length === 0 ? (
          <p className="text-sm" style={{ color: "var(--text-dim)" }}>
            No badge packs yet. Add one below.
          </p>
        ) : (
          <ul className="space-y-2">
            {rules.imports.map((pack) => {
              const isActive = pack === active;
              const enabled = pack.filters.filter((filter) => filter.isEnabled).length;
              const expanded = open === pack.sourceUrl;
              const label = packLabel(pack);
              return (
                <li
                  key={pack.sourceUrl}
                  className="space-y-3 rounded-xl border p-3"
                  style={{ borderColor: isActive ? "var(--accent)" : "var(--border)", background: "var(--bg-1)" }}
                >
                  <div className="flex flex-wrap items-center gap-2">
                    <button
                      type="button"
                      className="flex min-w-0 flex-1 items-center gap-2 text-left"
                      aria-expanded={expanded}
                      onClick={() => setOpen(expanded ? null : pack.sourceUrl)}
                    >
                      {expanded ? <ChevronDown size={16} aria-hidden="true" /> : <ChevronRight size={16} aria-hidden="true" />}
                      <span className="min-w-0">
                        <span className="block truncate text-sm font-medium" style={{ color: "var(--text)" }} title={pack.sourceUrl}>
                          {label}
                        </span>
                        <span className="block text-xs" style={{ color: "var(--text-mute)" }}>
                          {isActive ? "In use · " : ""}
                          {enabled} of {pack.filters.length} badges on
                        </span>
                      </span>
                    </button>
                    {isActive ? (
                      <span className="inline-flex items-center gap-1 text-xs text-success">
                        <Check size={14} aria-hidden="true" /> In use
                      </span>
                    ) : (
                      <button type="button" className="btn-secondary" onClick={() => update((latest) => setActiveBadgePack(latest, pack.sourceUrl))}>
                        Use this pack
                      </button>
                    )}
                    <button
                      type="button"
                      className="btn-secondary"
                      aria-label={`Delete ${label}`}
                      onClick={() => {
                        update((latest) => removeBadgePack(latest, pack.sourceUrl));
                        setMessage({ tone: "ok", text: `Deleted ${label}. Save to send it to the TV.` });
                      }}
                    >
                      <Trash2 size={16} /> Delete
                    </button>
                  </div>
                  {expanded && isCustomBadgePack(pack) && (
                    <CustomPackBadges
                      pack={pack}
                      apply={applyCustom}
                      onToggle={(index, on) => update((latest) => setBadgeEnabled(latest, pack.sourceUrl, index, on))}
                    />
                  )}
                  {expanded && !isCustomBadgePack(pack) && (
                    <>
                      {!custom && (
                        <button
                          type="button"
                          className="btn-secondary btn-sm"
                          onClick={() => {
                            const problem = applyCustom((latest) => copyBadgePackToCustom(latest, pack.sourceUrl));
                            if (problem) setMessage({ tone: "error", text: problem });
                            else {
                              setOpen(CUSTOM_BADGE_PACK_URL);
                              setMessage({ tone: "ok", text: `Copied ${label} into Custom badges. Use that pack to show them, and save to send it to the TV.` });
                            }
                          }}
                        >
                          <Copy size={14} /> Start my own badges from a copy of this pack
                        </button>
                      )}
                      <PackBadges
                        pack={pack}
                        onToggle={(index, on) => update((latest) => setBadgeEnabled(latest, pack.sourceUrl, index, on))}
                        onToggleAll={(on, groupId) => update((latest) => setBadgesEnabled(latest, pack.sourceUrl, on, groupId))}
                      />
                    </>
                  )}
                </li>
              );
            })}
          </ul>
        )}

        {!custom &&
          (making ? (
            <div className="space-y-2">
              <p className="text-xs" style={{ color: "var(--text-mute)" }}>
                Your first badge makes a pack called Custom badges. It counts towards the {STREAM_BADGE_IMPORT_LIMIT} packs.
              </p>
              <BadgeForm pack={null} onSubmit={startCustom} onCancel={() => setMaking(false)} />
            </div>
          ) : (
            <button type="button" className="btn-secondary" onClick={() => setMaking(true)}>
              <Plus size={16} /> Make your own badges
            </button>
          ))}

        <div className="space-y-2 rounded-xl border p-3" style={{ borderColor: "var(--border)" }}>
          <div role="radiogroup" aria-label="Add a pack from" className="flex flex-wrap gap-4 text-sm" style={{ color: "var(--text)" }}>
            <label className="flex items-center gap-2">
              <input type="radio" name={`${urlId}-mode`} checked={mode === "url"} onChange={() => setMode("url")} /> An address
            </label>
            <label className="flex items-center gap-2">
              <input type="radio" name={`${urlId}-mode`} checked={mode === "paste"} onChange={() => setMode("paste")} /> Pasted JSON
            </label>
          </div>
          {mode === "url" ? (
            <form
              className="flex flex-wrap items-end gap-2"
              onSubmit={(e) => {
                e.preventDefault();
                void importUrl();
              }}
            >
              <div className="min-w-[14rem] flex-1">
                <label htmlFor={urlId} className={labelClass} style={labelStyle}>
                  Badge pack address
                </label>
                <input
                  id={urlId}
                  type="url"
                  inputMode="url"
                  value={url}
                  spellCheck={false}
                  autoCapitalize="off"
                  placeholder="https://…/badges.json"
                  onChange={(e) => setUrl(e.target.value)}
                  className={inputClass}
                  style={inputStyle}
                />
              </div>
              <button type="submit" className="btn-primary disabled:opacity-50" disabled={busy || url.trim() === ""}>
                {busy ? <DotSpinner size={16} /> : <Link2 size={16} />} Add pack
              </button>
            </form>
          ) : (
            <div className="space-y-2">
              <label htmlFor={pasteId} className={labelClass} style={labelStyle}>
                Badge pack JSON
              </label>
              <textarea
                id={pasteId}
                rows={5}
                value={pasted}
                spellCheck={false}
                onChange={(e) => setPasted(e.target.value)}
                className={`${inputClass} font-mono`}
                style={inputStyle}
                placeholder='{ "filters": [{ "name": "4K", "pattern": "2160p", "imageURL": "https://…" }] }'
              />
              <button type="button" className="btn-primary disabled:opacity-50" disabled={pasted.trim() === ""} onClick={importPasted}>
                Add pasted pack
              </button>
            </div>
          )}
          <p aria-live="polite" className={`text-xs ${message?.tone === "error" ? "text-danger" : "text-success"}`}>
            {message?.text ?? ""}
          </p>
        </div>
      </section>

      {rules.imports.length > 0 && (
        <section className="space-y-3 rounded-2xl border p-4" style={{ borderColor: "var(--border)" }} aria-label="Badge preview">
          <h5 className={subHeading} style={{ color: "var(--text)" }}>
            Preview
          </h5>
          <BadgePreview rules={rules} placement={placement} showFileSize={showFileSize} showAddon={showAddon} />
        </section>
      )}
    </div>
  );
}
