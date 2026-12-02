import { useEffect, useId, useMemo, useRef, useState } from "react";
import { AlertTriangle, Check, ChevronDown, ChevronRight, Link2, Trash2 } from "lucide-react";
import {
  STREAM_BADGE_IMPORT_LIMIT,
  activeBadgePack,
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
  type MatchedBadge,
  type StreamBadgeImport,
  type StreamBadgeRules,
} from "@fetch/shared/stream-badges";
import { api } from "../../api";
import { DotSpinner } from "../DotSpinner";
import { errorMessage, inputClass, inputStyle, labelClass, labelStyle } from "./reorder";

const subHeading = "text-sm font-semibold";

/** How a pack is named: its address, or "Pasted pack N" for one pasted in. */
export const packLabel = (pack: StreamBadgeImport): string => {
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
  const unpreviewed = compiled.filter((entry) => entry.issue === "not-previewed").length;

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
        {unpreviewed > 0 &&
          ` ${unpreviewed} ${unpreviewed === 1 ? "badge's pattern is" : "badges' patterns are"} too complex to try in the browser; the TV still matches ${unpreviewed === 1 ? "it" : "them"}.`}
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
                          <AlertTriangle size={11} aria-hidden="true" /> The TV skips this one: its pattern uses lookaround or backreferences.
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
  const active = activeBadgePack(rules);
  // The packs as last rendered, for a check made after an import's request returns.
  const latestRules = useRef(rules);
  useEffect(() => {
    latestRules.current = rules;
  }, [rules]);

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
    onChange((latest) => upsertBadgePack(latest, result.pack));
    setMessage({
      tone: "ok",
      text: `Added ${result.pack.filters.length} ${result.pack.filters.length === 1 ? "badge" : "badges"} and put the pack in use. Save to send it to the TV.`,
    });
    return true;
  };

  const importUrl = async () => {
    const trimmed = url.trim();
    if (!trimmed) return;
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
            A pack is a list of badges, each shown on streams whose name matches its pattern. The TV uses one pack at a time.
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
                      <button type="button" className="btn-secondary" onClick={() => onChange((latest) => setActiveBadgePack(latest, pack.sourceUrl))}>
                        Use this pack
                      </button>
                    )}
                    <button
                      type="button"
                      className="btn-secondary"
                      aria-label={`Delete ${label}`}
                      onClick={() => {
                        onChange((latest) => removeBadgePack(latest, pack.sourceUrl));
                        setMessage({ tone: "ok", text: `Deleted ${label}. Save to send it to the TV.` });
                      }}
                    >
                      <Trash2 size={16} /> Delete
                    </button>
                  </div>
                  {expanded && (
                    <PackBadges
                      pack={pack}
                      onToggle={(index, on) => onChange((latest) => setBadgeEnabled(latest, pack.sourceUrl, index, on))}
                      onToggleAll={(on, groupId) => onChange((latest) => setBadgesEnabled(latest, pack.sourceUrl, on, groupId))}
                    />
                  )}
                </li>
              );
            })}
          </ul>
        )}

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
