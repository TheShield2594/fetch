import { type FormEvent, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Check, Eye, EyeOff, RefreshCw, RotateCcw } from "lucide-react";
import {
  MDBLIST_RATING_LABELS,
  readMdbListRatingSettings,
  withMdbListRatingSettings,
  type MdbListRatingSettings,
  type TvSettingsDocument,
} from "@fetch/shared/tv-settings";
import { api, type MdbListKeyStatus } from "../../api";
import { useSettingsHealth } from "../../hooks/useSettingsHealth";
import { RemoveKeyButton } from "./RemoveKeyButton";
import { useProfile } from "../../hooks/useProfile";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { ConflictNotice } from "../tv/ConflictNotice";
import { AutoSaveStatus } from "./AutoSaveStatus";
import { mergeTvSettings } from "../tv/merge";
import { useVersionedDocument } from "../tv/useVersionedDocument";
import {
  ReorderControls,
  errorMessage,
  moveItem,
  rowClass,
  rowStyle,
  useDragReorder,
} from "../tv/reorder";
import { StatusBadge } from "./StatusBadge";
import { useResource } from "../../hooks/useResource";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";

const switchRow =
  "flex items-center justify-between gap-3 rounded-xl border border-[var(--border)] bg-[var(--surface)] px-4 py-3 cursor-pointer";

const mdbListKeyLoadMessage = (err: unknown) => errorMessage(err, "Couldn't load the MDBList key");

/** The profile's MDBList API key, checked with MDBList before it is kept. */
function ApiKeyForm() {
  const loaded = useResource(api.getMdbListKeyStatus, mdbListKeyLoadMessage);
  // What saving or removing the key returned, over what the load said.
  const [changed, setChanged] = useState<MdbListKeyStatus | null>(null);
  const status = changed ?? loaded.data ?? null;
  const setStatus = setChanged;
  // The status board and sidebar dot read the shared report; tell it.
  const { refresh: refreshHealth } = useSettingsHealth();
  const [apiKey, setApiKey] = useState("");
  const [showKey, setShowKey] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useTransientFlag();
  // A save's or removal's own failure; until one is tried (undefined), the load's.
  const [saveError, setError] = useState<string | null | undefined>(undefined);
  const error = saveError === undefined ? loaded.error : saveError;

  const save = async (e: FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setError(null);
    try {
      setStatus(await api.setMdbListKey(apiKey.trim()));
      refreshHealth();
      setApiKey("");
      setSaved(true);
    } catch (err) {
      setError(errorMessage(err, "Couldn't save the MDBList key"));
    } finally {
      setSaving(false);
    }
  };

  const remove = async () => {
    setError(null);
    // RemoveKeyButton asks first, reports a failure and refreshes the status.
    setStatus(await api.removeMdbListKey());
  };

  if (!status && !error) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
        <DotSpinner size={16} /> Checking the MDBList key…
      </div>
    );
  }

  return (
    <div className="space-y-3">
      {status && (
        <div className="flex flex-wrap items-center gap-3">
          <StatusBadge
            ok={status.hasKey || status.signedIn}
            label={
              status.hasKey
                ? "API key saved"
                : status.signedIn
                  ? "Using your MDBList sign-in"
                  : status.signInAvailable
                    ? "Not signed in to MDBList"
                    : "No API key"
            }
          />
        </div>
      )}

      {/* Where the server has MDBList sign-in set up, the sign-in reads the
          ratings and no key is asked for. One saved earlier can still be removed. */}
      {status?.signInAvailable && !status.hasKey ? (
        !status.signedIn && (
          <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
            Sign in to MDBList under Where history comes from to show these ratings.
          </p>
        )
      ) : status?.hasKey ? (
        <RemoveKeyButton service="MDBList" consequence="The extra review scores stop showing on titles." onRemove={remove} />
      ) : (
        <form onSubmit={(e) => void save(e)} className="space-y-3">
          <div className="relative">
            <input
              type={showKey ? "text" : "password"}
              value={apiKey}
              onChange={(e) => setApiKey(e.target.value)}
              autoComplete="off"
              data-1p-ignore
              data-lpignore="true"
              data-bwignore
              spellCheck={false}
              placeholder="Paste your MDBList API key"
              aria-label="MDBList API key"
              className="w-full rounded-xl border px-4 py-3 pr-20 text-sm field-control"
              style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
            />
            <button
              type="button"
              onClick={() => setShowKey((shown) => !shown)}
              className="tap-target absolute right-3 top-1/2 -translate-y-1/2 rounded-lg p-1.5 transition-colors hover:bg-[var(--surface)] hover:text-[var(--text-dim)]"
              style={{ color: "var(--text-mute)" }}
              aria-label={showKey ? "Hide key" : "Show key"}
            >
              {showKey ? <EyeOff size={16} /> : <Eye size={16} />}
            </button>
          </div>
          <button type="submit" disabled={saving || !apiKey.trim()} className={`btn-primary ${saved ? "btn-saved" : ""}`}>
            {saved ? (
              <>
                <Check size={16} /> Saved
              </>
            ) : saving ? (
              <>
                <DotSpinner size={16} /> Checking…
              </>
            ) : (
              "Save API key"
            )}
          </button>
        </form>
      )}

      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}
    </div>
  );
}

/**
 * Which ratings show and in what order. These are the TV's own MDBList
 * settings, stored in the profile's TV settings document, so a change here
 * reaches the TV on its next sync and the TV's choices show up here.
 */
function DisplayForm({ profileId }: { profileId: string }) {
  // The TV saves this document 1.5 s after any change to it (its episode queue
  // and hidden titles live here too), so a save from here often meets a newer
  // version: the hook merges the edits made here onto it rather than drop them.
  const { doc: document, base, loading, loadError, saving, saveError, saved, dirty, conflict, change: changeDocument, save, reload, resolveConflict } =
    useVersionedDocument<TvSettingsDocument>({
      resetKey: profileId,
      initial: {},
      load: async () => {
        const result = await api.getTvSettings(profileId);
        // No document is a failed load with a Retry, not a crash further in.
        if (!result?.settings || typeof result.settings !== "object") throw new TypeError("Unexpected answer");
        return { doc: result.settings, version: result.version };
      },
      save: async (settings, at) => {
        const result = await api.saveTvSettings(profileId, settings, at);
        return { doc: result.settings, version: result.version };
      },
      merge: mergeTvSettings,
      loadErrorMessage: "Couldn't load the rating settings.",
      saveErrorMessage: "Couldn't save the rating settings.",
    });

  const settings = readMdbListRatingSettings(document);

  /*
   * Switches and an order, so each change saves as it is made (#1167; see
   * AutoSaveStatus). One save at a time: a change made while one is out is
   * saved by the next, which sends the document as it then is.
   */
  const savingRef = useRef(false);
  const againRef = useRef(false);
  const autoSave = async () => {
    if (savingRef.current) {
      againRef.current = true;
      return;
    }
    savingRef.current = true;
    try {
      do {
        againRef.current = false;
        await save();
      } while (againRef.current);
    } finally {
      savingRef.current = false;
    }
  };

  const change = (next: MdbListRatingSettings) => {
    changeDocument((current) => withMdbListRatingSettings(current, next, base));
    void autoSave();
  };

  const move = (from: number, to: number) => change({ ...settings, order: moveItem(settings.order, from, to) });
  const { rowProps, dragOverIndex } = useDragReorder(move);

  if (loading) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
        <DotSpinner size={16} /> Loading rating settings…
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

  return (
    <div className="space-y-4">
      <label className={switchRow}>
        <span className="text-sm" style={{ color: "var(--text)" }}>
          Show MDBList ratings on detail pages
        </span>
        <input
          type="checkbox"
          role="switch"
          className="switch-control"
          checked={settings.enabled}
          onChange={(e) => change({ ...settings, enabled: e.target.checked })}
        />
      </label>

      {settings.enabled && (
        <label className={switchRow}>
          <span className="min-w-0 text-sm" style={{ color: "var(--text)" }}>
            Show ratings on the Home hero
            <span className="mt-0.5 block text-xs" style={{ color: "var(--text-mute)" }}>
              On the TV, under the featured title at the top of Home.
            </span>
          </span>
          <input
            type="checkbox"
            role="switch"
            className="switch-control"
            checked={settings.showOnHero}
            onChange={(e) => change({ ...settings, showOnHero: e.target.checked })}
          />
        </label>
      )}

      <fieldset className="space-y-2" disabled={!settings.enabled}>
        <legend className="mb-2 text-xs font-medium" style={{ color: "var(--text-dim)" }}>
          Ratings to show, in order
        </legend>
        <ol className="space-y-2">
          {settings.order.map((source, index) => {
            const label = MDBLIST_RATING_LABELS[source];
            return (
              <li
                key={source}
                {...rowProps(index)}
                className={`${rowClass} flex items-center gap-3 ${dragOverIndex === index ? "ring-2 ring-accent-500/40" : ""}`}
                style={{ ...rowStyle, opacity: settings.enabled ? 1 : 0.6 }}
              >
                <ReorderControls
                  index={index}
                  count={settings.order.length}
                  label={label}
                  disabled={!settings.enabled}
                  onMove={move}
                />
                <label className="flex flex-1 cursor-pointer items-center justify-between gap-3">
                  <span className="text-sm" style={{ color: "var(--text)" }}>
                    {label}
                  </span>
                  <input
                    type="checkbox"
                    role="switch"
                    className="switch-control"
                    checked={settings.shown[source]}
                    onChange={(e) => change({ ...settings, shown: { ...settings.shown, [source]: e.target.checked } })}
                  />
                </label>
              </li>
            );
          })}
        </ol>
      </fieldset>

      <UnsavedChangesGuard when={dirty} />
      <AutoSaveStatus
        saving={saving}
        saved={saved && !dirty}
        error={saveError}
        savedText="Saved. The TV picks this up within a minute while this profile is open in Fetch."
      />
      {saveError && dirty && (
        <div className="flex flex-wrap gap-2">
          <button type="button" onClick={() => void autoSave()} disabled={saving} className="btn-secondary btn-sm">
            <RefreshCw size={14} /> Try again
          </button>
          <button type="button" onClick={reload} disabled={saving} className="btn-secondary btn-sm">
            <RotateCcw size={14} /> Discard changes
          </button>
        </div>
      )}

      {conflict && (
        <ConflictNotice
          subject="These settings were"
          labels={conflict.labels}
          disabled={saving}
          onResolve={(prefer) => void resolveConflict(prefer)}
        />
      )}
    </div>
  );
}

export function MdbListRatingsSettings() {
  const { profile } = useProfile();
  const profileId = profile?.id ?? null;

  if (!profileId) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        Choose a profile to set up its MDBList ratings.
      </p>
    );
  }

  return (
    <div className="space-y-6">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Ratings from IMDb, Trakt, TMDB, Rotten Tomatoes, Letterboxd, Metacritic and MyAnimeList on this profile&apos;s
        detail pages, read through MDBList with this profile&apos;s MDBList sign-in (under Where history comes from),
        or with an API key from{" "}
        <a
          href="https://mdblist.com/preferences/"
          target="_blank"
          rel="noopener noreferrer"
          className="text-accent-text underline underline-offset-2 hover:decoration-2"
        >
          mdblist.com
        </a>{" "}
        where the server has no MDBList sign-in set up.
      </p>
      {/* Keyed by profile: each holds state that belongs to the profile it loaded for. */}
      <ApiKeyForm key={`key-${profileId}`} />
      <div className="border-t pt-6" style={{ borderColor: "var(--border)" }}>
        <DisplayForm key={`display-${profileId}`} profileId={profileId} />
      </div>
    </div>
  );
}
