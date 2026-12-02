import { useEffect, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Check, Pencil, RotateCcw } from "lucide-react";
import { api, type HomeRow } from "../../api";
import { useProfile } from "../../hooks/useProfile";
import { StatusBadge } from "../settings/StatusBadge";
import { ReorderControls, moveItem, rowClass, rowStyle, useDragReorder } from "./reorder";
import { ConflictNotice } from "./ConflictNotice";
import { mergeHomeLayout } from "./merge";
import { useVersionedDocument } from "./useVersionedDocument";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";

const TYPE_LABELS: Record<string, string> = { movie: "Films", series: "Shows", anime: "Anime", tv: "TV", channel: "Channels" };

/** The line under a row's title: where it comes from. */
function describeRow(row: HomeRow): string {
  switch (row.source) {
    case "addon":
      return [row.addonName ?? "Addon", row.type ? (TYPE_LABELS[row.type] ?? row.type) : null].filter(Boolean).join(" · ");
    case "list":
      return "Your list on this website";
    case "collection":
      return "Home folders";
    case "builtin":
      return "Built into the TV";
    default:
      return "Made on the TV";
  }
}

/** Longest name a row can be given here; the API stores up to 300 characters. */
const MAX_ROW_TITLE = 80;

/** Only catalog rows can be renamed: the TV shows a list or folder under its own name. */
const canRename = (row: HomeRow): boolean => row.source === "addon" && row.defaultTitle !== null;

const isRenamed = (row: HomeRow): boolean => row.defaultTitle !== null && row.title !== row.defaultTitle;

/**
 * What a save sends for a row: its name only when it was renamed, or when the
 * server can't tell (an unresolved row keeps the name it was stored under).
 */
const storedRow = (row: HomeRow): { key: string; hidden: boolean; title?: string } =>
  row.defaultTitle !== null && !isRenamed(row)
    ? { key: row.key, hidden: row.hidden }
    : { key: row.key, hidden: row.hidden, title: row.title };

/**
 * The order of a profile's Home rows on the TV, and which are hidden. Every row
 * its addons and lists provide is listed; ones not arranged yet sit at the end.
 *
 * Unlike the addon list this is saved as a whole, with a Save button: an order
 * is one decision made over several moves, and the TV should get the finished
 * one rather than every step towards it.
 */
export function HomeLayoutSettings() {
  const { profile } = useProfile();
  const profileId = profile?.id ?? null;

  const {
    doc: rows,
    loading,
    loadError,
    saving,
    saveError,
    saved,
    dirty,
    conflict,
    change,
    save,
    reload,
    resolveConflict,
  } = useVersionedDocument<HomeRow[]>({
    resetKey: profileId,
    enabled: profileId !== null,
    initial: [],
    load: async () => {
      const layout = await api.getHomeLayout(profileId!);
      return { doc: layout.rows, version: layout.version };
    },
    save: async (next, version) => {
      const layout = await api.saveHomeLayout(
        profileId!,
        next.map(storedRow),
        version
      );
      return { doc: layout.rows, version: layout.version };
    },
    merge: mergeHomeLayout,
    loadErrorMessage: "Couldn't load the Home layout.",
    saveErrorMessage: "Couldn't save the Home layout.",
  });

  const move = (from: number, to: number) => change((current) => moveItem(current, from, to));
  const toggleHidden = (key: string) =>
    change((current) => current.map((row) => (row.key === key ? { ...row, hidden: !row.hidden } : row)));
  // Not while saving, as the arrows aren't (#1022). A rename or a hidden row
  // changed meanwhile is put back on top of the saved layout by
  // useVersionedDocument, but a move is judged against the whole order, and
  // the order the save answers with can differ from the one dragged over.
  const { rowProps, dragOverIndex } = useDragReorder(move, { disabled: saving });
  const [renaming, setRenaming] = useState<{ key: string; draft: string } | null>(null);
  const renameInput = useRef<HTMLInputElement>(null);
  const renamingKey = renaming?.key ?? null;
  // The name field takes focus when it opens, with its text selected to type over.
  useEffect(() => {
    if (renamingKey === null) return;
    renameInput.current?.focus();
    renameInput.current?.select();
  }, [renamingKey]);
  const rename = (key: string, title: string) =>
    change((current) =>
      current.map((row) => (row.key === key ? { ...row, title: title.trim() || (row.defaultTitle ?? row.title) } : row))
    );
  // A name typed but not yet applied (before Enter or leaving the field) is an edit too.
  const renameDraftChanged =
    renaming !== null &&
    renaming.draft.trim() !== (rows.find((row) => row.key === renaming.key)?.title ?? "").trim();
  const finishRenaming = () => {
    if (renaming) rename(renaming.key, renaming.draft);
    setRenaming(null);
  };

  if (!profileId) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        Choose a profile to arrange its Home rows.
      </p>
    );
  }

  if (loading) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
        <DotSpinner size={16} /> Loading Home rows…
      </div>
    );
  }

  if (loadError) {
    return (
      <p role="alert" className="flex items-center gap-2 text-sm text-danger">
        <AlertCircle size={16} /> {loadError}
      </p>
    );
  }

  const visibleCount = rows.filter((row) => !row.hidden).length;

  return (
    <div className="space-y-4">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Drag rows into the order the TV's Home screen should show them, switch off the ones you don't want, and rename
        catalog rows. Rows from new addons and lists appear at the bottom until you place them. {visibleCount} of {rows.length} shown.
      </p>

      {rows.length === 0 ? (
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>
          Nothing to arrange yet. Add an addon with catalogs, or make a list.
        </p>
      ) : (
        <ul className="space-y-2" aria-label="Home rows">
          {rows.map((row, index) => (
            <li
              key={row.key}
              {...rowProps(index)}
              className={rowClass}
              style={{
                ...rowStyle,
                ...(dragOverIndex === index ? { borderColor: "var(--accent)" } : {}),
                ...(row.hidden ? { opacity: 0.6 } : {}),
              }}
            >
              <div className="flex flex-wrap items-center gap-2">
                <ReorderControls index={index} count={rows.length} label={row.title} disabled={saving} onMove={move} />
                <span className="min-w-0">
                  {renaming?.key === row.key ? (
                    <input
                      type="text"
                      className="w-full min-w-0 rounded-lg border px-2.5 py-1.5 text-sm field-control"
                      value={renaming.draft}
                      maxLength={MAX_ROW_TITLE}
                      placeholder={row.defaultTitle ?? undefined}
                      aria-label={`New name for ${row.defaultTitle ?? row.title}`}
                      ref={renameInput}
                      onChange={(event) => setRenaming({ key: row.key, draft: event.target.value })}
                      onBlur={finishRenaming}
                      onKeyDown={(event) => {
                        if (event.key === "Enter") {
                          event.preventDefault();
                          finishRenaming();
                        } else if (event.key === "Escape") {
                          event.preventDefault();
                          setRenaming(null);
                        }
                      }}
                    />
                  ) : (
                    <span className="block truncate text-sm font-medium" style={{ color: "var(--text)" }}>
                      {row.title}
                    </span>
                  )}
                  <span className="block truncate text-xs" style={{ color: "var(--text-mute)" }}>
                    {describeRow(row)}
                    {isRenamed(row) ? ` · Was “${row.defaultTitle}”` : ""}
                  </span>
                </span>
                {canRename(row) && renaming?.key !== row.key && (
                  <span className="flex items-center gap-1">
                    <button
                      type="button"
                      className="btn-secondary btn-sm"
                      disabled={saving}
                      onClick={() => setRenaming({ key: row.key, draft: row.title })}
                      aria-label={`Rename ${row.title}`}
                    >
                      <Pencil size={14} /> Rename
                    </button>
                    {isRenamed(row) && (
                      <button
                        type="button"
                        className="btn-secondary btn-sm"
                        disabled={saving}
                        onClick={() => rename(row.key, row.defaultTitle!)}
                        aria-label={`Give ${row.title} back its own name`}
                      >
                        <RotateCcw size={14} /> Reset name
                      </button>
                    )}
                  </span>
                )}
                {!row.available && <StatusBadge ok={false} label="Not reachable from here" />}
                <label className="ml-auto flex items-center gap-2 text-xs" style={{ color: "var(--text-dim)" }}>
                  Show
                  <input
                    type="checkbox"
                    role="switch"
                    className="switch-control"
                    checked={!row.hidden}
                    disabled={saving}
                    onChange={() => toggleHidden(row.key)}
                    aria-label={`Show ${row.title} on Home`}
                  />
                </label>
              </div>
            </li>
          ))}
        </ul>
      )}

      <UnsavedChangesGuard when={dirty || renameDraftChanged} />
      <div className="flex flex-wrap items-center gap-2">
        <button type="button" onClick={() => void save()} disabled={saving || !dirty} className="btn-primary disabled:opacity-50">
          {saving ? <DotSpinner size={16} /> : <Check size={16} />} Save layout
        </button>
        {dirty && (
          <button type="button" onClick={reload} disabled={saving} className="btn-secondary disabled:opacity-50">
            <RotateCcw size={16} /> Discard changes
          </button>
        )}
        <span aria-live="polite" className="text-xs text-success">
          {saved && !dirty ? "Saved. The TV picks this up on its next sync." : ""}
        </span>
      </div>

      {conflict && (
        <ConflictNotice
          subject="This layout was"
          labels={conflict.labels}
          disabled={saving}
          onResolve={(prefer) => void resolveConflict(prefer)}
        />
      )}
      {saveError && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {saveError}
        </p>
      )}
    </div>
  );
}
