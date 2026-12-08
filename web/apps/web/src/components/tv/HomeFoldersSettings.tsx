import { userMessage } from "../../utils/userMessage";
import { useId, useMemo, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Check, ChevronRight, Eye, Pencil, FolderPlus, Plus, RotateCcw, Save, Trash2, X } from "lucide-react";
import {
  api,
  type CatalogList,
  type Collection,
  type CollectionFolder,
  type CollectionSource,
  type CollectionViewMode,
  type TmdbCollectionFilters,
  type TmdbSourceType,
} from "../../api";
import type { AddonManifestSummary, TmdbEntityKind } from "../../api/collections";
import { SegmentedControl } from "../SegmentedControl";
import { SelectField } from "../SelectField";
import { useToast } from "../../hooks/useToast";
import { useProfile } from "../../hooks/useProfile";
import {
  describeSource,
  idFromPaste,
  newCollection,
  newFolder,
  rememberAddonUrl,
  TMDB_NETWORKS,
  TMDB_SOURCE_LABELS,
} from "../../utils/collections";
import { ConflictNotice } from "./ConflictNotice";
import { mergeCollections } from "./merge";
import { useVersionedDocument } from "./useVersionedDocument";
import { ReorderControls, inputClass, inputStyle, labelClass, labelStyle, moveItem, rowClass, rowStyle, useDragReorder } from "./reorder";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";
import { DiscoverFilterEditor, type DiscoverRules, EntityPicker, Field, NO_FILTERS } from "../DiscoverFilterEditor";
import { SourcePreview } from "./SourcePreview";

const isDiscover = (source: CollectionSource) => source.provider === "tmdb" && (source.tmdbSourceType ?? "DISCOVER") === "DISCOVER";

/*
 * Home folders: custom rows on the TV's Home screen.
 *
 * This was the Collections page — a page of its own in the rail, with its own
 * word for a thing the TV and the desktop app have since renamed, and its own
 * form controls. It lives in Settings now, beside Home rows, so everything
 * about the TV's Home screen is in one place and "Collection" on the web means
 * one thing again (the built-in list).
 *
 * The vocabulary is the TV's: Home folders is the feature, a *folder row* is
 * one row on Home, and each row holds *folders* filled from sources. The API
 * and the stored document still say "collections", as the TV's storage does.
 *
 * Rebuilt on the shared controls (`reorder.tsx`'s inputs and drag handles,
 * `SegmentedControl`, `SelectField`, the switch), with search in place of
 * typed TMDB ids, drag to reorder, Undo on every delete, and a live preview
 * of each folder's first source.
 */

const VIEW_MODES: { value: CollectionViewMode; label: string }[] = [
  { value: "TABBED_GRID", label: "Tabs" },
  { value: "ROWS", label: "Rows" },
  { value: "FOLLOW_LAYOUT", label: "Like Home" },
];

const TILE_SHAPES: { value: NonNullable<CollectionFolder["tileShape"]>; label: string }[] = [
  { value: "POSTER", label: "Poster" },
  { value: "LANDSCAPE", label: "Wide" },
  { value: "SQUARE", label: "Square" },
];

type Provider = Exclude<CollectionSource["provider"], "local">;

const PROVIDERS: { value: Provider; label: string }[] = [
  { value: "fetch", label: "Your list" },
  { value: "tmdb", label: "TMDB" },
  { value: "trakt", label: "Trakt" },
  { value: "addon", label: "Addon" },
];

const MEDIA: { value: "MOVIE" | "TV"; label: string }[] = [
  { value: "MOVIE", label: "Films" },
  { value: "TV", label: "Shows" },
];

const ENTITY_KIND: Partial<Record<TmdbSourceType, TmdbEntityKind>> = {
  PERSON: "person",
  DIRECTOR: "person",
  COMPANY: "company",
  COLLECTION: "collection",
};

const iconButton = "rounded-lg p-1.5 hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus";

/** An absolute http(s) address with a host; `https://?` and the like are not. */
const isHttpUrl = (value: string) => {
  if (/\s/.test(value)) return false;
  try {
    const url = new URL(value);
    return (url.protocol === "http:" || url.protocol === "https:") && url.hostname !== "";
  } catch {
    return false;
  }
};

/**
 * One artwork address. What is typed stays in the field, but only an empty
 * field (saved as `null`, which clears a value set on the TV) or an http(s)
 * address reaches the document; anything else shows an error and leaves the
 * saved value as it was. Images get a thumbnail once the address loads.
 */
function ArtworkUrlField({
  label,
  value,
  onChange,
  preview = true,
}: {
  label: string;
  value: string | null | undefined;
  onChange: (value: string | null) => void;
  preview?: boolean;
}) {
  const saved = value ?? "";
  const [text, setText] = useState(saved);
  // Follow a change made elsewhere (Undo, Discard, a merge) without undoing the typing that made it.
  const [seen, setSeen] = useState(saved);
  if (saved !== seen) {
    setSeen(saved);
    setText(saved);
  }
  const [failed, setFailed] = useState<string | null>(null);
  const errorId = useId();
  const trimmed = text.trim();
  const invalid = trimmed !== "" && !isHttpUrl(trimmed);
  const showPreview = preview && saved !== "" && isHttpUrl(saved) && failed !== saved;

  return (
    <div className="min-w-0">
      <label className="block">
        <span className={labelClass} style={labelStyle}>{label}</span>
        <span className="flex items-center gap-2">
          <input
            type="url"
            inputMode="url"
            value={text}
            onChange={(e) => {
              const next = e.target.value;
              const nextTrimmed = next.trim();
              setText(next);
              if (nextTrimmed !== "" && !isHttpUrl(nextTrimmed)) return;
              const out = nextTrimmed || null;
              setSeen(out ?? "");
              onChange(out);
            }}
            placeholder="https://…"
            aria-invalid={invalid || undefined}
            aria-describedby={invalid ? errorId : undefined}
            className={inputClass}
            style={inputStyle}
          />
          {showPreview && (
            // onError is a load event, not a user interaction.
            // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions
            <img
              src={saved}
              alt=""
              loading="lazy"
              referrerPolicy="no-referrer"
              onError={() => setFailed(saved)}
              className="h-9 w-14 flex-none rounded-md object-cover"
              style={{ background: "var(--surface-strong)" }}
            />
          )}
        </span>
      </label>
      {invalid && (
        <p id={errorId} className="mt-1 text-xs text-danger">Use an address starting with http:// or https://.</p>
      )}
    </div>
  );
}

/** A row of posters standing in for a loading one, the same height. */
// ─── Adding a source ───

function SourceBuilder({
  lists,
  initial,
  onAdd,
  onCancel,
}: {
  lists: CatalogList[];
  /** A Discover source being edited: its filters fill the controls, and what they don't cover is kept. */
  initial?: CollectionSource | undefined;
  onAdd: (source: CollectionSource) => void;
  onCancel: () => void;
}) {
  const editing = initial !== undefined;
  const was: TmdbCollectionFilters = initial?.filters ?? NO_FILTERS;
  const [provider, setProvider] = useState<Provider>(editing ? "tmdb" : lists.length > 0 ? "fetch" : "tmdb");
  const [mediaType, setMediaType] = useState<"MOVIE" | "TV">(initial?.mediaType ?? "MOVIE");
  const [previewing, setPreviewing] = useState(false);

  // Your list
  const [listId, setListId] = useState(lists[0]?.id ?? "");
  const [listMedia, setListMedia] = useState<"" | "MOVIE" | "TV">("");

  // TMDB
  const [tmdbType, setTmdbType] = useState<TmdbSourceType>("DISCOVER");
  const [entity, setEntity] = useState<{ id: number; name: string } | null>(null);
  const [networkId, setNetworkId] = useState(String(TMDB_NETWORKS[0]!.id));
  const [pastedId, setPastedId] = useState("");
  const [rowTitle, setRowTitle] = useState(initial?.title ?? "");
  // Discover's sort and filters, from its editor (DiscoverFilterEditor). The
  // sort also applies to the person and studio sources, as it always has.
  const [discoverRules, setDiscoverRules] = useState<DiscoverRules>(() => ({
    sortBy: initial?.sortBy ?? "popularity.desc",
    filters: was,
  }));
  const sortBy = discoverRules.sortBy;

  // Trakt
  const [traktId, setTraktId] = useState("");

  // Addon
  const [manifestUrl, setManifestUrl] = useState("");
  const [manifest, setManifest] = useState<AddonManifestSummary | null>(null);
  const [catalogKey, setCatalogKey] = useState("");
  const [manifestError, setManifestError] = useState<string | null>(null);
  const [loadingManifest, setLoadingManifest] = useState(false);

  const source = useMemo((): CollectionSource | null => {
    switch (provider) {
      case "fetch": {
        const list = lists.find((l) => l.id === listId);
        if (!list) return null;
        return { provider: "fetch", listId: list.id, title: list.name, ...(listMedia ? { mediaType: listMedia } : {}) };
      }
      case "tmdb": {
        if (tmdbType === "DISCOVER") {
          const filters = discoverRules.filters;
          return { ...initial, provider: "tmdb", tmdbSourceType: "DISCOVER", title: rowTitle.trim() || "Discover", mediaType, sortBy, filters };
        }
        let picked: { id: number; name: string } | null;
        if (ENTITY_KIND[tmdbType]) picked = entity;
        else if (tmdbType === "NETWORK") {
          const network = TMDB_NETWORKS.find((n) => String(n.id) === networkId);
          const typed = networkId === "other" ? idFromPaste(pastedId) : null;
          picked = network ? { id: network.id, name: network.name } : typed ? { id: typed, name: `Network ${typed}` } : null;
        } else {
          const typed = idFromPaste(pastedId);
          picked = typed ? { id: typed, name: `${TMDB_SOURCE_LABELS[tmdbType]} ${typed}` } : null;
        }
        if (!picked) return null;
        return {
          provider: "tmdb",
          tmdbSourceType: tmdbType,
          tmdbId: picked.id,
          title: rowTitle.trim() || picked.name,
          mediaType: tmdbType === "COLLECTION" ? "MOVIE" : tmdbType === "NETWORK" ? "TV" : mediaType,
          sortBy: tmdbType === "LIST" || tmdbType === "COLLECTION" ? "original" : sortBy,
          filters: {},
        };
      }
      case "trakt": {
        const id = idFromPaste(traktId);
        if (!id) return null;
        return {
          provider: "trakt",
          traktListId: id,
          title: rowTitle.trim() || `Trakt list ${id}`,
          mediaType,
          sortBy: "rank",
          sortHow: "asc",
        };
      }
      case "addon": {
        const catalog = manifest?.catalogs.find((c) => `${c.type}/${c.id}` === catalogKey);
        if (!manifest || !catalog) return null;
        return {
          provider: "addon",
          addonId: manifest.id,
          addonUrl: manifest.transportUrl,
          type: catalog.type,
          catalogId: catalog.id,
          title: catalog.name,
        };
      }
    }
  }, [
    provider, lists, listId, listMedia, tmdbType, entity, networkId, pastedId, rowTitle, initial, discoverRules, sortBy,
    mediaType, traktId, manifest, catalogKey,
  ]);

  const loadManifest = async () => {
    setLoadingManifest(true);
    setManifestError(null);
    try {
      const { manifest: loaded } = await api.readAddonManifest(manifestUrl);
      if (loaded.catalogs.length === 0) throw new Error("This addon has no catalogs.");
      rememberAddonUrl(loaded.id, loaded.transportUrl);
      setManifest(loaded);
      setCatalogKey(`${loaded.catalogs[0]!.type}/${loaded.catalogs[0]!.id}`);
    } catch (err) {
      setManifest(null);
      setManifestError(userMessage(err, "Could not read that addon."));
    } finally {
      setLoadingManifest(false);
    }
  };

  const mediaPicker = <SegmentedControl label="Type" options={MEDIA} value={mediaType} onChange={setMediaType} className="max-w-[12rem]" />;
  const titleField = (
    <Field label="Row title">
      <input value={rowTitle} onChange={(e) => setRowTitle(e.target.value)} placeholder="Shown on the TV" className={inputClass} style={inputStyle} />
    </Field>
  );

  return (
    <div className="mt-3 space-y-3 rounded-xl border p-3" style={{ borderColor: "var(--border-strong)" }}>
      {/* An edited source stays a Discover source; a different kind is a new source. */}
      {!editing && (
        <SegmentedControl label="Source" options={PROVIDERS} value={provider} onChange={(next) => { setProvider(next); setPreviewing(false); }} />
      )}

      {provider === "fetch" && (
        lists.length === 0 ? (
          <p className="text-sm" style={{ color: "var(--text-mute)" }}>
            Make a list on the Lists page first — your watchlist and any list you made can become a folder on the TV.
          </p>
        ) : (
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label="List">
              <SelectField value={listId} onChange={(e) => setListId(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
                {lists.map((list) => (
                  <option key={list.id} value={list.id}>{list.name} ({list.itemCount})</option>
                ))}
              </SelectField>
            </Field>
            <Field label="Show">
              <SelectField value={listMedia} onChange={(e) => setListMedia(e.target.value as "" | "MOVIE" | "TV")} className={inputClass} style={inputStyle} chevronSize={16}>
                <option value="">Films and shows</option>
                <option value="MOVIE">Films only</option>
                <option value="TV">Shows only</option>
              </SelectField>
            </Field>
          </div>
        )
      )}

      {provider === "tmdb" && (
        <div className="space-y-3">
          <div className="flex flex-wrap items-end gap-3">
            {!editing && <Field label="From" className="min-w-[12rem] flex-1">
              <SelectField
                value={tmdbType}
                onChange={(e) => { setTmdbType(e.target.value as TmdbSourceType); setEntity(null); setPastedId(""); }}
                className={inputClass}
                style={inputStyle}
                chevronSize={16}
              >
                {(Object.keys(TMDB_SOURCE_LABELS) as TmdbSourceType[]).map((type) => (
                  <option key={type} value={type}>{TMDB_SOURCE_LABELS[type]}</option>
                ))}
              </SelectField>
            </Field>}
            {tmdbType !== "COLLECTION" && tmdbType !== "NETWORK" && tmdbType !== "LIST" && mediaPicker}
          </div>
          {tmdbType === "DISCOVER" ? (
            <>
              <DiscoverFilterEditor
                mediaType={mediaType}
                // Mounted again after another source type: from the draft, so a
                // network or genre set for the other media type is still there.
                initial={{ sortBy: discoverRules.sortBy, filters: discoverRules.draft ?? discoverRules.filters }}
                onChange={setDiscoverRules}
              />
              {titleField}
            </>
          ) : ENTITY_KIND[tmdbType] ? (
            <>
              <EntityPicker kind={ENTITY_KIND[tmdbType]!} value={entity} onPick={setEntity} />
              {titleField}
            </>
          ) : tmdbType === "NETWORK" ? (
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="Network">
                <SelectField value={networkId} onChange={(e) => setNetworkId(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
                  {TMDB_NETWORKS.map((network) => <option key={network.id} value={network.id}>{network.name}</option>)}
                  <option value="other">Another network…</option>
                </SelectField>
              </Field>
              {networkId === "other" && (
                <Field label="TMDB network id or link">
                  <input value={pastedId} onChange={(e) => setPastedId(e.target.value)} placeholder="e.g. 1024" className={inputClass} style={inputStyle} />
                </Field>
              )}
              {titleField}
            </div>
          ) : (
            <div className="grid gap-3 sm:grid-cols-2">
              <Field label="TMDB list link or id">
                <input value={pastedId} onChange={(e) => setPastedId(e.target.value)} placeholder="themoviedb.org/list/…" className={inputClass} style={inputStyle} />
              </Field>
              {titleField}
            </div>
          )}
        </div>
      )}

      {provider === "trakt" && (
        <div className="space-y-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label="Trakt list id">
              <input value={traktId} onChange={(e) => setTraktId(e.target.value)} inputMode="numeric" placeholder="The number in the list's API link" className={inputClass} style={inputStyle} />
            </Field>
            {titleField}
          </div>
          {mediaPicker}
        </div>
      )}

      {provider === "addon" && (
        <div className="space-y-3">
          <p className="text-xs" style={{ color: "var(--text-mute)" }}>
            The folder uses the addon installed on the TV when there is one, and loads straight from this address
            when there isn&apos;t.
          </p>
          <div className="flex gap-2">
            <input
              value={manifestUrl}
              onChange={(e) => setManifestUrl(e.target.value)}
              placeholder="https://…/manifest.json"
              aria-label="Addon manifest URL"
              className={inputClass}
              style={inputStyle}
            />
            <button type="button" onClick={() => void loadManifest()} disabled={!manifestUrl.trim() || loadingManifest} className="btn-secondary btn-sm flex-none">
              {loadingManifest ? <DotSpinner size={14} /> : null} Load
            </button>
          </div>
          {manifestError && <p role="alert" className="text-xs text-danger">{manifestError}</p>}
          {manifest && (
            <Field label={`Catalog from ${manifest.name}`}>
              <SelectField value={catalogKey} onChange={(e) => setCatalogKey(e.target.value)} className={inputClass} style={inputStyle} chevronSize={16}>
                {manifest.catalogs.map((c) => (
                  <option key={`${c.type}/${c.id}`} value={`${c.type}/${c.id}`}>{c.name} ({c.type})</option>
                ))}
              </SelectField>
            </Field>
          )}
        </div>
      )}

      {previewing && source && (
        <div className="rounded-lg p-2" style={{ background: "var(--surface)" }}>
          <SourcePreview source={source} />
        </div>
      )}

      <div className="flex flex-wrap gap-2">
        <button type="button" disabled={!source} onClick={() => source && onAdd(source)} className="btn-primary btn-sm">
          {editing ? <><Check size={14} /> Update source</> : <><Plus size={14} /> Add source</>}
        </button>
        <button type="button" disabled={!source} onClick={() => setPreviewing((on) => !on)} aria-pressed={previewing} className="btn-secondary btn-sm">
          <Eye size={14} /> Preview
        </button>
        <button type="button" onClick={onCancel} className="btn-secondary btn-sm">Cancel</button>
      </div>
    </div>
  );
}

// ─── Folders ───

function FolderEditor({
  folder,
  index,
  count,
  lists,
  dragProps,
  dropTarget,
  onChange,
  onMove,
  onRemove,
  onRemoveSource,
}: {
  folder: CollectionFolder;
  index: number;
  count: number;
  lists: CatalogList[];
  dragProps: ReturnType<ReturnType<typeof useDragReorder>["rowProps"]>;
  dropTarget: boolean;
  onChange: (folder: CollectionFolder) => void;
  onMove: (from: number, to: number) => void;
  onRemove: () => void;
  onRemoveSource: (sourceIndex: number) => void;
}) {
  const [adding, setAdding] = useState(false);
  // The Discover source open for editing, held by identity rather than by its
  // place: an Undo that puts a removed source back shifts the places, and the
  // edit must still land on the source that was opened (or close if it's gone).
  const [editing, setEditing] = useState<CollectionSource | null>(null);
  const [editCount, setEditCount] = useState(0);
  const sources = folder.sources ?? [];
  const editingIndex = editing === null ? -1 : sources.indexOf(editing);
  const editingSource = editingIndex === -1 ? undefined : sources[editingIndex];
  const label = folder.title || "Untitled folder";
  const firstPreviewable = sources.find((s) => s.provider !== "local");

  return (
    <li
      {...dragProps}
      className={`${rowClass} transition-[border-color] duration-fast`}
      style={{ ...rowStyle, ...(dropTarget ? { borderColor: "var(--accent)" } : {}) }}
    >
      <div className="flex flex-wrap items-end gap-2">
        <ReorderControls index={index} count={count} label={label} onMove={onMove} />
        <Field label="Icon" className="w-14">
          <input
            value={folder.coverEmoji ?? ""}
            onChange={(e) => onChange({ ...folder, coverEmoji: e.target.value.slice(0, 4) || null })}
            aria-label={`Emoji for ${label}`}
            className={`${inputClass} px-2 text-center`}
            style={inputStyle}
          />
        </Field>
        <Field label="Folder" className="min-w-[9rem] flex-1">
          <input value={folder.title} onChange={(e) => onChange({ ...folder, title: e.target.value })} aria-label="Folder title" className={inputClass} style={inputStyle} />
        </Field>
        <SegmentedControl
          label={`Tiles in ${label}`}
          options={TILE_SHAPES}
          value={folder.tileShape ?? "POSTER"}
          onChange={(tileShape) => onChange({ ...folder, tileShape })}
          className="max-w-[15rem]"
        />
        <button type="button" onClick={onRemove} aria-label={`Remove folder ${label}`} className={`${iconButton} hover:text-danger`} style={{ color: "var(--text-mute)" }}>
          <Trash2 size={15} />
        </button>
      </div>

      <details className="group mt-3">
        <summary
          className="inline-flex cursor-pointer list-none items-center gap-1.5 rounded text-sm font-medium focus:outline-none focus-visible:ring-2 focus-visible:ring-focus [@media(pointer:coarse)]:min-h-11 [&::-webkit-details-marker]:hidden"
          style={{ color: "var(--text-dim)" }}
        >
          <ChevronRight aria-hidden="true" size={14} className="transition-transform duration-fast group-open:rotate-90" />
          Artwork
        </summary>
        <div className="mt-2 grid gap-3 sm:grid-cols-2">
          <ArtworkUrlField label="Cover image" value={folder.coverImageUrl} onChange={(coverImageUrl) => onChange({ ...folder, coverImageUrl })} />
          <div className="space-y-1.5">
            <ArtworkUrlField label="Focus GIF" value={folder.focusGifUrl} onChange={(focusGifUrl) => onChange({ ...folder, focusGifUrl })} />
            <label className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
              <input
                type="checkbox"
                role="switch"
                className="switch-control"
                checked={folder.focusGifEnabled ?? true}
                onChange={(e) => onChange({ ...folder, focusGifEnabled: e.target.checked })}
              />
              Play the GIF on focus
            </label>
          </div>
          <ArtworkUrlField label="Hero backdrop" value={folder.heroBackdropUrl} onChange={(heroBackdropUrl) => onChange({ ...folder, heroBackdropUrl })} />
          <ArtworkUrlField label="Hero video" value={folder.heroVideoUrl} preview={false} onChange={(heroVideoUrl) => onChange({ ...folder, heroVideoUrl })} />
          <ArtworkUrlField label="Title logo" value={folder.titleLogoUrl} onChange={(titleLogoUrl) => onChange({ ...folder, titleLogoUrl })} />
          <label className="flex items-center gap-2 self-end text-sm sm:pb-2" style={{ color: "var(--text)" }}>
            <input
              type="checkbox"
              role="switch"
              className="switch-control"
              checked={folder.hideTitle ?? false}
              onChange={(e) => onChange({ ...folder, hideTitle: e.target.checked })}
            />
            Hide title
          </label>
        </div>
      </details>

      <ul className="mt-3 space-y-1.5" aria-label={`Sources in ${label}`}>
        {sources.length === 0 && (
          <li className="text-xs" style={{ color: "var(--text-mute)" }}>No sources yet — this folder will be empty on the TV.</li>
        )}
        {sources.map((source, sourceIndex) => (
          <li key={sourceIndex} className="flex items-center gap-2 rounded-lg px-2.5 py-1.5" style={{ background: "var(--surface)" }}>
            <span className="min-w-0 flex-1 truncate text-sm" style={{ color: "var(--text)" }}>{describeSource(source)}</span>
            {isDiscover(source) && (
              <button
                type="button"
                onClick={() => { setAdding(false); setEditing(source); setEditCount((n) => n + 1); }}
                aria-label={`Edit ${describeSource(source)}`}
                aria-expanded={editingIndex === sourceIndex}
                className={`${iconButton} p-1`}
                style={{ color: "var(--text-mute)" }}
              >
                <Pencil size={14} />
              </button>
            )}
            <button
              type="button"
              onClick={() => { if (source === editing) setEditing(null); onRemoveSource(sourceIndex); }}
              aria-label={`Remove ${describeSource(source)}`}
              className={`${iconButton} p-1 hover:text-danger`}
              style={{ color: "var(--text-mute)" }}
            >
              <X size={14} />
            </button>
          </li>
        ))}
      </ul>

      {/* The live preview: what the folder's first source fills it with, at
          the folder's tile shape's scale, so a change is checked as it is made
          rather than after a save and a trip to the TV. */}
      {firstPreviewable && (
        <div className="mt-3">
          <SourcePreview key={JSON.stringify(firstPreviewable)} source={firstPreviewable} compact />
        </div>
      )}

      {editingSource ? (
        <SourceBuilder
          // A fresh form for each opening, even of the same source.
          key={editCount}
          lists={lists}
          initial={editingSource}
          onCancel={() => setEditing(null)}
          onAdd={(source) => {
            onChange({ ...folder, sources: sources.map((s) => (s === editingSource ? source : s)) });
            setEditing(null);
          }}
        />
      ) : adding ? (
        <SourceBuilder
          lists={lists}
          onCancel={() => setAdding(false)}
          onAdd={(source) => {
            onChange({ ...folder, sources: [...sources, source] });
            setAdding(false);
          }}
        />
      ) : (
        <button type="button" onClick={() => setAdding(true)} className="btn-secondary btn-sm mt-3">
          <Plus size={14} /> Add source
        </button>
      )}
    </li>
  );
}

// ─── A folder row ───

function FolderRowEditor({
  collection,
  lists,
  onChange,
  onRemove,
}: {
  collection: Collection;
  lists: CatalogList[];
  onChange: (collection: Collection) => void;
  onRemove: () => void;
}) {
  const { showToast } = useToast();
  // Read by the Undo handlers, which run after this render's `collection` is stale.
  const latest = useRef(collection);
  latest.current = collection;
  const setFolders = (folders: CollectionFolder[]) => onChange({ ...latest.current, folders });
  const moveFolder = (from: number, to: number) => setFolders(moveItem(latest.current.folders, from, to));
  const { rowProps, dragOverIndex } = useDragReorder(moveFolder);

  const removeFolder = (folder: CollectionFolder, index: number) => {
    setFolders(collection.folders.filter((f) => f.id !== folder.id));
    showToast(`Removed ${folder.title || "folder"}`, "info", {
      action: {
        label: "Undo",
        onAction: () => {
          const folders = [...latest.current.folders];
          folders.splice(Math.min(index, folders.length), 0, folder);
          setFolders(folders);
        },
      },
    });
  };

  const removeSource = (folder: CollectionFolder, sourceIndex: number) => {
    const sources = folder.sources ?? [];
    const source = sources[sourceIndex];
    if (!source) return;
    const without = (f: CollectionFolder): CollectionFolder => ({ ...f, sources: (f.sources ?? []).filter((_, i) => i !== sourceIndex) });
    setFolders(collection.folders.map((f) => (f.id === folder.id ? without(f) : f)));
    showToast(`Removed ${source.title ?? "source"}`, "info", {
      action: {
        label: "Undo",
        onAction: () => {
          setFolders(latest.current.folders.map((f) => {
            if (f.id !== folder.id) return f;
            const next = [...(f.sources ?? [])];
            next.splice(Math.min(sourceIndex, next.length), 0, source);
            return { ...f, sources: next };
          }));
        },
      },
    });
  };

  return (
    <section className="space-y-4" aria-label={`Editing ${collection.title || "folder row"}`}>
      <div className="flex flex-wrap items-end gap-3">
        <Field label="Folder row" className="min-w-[12rem] flex-1">
          <input value={collection.title} onChange={(e) => onChange({ ...collection, title: e.target.value })} aria-label="Folder row title" className={inputClass} style={inputStyle} />
        </Field>
        <button type="button" onClick={onRemove} className="btn-secondary btn-sm">
          <Trash2 size={14} /> Delete row
        </button>
      </div>
      <div className="flex flex-wrap items-center gap-x-6 gap-y-3">
        <div>
          <span className={labelClass} style={labelStyle}>On the TV</span>
          <SegmentedControl
            label="Layout on the TV"
            options={VIEW_MODES}
            value={collection.viewMode ?? "TABBED_GRID"}
            onChange={(viewMode) => onChange({ ...collection, viewMode })}
            className="max-w-[18rem]"
          />
        </div>
        <label className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
          <input
            type="checkbox"
            role="switch"
            className="switch-control"
            checked={collection.pinToTop ?? false}
            onChange={(e) => onChange({ ...collection, pinToTop: e.target.checked })}
          />
          Pin to the top of Home
        </label>
        <label className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
          <input
            type="checkbox"
            role="switch"
            className="switch-control"
            checked={collection.showAllTab ?? true}
            onChange={(e) => onChange({ ...collection, showAllTab: e.target.checked })}
          />
          Show an &ldquo;All&rdquo; tab
        </label>
      </div>
      <div className="max-w-xl">
        <ArtworkUrlField
          label="Backdrop image URL"
          value={collection.backdropImageUrl}
          onChange={(backdropImageUrl) => onChange({ ...collection, backdropImageUrl })}
        />
      </div>

      <ol className="space-y-3" aria-label="Folders">
        {collection.folders.map((folder, index) => (
          <FolderEditor
            key={folder.id}
            folder={folder}
            index={index}
            count={collection.folders.length}
            lists={lists}
            dragProps={rowProps(index)}
            dropTarget={dragOverIndex === index}
            onChange={(next) => setFolders(latest.current.folders.map((f) => (f.id === folder.id ? next : f)))}
            onMove={moveFolder}
            onRemove={() => removeFolder(folder, index)}
            onRemoveSource={(sourceIndex) => removeSource(folder, sourceIndex)}
          />
        ))}
      </ol>
      <button type="button" onClick={() => setFolders([...collection.folders, newFolder()])} className="btn-secondary btn-sm">
        <FolderPlus size={14} /> Add folder
      </button>
    </section>
  );
}

// ─── The section ───

/**
 * Home folders for the active profile: its folder rows, each a set of folders
 * filled from sources. Saved as one document per profile, the way the TV saves
 * them, and picked up by paired TVs on their next sync.
 */
export function HomeFoldersSettings() {
  const { profile } = useProfile();
  const profileId = profile?.id ?? null;
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [lists, setLists] = useState<CatalogList[]>([]);
  const { showToast } = useToast();
  const {
    doc: draft,
    loading,
    loadError,
    saving,
    saveError,
    dirty,
    conflict,
    change: setDraft,
    save,
    reload,
    discard,
    resolveConflict,
    loadedAt,
  } = useVersionedDocument<Collection[]>({
    // Per profile: switching profile is switching whose Home this is.
    resetKey: profileId,
    initial: [],
    load: async () => {
      const [doc, { lists: fetched }] = await Promise.all([api.getCollections(), api.getLists()]);
      // The watchlist, then the lists you made (#1013): the TV reads either
      // one as a folder. The collection is no TV row, so it isn't offered.
      setLists([
        ...fetched.filter((list) => list.kind === "watchlist"),
        ...fetched.filter((list) => list.kind === "custom"),
      ]);
      return { doc: doc.collections, version: doc.version };
    },
    save: async (collections, version) => {
      const doc = await api.saveCollections(collections, version);
      return { doc: doc.collections, version: doc.version };
    },
    merge: mergeCollections,
    loadErrorMessage: "Could not load Home folders.",
    saveErrorMessage: "Could not save Home folders.",
    onSaved: () => showToast("Home folders saved"),
  });
  // The open row, or the first one when it has gone (a discard, a reload, a merge).
  const selected = draft.find((c) => c.id === selectedId) ?? draft[0] ?? null;
  const moveRow = (from: number, to: number) => setDraft((d) => moveItem(d, from, to));
  const { rowProps, dragOverIndex } = useDragReorder(moveRow);

  const addRow = () => {
    const created = newCollection();
    setDraft((d) => [...d, created]);
    setSelectedId(created.id);
  };

  const removeRow = (row: Collection) => {
    const index = draft.findIndex((c) => c.id === row.id);
    setDraft((d) => d.filter((c) => c.id !== row.id));
    setSelectedId(draft.find((c) => c.id !== row.id)?.id ?? null);
    showToast(`Deleted ${row.title || "folder row"}`, "info", {
      action: {
        label: "Undo",
        onAction: () => {
          setDraft((current) => {
            const next = [...current];
            next.splice(Math.min(index, next.length), 0, row);
            return next;
          });
          setSelectedId(row.id);
        },
      },
    });
  };

  if (loadError) {
    return (
      <div role="alert" className="flex flex-wrap items-center gap-2 text-sm text-danger">
        <AlertCircle size={16} /> {loadError}
        <button type="button" onClick={reload} className="btn-secondary btn-sm">Try again</button>
      </div>
    );
  }

  if (loading) {
    return (
      <div aria-busy="true" aria-label="Loading Home folders" className="space-y-3">
        <div className="skeleton h-9 w-1/2 rounded-xl" />
        <div className="skeleton h-28 rounded-xl" />
        <div className="skeleton h-28 rounded-xl" />
      </div>
    );
  }

  return (
    <div className="space-y-4">
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        Rows of folders on the TV&apos;s Home screen. Each folder opens a page filled from your lists, TMDB, Trakt or
        an addon. Paired TVs pick changes up on their next sync.
      </p>

      {conflict && (
        <ConflictNotice
          subject="These Home folders were"
          labels={conflict.labels}
          disabled={saving}
          onResolve={(prefer) => void resolveConflict(prefer)}
        />
      )}
      {saveError && <p role="alert" className="flex items-center gap-1.5 text-sm text-danger"><AlertCircle size={14} /> {saveError}</p>}

      <div className="space-y-4">
        <ol aria-label="Folder rows" className="space-y-1.5">
          {draft.map((row, index) => {
            const current = row.id === selected?.id;
            const label = row.title || "Untitled folder row";
            return (
              <li
                key={row.id}
                {...rowProps(index)}
                className="flex items-center gap-1 rounded-xl border pr-2 transition-[border-color,background-color] duration-fast"
                style={{
                  borderColor: dragOverIndex === index ? "var(--accent)" : current ? "rgb(var(--accent-rgb) / 0.4)" : "var(--border)",
                  background: current ? "rgb(var(--accent-rgb) / 0.08)" : "var(--bg-1)",
                }}
              >
                <button
                  type="button"
                  onClick={() => setSelectedId(row.id)}
                  aria-current={current ? "true" : undefined}
                  className="min-w-0 flex-1 rounded-xl px-3 py-2.5 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                >
                  <span className={`block truncate text-sm font-semibold ${current ? "text-accent-text" : ""}`} style={current ? undefined : { color: "var(--text)" }}>
                    {label}
                  </span>
                  <span className="meta-row" style={{ color: "var(--text-mute)" }}>
                    {row.folders.length} {row.folders.length === 1 ? "folder" : "folders"}
                    {row.pinToTop ? " · pinned" : ""}
                  </span>
                </button>
                <ReorderControls index={index} count={draft.length} label={label} onMove={moveRow} />
              </li>
            );
          })}
        </ol>
        <button type="button" onClick={addRow} className="btn-secondary btn-sm">
          <Plus size={14} /> New folder row
        </button>

        {selected ? (
          <div className="border-t pt-4" style={{ borderColor: "var(--border)" }}>
            {/* Keyed on loadedAt too: a Discard or reload starts the editor again
                from the document, so text an artwork field held back (an invalid
                address) and an open source form don't outlive the edits they belonged to. */}
            <FolderRowEditor
              key={`${selected.id}:${loadedAt}`}
              collection={selected}
              lists={lists}
              onChange={(next) => setDraft((d) => d.map((c) => (c.id === next.id ? next : c)))}
              onRemove={() => removeRow(selected)}
            />
          </div>
        ) : (
          <div className={rowClass} style={rowStyle}>
            <p className="text-sm font-semibold" style={{ color: "var(--text)" }}>No folder rows yet</p>
            <p className="mt-1 text-sm" style={{ color: "var(--text-dim)" }}>
              Start one, add a folder, and fill it from a list you made here, a TMDB search, a Trakt list or an addon
              catalog.
            </p>
          </div>
        )}
      </div>

      <UnsavedChangesGuard when={dirty} />
      {/* Sticky so the decision is always in reach of the edit that made it. */}
      <div
        className="sticky bottom-[calc(5rem+env(safe-area-inset-bottom))] z-10 flex flex-wrap items-center justify-end gap-2 rounded-xl border px-3 py-2 sm:bottom-3"
        style={{ borderColor: "var(--border)", background: "var(--bg-1)", boxShadow: dirty ? "var(--elevation-2)" : undefined }}
      >
        <span className="mr-auto text-xs" role="status" style={{ color: "var(--text-mute)" }}>
          {dirty ? "Unsaved changes" : "Saved"}
        </span>
        <button type="button" onClick={discard} disabled={!dirty || saving} className="btn-secondary btn-sm">
          <RotateCcw size={14} /> Discard
        </button>
        <button type="button" onClick={() => void save()} disabled={!dirty || saving} className="btn-primary btn-sm">
          {saving ? <DotSpinner size={14} /> : <Save size={14} />} Save
        </button>
      </div>
    </div>
  );
}
