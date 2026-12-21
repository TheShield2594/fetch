import { useEffect, useMemo, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Check, Pencil, RotateCcw } from "lucide-react";
import {
  readHeroCatalogKeys,
  readPinnedCatalogKeys,
  toggleHeroCatalogKey,
  togglePinnedCatalogKey,
  tvCatalogKey,
  type TvSettingsDocument,
} from "@fetch/shared/tv-settings";
import { api, type HomeRow } from "../../api";
import { useTvProfile } from "./TvProfileContext";
import { StatusBadge } from "../settings/StatusBadge";
import { ReorderControls, moveItem, rowBaseClass, useDragReorder } from "./reorder";
import { ConflictNotice } from "./ConflictNotice";
import { mergeHomeLayout, mergeTvSettings } from "./merge";
import { useVersionedDocument } from "./useVersionedDocument";
import { DeviceApplyStatus } from "./DeviceApplyStatus";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";
import { HomeLayoutAssistant } from "./HomeLayoutAssistant";
import { pinsAsRowKeys, withAssistantPins } from "./homePins";

const TYPE_LABELS: Record<string, string> = { movie: "Films", series: "Shows", anime: "Anime", tv: "TV", channel: "Channels" };

/** What the TV's own rows hold, by row key. */
const BUILTIN_ABOUT: Record<string, string> = {
  "builtin:live_now": "Sports on now on your Live TV channels, shown only while a game is on",
  "builtin:watchlist": "Your watchlist, most recently added first",
  "builtin:new_episodes": "New episodes of shows you follow",
};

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
      return ["Built into the TV", BUILTIN_ABOUT[row.key]].filter(Boolean).join(" · ");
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
 *
 * Rows pinned to the top and the catalogs feeding the hero are TV settings
 * (`pinned_home_catalog_keys`, `hero_catalog_keys`), not part of the layout:
 * they are saved to the TV settings document by the same button. Keys there
 * that match no row here are kept as they are.
 */
export function HomeLayoutSettings() {
  const { profile } = useTvProfile();
  const profileId = profile?.id ?? null;

  const {
    doc: rows,
    updatedAt,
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
      return { doc: layout.rows, version: layout.version, updatedAt: layout.updatedAt };
    },
    save: async (next, version) => {
      const layout = await api.saveHomeLayout(
        profileId!,
        next.map(storedRow),
        version
      );
      return { doc: layout.rows, version: layout.version, updatedAt: layout.updatedAt };
    },
    merge: mergeHomeLayout,
    loadErrorMessage: "Couldn't load the Home layout.",
    saveErrorMessage: "Couldn't save the Home layout.",
  });

  const tv = useVersionedDocument<TvSettingsDocument>({
    resetKey: profileId,
    enabled: profileId !== null,
    initial: {},
    load: async () => {
      const result = await api.getTvSettings(profileId!);
      return { doc: result.settings, version: result.version, updatedAt: result.updatedAt };
    },
    save: async (settings, at) => {
      const result = await api.saveTvSettings(profileId!, settings, at);
      return { doc: result.settings, version: result.version, updatedAt: result.updatedAt };
    },
    merge: mergeTvSettings,
    loadErrorMessage: "Couldn't load the TV's settings.",
    saveErrorMessage: "Couldn't save the pinned rows and hero catalogs.",
  });
  const pinned = readPinnedCatalogKeys(tv.doc);
  // The pins and hero rows as the assistant names rows; none offered while the TV settings didn't load.
  const assistantPins = useMemo(() => (tv.loadError ? null : pinsAsRowKeys(rows, tv.doc)), [rows, tv.doc, tv.loadError]);
  const hero = readHeroCatalogKeys(tv.doc);
  const togglePinned = (key: string) => tv.change((current) => togglePinnedCatalogKey(current, key));
  const toggleHero = (key: string) => tv.change((current) => toggleHeroCatalogKey(current, key));
  const anyDirty = dirty || tv.dirty;
  /** The later of the two documents' saves: what a device has to have synced after (#1028). */
  const lastStoredAt = [updatedAt, tv.updatedAt].reduce<string | null>(
    (latest, at) => (at && (!latest || Date.parse(at) > Date.parse(latest)) ? at : latest),
    null
  );
  const anySaving = saving || tv.saving;
  /** The assistant is making new rows; Save waits, so its answer can't drop them. */
  const [assistantCreating, setAssistantCreating] = useState(false);
  const saveAll = async () => {
    if (dirty) await save();
    if (tv.dirty) await tv.save();
  };

  const move = (from: number, to: number) => change((current) => moveItem(current, from, to));
  const toggleHidden = (key: string) =>
    change((current) => current.map((row) => (row.key === key ? { ...row, hidden: !row.hidden } : row)));
  // Not while saving, as the arrows aren't (#1022). A rename or a hidden row
  // changed meanwhile is put back on top of the saved layout by
  // useVersionedDocument, but a move is judged against the whole order, and
  // the order the save answers with can differ from the one dragged over.
  const { rowProps, dragOverIndex, dragIndex, grabbedIndex } = useDragReorder(move, { disabled: saving });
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
      <p className="text-sm text-ink-dim">
        Choose a profile to arrange its Home rows.
      </p>
    );
  }

  if (loading || tv.loading) {
    return (
      <div className="flex items-center gap-2 text-sm text-ink-dim">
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
      <p className="text-sm leading-relaxed text-ink-dim">
        Drag rows into the order the TV's Home screen should show them, switch off the ones you don't want, and rename
        catalog rows. Rows from new addons and lists appear at the bottom until you place them. {visibleCount} of {rows.length} shown.
        {!tv.loadError && " Pinned rows sit above the rest on the TV, in the order they were pinned; the hero picks its titles from the catalogs you tick."}
      </p>
      {tv.loadError && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> Pins and hero catalogs can't be changed here. {tv.loadError}
        </p>
      )}

      {rows.length > 0 && (
        <HomeLayoutAssistant
          profileId={profileId}
          rows={rows}
          pins={assistantPins}
          storedRow={storedRow}
          disabled={saving}
          onCreatingChange={setAssistantCreating}
          onApply={(next, pinChange) => {
            // A name typed but not yet applied is an edit too: keep it rather than the suggestion.
            if (renameDraftChanged) return false;
            // A row being dragged or picked up with the keyboard is held by its index, which a new
            // order would point at a different row.
            if (dragIndex !== null || grabbedIndex !== null) return false;
            setRenaming(null);
            change(() => next);
            if (pinChange && !tv.loadError) tv.change((current) => withAssistantPins(current, next, pinChange));
            return true;
          }}
        />
      )}

      {rows.length === 0 ? (
        <p className="text-sm text-ink-dim">
          Nothing to arrange yet. Add an addon with catalogs, or make a list.
        </p>
      ) : (
        <ul className="space-y-2" aria-label="Home rows">
          {rows.map((row, index) => {
            const tvKey = tv.loadError ? null : tvCatalogKey(row);
            const pinIndex = tvKey ? pinned.indexOf(tvKey) : -1;
            return (
              <li
                key={row.key}
                {...rowProps(index)}
                className={`${rowBaseClass} ${dragOverIndex === index ? "[border-color:var(--accent)]" : "border-line"}`}
                style={row.hidden ? { opacity: 0.6 } : undefined}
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
                      <span className="block truncate text-sm font-medium text-ink">
                        {row.title}
                      </span>
                    )}
                    <span className="block truncate text-xs text-ink-mute">
                      {describeRow(row)}
                      {isRenamed(row) ? ` · Was “${row.defaultTitle}”` : ""}
                      {pinIndex >= 0 ? ` · Pinned ${pinIndex + 1} of ${pinned.length}` : ""}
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
                  <span className="ml-auto flex flex-wrap items-center gap-4">
                    {tvKey && row.source === "addon" && (
                      <label className="flex items-center gap-2 text-xs text-ink-dim">
                        <input
                          type="checkbox"
                          checked={hero.includes(tvKey)}
                          disabled={tv.saving}
                          onChange={() => toggleHero(tvKey)}
                          aria-label={`Use ${row.title} in the hero`}
                        />
                        Use in hero
                      </label>
                    )}
                    {tvKey && (
                      <label className="flex items-center gap-2 text-xs text-ink-dim">
                        Pin to top
                        <input
                          type="checkbox"
                          role="switch"
                          className="switch-control"
                          checked={pinIndex >= 0}
                          disabled={tv.saving}
                          onChange={() => togglePinned(tvKey)}
                          aria-label={`Pin ${row.title} to the top`}
                        />
                      </label>
                    )}
                    <label className="flex items-center gap-2 text-xs text-ink-dim">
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
                  </span>
                </div>
              </li>
            );
          })}
        </ul>
      )}

      <UnsavedChangesGuard when={anyDirty || renameDraftChanged} />
      <div className="flex flex-wrap items-center gap-2">
        <button type="button" onClick={() => void saveAll()} disabled={anySaving || !anyDirty || assistantCreating} className="btn-primary disabled:opacity-50">
          {anySaving ? <DotSpinner size={16} /> : <Check size={16} />} Save layout
        </button>
        {anyDirty && (
          <button
            type="button"
            onClick={() => {
              if (dirty) reload();
              if (tv.dirty) tv.reload();
            }}
            disabled={anySaving}
            className="btn-secondary disabled:opacity-50"
          >
            <RotateCcw size={16} /> Discard changes
          </button>
        )}
        <span aria-live="polite" className="text-xs text-success">
          {(saved || tv.saved) && !anyDirty
            ? "Saved. The TV picks this up within a minute while this profile is open in Fetch."
            : ""}
        </span>
      </div>
      {profileId && <DeviceApplyStatus profileId={profileId} updatedAt={lastStoredAt} />}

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
      {tv.conflict && (
        <ConflictNotice
          subject="These TV settings were"
          labels={tv.conflict.labels}
          disabled={tv.saving}
          onResolve={(prefer) => void tv.resolveConflict(prefer)}
        />
      )}
      {tv.saveError && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {tv.saveError}
        </p>
      )}
    </div>
  );
}
