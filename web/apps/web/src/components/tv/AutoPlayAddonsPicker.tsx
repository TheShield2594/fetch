import { useEffect, useState } from "react";
import { AlertCircle } from "lucide-react";
import { DotSpinner } from "../DotSpinner";
import { api } from "../../api";
import { errorMessage, labelClass, labelStyle } from "./reorder";

/**
 * Which addons auto-play may pick from (`stream_auto_play_selected_addons`),
 * as the TV's "Allowed addons" list: the profile's enabled TV addons, by name,
 * since the TV matches each stream's addon name. A ticked name that is no
 * longer installed stays listed, marked, so it can be unticked.
 */
export function AutoPlayAddonsPicker({
  profileId,
  label,
  help,
  selected,
  onChange,
}: {
  profileId: string;
  label: string;
  help?: string | undefined;
  selected: string[];
  onChange: (next: string[]) => void;
}) {
  const [names, setNames] = useState<string[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    void (async () => {
      try {
        const { addons } = await api.getTvAddons(profileId);
        if (cancelled) return;
        const enabled = addons
          .filter((addon) => addon.enabled)
          .sort((a, b) => a.position - b.position)
          .map((addon) => addon.name.trim())
          .filter(Boolean);
        setNames([...new Set(enabled)]);
        setLoadError(null);
      } catch (err) {
        if (cancelled) return;
        setNames([]);
        setLoadError(errorMessage(err, "Couldn't load this profile's addons."));
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [profileId]);

  const installed = names ?? [];
  const missing = selected.filter((name) => !installed.includes(name));
  const options = [
    ...installed.map((name) => ({ name, label: name })),
    // While the list loads, a stored name isn't "not installed" yet.
    ...missing.map((name) => ({ name, label: names === null || loadError ? name : `${name} (not installed)` })),
  ];

  return (
    <fieldset className="sm:col-span-2">
      <legend className={labelClass} style={labelStyle}>
        {label}
      </legend>
      {names === null && (
        <p className="mb-2 flex items-center gap-2 text-xs" style={{ color: "var(--text-dim)" }}>
          <DotSpinner size={12} /> Loading addons…
        </p>
      )}
      {loadError && (
        <p role="alert" className="mb-2 flex items-center gap-2 text-xs text-danger">
          <AlertCircle size={14} /> {loadError}
        </p>
      )}
      {names !== null && options.length === 0 && !loadError && (
        <p className="mb-2 text-xs" style={{ color: "var(--text-mute)" }}>
          This profile has no addons on the TV yet.
        </p>
      )}
      <div className="flex flex-wrap gap-x-4 gap-y-2">
        {options.map((option) => (
          <label key={option.name} className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
            <input
              type="checkbox"
              checked={selected.includes(option.name)}
              onChange={(e) =>
                onChange(e.target.checked ? [...selected, option.name] : selected.filter((name) => name !== option.name))
              }
            />
            {option.label}
          </label>
        ))}
      </div>
      {help && (
        <p className="mt-1 text-xs" style={{ color: "var(--text-mute)" }}>
          {help}
        </p>
      )}
    </fieldset>
  );
}
