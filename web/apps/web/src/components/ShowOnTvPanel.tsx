import { useRef, useState } from "react";
import { Link } from "react-router";
import { AlertCircle } from "lucide-react";
import { DotSpinner } from "./DotSpinner";
import { api, runtimeConfig, type CatalogList, type Collection } from "../api";
import { useProfile } from "../hooks/useProfile";
import { useToast } from "../hooks/useToast";
import { ConflictNotice } from "./tv/ConflictNotice";
import { mergeCollections } from "./tv/merge";
import { errorMessage } from "./tv/reorder";
import { useVersionedDocument } from "./tv/useVersionedDocument";
import { isListOnHome, stremioCatalogId, withListOnHome, withoutListOnHome, withStremioCatalog } from "../utils/listOnTv";

/**
 * What "Show on TV" opens: a list as a row on the TV's Home, and as a Stremio
 * catalog, one switch each.
 *
 * The Home row goes through the Home folders document with the same versioned
 * save and three-way merge as the editor in TV → Home folders, so a TV saving
 * its own copy meanwhile (it does, often) costs nothing. The Stremio switch
 * flips the list's entry in the addon config, the one the Stremio addon
 * settings' checkbox flips.
 *
 * Loaded on the first open, and kept mounted after (the menu hides it), so a
 * save in flight or a conflict to answer outlives closing the menu.
 */
export function ShowOnTvPanel({
  list,
  fullLoads = 0,
  onChanged,
}: {
  list: CatalogList;
  /** Moves each time the page applies a full lists answer from the server. */
  fullLoads?: number | undefined;
  onChanged: () => void;
}) {
  const { profile } = useProfile();
  const { showToast } = useToast();
  // What the save under way does, for the toast once it lands.
  const action = useRef<"add" | "remove">("add");
  const home = useVersionedDocument<Collection[]>({
    resetKey: profile?.id ?? null,
    initial: [],
    load: async () => {
      const doc = await api.getCollections();
      return { doc: doc.collections, version: doc.version };
    },
    save: async (collections, version) => {
      const doc = await api.saveCollections(collections, version);
      return { doc: doc.collections, version: doc.version };
    },
    merge: mergeCollections,
    loadErrorMessage: "Couldn't read the TV's Home.",
    saveErrorMessage: "Couldn't change the TV's Home.",
    onSaved: () => {
      showToast(action.current === "add" ? `${list.name} is on the TV's Home` : `${list.name} is out of the TV's Home folders`, "success");
      onChanged();
    },
  });

  // Until Home has loaded, the index's answer stands in, so the switch doesn't flicker off and on.
  const onHome = home.loading ? (list.onTvHome ?? false) : isListOnHome(home.doc, list.id);
  // An edit that didn't save (an error, or a conflict to answer) is still in the draft.
  const homeStuck = home.dirty && !home.saving;

  const toggleHome = () => {
    action.current = onHome ? "remove" : "add";
    home.change((doc) => (onHome ? withoutListOnHome(doc, list.id) : withListOnHome(doc, list)));
    void home.save();
  };

  const [stremio, setStremio] = useState<boolean | null>(null);
  const [stremioBusy, setStremioBusy] = useState(false);
  const [stremioError, setStremioError] = useState<string | null>(null);
  // The panel's own result shows until the server's answer replaces it: a full lists answer the
  // page applied (whatever asked for it, and even when it says the same as before), or a changed
  // value. A sidebar summary hands over new list objects with the old value and moves neither.
  const [seen, setSeen] = useState({ fullLoads, catalog: list.stremioCatalog });
  if (seen.fullLoads !== fullLoads || seen.catalog !== list.stremioCatalog) {
    setSeen({ fullLoads, catalog: list.stremioCatalog });
    setStremio(null);
  }
  const inStremio = stremio ?? list.stremioCatalog ?? false;

  const toggleStremio = async () => {
    const on = !inStremio;
    setStremioBusy(true);
    setStremioError(null);
    try {
      // Read right before writing: the addon config has no version to guard a
      // save with, so the newest copy is what keeps a change made elsewhere.
      const profileId = runtimeConfig.getProfileId();
      const { config } = await api.getAddonConfig();
      // A profile switch meanwhile would send this profile's catalogs to the other one.
      if (runtimeConfig.getProfileId() !== profileId) {
        throw new Error("The profile changed while this was saving, so nothing was changed.");
      }
      const { config: saved } = await api.updateAddonConfig(withStremioCatalog(config.enabledCatalogs, list.id, on));
      const now = saved.enabledCatalogs.includes(stremioCatalogId(list.id));
      setStremio(now);
      showToast(now ? `${list.name} is in Stremio within a minute` : `${list.name} is out of Stremio`, "success");
      onChanged();
    } catch (err) {
      setStremioError(errorMessage(err, "Couldn't change the Stremio catalogs."));
    } finally {
      setStremioBusy(false);
    }
  };

  const hintStyle = { color: "var(--text-mute)" };

  return (
    <div className="space-y-1 p-1">
      <label className="flex cursor-pointer items-start gap-3 rounded-xl px-3 py-2.5 hover:bg-[var(--surface)]">
        <span className="min-w-0 flex-1">
          <span className="block text-sm font-medium" style={{ color: "var(--text)" }}>Home row</span>
          <span className="block text-xs" style={hintStyle}>
            {home.loadError ? "Couldn't check the TV's Home." : onHome ? "On TV Home, as a folder row." : "A folder row on the TV's Home."}
          </span>
        </span>
        {home.saving || (home.loading && !home.loadError) ? (
          <span role="status" aria-label="Working" className="mt-1 flex-none">
            <DotSpinner size={16} style={hintStyle} />
          </span>
        ) : null}
        <input
          type="checkbox"
          role="switch"
          className="switch-control mt-0.5 flex-none"
          aria-label="Home row on the TV"
          checked={onHome}
          // Writing before Home has loaded would be writing over it.
          disabled={home.loading || home.saving || homeStuck || home.loadError !== null}
          onChange={toggleHome}
        />
      </label>
      {home.loadError && (
        <div role="alert" className="flex flex-wrap items-center gap-2 px-3 text-xs text-danger">
          <AlertCircle className="h-3.5 w-3.5" /> {home.loadError}
          <button type="button" onClick={home.reload} className="btn-secondary btn-sm">Try again</button>
        </div>
      )}
      {home.conflict && (
        <div className="px-1">
          <ConflictNotice
            subject="The TV's Home folders were"
            labels={home.conflict.labels}
            disabled={home.saving}
            onResolve={(prefer) => void home.resolveConflict(prefer)}
          />
        </div>
      )}
      {home.saveError && (
        <div role="alert" className="space-y-2 px-3 text-xs text-danger">
          <p className="flex items-start gap-1.5"><AlertCircle className="mt-0.5 h-3.5 w-3.5 flex-none" /> {home.saveError}</p>
          <div className="flex gap-2">
            <button type="button" onClick={() => void home.save()} className="btn-secondary btn-sm">Try again</button>
            <button type="button" onClick={home.discard} className="btn-secondary btn-sm">Cancel</button>
          </div>
        </div>
      )}

      <label className="flex cursor-pointer items-start gap-3 rounded-xl px-3 py-2.5 hover:bg-[var(--surface)]">
        <span className="min-w-0 flex-1">
          <span className="block text-sm font-medium" style={{ color: "var(--text)" }}>Stremio catalog</span>
          <span className="block text-xs" style={hintStyle}>
            {inStremio ? "In Stremio, as Movies and Series catalogs." : "Movies and Series catalogs in the Stremio addon."}
          </span>
        </span>
        {stremioBusy && <span role="status" aria-label="Working" className="mt-1 flex-none">
            <DotSpinner size={16} style={hintStyle} />
          </span>}
        <input
          type="checkbox"
          role="switch"
          className="switch-control mt-0.5 flex-none"
          aria-label="Stremio catalog"
          checked={inStremio}
          disabled={stremioBusy}
          onChange={() => void toggleStremio()}
        />
      </label>
      {stremioError && (
        <p role="alert" className="flex items-start gap-1.5 px-3 text-xs text-danger">
          <AlertCircle className="mt-0.5 h-3.5 w-3.5 flex-none" /> {stremioError}
        </p>
      )}

      <p className="border-t px-3 pb-1 pt-2 text-xs" style={{ borderColor: "var(--border)", ...hintStyle }}>
        Arrange it in <Link to="/tv?section=home-folders" className="underline hover:text-[var(--text)]">Home folders</Link> or{" "}
        <Link to="/settings?section=addon" className="underline hover:text-[var(--text)]">Stremio addon</Link>.
      </p>
    </div>
  );
}
