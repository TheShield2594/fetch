import { type FormEvent, useEffect, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, ExternalLink, Plus, Puzzle, RefreshCw, Settings2, Trash2, Wrench } from "lucide-react";
import { api, type TvAddon } from "../../api";
import { isOwnAddonManifestUrl, ownAddonManifestUrl } from "../../utils/ownAddon";
import { useTvProfile } from "./TvProfileContext";
import { request as apiRequest } from "../../api/client";
import { useOptionalToast } from "../../hooks/useToast";
import { ConfirmReview } from "../ConfirmReview";
import { StatusBadge } from "../settings/StatusBadge";
import {
  ReorderControls,
  errorMessage,
  inputClass,
  inputStyle,
  labelClass,
  labelStyle,
  moveItem,
  rowClass,
  rowStyle,
  useDragReorder,
} from "./reorder";

/** The host an addon lives on. The full URL can hold the addon's credentials, so it isn't shown. */
const hostOf = (manifestUrl: string): string => {
  try {
    return new URL(manifestUrl).host;
  } catch {
    return manifestUrl;
  }
};


/**
 * The browser's own read of a manifest, sent along as the fallback for an addon
 * the API server can't reach (this server's addon on a public address it can't
 * resolve from inside its container). Null when the browser can't read it
 * either; the server's answer then stands.
 */
async function fetchManifestInBrowser(manifestUrl: string): Promise<unknown> {
  try {
    const response = await fetch(manifestUrl, { headers: { Accept: "application/json" } });
    return response.ok ? ((await response.json()) as unknown) : undefined;
  } catch {
    return undefined;
  }
}

/**
 * An addon's logo, or the puzzle piece when it has none or it won't load. Logos
 * live on whatever host the addon chose, and the production CSP's `img-src`
 * names only the artwork CDNs, so the fallback is the common case there rather
 * than an edge one.
 *
 * Keyed by `src` where it is used, so a new logo address gets a fresh attempt.
 */
function AddonLogo({ src }: { src: string | null }) {
  const [failed, setFailed] = useState(false);
  if (!src || failed) {
    return <Puzzle size={20} className="flex-none" style={{ color: "var(--text-mute)" }} aria-hidden="true" />;
  }
  return (
    // onError is a load event, not a user interaction.
    // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions
    <img
      src={src}
      alt=""
      className="h-8 w-8 flex-none rounded-lg object-contain"
      loading="lazy"
      onError={() => setFailed(true)}
    />
  );
}


/**
 * The addons a profile's TV runs, in the order it lists them. Each change is
 * saved as it is made; the TV picks the list up on its next sync.
 */
export function TvAddonsSettings() {
  const { profile, isActive } = useTvProfile();
  const profileId = profile?.id ?? null;
  // Bonus-only toasts (#1042): the row's own state is the real feedback, the
  // toast just names what happened. Never the address — it can hold secrets.
  const toast = useOptionalToast();

  const [addons, setAddons] = useState<TvAddon[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  // A set, not one id: toggling B while A is still saving used to hand A's
  // controls back early, and A finishing then cleared B's busy state.
  const [busyIds, setBusyIds] = useState<ReadonlySet<string>>(() => new Set());
  const isBusy = (id: string) => busyIds.has(id);
  // One order save at a time: two in flight could land out of order, and the
  // older answer would put back the order the newer move replaced.
  const [reordering, setReordering] = useState(false);

  const [manifestUrl, setManifestUrl] = useState("");
  const [adding, setAdding] = useState(false);
  const [addError, setAddError] = useState<string | null>(null);
  // This profile's key for the signed install URL of this server's own addon.
  const [profileKey, setProfileKey] = useState<string | null>(null);

  // Inline rather than a shared `load()`, and setting state only once the
  // request settles, so mounting starts the request without an extra render;
  // `loading` starts true for the same reason.
  useEffect(() => {
    if (!profileId) return;
    // A newer load (another profile, or a reload) supersedes this one.
    let cancelled = false;
    void (async () => {
      try {
        // The key comes from the addon config, asked as the profile being set
        // up (`x-profile-id`, which a profile with no PIN lets any signed-in
        // member use): another one's TV needs its own signed install URL.
        const [{ addons: loaded }, addonConfig] = await Promise.all([
          api.getTvAddons(profileId),
          (isActive
            ? api.getAddonConfig()
            : apiRequest<{ stremioProfileKey?: string | null }>("/addon/config", { headers: { "x-profile-id": profileId } })
          ).catch(() => null),
        ]);
        if (cancelled) return;
        setAddons(loaded);
        setProfileKey(addonConfig?.stremioProfileKey ?? null);
        setLoadError(null);
      } catch (err) {
        if (cancelled) return;
        setLoadError(errorMessage(err, "Couldn't load this profile's addons."));
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [profileId, isActive]);

  const install = async (url: string, withBrowserFallback: boolean) => {
    if (!profileId) return;
    setAdding(true);
    setAddError(null);
    try {
      const fallback = withBrowserFallback ? await fetchManifestInBrowser(url) : undefined;
      const { addon } = await api.addTvAddon(profileId, url, fallback);
      setAddons((current) => [...current, addon]);
      setManifestUrl("");
    } catch (err) {
      setAddError(errorMessage(err, "Couldn't add that addon."));
    } finally {
      setAdding(false);
    }
  };

  const add = (event: FormEvent) => {
    event.preventDefault();
    if (manifestUrl.trim()) void install(manifestUrl.trim(), false);
  };

  const run = async (addon: TvAddon, action: () => Promise<void>, fallback: string) => {
    setBusyIds((current) => new Set(current).add(addon.id));
    setActionError(null);
    try {
      await action();
    } catch (err) {
      setActionError(errorMessage(err, fallback));
    } finally {
      setBusyIds((current) => {
        const next = new Set(current);
        next.delete(addon.id);
        return next;
      });
    }
  };

  const toggle = (addon: TvAddon) =>
    run(
      addon,
      async () => {
        const { addon: updated } = await api.updateTvAddon(profileId!, addon.id, { enabled: !addon.enabled });
        setAddons((current) => current.map((a) => (a.id === updated.id ? updated : a)));
      },
      `Couldn't ${addon.enabled ? "turn off" : "turn on"} ${addon.name}.`
    );

  const refresh = (addon: TvAddon) =>
    run(
      addon,
      async () => {
        const { addon: updated } = await api.refreshTvAddon(profileId!, addon.id);
        setAddons((current) => current.map((a) => (a.id === updated.id ? updated : a)));
      },
      `Couldn't reload ${addon.name}.`
    );

  // Removing asks first (#1029): a manifest address often carries the
  // addon's own configuration (a debrid key, chosen catalogs), and once it is
  // gone it has to be set up again on the addon's site. A confirmation rather
  // than an Undo, as signing out a TV beside it does: the removal is saved at
  // once, and adding it back would refetch the manifest under a new id.
  const [confirmingRemove, setConfirmingRemove] = useState<string | null>(null);
  const [removeError, setRemoveError] = useState<string | null>(null);
  const askToRemove = (addon: TvAddon | null) => {
    setConfirmingRemove(addon?.id ?? null);
    setRemoveError(null);
  };

  const remove = async (addon: TvAddon) => {
    setBusyIds((current) => new Set(current).add(addon.id));
    setRemoveError(null);
    try {
      await api.removeTvAddon(profileId!, addon.id);
      setAddons((current) => current.filter((a) => a.id !== addon.id));
      setConfirmingRemove(null);
    } catch (err) {
      setRemoveError(errorMessage(err, `Couldn't remove ${addon.name}.`));
    } finally {
      setBusyIds((current) => {
        const next = new Set(current);
        next.delete(addon.id);
        return next;
      });
    }
  };

  // Reconfiguring an addon (#1042): its configure page hands out a new install
  // link, which is pasted back and PATCHed as the new manifest address. The
  // server fetches the new manifest and answers with the same addon — position
  // and enabled state kept — so no remove-and-add round trip is needed.
  const [reconfiguringId, setReconfiguringId] = useState<string | null>(null);
  const [reconfigureUrl, setReconfigureUrl] = useState("");
  const [reconfigureError, setReconfigureError] = useState<string | null>(null);
  const askToReconfigure = (addon: TvAddon | null) => {
    setReconfiguringId(addon?.id ?? null);
    setReconfigureUrl("");
    setReconfigureError(null);
  };

  const reconfigure = async (addon: TvAddon) => {
    if (!reconfigureUrl.trim()) return;
    setBusyIds((current) => new Set(current).add(addon.id));
    setReconfigureError(null);
    try {
      const { addon: updated } = await api.updateTvAddon(profileId!, addon.id, {
        manifestUrl: reconfigureUrl.trim(),
      });
      setAddons((current) => current.map((a) => (a.id === updated.id ? updated : a)));
      setReconfiguringId(null);
      setReconfigureUrl("");
      toast?.showToast(`${addon.name} was updated`, "success");
    } catch (err) {
      // The server's own message, not the address: a manifest address can hold
      // the addon's credentials, so it is never echoed back.
      setReconfigureError(errorMessage(err, `Couldn't update ${addon.name}.`));
    } finally {
      setBusyIds((current) => {
        const next = new Set(current);
        next.delete(addon.id);
        return next;
      });
    }
  };

  // No moving while any addon is being saved, by drag as by the arrows: an
  // addon's answer replaces its row, and the order save answers with the
  // whole list, so either could land over a move made meanwhile (#1022).
  const orderLocked = reordering || busyIds.size > 0;

  const move = (from: number, to: number) => {
    if (!profileId || orderLocked) return;
    const previous = addons;
    const next = moveItem(addons, from, to);
    if (next.every((addon, index) => addon.id === previous[index]?.id)) return;
    // Shown at once and put back if the save fails, so dragging feels direct.
    setAddons(next);
    setActionError(null);
    setReordering(true);
    api
      .reorderTvAddons(profileId, next.map((addon) => addon.id))
      .then(
        ({ addons: saved }) => setAddons(saved),
        (err: unknown) => {
          setAddons(previous);
          setActionError(errorMessage(err, "Couldn't save the new order."));
        }
      )
      .finally(() => setReordering(false));
  };

  const { rowProps, dragOverIndex } = useDragReorder(move, { disabled: orderLocked });

  if (!profileId) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        Choose a profile to manage its addons.
      </p>
    );
  }

  const ownUrl = ownAddonManifestUrl(profileId, profileKey);
  const ownInstalled = addons.some((addon) => isOwnAddonManifestUrl(addon.manifestUrl, profileId));

  return (
    <div className="space-y-4">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        The Stremio addons {profile?.name ? `${profile.name}'s` : "this profile's"} TV uses, top to bottom in the
        order the TV lists them. Changes reach the TV the next time it syncs.
      </p>

      {loading ? (
        <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
          <DotSpinner size={16} /> Loading addons…
        </div>
      ) : loadError ? (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {loadError}
        </p>
      ) : addons.length === 0 ? (
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>
          No addons yet. Add one by its manifest address below.
        </p>
      ) : (
        <ul className="space-y-2" aria-label="Installed addons">
          {addons.map((addon, index) => (
            <li
              key={addon.id}
              {...rowProps(index)}
              className={rowClass}
              style={{
                ...rowStyle,
                ...(dragOverIndex === index ? { borderColor: "var(--accent)" } : {}),
                ...(addon.enabled ? {} : { opacity: 0.6 }),
              }}
            >
              <div className="flex flex-wrap items-center gap-2">
                <ReorderControls
                  index={index}
                  count={addons.length}
                  label={addon.name}
                  disabled={orderLocked}
                  onMove={move}
                />
                <AddonLogo key={addon.logo ?? ""} src={addon.logo} />
                <span className="min-w-0">
                  <span className="block truncate text-sm font-medium" style={{ color: "var(--text)" }}>
                    {addon.name}
                    {addon.version && (
                      <span className="ml-2 font-mono text-2xs" style={{ color: "var(--text-mute)" }}>
                        v{addon.version}
                      </span>
                    )}
                  </span>
                  <span className="block truncate text-xs" style={{ color: "var(--text-mute)" }}>
                    {hostOf(addon.manifestUrl)}
                    {addon.resources.length > 0 && ` · ${addon.resources.join(", ")}`}
                    {addon.catalogs.length > 0 &&
                      ` · ${addon.catalogs.length} catalog${addon.catalogs.length === 1 ? "" : "s"}`}
                  </span>
                </span>
                {!addon.reachable && <StatusBadge ok={false} label="Couldn't read manifest" />}
                <span className="ml-auto flex items-center gap-1">
                  <label className="flex items-center gap-2 px-1 text-xs" style={{ color: "var(--text-dim)" }}>
                    <input
                      type="checkbox"
                      role="switch"
                      className="switch-control"
                      checked={addon.enabled}
                      disabled={isBusy(addon.id)}
                      onChange={() => void toggle(addon)}
                      aria-label={`${addon.name} enabled`}
                    />
                  </label>
                  {addon.configureUrl && (
                    <a
                      href={addon.configureUrl}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="rounded-lg p-1.5 hover:bg-[var(--surface-strong)]"
                      style={{ color: "var(--text-dim)" }}
                      title="Configure (opens the addon's own page)"
                      aria-label={`Configure ${addon.name}`}
                    >
                      <Settings2 size={16} />
                    </a>
                  )}
                  <button
                    type="button"
                    onClick={() => {
                      if (addon.configureUrl) window.open(addon.configureUrl, "_blank", "noopener,noreferrer");
                      askToReconfigure(addon);
                    }}
                    disabled={isBusy(addon.id) || confirmingRemove === addon.id}
                    className="rounded-lg p-1.5 hover:bg-[var(--surface-strong)] disabled:opacity-50"
                    style={{ color: "var(--text-dim)" }}
                    title={
                      addon.configureUrl
                        ? "Reconfigure (opens the addon's own page; paste the new install link back here)"
                        : "Replace this addon's manifest address"
                    }
                    aria-label={addon.configureUrl ? `Reconfigure ${addon.name}` : `Replace ${addon.name}'s address`}
                  >
                    <Wrench size={16} />
                  </button>
                  <button
                    type="button"
                    onClick={() => void refresh(addon)}
                    disabled={isBusy(addon.id)}
                    className="rounded-lg p-1.5 hover:bg-[var(--surface-strong)] disabled:opacity-50"
                    style={{ color: "var(--text-dim)" }}
                    title="Reload the manifest"
                    aria-label={`Reload ${addon.name}'s manifest`}
                  >
                    {isBusy(addon.id) ? <DotSpinner size={16} /> : <RefreshCw size={16} />}
                  </button>
                  <button
                    type="button"
                    onClick={() => askToRemove(addon)}
                    disabled={isBusy(addon.id) || confirmingRemove === addon.id}
                    className="rounded-lg p-1.5 text-danger hover:bg-[var(--surface-strong)] disabled:opacity-50"
                    title="Remove addon"
                    aria-label={`Remove ${addon.name}`}
                  >
                    <Trash2 size={16} />
                  </button>
                </span>
              </div>
              {confirmingRemove === addon.id && (
                <ConfirmReview
                  label={`Remove ${addon.name}?`}
                  message={
                    <>
                      Remove <strong>{addon.name}</strong> from {profile?.name ? `${profile.name}'s` : "this profile's"} TV?
                      Its address can hold settings you chose on the addon&apos;s own page, such as a debrid key or which
                      catalogs to show. To get it back, you&apos;d install it again from that page.
                    </>
                  }
                  confirmLabel="Remove addon"
                  onConfirm={() => void remove(addon)}
                  onCancel={() => askToRemove(null)}
                  busy={isBusy(addon.id)}
                  error={removeError}
                />
              )}
              {reconfiguringId === addon.id && (
                <form
                  onSubmit={(event) => {
                    event.preventDefault();
                    void reconfigure(addon);
                  }}
                  className="mt-3 space-y-2 border-t pt-3"
                  style={{ borderColor: "var(--border)" }}
                >
                  <label htmlFor={`tv-addon-replace-${addon.id}`} className={labelClass} style={labelStyle}>
                    Paste the new install link
                  </label>
                  <div className="flex flex-wrap gap-2">
                    <input
                      id={`tv-addon-replace-${addon.id}`}
                      type="url"
                      inputMode="url"
                      autoComplete="off"
                      spellCheck={false}
                      value={reconfigureUrl}
                      onChange={(e) => {
                        setReconfigureUrl(e.target.value);
                        setReconfigureError(null);
                      }}
                      placeholder="https://addon.example/manifest.json"
                      className={inputClass}
                      style={inputStyle}
                    />
                    <button
                      type="submit"
                      disabled={isBusy(addon.id) || !reconfigureUrl.trim()}
                      className="btn-primary disabled:opacity-50"
                    >
                      {isBusy(addon.id) ? <DotSpinner size={16} /> : <Wrench size={16} />} Update address
                    </button>
                    <button type="button" onClick={() => askToReconfigure(null)} className="btn-secondary">
                      Cancel
                    </button>
                  </div>
                  {reconfigureError && (
                    <p className="flex items-center gap-2 text-sm text-danger" role="alert">
                      <AlertCircle size={16} /> {reconfigureError}
                    </p>
                  )}
                </form>
              )}
            </li>
          ))}
        </ul>
      )}

      {actionError && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {actionError}
        </p>
      )}

      <form onSubmit={add} className="space-y-3 border-t pt-4" style={{ borderColor: "var(--border)" }}>
        <div>
          <label htmlFor="tv-addon-url" className={labelClass} style={labelStyle}>
            Manifest address
          </label>
          <input
            id="tv-addon-url"
            type="url"
            inputMode="url"
            autoComplete="off"
            spellCheck={false}
            value={manifestUrl}
            onChange={(e) => {
              setManifestUrl(e.target.value);
              setAddError(null);
            }}
            placeholder="https://addon.example/manifest.json"
            className={inputClass}
            style={inputStyle}
          />
          <p className="mt-1 text-xs" style={{ color: "var(--text-mute)" }}>
            The address an addon's Install button gives you, ending in /manifest.json. stremio:// links work too.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          <button type="submit" disabled={adding || !manifestUrl.trim()} className="btn-primary disabled:opacity-50">
            {adding ? <DotSpinner size={16} /> : <Plus size={16} />} Add addon
          </button>
          {!loading && !loadError && !ownInstalled && (
            <button
              type="button"
              disabled={adding}
              onClick={() => void install(ownUrl, true)}
              className="btn-secondary disabled:opacity-50"
            >
              <ExternalLink size={16} /> Add this server's addon
            </button>
          )}
        </div>
        {addError && (
          <p className="flex items-center gap-2 text-sm text-danger" role="alert">
            <AlertCircle size={16} /> {addError}
          </p>
        )}
      </form>
    </div>
  );
}
