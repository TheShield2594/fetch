import { useCallback, useEffect, useMemo, useState } from "react";
import { AlertCircle, PowerOff } from "lucide-react";
import { api, type HelpReport, type TvAddon } from "../../api";
import { DotSpinner } from "../DotSpinner";
import { userMessage } from "../../utils/userMessage";

/** Names as the TV and the server both spell them, compared loosely. */
const nameKey = (name: string) => name.trim().toLowerCase();

/**
 * The addons the report says aren't answering go first, each with a button
 * that turns it off; the rest keep the order the TV lists them in.
 */
export function sortFailingFirst(
  addons: TvAddon[],
  failing: ReadonlySet<string>,
): TvAddon[] {
  const isFailing = (addon: TvAddon) => failing.has(nameKey(addon.name));
  return [
    ...addons.filter(isFailing),
    ...addons.filter((addon) => !isFailing(addon)),
  ];
}

/**
 * The helped profile's addons, from the server (by its id in the path, which
 * the help session opens for this helper), with On/Off for each.
 */
export function HelpAddonsSection({
  profile,
  addonsProfileId = profile.id,
  report,
  disabled,
  reloadKey,
}: {
  profile: { id: string; name: string };
  /** Where its addons are kept: the main profile's id when it shares them. */
  addonsProfileId?: string;
  report: HelpReport | null;
  /** The session has ended: nothing can be changed any more. */
  disabled: boolean;
  /** Bumped when something else (Copy my setup) replaced the list. */
  reloadKey: number;
}) {
  const [addons, setAddons] = useState<TvAddon[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [busy, setBusy] = useState<ReadonlySet<string>>(() => new Set());
  const [error, setError] = useState<string | null>(null);
  const [status, setStatus] = useState("");

  const load = useCallback(
    () =>
      api.getTvAddons(addonsProfileId).then(
        (result) => {
          setAddons(result.addons);
          setLoadError(null);
        },
        (err: unknown) =>
          setLoadError(userMessage(err, "Couldn't load the TV's addons.")),
      ),
    [addonsProfileId],
  );

  useEffect(() => {
    void load();
  }, [load, reloadKey]);

  const failing = useMemo(
    () =>
      new Set(
        (report?.addons ?? [])
          .filter((addon) => addon.status === "failing")
          .map((addon) => nameKey(addon.name)),
      ),
    [report],
  );
  const sorted = useMemo(
    () => (addons ? sortFailingFirst(addons, failing) : null),
    [addons, failing],
  );

  const setEnabled = async (addon: TvAddon, enabled: boolean) => {
    setBusy((current) => new Set(current).add(addon.id));
    setError(null);
    setStatus("");
    try {
      const { addon: updated } = await api.updateTvAddon(
        addonsProfileId,
        addon.id,
        { enabled },
      );
      setAddons(
        (current) =>
          current?.map((a) => (a.id === updated.id ? updated : a)) ?? current,
      );
      setStatus(
        `${addon.name} is ${enabled ? "on" : "off"}. The TV picks this up in a few seconds.`,
      );
    } catch (err) {
      setError(
        userMessage(
          err,
          `Couldn't turn ${addon.name} ${enabled ? "on" : "off"}.`,
        ),
      );
    } finally {
      setBusy((current) => {
        const next = new Set(current);
        next.delete(addon.id);
        return next;
      });
    }
  };

  if (loadError) {
    return (
      <div className="space-y-2">
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} aria-hidden="true" /> {loadError}
        </p>
        <button
          type="button"
          className="btn-secondary btn-sm"
          onClick={() => {
            setLoadError(null);
            void load();
          }}
        >
          Try again
        </button>
      </div>
    );
  }

  if (!sorted) {
    return (
      <div
        className="flex items-center gap-2 text-sm"
        style={{ color: "var(--text-dim)" }}
      >
        <DotSpinner size={16} /> Loading addons…
      </div>
    );
  }

  if (sorted.length === 0) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        {profile.name} has no addons on this TV.
      </p>
    );
  }

  return (
    <div className="space-y-3">
      <ul className="space-y-2" aria-label={`${profile.name}'s addons`}>
        {sorted.map((addon) => {
          const broken = failing.has(nameKey(addon.name));
          const isBusy = busy.has(addon.id);
          return (
            <li
              key={addon.id}
              data-failing={broken ? "true" : undefined}
              className={`rounded-xl border px-4 py-3 ${broken ? "border-danger/30" : ""}`}
              style={{
                ...(broken ? {} : { borderColor: "var(--border)" }),
                background: "var(--bg-1)",
                ...(addon.enabled ? {} : { opacity: 0.7 }),
              }}
            >
              <div className="flex flex-wrap items-center gap-3">
                <span className="min-w-0 flex-1">
                  <span
                    className="block truncate text-sm font-medium"
                    style={{ color: "var(--text)" }}
                  >
                    {addon.name}
                  </span>
                  {broken ? (
                    <span className="mt-0.5 flex items-center gap-1 text-xs text-danger">
                      <AlertCircle size={13} aria-hidden="true" />
                      {addon.enabled
                        ? "Not answering — turn it off"
                        : "Not answering · off"}
                    </span>
                  ) : !addon.reachable ? (
                    <span
                      className="mt-0.5 block text-xs"
                      style={{ color: "var(--text-mute)" }}
                    >
                      The server couldn&apos;t read this addon either.
                    </span>
                  ) : null}
                </span>
                {broken && addon.enabled && (
                  <button
                    type="button"
                    className="btn-primary btn-sm disabled:opacity-50"
                    disabled={disabled || isBusy}
                    onClick={() => void setEnabled(addon, false)}
                  >
                    {isBusy ? (
                      <DotSpinner size={14} />
                    ) : (
                      <PowerOff size={14} aria-hidden="true" />
                    )}{" "}
                    Turn {addon.name} off
                  </button>
                )}
                <label
                  className="flex items-center gap-2 text-xs"
                  style={{ color: "var(--text-dim)" }}
                >
                  <span aria-hidden="true">{addon.enabled ? "On" : "Off"}</span>
                  <input
                    type="checkbox"
                    role="switch"
                    className="switch-control"
                    checked={addon.enabled}
                    disabled={disabled || isBusy}
                    onChange={(event) =>
                      void setEnabled(addon, event.target.checked)
                    }
                    aria-label={`${addon.name} on`}
                  />
                </label>
              </div>
            </li>
          );
        })}
      </ul>
      <p aria-live="polite" className="text-xs text-success">
        {status}
      </p>
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} aria-hidden="true" /> {error}
        </p>
      )}
    </div>
  );
}
