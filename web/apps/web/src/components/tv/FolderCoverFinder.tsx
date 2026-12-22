import { useEffect, useRef, useState } from "react";
import { AlertCircle, ImagePlus, Sparkles, Upload } from "lucide-react";
import { api, folderCoverUrl, type Collection, type CollectionFolder, type FolderCoverCandidate } from "../../api";
import { userMessage } from "../../utils/userMessage";
import { TILE_ASPECT } from "../../utils/homeFolderBoard";
import { DotSpinner } from "../DotSpinner";
import { useTvProfile } from "./TvProfileContext";

/** The API's limit on folders per request. */
export const MAX_COVER_FOLDERS = 12;

type Shape = NonNullable<CollectionFolder["tileShape"]>;

/** The largest image the API takes as an upload. */
export const MAX_COVER_UPLOAD_BYTES = 10 * 1024 * 1024;

const readAsDataUrl = (file: File) =>
  new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error ?? new Error("Couldn't read the file."));
    reader.readAsDataURL(file);
  });

/** The image that fits a tile: the poster for a poster tile, the backdrop for the wider ones. */
export const coverFor = (candidate: FolderCoverCandidate, shape: Shape): string | null =>
  shape === "POSTER" ? (candidate.poster ?? candidate.backdrop) : (candidate.backdrop ?? candidate.poster);

/**
 * `folders` with a cover for each one that has none and was found some
 * artwork in `found` (by folder id): the first that fits its tile. Folders that
 * got a cover meanwhile keep it. Returns the same array when none was filled.
 */
export const withFoundCovers = (
  folders: CollectionFolder[],
  found: ReadonlyMap<string, FolderCoverCandidate[]>
): { folders: CollectionFolder[]; filled: number } => {
  let filled = 0;
  const next = folders.map((folder) => {
    if (folder.coverImageUrl) return folder;
    const url = (found.get(folder.id) ?? []).map((c) => coverFor(c, folder.tileShape ?? "POSTER")).find(Boolean);
    if (!url) return folder;
    filled++;
    return { ...folder, coverImageUrl: url };
  });
  return { folders: filled > 0 ? next : folders, filled };
};

/**
 * "Find a cover": the account's AI picks well-known titles that stand for the
 * folder's name ("Action" → Mad Max: Fury Road), and TMDB supplies their
 * artwork. Picking one fills the folder's cover image, as an unsaved edit.
 *
 * Also (#1647) "Upload a cover", an image from this device, and, with an
 * image-generation provider set up, "Generate a cover with AI": original images for
 * the folder's name, billed to the account. Both are kept by the API, cropped
 * to the tile, and go into the folder by address; one nobody saves is removed
 * after a day.
 */
export function FolderCoverPicker({
  folder,
  rowTitle,
  onPick,
}: {
  folder: CollectionFolder;
  rowTitle: string;
  onPick: (url: string) => void;
}) {
  const { profile } = useTvProfile();
  const [working, setWorking] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [candidates, setCandidates] = useState<FolderCoverCandidate[] | null>(null);
  const [imageProvider, setImageProvider] = useState<{ imagesPerRequest: number } | null>(null);
  const [made, setMade] = useState<{ urls: string[]; remainingToday: number } | null>(null);
  const [making, setMaking] = useState<"upload" | "generate" | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const shape = folder.tileShape ?? "POSTER";
  const title = folder.title.trim();

  useEffect(() => {
    let live = true;
    api
      .getImageConfig()
      .then((res) => {
        if (live && res.configured) setImageProvider({ imagesPerRequest: res.imagesPerRequest });
      })
      // Without it the button just isn't offered.
      .catch(() => {});
    return () => {
      live = false;
    };
  }, []);

  if (!profile) return null;

  const upload = async (file: File) => {
    setError(null);
    if (!file.type.startsWith("image/")) return setError("Choose an image file (JPEG, PNG, WebP or similar).");
    if (file.size > MAX_COVER_UPLOAD_BYTES) return setError("That image is larger than 10 MB. Choose a smaller one.");
    setMaking("upload");
    try {
      const { path } = await api.uploadFolderCover(profile.id, await readAsDataUrl(file), shape);
      onPick(folderCoverUrl(path));
    } catch (err) {
      setError(userMessage(err, "Couldn't upload the cover."));
    } finally {
      setMaking(null);
    }
  };

  const generate = async () => {
    setMaking("generate");
    setError(null);
    try {
      const { covers, remainingToday } = await api.generateFolderCovers(profile.id, title, shape, rowTitle);
      setMade({ urls: covers.map((c) => folderCoverUrl(c.path)), remainingToday });
    } catch (err) {
      setError(userMessage(err, "Couldn't generate covers."));
    } finally {
      setMaking(null);
    }
  };

  const find = async () => {
    setWorking(true);
    setError(null);
    try {
      const { covers } = await api.suggestFolderCovers(profile.id, [{ id: folder.id, title }], rowTitle);
      const suggestion = covers.find((c) => c.id === folder.id);
      const found = suggestion?.candidates.filter((c) => coverFor(c, shape)) ?? [];
      setCandidates(found);
      if (found.length === 0) {
        setError(
          suggestion?.lookupFailed
            ? `Couldn't look up artwork on TMDB for “${title}” just now. Try again in a moment.`
            : `No artwork found for “${title}”. Try a more specific folder name.`
        );
      }
    } catch (err) {
      setError(userMessage(err, "Couldn't find covers."));
    } finally {
      setWorking(false);
    }
  };

  return (
    <div className="space-y-2 sm:col-span-2">
      <div className="flex flex-wrap gap-2">
        <button type="button" className="btn-secondary btn-sm disabled:opacity-50" disabled={working || !title} onClick={() => void find()}>
          {working ? <DotSpinner size={14} /> : <Sparkles size={14} />} Find a cover with AI
        </button>
        <button
          type="button"
          className="btn-secondary btn-sm disabled:opacity-50"
          disabled={making !== null}
          onClick={() => fileInput.current?.click()}
        >
          {making === "upload" ? <DotSpinner size={14} /> : <Upload size={14} />} Upload a cover
        </button>
        <input
          ref={fileInput}
          type="file"
          accept="image/*"
          className="hidden"
          aria-label={`Cover image file for ${title || "this folder"}`}
          onChange={(e) => {
            const file = e.target.files?.[0];
            e.target.value = "";
            if (file) void upload(file);
          }}
        />
        {imageProvider && (
          <button
            type="button"
            className="btn-secondary btn-sm disabled:opacity-50"
            disabled={making !== null || !title}
            onClick={() => void generate()}
          >
            {making === "generate" ? <DotSpinner size={14} /> : <ImagePlus size={14} />} Generate a cover with AI (
            {imageProvider.imagesPerRequest} billed images)
          </button>
        )}
      </div>
      {making === "generate" && (
        <p aria-live="polite" className="text-xs text-ink-dim">
          Making {imageProvider?.imagesPerRequest ?? 2} images. This can take a minute.
        </p>
      )}
      {made && made.urls.length > 0 && (
        <div className="space-y-1">
          <ul className="flex flex-wrap gap-2" aria-label={`AI-generated covers for ${title}`}>
            {made.urls.map((url, index) => {
              const chosen = folder.coverImageUrl === url;
              return (
                <li key={url}>
                  <button
                    type="button"
                    onClick={() => onPick(url)}
                    aria-pressed={chosen}
                    aria-label={`Use AI-generated cover ${index + 1}`}
                    className={`block w-24 overflow-hidden rounded-md bg-surface-strong focus:outline-none focus-visible:ring-2 focus-visible:ring-focus ${chosen ? "[box-shadow:0_0_0_2px_var(--accent)]" : ""}`}
                    style={{ aspectRatio: TILE_ASPECT[shape] }}
                  >
                    <img src={url} alt="" loading="lazy" className="h-full w-full object-cover" />
                  </button>
                </li>
              );
            })}
          </ul>
          <p className="text-xs text-ink-dim">
            Made by AI. Pick one and save to keep it; the others are removed after a day. {made.remainingToday} image
            {made.remainingToday === 1 ? "" : "s"} left today.
          </p>
        </div>
      )}
      {candidates && candidates.length > 0 && (
        <ul className="flex flex-wrap gap-2" aria-label={`Covers for ${title}`}>
          {candidates.map((candidate) => {
            const url = coverFor(candidate, shape)!;
            const chosen = folder.coverImageUrl === url;
            return (
              <li key={url}>
                <button
                  type="button"
                  onClick={() => onPick(url)}
                  aria-pressed={chosen}
                  aria-label={`Use artwork from ${candidate.name}${candidate.year ? ` (${candidate.year})` : ""}`}
                  title={`${candidate.name}${candidate.year ? ` (${candidate.year})` : ""}`}
                  className={`block w-24 overflow-hidden rounded-md bg-surface-strong focus:outline-none focus-visible:ring-2 focus-visible:ring-focus ${chosen ? "[box-shadow:0_0_0_2px_var(--accent)]" : ""}`}
                  style={{ aspectRatio: TILE_ASPECT[shape] }}
                >
                  <img src={url} alt="" loading="lazy" referrerPolicy="no-referrer" className="h-full w-full object-cover" />
                </button>
              </li>
            );
          })}
        </ul>
      )}
      {error && (
        <p role="alert" className="flex items-center gap-2 text-xs text-danger">
          <AlertCircle size={14} /> {error}
        </p>
      )}
    </div>
  );
}

/**
 * Fills the cover of every folder in a row that has none, with the first
 * artwork found for its name. Folders that got a cover meanwhile, or were
 * removed, are left alone.
 */
export function FillMissingCovers({ collection, onChange }: { collection: Collection; onChange: (collection: Collection) => void }) {
  const { profile } = useTvProfile();
  const [working, setWorking] = useState(false);
  const [message, setMessage] = useState<{ text: string; error: boolean } | null>(null);
  // Folders already asked about, so the next run moves on to the rest.
  const [tried, setTried] = useState<ReadonlySet<string>>(() => new Set());
  const latest = useRef(collection);
  useEffect(() => {
    latest.current = collection;
  }, [collection]);
  // Closed (opening a folder closes the row's settings) means this copy of the
  // row may be stale: an answer arriving then is dropped rather than written
  // over edits made since.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const missing = collection.folders.filter((f) => !f.coverImageUrl && f.title.trim());
  const untried = missing.filter((f) => !tried.has(f.id));
  if (!profile || (missing.length === 0 && !message)) return null;

  const fill = async () => {
    // Once every folder was tried, a run tries them all again.
    const retry = untried.length === 0;
    const batch = (retry ? missing : untried).slice(0, MAX_COVER_FOLDERS);
    setWorking(true);
    setMessage(null);
    try {
      const { covers } = await api.suggestFolderCovers(
        profile.id,
        batch.map((f) => ({ id: f.id, title: f.title.trim() })),
        collection.title
      );
      if (!mounted.current) return;
      setTried((prev) => new Set([...(retry ? [] : prev), ...batch.map((f) => f.id)]));
      const current = latest.current;
      const { folders, filled } = withFoundCovers(current.folders, new Map(covers.map((c) => [c.id, c.candidates])));
      if (filled > 0) onChange({ ...current, folders });
      const failed = covers.filter((c) => c.lookupFailed).length;
      const lookupNote = failed > 0 ? ` TMDB couldn't be reached for ${failed} of them: try again in a moment.` : "";
      const left = (retry ? missing : untried).length - batch.length;
      const more = left > 0 ? ` ${left} more not tried yet: run it again.` : "";
      setMessage({
        text: `Found covers for ${filled} of ${batch.length} folder${batch.length === 1 ? "" : "s"}.${lookupNote}${more} Change any of them in the folder's Artwork. Nothing is saved until you save.`,
        error: false,
      });
    } catch (err) {
      if (mounted.current) setMessage({ text: userMessage(err, "Couldn't find covers."), error: true });
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  return (
    <div className="space-y-1">
      {missing.length > 0 && (
        <button type="button" className="btn-secondary btn-sm disabled:opacity-50" disabled={working} onClick={() => void fill()}>
          {working ? <DotSpinner size={14} /> : <Sparkles size={14} />}{" "}
          {untried.length > 0
            ? `Find covers for ${untried.length} folder${untried.length === 1 ? "" : "s"} without one`
            : `Try again for ${missing.length} folder${missing.length === 1 ? "" : "s"} without a cover`}
        </button>
      )}
      {message && (
        <p role={message.error ? "alert" : undefined} aria-live="polite" className={`text-xs ${message.error ? "text-danger" : "text-ink-dim"}`}>
          {message.text}
        </p>
      )}
    </div>
  );
}
