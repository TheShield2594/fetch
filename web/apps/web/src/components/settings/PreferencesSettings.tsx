import { userMessage } from "../../utils/userMessage";
import { useEffect, useMemo, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { api, type UserPreferences } from "../../api";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { CalendarClock, Shield } from "lucide-react";
import { AutoSaveStatus } from "./AutoSaveStatus";
import { SelectField } from "../SelectField";
import { useAccount } from "../../hooks/useAccount";
import { LoadErrorBanner } from "../LoadErrorBanner";
import { loadErrorMessage } from "../../utils/loadError";
import { filterLocaleOptions, languageOptions, regionOptions } from "../../utils/locales";
import { useAskWatchDate } from "../../utils/watchDatePreference";

/**
 * A text box that narrows the select under it by name or code (#1171). The
 * lists are every language and region there is, too long to scroll through.
 * The select stays a native one, so the keyboard works on it as before.
 */
function LocaleFilter({ id, label, value, onChange }: { id: string; label: string; value: string; onChange: (value: string) => void }) {
  return (
    <input
      id={id}
      type="search"
      aria-label={label}
      placeholder="Filter"
      value={value}
      onChange={(e) => onChange(e.target.value)}
      className="mb-2 w-full rounded-xl border px-4 py-2 text-sm field-control"
      style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-0)" }}
      autoComplete="off"
      spellCheck={false}
    />
  );
}

/** How many services Discover gives a rail to; the API refuses a fourth. */
const MAX_DISCOVER_PROVIDERS = 3;

export function PreferencesSettings() {
  // Region and spoiler protection are each account's; the metadata language
  // is the server's, since everyone shares the same fetched metadata.
  const { isAdmin } = useAccount();
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useTransientFlag();
  const [error, setError] = useState<string | null>(null);
  const [language, setLanguage] = useState("en-US");
  const [region, setRegion] = useState("US");
  const [spoilerProtection, setSpoilerProtection] = useState(false);
  // The services Discover gives an "On <service>" rail (#1298), and every one
  // there is to choose from. The account's, like the region.
  const [streamingProviders, setStreamingProviders] = useState<string[]>([]);
  const [availableProviders, setAvailableProviders] = useState<NonNullable<UserPreferences["availableProviders"]>>([]);
  // A failed load must not leave an editable form showing the defaults: a
  // change would then post them over the real values (for the admin, resetting
  // the server-wide metadata language and clearing every cache).
  const [loadError, setLoadError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  // Every language and region, named in the browser's language (#1171).
  const allLanguages = useMemo(() => languageOptions(), []);
  const allRegions = useMemo(() => regionOptions(), []);
  const [languageQuery, setLanguageQuery] = useState("");
  const [regionQuery, setRegionQuery] = useState("");
  const [askWatchDate, setAskWatchDate] = useAskWatchDate();

  useEffect(() => {
    let cancelled = false;
    void (async () => {
      try {
        const prefs = await api.getPreferences();
        if (cancelled) return;
        setLanguage(prefs.language);
        setRegion(prefs.region);
        setSpoilerProtection(prefs.spoilerProtection);
        setStreamingProviders(prefs.streamingProviders ?? []);
        setAvailableProviders(prefs.availableProviders ?? []);
      } catch (err) {
        if (!cancelled) setLoadError(loadErrorMessage(err, "your preferences"));
      } finally {
        if (!cancelled) setLoading(false);
      }
    })();
    return () => { cancelled = true; };
  }, [attempt]);

  /**
   * Saves on change: these are selects and a switch, and Settings saves those
   * the moment they change (AutoSaveStatus has the rule; text and keys are the
   * ones behind a Save button). These three used to be behind a button too,
   * which made them read as a form to fill in, and left a changed select
   * silently unsaved if you navigated away.
   *
   * Takes the changed field as an argument rather than reading it back from
   * state: a `setLanguage` immediately followed by a save would otherwise post
   * the previous language, since the state update hasn't landed yet. Posts
   * only that field, so a member changing their region never sends the
   * metadata language (admin-only) back, and nothing stale overwrites a value
   * another tab changed meanwhile.
   */
  const save = async (
    patch: Partial<Pick<UserPreferences, "language" | "region" | "spoilerProtection" | "streamingProviders">>
  ) => {
    setSaving(true);
    setError(null);
    try {
      const updated = await api.updatePreferences(patch);
      setLanguage(updated.language);
      setRegion(updated.region);
      setSpoilerProtection(updated.spoilerProtection);
      if (updated.streamingProviders) setStreamingProviders(updated.streamingProviders);
      setSaved(true);
    } catch (err) {
      setError(userMessage(err, "Failed to save preferences"));
      // Nothing local to roll back to — the inputs already show the attempted
      // value, and the loader below re-reads the server's on the next mount.
    } finally {
      setSaving(false);
    }
  };

  if (loadError) {
    return <LoadErrorBanner message={loadError} onRetry={() => { setLoadError(null); setLoading(true); setAttempt((n) => n + 1); }} className="" />;
  }

  if (loading) {
    return <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}><DotSpinner size={16} /> Loading preferences…</div>;
  }

  return (
    <div className="space-y-5">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Configure metadata language, streaming region, and spoiler protection.
        Changes affect TMDB metadata fetching and Stremio catalog content.
      </p>

      {/* Language */}
      <div>
        <label htmlFor="pref-language" className="mb-1.5 block text-sm font-medium" style={{ color: "var(--text-dim)" }}>Metadata language</label>
        {isAdmin && (
          <LocaleFilter id="pref-language-filter" label="Filter languages" value={languageQuery} onChange={setLanguageQuery} />
        )}
        <SelectField
          id="pref-language"
          value={language}
          disabled={saving || !isAdmin}
          onChange={(e) => { setLanguage(e.target.value); void save({ language: e.target.value }); }}
          className="w-full rounded-xl px-4 py-3 text-sm"
          wrapperClassName="w-full"
          chevronSize={16}
        >
          {filterLocaleOptions(allLanguages, languageQuery, language).map((l) => (
            <option key={l.code} value={l.code}>{l.label === l.code ? l.code : `${l.label} (${l.code})`}</option>
          ))}
        </SelectField>
        <p className="mt-1 text-xs" style={{ color: "var(--text-mute)" }}>
          Titles, descriptions, and metadata will be fetched in this language from TMDB.
          {isAdmin ? " Everyone on this server shares it." : " It is the same for everyone on this server, and only the admin can change it."}
        </p>
      </div>

      {/* Region */}
      <div>
        <label htmlFor="pref-region" className="mb-1.5 block text-sm font-medium" style={{ color: "var(--text-dim)" }}>Streaming region</label>
        <LocaleFilter id="pref-region-filter" label="Filter regions" value={regionQuery} onChange={setRegionQuery} />
        <SelectField
          id="pref-region"
          value={region}
          disabled={saving}
          onChange={(e) => { setRegion(e.target.value); void save({ region: e.target.value }); }}
          className="w-full rounded-xl px-4 py-3 text-sm"
          wrapperClassName="w-full"
          chevronSize={16}
        >
          {filterLocaleOptions(allRegions, regionQuery, region).map((r) => (
            <option key={r.code} value={r.code}>{r.label === r.code ? r.code : `${r.label} (${r.code})`}</option>
          ))}
        </SelectField>
        <p className="mt-1 text-xs" style={{ color: "var(--text-mute)" }}>
          Streaming service catalogs (Netflix, Disney+, etc.) show content available in this region.
        </p>
      </div>

      {/* Discover's "On <service>" rails (#1298). Checkboxes rather than a
          select: several can be on at once, up to three, and the rest are
          disabled rather than refused after the click. */}
      {availableProviders.length > 0 && (
        <fieldset>
          <legend className="mb-1.5 block text-sm font-medium" style={{ color: "var(--text-dim)" }}>Show on Discover</legend>
          <div className="grid grid-cols-2 gap-x-4 gap-y-1 sm:grid-cols-3">
            {availableProviders.map((provider) => {
              const checked = streamingProviders.includes(provider.key);
              const full = !checked && streamingProviders.length >= MAX_DISCOVER_PROVIDERS;
              return (
                <label
                  key={provider.key}
                  className={`flex items-center gap-2 py-1 text-sm [@media(pointer:coarse)]:min-h-11 ${full ? "opacity-60" : "cursor-pointer"}`}
                  style={{ color: "var(--text)" }}
                >
                  <input
                    type="checkbox"
                    checked={checked}
                    disabled={saving || full}
                    onChange={(e) => {
                      const next = e.target.checked
                        ? [...streamingProviders, provider.key]
                        : streamingProviders.filter((key) => key !== provider.key);
                      setStreamingProviders(next);
                      void save({ streamingProviders: next });
                    }}
                  />
                  {provider.name}
                </label>
              );
            })}
          </div>
          <p className="mt-1 text-xs" style={{ color: "var(--text-mute)" }}>
            {streamingProviders.length >= MAX_DISCOVER_PROVIDERS
              ? `Up to ${MAX_DISCOVER_PROVIDERS}. Untick one to choose another.`
              : `Up to ${MAX_DISCOVER_PROVIDERS}.`}{" "}
            Each gets a row on Discover of what it carries in your streaming region.
          </p>
        </fieldset>
      )}

      {/* Spoiler Protection — a switch rather than a checkbox: it governs an
          ongoing behaviour in Stremio, not a value being submitted. */}
      <label htmlFor="pref-spoiler" className="flex items-start gap-3 rounded-xl border border-[var(--border)] bg-[var(--surface)] px-4 py-3.5 cursor-pointer transition-colors hover:bg-[var(--surface-strong)]">
        <input
          id="pref-spoiler"
          type="checkbox"
          role="switch"
          checked={spoilerProtection}
          disabled={saving}
          onChange={(e) => { setSpoilerProtection(e.target.checked); void save({ spoilerProtection: e.target.checked }); }}
          className="switch-control mt-0.5"
        />
        <div>
          <span className="text-sm font-medium flex items-center gap-2" style={{ color: "var(--text)" }}>
            <Shield size={14} className="text-[var(--text-mute)]" />
            Spoiler Protection
          </span>
          <p className="mt-0.5 text-xs" style={{ color: "var(--text-mute)" }}>
            Hides series descriptions in Stremio for shows you haven't finished watching yet.
          </p>
        </div>
      </label>

      {/* This browser's, and saved as it changes, so it needs no request
          and has no part in the save status below (#1213). */}
      <label htmlFor="pref-ask-watch-date" className="grid grid-cols-[auto_1fr] items-start gap-x-3 rounded-xl border border-[var(--border)] bg-[var(--surface)] px-4 py-3.5 cursor-pointer transition-colors hover:bg-[var(--surface-strong)]">
        <input
          id="pref-ask-watch-date"
          type="checkbox"
          role="switch"
          checked={askWatchDate}
          onChange={(e) => setAskWatchDate(e.target.checked)}
          className="switch-control row-span-2 mt-0.5"
        />
        <span className="text-sm font-medium flex items-center gap-2" style={{ color: "var(--text)" }}>
          <CalendarClock size={14} className="text-[var(--text-mute)]" aria-hidden="true" />
          Ask when I watched
        </span>
        <span className="col-start-2 mt-0.5 text-xs" style={{ color: "var(--text-mute)" }}>
          Off: Mark watched logs a film or episode as watched just now, with Undo and Change date on the confirmation.
          A whole season still asks. Saved on this browser.
        </span>
      </label>

      <AutoSaveStatus saving={saving} saved={saved} error={error} />
    </div>
  );
}
