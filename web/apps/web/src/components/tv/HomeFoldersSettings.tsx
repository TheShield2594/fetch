import { userMessage } from "../../utils/userMessage";
import { useEffect, useId, useMemo, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import {
  AlertCircle,
  ArrowLeft,
  ArrowRight,
  Check,
  ChevronRight,
  Baby,
  CircleHelp,
  Eye,
  FileUp,
  FolderPlus,
  Pencil,
  Plus,
  RotateCcw,
  Save,
  Settings2,
  Share2,
  Trash2,
  X,
} from "lucide-react";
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
import type { Profile } from "../../api";
import { isKidsProfile, readableHere } from "../../utils/setupShare";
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
import { announce, ReorderControls, inputClass, inputStyle, labelClass, labelStyle, moveItem, useDragReorder } from "./reorder";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";
import { DiscoverFilterEditor, type DiscoverRules, EntityPicker, Field, NO_FILTERS } from "../DiscoverFilterEditor";
import { SourcePreview } from "./SourcePreview";
import { homeFoldersApi } from "../../api/homeFolders";
import { ImportPanel, SharePanel } from "./HomeFoldersTransfer";
import { type BoardSpot, moveFolder, TILE_ASPECT } from "../../utils/homeFolderBoard";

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
 * The page draws the rows the way the TV does: each row a strip of its folder
 * tiles, in their shapes and covers. Tiles drag within a row and between rows
 * (Alt and the arrows from the keyboard, or the inspector's "In row" and arrows
 * by touch); rows reorder with `reorder.tsx`'s grip. Choosing a tile or a row's
 * settings opens its editor under that row, so the edit stays beside what it
 * changes. Import and Share (HomeFoldersTransfer.tsx) read and write the TV's
 * export format, which Nuvio's collections use too.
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

// ─── What Home folders are ───

const INTRO_KEY = "fetch:home-folders-intro-hidden";

/**
 * A picture of the TV's Home with a folder row on it, and the three sentences
 * that say what one is. Shown until hidden, and always while there are no rows.
 */
function HomeFoldersIntro({ hidable, onHide }: { hidable: boolean; onHide: () => void }) {
  const tile = (label: string, focused = false) => (
    <span
      className="flex h-9 w-16 flex-none items-center justify-center rounded-md text-[10px] font-semibold"
      style={{
        background: focused ? "rgb(var(--accent-rgb) / 0.22)" : "var(--surface-strong)",
        color: focused ? "var(--accent-text)" : "var(--text-dim)",
        boxShadow: focused ? "0 0 0 2px rgb(var(--accent-rgb) / 0.7)" : undefined,
      }}
    >
      {label}
    </span>
  );
  const poster = (key: number) => <span key={key} className="h-9 w-6 flex-none rounded-[3px]" style={{ background: "var(--surface-strong)" }} />;

  return (
    <div className="grid gap-5 rounded-xl border p-4 sm:grid-cols-[minmax(0,1fr)_15rem] sm:items-center" style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}>
      <div className="min-w-0 space-y-2">
        <h2 className="text-base font-semibold" style={{ color: "var(--text)" }}>Rows of tiles on your TV&apos;s Home</h2>
        <p className="max-w-[62ch] text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
          A folder row sits on Home beside Continue Watching. A row called <em>Studios</em> might hold tiles for Marvel,
          Pixar and A24, and each tile opens a page of titles filled from TMDB, a Trakt list, an addon catalog or one of
          your lists. Nuvio calls these collections, and its exports import here.
        </p>
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          Drag tiles to reorder them or move them between rows. Paired TVs pick up saved changes on their next sync.
        </p>
        {hidable && (
          <button type="button" onClick={onHide} className="text-xs font-medium text-accent-text underline-offset-2 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-focus">
            Hide this
          </button>
        )}
      </div>
      {/* The TV's Home, drawn small: a row of posters, then a folder row with one tile focused. */}
      <div aria-hidden="true" className="hidden space-y-2.5 rounded-lg p-3 sm:block" style={{ background: "var(--bg-0)", border: "1px solid var(--border)" }}>
        <span className="block text-[9px] font-semibold" style={{ color: "var(--text-mute)" }}>Continue Watching</span>
        <span className="flex gap-1.5 overflow-hidden">{[0, 1, 2, 3, 4, 5, 6].map(poster)}</span>
        <span className="block text-[9px] font-semibold" style={{ color: "var(--accent-text)" }}>Studios</span>
        <span className="flex gap-1.5 overflow-hidden p-0.5">
          {tile("Marvel", true)}
          {tile("Pixar")}
          {tile("A24")}
        </span>
      </div>
    </div>
  );
}

// ─── A folder tile ───

const TILE_HEIGHT = "h-24 sm:h-28";

/** What a tile shows when it has no cover: its emoji, else its title's first letter. */
function TileFace({ folder }: { folder: CollectionFolder }) {
  const [failed, setFailed] = useState<string | null>(null);
  const cover = folder.coverImageUrl && failed !== folder.coverImageUrl ? folder.coverImageUrl : null;
  if (cover) {
    return (
      // onError is a load event, not a user interaction.
      // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions
      <img src={cover} alt="" loading="lazy" referrerPolicy="no-referrer" draggable={false} onError={() => setFailed(cover)} className="h-full w-full object-cover" />
    );
  }
  const glyph = folder.coverEmoji?.trim() || (folder.title.trim()[0] ?? "?").toUpperCase();
  return (
    <span className="flex h-full w-full items-center justify-center text-2xl font-semibold" style={{ color: "var(--text-dim)" }}>
      {glyph}
    </span>
  );
}

function FolderTile({
  folder,
  rowTitle,
  selected,
  dropBefore,
  dragging,
  onSelect,
  onDragStart,
  onDragOver,
  onDrop,
  onDragEnd,
  onKeyMove,
}: {
  folder: CollectionFolder;
  rowTitle: string;
  selected: boolean;
  dropBefore: boolean;
  dragging: boolean;
  onSelect: () => void;
  onDragStart: (event: React.DragEvent) => void;
  onDragOver: (event: React.DragEvent) => void;
  onDrop: (event: React.DragEvent) => void;
  onDragEnd: () => void;
  onKeyMove: (direction: "left" | "right" | "up" | "down") => void;
}) {
  const shape = folder.tileShape ?? "POSTER";
  const sources = folder.sources?.length ?? 0;
  const label = folder.title || "Untitled folder";
  return (
    // A drop target for a dragged tile; the tile's own button is what takes focus and clicks.
    // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions
    <li className="relative flex-none" onDragOver={onDragOver} onDrop={onDrop}>
      {dropBefore && <span aria-hidden="true" className="absolute -left-[7px] top-0 z-10 h-24 w-[3px] rounded-full sm:h-28" style={{ background: "var(--accent)" }} />}
      <button
        type="button"
        draggable
        onDragStart={onDragStart}
        onDragEnd={onDragEnd}
        onClick={onSelect}
        onKeyDown={(event) => {
          if (!event.altKey) return;
          const direction = ({ ArrowLeft: "left", ArrowRight: "right", ArrowUp: "up", ArrowDown: "down" } as const)[event.key as "ArrowLeft"];
          if (!direction) return;
          event.preventDefault();
          onKeyMove(direction);
        }}
        aria-pressed={selected}
        aria-label={`${label}, in ${rowTitle}. ${sources === 0 ? "No sources." : `${sources} ${sources === 1 ? "source" : "sources"}.`} Alt and the arrow keys move it.`}
        className="group block cursor-grab text-left focus:outline-none active:cursor-grabbing"
        style={{ opacity: dragging ? 0.4 : 1 }}
      >
        <span
          className={`${TILE_HEIGHT} block overflow-hidden rounded-lg transition-[box-shadow,transform] duration-fast group-hover:-translate-y-0.5 group-focus-visible:ring-2 group-focus-visible:ring-focus`}
          style={{
            aspectRatio: TILE_ASPECT[shape],
            background: "var(--surface-strong)",
            boxShadow: selected ? "0 0 0 2px var(--accent), 0 6px 16px rgba(0,0,0,0.18)" : "0 1px 2px rgba(0,0,0,0.12)",
          }}
        >
          <TileFace folder={folder} />
        </span>
        <span className="mt-1.5 block max-w-[11rem] truncate text-xs font-medium" style={{ color: folder.hideTitle ? "var(--text-mute)" : "var(--text)" }}>
          {label}
        </span>
        <span className={`block text-[11px] ${sources === 0 ? "text-danger" : ""}`} style={sources === 0 ? undefined : { color: "var(--text-mute)" }}>
          {sources === 0 ? "No sources" : `${sources} ${sources === 1 ? "source" : "sources"}`}
          {folder.hideTitle ? " · title hidden" : ""}
        </span>
      </button>
    </li>
  );
}

// ─── The folder inspector ───

function FolderEditor({
  folder,
  rowId,
  rows,
  index,
  lists,
  onChange,
  onMove,
  onRemove,
  onRemoveSource,
  onClose,
}: {
  folder: CollectionFolder;
  rowId: string;
  rows: Collection[];
  index: number;
  lists: CatalogList[];
  onChange: (folder: CollectionFolder) => void;
  onMove: (to: BoardSpot) => void;
  onRemove: () => void;
  onRemoveSource: (sourceIndex: number) => void;
  onClose: () => void;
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
  const row = rows.find((r) => r.id === rowId);
  const count = row?.folders.length ?? 0;

  return (
    <div className="space-y-4 rounded-xl border p-4" style={{ borderColor: "var(--border-strong)", background: "var(--bg-0)" }} aria-label={`Editing folder ${label}`} role="group">
      <div className="flex flex-wrap items-end gap-2">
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
        <button type="button" onClick={onClose} aria-label="Close folder" className={iconButton} style={{ color: "var(--text-mute)" }}>
          <X size={16} />
        </button>
      </div>

      {/* Moving without dragging: for a finger, a keyboard, or a row far down the page. */}
      <div className="flex flex-wrap items-end gap-2">
        <Field label="In row" className="min-w-[10rem]">
          <SelectField
            value={rowId}
            onChange={(e) => {
              const target = rows.find((r) => r.id === e.target.value);
              if (target) onMove({ rowId: target.id, index: target.folders.length });
            }}
            className={inputClass}
            style={inputStyle}
            chevronSize={16}
          >
            {rows.map((r) => <option key={r.id} value={r.id}>{r.title || "Untitled folder row"}</option>)}
          </SelectField>
        </Field>
        <span className="flex items-center gap-1 pb-1">
          <button type="button" className="btn-secondary btn-sm" disabled={index === 0} onClick={() => onMove({ rowId, index: index - 1 })} aria-label={`Move ${label} left`}>
            <ArrowLeft size={14} />
          </button>
          <span className="w-14 text-center text-xs tabular-nums" style={{ color: "var(--text-mute)" }}>{index + 1} of {count}</span>
          <button type="button" className="btn-secondary btn-sm" disabled={index >= count - 1} onClick={() => onMove({ rowId, index: index + 2 })} aria-label={`Move ${label} right`}>
            <ArrowRight size={14} />
          </button>
        </span>
        <button type="button" onClick={onRemove} aria-label={`Remove folder ${label}`} className="btn-secondary btn-sm ml-auto hover:text-danger">
          <Trash2 size={14} /> Remove folder
        </button>
      </div>

      <div>
        <h3 className={labelClass} style={labelStyle}>Filled from</h3>
        <ul className="space-y-1.5" aria-label={`Sources in ${label}`}>
          {sources.length === 0 && (
            <li className="text-xs" style={{ color: "var(--text-mute)" }}>No sources yet. The folder is empty on the TV until it has one.</li>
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
          <button type="button" onClick={() => setAdding(true)} className="btn-secondary btn-sm mt-2">
            <Plus size={14} /> Add source
          </button>
        )}
      </div>

      {/* What the folder's first source fills it with, so a change is checked
          as it is made rather than after a save and a trip to the TV. */}
      {firstPreviewable && <SourcePreview key={JSON.stringify(firstPreviewable)} source={firstPreviewable} compact />}

      <details className="group">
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
    </div>
  );
}

// ─── A row's own settings ───

function RowSettings({
  collection,
  onChange,
  onRemove,
  onClose,
}: {
  collection: Collection;
  onChange: (collection: Collection) => void;
  onRemove: () => void;
  onClose: () => void;
}) {
  return (
    <div className="space-y-4 rounded-xl border p-4" style={{ borderColor: "var(--border-strong)", background: "var(--bg-0)" }} role="group" aria-label={`Settings for ${collection.title || "folder row"}`}>
      <div className="flex flex-wrap items-end gap-3">
        <Field label="Row name, as the TV shows it" className="min-w-[12rem] flex-1">
          <input value={collection.title} onChange={(e) => onChange({ ...collection, title: e.target.value })} aria-label="Folder row title" className={inputClass} style={inputStyle} />
        </Field>
        <button type="button" onClick={onClose} aria-label="Close row settings" className={iconButton} style={{ color: "var(--text-mute)" }}>
          <X size={16} />
        </button>
      </div>
      <div className="flex flex-wrap items-center gap-x-6 gap-y-3">
        <div>
          <span className={labelClass} style={labelStyle}>A folder opens as</span>
          <SegmentedControl
            label="Layout on the TV"
            options={VIEW_MODES}
            value={collection.viewMode ?? "TABBED_GRID"}
            onChange={(viewMode) => onChange({ ...collection, viewMode })}
            className="max-w-[18rem]"
          />
        </div>
        <label className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
          <input type="checkbox" role="switch" className="switch-control" checked={collection.pinToTop ?? false} onChange={(e) => onChange({ ...collection, pinToTop: e.target.checked })} />
          Pin to the top of Home
        </label>
        <label className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
          <input type="checkbox" role="switch" className="switch-control" checked={collection.showAllTab ?? true} onChange={(e) => onChange({ ...collection, showAllTab: e.target.checked })} />
          Show an &ldquo;All&rdquo; tab
        </label>
      </div>
      <div className="max-w-xl">
        <ArtworkUrlField label="Backdrop image" value={collection.backdropImageUrl} onChange={(backdropImageUrl) => onChange({ ...collection, backdropImageUrl })} />
      </div>
      <button type="button" onClick={onRemove} className="btn-secondary btn-sm hover:text-danger">
        <Trash2 size={14} /> Delete row
      </button>
    </div>
  );
}

// ─── The section ───

type Open = { kind: "folder"; rowId: string; folderId: string } | { kind: "row"; rowId: string } | null;

const VIEW_MODE_LABEL: Record<CollectionViewMode, string> = { TABBED_GRID: "tabs", ROWS: "rows", FOLLOW_LAYOUT: "like Home" };

/**
 * Whose Home folders are open: this profile's, or one of the account's kids
 * profiles. Held while there are unsaved edits, so switching can't drop them.
 */
function ProfilePicker({
  you,
  kids,
  value,
  locked,
  onChange,
}: {
  you: string | null;
  kids: Profile[];
  value: string;
  locked: boolean;
  onChange: (profileId: string) => void;
}) {
  const id = useId();
  const hintId = useId();
  const lead = (
    <span className="font-semibold" style={{ color: "var(--text-dim)" }}>
      Applies to:{" "}
    </span>
  );
  if (kids.length === 0) {
    return (
      <p className="-mt-3 text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
        {lead}
        {you ? `This profile (${you})` : "This profile"}
      </p>
    );
  }
  return (
    <div className="-mt-3 flex flex-wrap items-center gap-x-2 gap-y-1 text-xs">
      <label htmlFor={id}>{lead}</label>
      <SelectField
        id={id}
        value={value}
        disabled={locked}
        aria-describedby={locked ? hintId : undefined}
        onChange={(event) => onChange(event.target.value)}
        className="w-full rounded-lg py-1.5 pl-3 pr-8 text-sm"
        wrapperClassName="w-56 max-w-full"
        chevronSize={14}
      >
        <option value="">{you ? `This profile (${you})` : "This profile"}</option>
        {kids.map((kid) => (
          <option key={kid.id} value={kid.id} disabled={!readableHere(kid)}>
            {readableHere(kid) ? `${kid.name} (kids profile)` : `${kid.name} (kids profile, has a PIN)`}
          </option>
        ))}
      </SelectField>
      {locked && (
        <span id={hintId} style={{ color: "var(--text-mute)" }}>
          Save or discard your changes to switch.
        </span>
      )}
    </div>
  );
}

/**
 * Home folders for the active profile: its folder rows, each a set of folders
 * filled from sources, laid out as the TV shows them. Saved as one document per
 * profile, the way the TV saves them, and picked up by paired TVs on their next
 * sync.
 */
export function HomeFoldersSettings() {
  const { profile } = useProfile();
  const profileId = profile?.id ?? null;
  // Whose folders are open: this profile's, or a kids profile's, which can't
  // open this page itself (KidsGate) but whose Home a grown-up sets up here.
  const [kidsProfiles, setKidsProfiles] = useState<Profile[]>([]);
  const [chosenId, setChosenId] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    api.getProfiles().then(
      ({ profiles }) => {
        if (live) setKidsProfiles(profiles.filter((p) => isKidsProfile(p) && p.id !== profileId));
      },
      () => {
        /* No picker: this profile's folders are still here. */
      }
    );
    return () => {
      live = false;
    };
  }, [profileId]);
  const forKid = kidsProfiles.find((p) => p.id === chosenId && readableHere(p)) ?? null;
  const [open, setOpen] = useState<Open>(null);
  const [panel, setPanel] = useState<"import" | "share" | null>(null);
  const [lists, setLists] = useState<CatalogList[]>([]);
  const [introHidden, setIntroHidden] = useState(() => {
    try {
      return localStorage.getItem(INTRO_KEY) === "1";
    } catch {
      return false;
    }
  });
  const [dragging, setDragging] = useState<BoardSpot | null>(null);
  const [dropAt, setDropAt] = useState<BoardSpot | null>(null);
  const { showToast } = useToast();
  const {
    doc: draft,
    base,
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
    resetKey: `${profileId}:${forKid?.id ?? ""}`,
    initial: [],
    load: async () => {
      const [doc, { lists: fetched }] = forKid
        ? await homeFoldersApi.getProfileCollections(forKid.id).then((d) => [d, d] as const)
        : await Promise.all([api.getCollections(), api.getLists()]);
      // The watchlist, then the lists you made (#1013): the TV reads either
      // one as a folder. The collection is no TV row, so it isn't offered.
      setLists([
        ...fetched.filter((list) => list.kind === "watchlist"),
        ...fetched.filter((list) => list.kind === "custom"),
      ]);
      return { doc: doc.collections, version: doc.version };
    },
    save: async (collections, version) => {
      const doc = forKid
        ? await homeFoldersApi.saveProfileCollections(forKid.id, collections, version)
        : await api.saveCollections(collections, version);
      return { doc: doc.collections, version: doc.version };
    },
    merge: mergeCollections,
    loadErrorMessage: "Could not load Home folders.",
    saveErrorMessage: "Could not save Home folders.",
    onSaved: () => showToast(forKid ? `${forKid.name}'s Home folders saved` : "Home folders saved"),
  });
  const knownListIds = useMemo(() => new Set(lists.map((list) => list.id)), [lists]);
  const moveRow = (from: number, to: number) => setDraft((d) => moveItem(d, from, to));
  const { rowProps, dragOverIndex } = useDragReorder(moveRow);

  const updateRow = (next: Collection) => setDraft((d) => d.map((c) => (c.id === next.id ? next : c)));
  const updateFolder = (rowId: string, next: CollectionFolder) =>
    setDraft((d) => d.map((c) => (c.id === rowId ? { ...c, folders: c.folders.map((f) => (f.id === next.id ? next : f)) } : c)));

  const moveTile = (from: BoardSpot, to: BoardSpot) => {
    const folder = draft.find((r) => r.id === from.rowId)?.folders[from.index];
    if (!folder) return;
    const next = moveFolder(draft, from, to);
    setDraft(() => next);
    // The open folder follows its tile, which may have a new id in a new row.
    const landed = next.find((r) => r.id === to.rowId)?.folders.find((f) => f.id === folder.id || f.id.startsWith(`${folder.id}-`));
    if (landed && open?.kind === "folder" && open.folderId === folder.id) setOpen({ kind: "folder", rowId: to.rowId, folderId: landed.id });
    const row = next.find((r) => r.id === to.rowId);
    const at = row?.folders.findIndex((f) => f.id === landed?.id) ?? -1;
    if (row && at !== -1) announce(`${folder.title || "Folder"} moved to ${row.title || "folder row"}, position ${at + 1} of ${row.folders.length}.`);
  };

  const keyMove = (rowIndex: number, index: number, direction: "left" | "right" | "up" | "down") => {
    const row = draft[rowIndex];
    if (!row) return;
    const from = { rowId: row.id, index };
    if (direction === "left" && index > 0) moveTile(from, { rowId: row.id, index: index - 1 });
    else if (direction === "right" && index < row.folders.length - 1) moveTile(from, { rowId: row.id, index: index + 2 });
    else if (direction === "up" || direction === "down") {
      const target = draft[rowIndex + (direction === "up" ? -1 : 1)];
      if (target) moveTile(from, { rowId: target.id, index: Math.min(index, target.folders.length) });
    }
  };

  const addRow = () => {
    const created = newCollection();
    setDraft((d) => [...d, created]);
    setOpen({ kind: "row", rowId: created.id });
  };

  const addFolder = (rowId: string) => {
    const created = newFolder();
    setDraft((d) => d.map((c) => (c.id === rowId ? { ...c, folders: [...c.folders, created] } : c)));
    setOpen({ kind: "folder", rowId, folderId: created.id });
  };

  const removeRow = (row: Collection) => {
    const index = draft.findIndex((c) => c.id === row.id);
    setDraft((d) => d.filter((c) => c.id !== row.id));
    setOpen(null);
    showToast(`Deleted ${row.title || "folder row"}`, "info", {
      action: {
        label: "Undo",
        onAction: () => {
          setDraft((current) => {
            const next = [...current];
            next.splice(Math.min(index, next.length), 0, row);
            return next;
          });
        },
      },
    });
  };

  const removeFolder = (rowId: string, folder: CollectionFolder) => {
    const index = draft.find((c) => c.id === rowId)?.folders.findIndex((f) => f.id === folder.id) ?? -1;
    setDraft((d) => d.map((c) => (c.id === rowId ? { ...c, folders: c.folders.filter((f) => f.id !== folder.id) } : c)));
    setOpen(null);
    showToast(`Removed ${folder.title || "folder"}`, "info", {
      action: {
        label: "Undo",
        onAction: () => {
          setDraft((d) =>
            d.map((c) => {
              if (c.id !== rowId) return c;
              const folders = [...c.folders];
              folders.splice(Math.min(Math.max(index, 0), folders.length), 0, folder);
              return { ...c, folders };
            })
          );
        },
      },
    });
  };

  const removeSource = (rowId: string, folder: CollectionFolder, sourceIndex: number) => {
    const source = (folder.sources ?? [])[sourceIndex];
    if (!source) return;
    const edit = (change: (sources: CollectionSource[]) => CollectionSource[]) =>
      setDraft((d) =>
        d.map((c) =>
          c.id === rowId ? { ...c, folders: c.folders.map((f) => (f.id === folder.id ? { ...f, sources: change(f.sources ?? []) } : f)) } : c
        )
      );
    edit((sources) => sources.filter((_, i) => i !== sourceIndex));
    showToast(`Removed ${source.title ?? "source"}`, "info", {
      action: {
        label: "Undo",
        onAction: () =>
          edit((sources) => {
            const next = [...sources];
            next.splice(Math.min(sourceIndex, next.length), 0, source);
            return next;
          }),
      },
    });
  };

  const endDrag = () => {
    setDragging(null);
    setDropAt(null);
  };
  /** Over a tile: before it in its left half, after it in its right. */
  const overTile = (rowId: string, index: number) => (event: React.DragEvent) => {
    if (!dragging) return;
    event.preventDefault();
    event.stopPropagation();
    event.dataTransfer.dropEffect = "move";
    const box = (event.currentTarget as HTMLElement).getBoundingClientRect();
    const at = event.clientX > box.left + box.width / 2 ? index + 1 : index;
    if (dropAt?.rowId !== rowId || dropAt.index !== at) setDropAt({ rowId, index: at });
  };
  const dropTile = (event: React.DragEvent) => {
    if (!dragging) return;
    event.preventDefault();
    event.stopPropagation();
    if (dropAt) moveTile(dragging, dropAt);
    endDrag();
  };

  const picker = (
    <ProfilePicker
      you={profile?.name ?? null}
      kids={kidsProfiles}
      value={forKid?.id ?? ""}
      locked={dirty}
      onChange={(id) => {
        setChosenId(id || null);
        setOpen(null);
        setPanel(null);
      }}
    />
  );

  if (loadError) {
    return (
      <div className="space-y-4">
        {picker}
        <div role="alert" className="flex flex-wrap items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {loadError}
          <button type="button" onClick={reload} className="btn-secondary btn-sm">Try again</button>
        </div>
      </div>
    );
  }

  if (loading) {
    return (
      <div className="space-y-4">
        {picker}
        <div aria-busy="true" aria-label="Loading Home folders" className="space-y-3">
          <div className="skeleton h-24 rounded-xl" />
          <div className="skeleton h-40 rounded-xl" />
          <div className="skeleton h-40 rounded-xl" />
        </div>
      </div>
    );
  }

  const showIntro = !introHidden || draft.length === 0;

  return (
    <div className="space-y-4">
      {picker}
      {forKid && (
        <p className="flex items-start gap-2 rounded-xl border px-3 py-2 text-sm" style={{ borderColor: "var(--border)", color: "var(--text-dim)" }}>
          <Baby size={16} className="mt-0.5 shrink-0" aria-hidden="true" />
          <span>
            You&apos;re setting up {forKid.name}&apos;s Home. Their TVs pick it up on the next sync, and their parental
            limits still decide what each folder shows. Folders can use {forKid.name}&apos;s own lists, not yours.
          </span>
        </p>
      )}
      {showIntro && (
        <HomeFoldersIntro
          hidable={draft.length > 0}
          onHide={() => {
            setIntroHidden(true);
            try {
              localStorage.setItem(INTRO_KEY, "1");
            } catch {
              /* storage unavailable: hidden for this visit */
            }
          }}
        />
      )}

      <div className="flex flex-wrap items-center gap-2" role="toolbar" aria-label="Home folders">
        <button type="button" onClick={addRow} className="btn-primary btn-sm">
          <Plus size={14} /> New folder row
        </button>
        <button type="button" onClick={() => setPanel((p) => (p === "import" ? null : "import"))} aria-expanded={panel === "import"} className="btn-secondary btn-sm">
          <FileUp size={14} /> Import
        </button>
        {!forKid && (
          <button type="button" onClick={() => setPanel((p) => (p === "share" ? null : "share"))} aria-expanded={panel === "share"} disabled={base.length === 0} className="btn-secondary btn-sm">
            <Share2 size={14} /> Share
          </button>
        )}
        {introHidden && draft.length > 0 && (
          <button
            type="button"
            onClick={() => {
              setIntroHidden(false);
              try {
                localStorage.removeItem(INTRO_KEY);
              } catch {
                /* nothing to forget */
              }
            }}
            className="ml-auto inline-flex items-center gap-1 rounded-lg px-2 py-1 text-xs font-medium hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
            style={{ color: "var(--text-mute)" }}
          >
            <CircleHelp size={14} /> What are these?
          </button>
        )}
      </div>

      {panel === "import" && (
        <ImportPanel
          current={draft}
          knownListIds={knownListIds}
          onClose={() => setPanel(null)}
          onImport={(next, summary) => {
            setDraft(() => next);
            setPanel(null);
            setOpen(null);
            showToast(`${summary}. Save to send them to ${forKid ? `${forKid.name}'s` : "your"} TV.`);
          }}
        />
      )}
      {panel === "share" && !forKid && <SharePanel profileId={profileId} saved={base} dirty={dirty} onClose={() => setPanel(null)} />}

      {conflict && (
        <ConflictNotice subject="These Home folders were" labels={conflict.labels} disabled={saving} onResolve={(prefer) => void resolveConflict(prefer)} />
      )}
      {saveError && <p role="alert" className="flex items-center gap-1.5 text-sm text-danger"><AlertCircle size={14} /> {saveError}</p>}

      {draft.length === 0 ? (
        <div className="rounded-xl border border-dashed p-6 text-center" style={{ borderColor: "var(--border-strong)" }}>
          <p className="text-sm font-semibold" style={{ color: "var(--text)" }}>No folder rows yet</p>
          <p className="mx-auto mt-1 max-w-[52ch] text-sm" style={{ color: "var(--text-dim)" }}>
            Start a row and add folders to it, or import a row someone shared: a file from a TV or Nuvio, or a Fetch link.
          </p>
          <div className="mt-3 flex justify-center gap-2">
            <button type="button" onClick={addRow} className="btn-primary btn-sm"><Plus size={14} /> New folder row</button>
            <button type="button" onClick={() => setPanel("import")} className="btn-secondary btn-sm"><FileUp size={14} /> Import</button>
          </div>
        </div>
      ) : (
        // Keyed on loadedAt: a Discard or reload starts the editors again from the
        // document, so text an artwork field held back and an open source form
        // don't outlive the edits they belonged to.
        <ol key={loadedAt} aria-label="Folder rows, as they appear on Home" className="space-y-3">
          {draft.map((row, rowIndex) => {
            const label = row.title || "Untitled folder row";
            const rp = rowProps(rowIndex);
            const openFolder = open?.kind === "folder" && open.rowId === row.id ? row.folders.find((f) => f.id === open.folderId) : undefined;
            const openFolderIndex = openFolder ? row.folders.indexOf(openFolder) : -1;
            const settingsOpen = open?.kind === "row" && open.rowId === row.id;
            const dropHere = dragging !== null && dropAt?.rowId === row.id;
            return (
              // The row is a drop target and, by mouse, a drag source; its grip is the keyboard's way to move it.
              // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions
              <li
                key={row.id}
                {...rp}
                // A folder dragged anywhere over the row lands at its end; a row dragged here moves the row.
                onDragOver={(event) => {
                  if (dragging) {
                    event.preventDefault();
                    if (dropAt?.rowId !== row.id || dropAt.index !== row.folders.length) setDropAt({ rowId: row.id, index: row.folders.length });
                  } else rp.onDragOver(event);
                }}
                onDrop={(event) => (dragging ? dropTile(event) : rp.onDrop(event))}
                className="rounded-xl border p-3 transition-[border-color,background-color] duration-fast sm:p-4"
                style={{
                  borderColor: dragOverIndex === rowIndex || dropHere ? "var(--accent)" : "var(--border)",
                  background: "var(--bg-1)",
                }}
              >
                <div className="flex items-center gap-2">
                  <ReorderControls index={rowIndex} count={draft.length} label={label} onMove={moveRow} />
                  <button
                    type="button"
                    onClick={() => setOpen(settingsOpen ? null : { kind: "row", rowId: row.id })}
                    aria-expanded={settingsOpen}
                    className="min-w-0 flex-1 rounded-lg px-1 py-0.5 text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                  >
                    <span className="block truncate text-base font-semibold" style={{ color: "var(--text)" }}>{label}</span>
                    <span className="block truncate text-xs" style={{ color: "var(--text-mute)" }}>
                      {row.folders.length} {row.folders.length === 1 ? "folder" : "folders"} · opens as {VIEW_MODE_LABEL[row.viewMode ?? "TABBED_GRID"]}
                      {row.pinToTop ? " · pinned to the top" : ""}
                    </span>
                  </button>
                  <button
                    type="button"
                    onClick={() => setOpen(settingsOpen ? null : { kind: "row", rowId: row.id })}
                    aria-label={`Settings for ${label}`}
                    aria-pressed={settingsOpen}
                    className={iconButton}
                    style={{ color: settingsOpen ? "var(--accent-text)" : "var(--text-mute)" }}
                  >
                    <Settings2 size={16} />
                  </button>
                </div>

                <ul className="-mx-1 mt-3 flex gap-3 overflow-x-auto px-1 pb-1 pt-1" aria-label={`Folders in ${label}`}>
                  {row.folders.map((folder, index) => (
                    <FolderTile
                      key={folder.id}
                      folder={folder}
                      rowTitle={label}
                      selected={openFolder?.id === folder.id}
                      dropBefore={dropHere && dropAt?.index === index}
                      dragging={dragging?.rowId === row.id && dragging.index === index}
                      onSelect={() => setOpen(openFolder?.id === folder.id ? null : { kind: "folder", rowId: row.id, folderId: folder.id })}
                      onDragStart={(event) => {
                        // A tile's drag, not its row's.
                        event.stopPropagation();
                        event.dataTransfer.effectAllowed = "move";
                        event.dataTransfer.setData("text/plain", folder.title);
                        setDragging({ rowId: row.id, index });
                      }}
                      onDragOver={overTile(row.id, index)}
                      onDrop={dropTile}
                      onDragEnd={endDrag}
                      onKeyMove={(direction) => keyMove(rowIndex, index, direction)}
                    />
                  ))}
                  <li className="relative flex-none">
                    {dropHere && dropAt?.index === row.folders.length && row.folders.length > 0 && (
                      <span aria-hidden="true" className="absolute -left-[7px] top-0 z-10 h-24 w-[3px] rounded-full sm:h-28" style={{ background: "var(--accent)" }} />
                    )}
                    <button
                      type="button"
                      onClick={() => addFolder(row.id)}
                      className={`${TILE_HEIGHT} flex w-20 flex-col items-center justify-center gap-1 rounded-lg border border-dashed text-xs font-medium transition-colors duration-fast hover:border-[var(--accent)] hover:text-[var(--accent-text)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus`}
                      style={{ borderColor: "var(--border-strong)", color: "var(--text-mute)" }}
                    >
                      <FolderPlus size={18} /> Folder
                    </button>
                  </li>
                </ul>

                {settingsOpen && (
                  <div className="mt-3">
                    <RowSettings collection={row} onChange={updateRow} onRemove={() => removeRow(row)} onClose={() => setOpen(null)} />
                  </div>
                )}
                {openFolder && (
                  <div className="mt-3">
                    <FolderEditor
                      key={openFolder.id}
                      folder={openFolder}
                      rowId={row.id}
                      rows={draft}
                      index={openFolderIndex}
                      lists={lists}
                      onChange={(next) => updateFolder(row.id, next)}
                      onMove={(to) => moveTile({ rowId: row.id, index: openFolderIndex }, to)}
                      onRemove={() => removeFolder(row.id, openFolder)}
                      onRemoveSource={(sourceIndex) => removeSource(row.id, openFolder, sourceIndex)}
                      onClose={() => setOpen(null)}
                    />
                  </div>
                )}
              </li>
            );
          })}
        </ol>
      )}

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
