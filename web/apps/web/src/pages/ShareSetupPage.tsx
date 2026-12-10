import { type FormEvent, useCallback, useEffect, useId, useRef, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, Check, ChevronLeft, Copy, KeyRound, Link2, Unlink } from "lucide-react";
import { api, type Profile, runtimeConfig } from "../api";
import { type SetupShare, type SetupShareCandidates, setupShareLink, setupSharesApi } from "../api/setupShares";
import { ConfirmReview } from "../components/ConfirmReview";
import { CopyLinkField } from "../components/CopyLinkField";
import { DotSpinner } from "../components/DotSpinner";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SelectField } from "../components/SelectField";
import { SECTION_TITLE } from "../components/typography";
import { useTransientFlag } from "../hooks/useTransientFlag";
import { looksLikePersonalKey } from "../utils/addonKey";
import { copyText } from "../utils/copyText";
import { formatShareExpiry, isKidsProfile, readableHere } from "../utils/setupShare";
import { userMessage } from "../utils/userMessage";

const plural = (count: number, word: string) => `${count} ${word}${count === 1 ? "" : "s"}`;

const hint = { color: "var(--text-mute)" } as const;
const dim = { color: "var(--text-dim)" } as const;

/**
 * `/share-setup`: a profile's addons and TV settings as a link a friend or
 * relative opens on their own Fetch website, for a week.
 *
 * Its own page rather than a section of the TV page: it makes and lists links
 * for the whole account, and the TV page is this profile's settings. The TV
 * page links here, beside Help someone else's TV and Import a setup.
 */
export function ShareSetupPage() {
  const [profiles, setProfiles] = useState<Profile[] | null>(null);
  const [profileId, setProfileId] = useState("");
  const [loadError, setLoadError] = useState<string | null>(null);
  const [shares, setShares] = useState<SetupShare[] | null>(null);
  const [sharesError, setSharesError] = useState<string | null>(null);
  const [created, setCreated] = useState<SetupShare | null>(null);
  const profileSelectId = useId();

  useEffect(() => {
    let live = true;
    api.getProfiles().then(
      ({ profiles: list }) => {
        if (!live) return;
        const offered = list.filter((p) => !isKidsProfile(p));
        setProfiles(offered);
        const open = offered.find((p) => p.id === runtimeConfig.getProfileId());
        setProfileId((open ?? offered.find(readableHere))?.id ?? "");
      },
      (err: unknown) => {
        if (live) setLoadError(userMessage(err, "Couldn't load your profiles."));
      }
    );
    return () => {
      live = false;
    };
  }, []);

  // Only the newest read answers: the first load finishing after the read a
  // new link asked for can't put back the list from before it.
  const sharesRead = useRef(0);
  const loadShares = useCallback(() => {
    const asked = ++sharesRead.current;
    setupSharesApi.getSetupShares().then(
      ({ shares: list }) => {
        if (asked !== sharesRead.current) return;
        setShares(list);
        setSharesError(null);
      },
      (err: unknown) => {
        if (asked === sharesRead.current) setSharesError(userMessage(err, "Couldn't load your links."));
      }
    );
  }, []);
  useEffect(loadShares, [loadShares]);

  const profile = profiles?.find((p) => p.id === profileId) ?? null;
  const lockedCount = profiles?.filter((p) => !readableHere(p)).length ?? 0;

  return (
    <PageFrame className="space-y-8">
      <div className="space-y-3">
        <Link to="/tv" className="inline-flex items-center gap-1 text-sm" style={dim}>
          <ChevronLeft size={14} aria-hidden="true" /> TV
        </Link>
        <PageHeader title="Share my setup" className="" />
        <p className="max-w-prose text-sm leading-relaxed [text-wrap:pretty]" style={dim}>
          Make a link that gives a friend or relative your addons, Home folders and TV settings. They add it on their
          own Fetch website, even if it isn&apos;t this one. Your watch history and lists aren&apos;t shared. The link works for 7
          days, and you can turn it off sooner.
        </p>
      </div>

      <section aria-labelledby="share-make" className="space-y-4">
        <h2 id="share-make" className={SECTION_TITLE} style={{ color: "var(--text)" }}>
          Make a link
        </h2>
        {loadError ? (
          <p role="alert" className="flex items-center gap-2 text-sm text-danger">
            <AlertCircle size={16} aria-hidden="true" /> {loadError}
          </p>
        ) : !profiles ? (
          <p className="flex items-center gap-2 text-sm" style={dim}>
            <DotSpinner size={16} /> Loading your profiles…
          </p>
        ) : profiles.length === 0 ? (
          <p className="text-sm" style={dim}>
            There&apos;s no grown-up&apos;s profile to share from.
          </p>
        ) : (
          <>
            {profiles.length > 1 && (
              <div className="flex max-w-xs flex-col gap-1">
                <label htmlFor={profileSelectId} className="text-xs font-semibold" style={dim}>
                  Share the setup of
                </label>
                <SelectField
                  id={profileSelectId}
                  value={profileId}
                  onChange={(event) => {
                    setProfileId(event.target.value);
                    setCreated(null);
                  }}
                  className="w-full rounded-xl px-4 py-2.5 text-sm"
                  wrapperClassName="w-full"
                  chevronSize={16}
                >
                  {profileId === "" && <option value="">Choose a profile</option>}
                  {profiles.map((p) => (
                    <option key={p.id} value={p.id} disabled={!readableHere(p)}>
                      {readableHere(p) ? p.name : `${p.name} (has a PIN)`}
                    </option>
                  ))}
                </SelectField>
                {lockedCount > 0 && (
                  <p className="text-xs" style={hint}>
                    To share a profile with a PIN, open that profile on this website first.
                  </p>
                )}
              </div>
            )}
            {profile && readableHere(profile) && (
              <ShareForm
                key={profile.id}
                profile={profile}
                onCreated={(share) => {
                  setCreated(share);
                  loadShares();
                }}
              />
            )}
          </>
        )}
        {created && <CreatedLink share={created} />}
      </section>

      <section aria-labelledby="share-open" className="space-y-3">
        <h2 id="share-open" className={SECTION_TITLE} style={{ color: "var(--text)" }}>
          Your open links
        </h2>
        {sharesError ? (
          <p role="alert" className="flex items-center gap-2 text-sm text-danger">
            <AlertCircle size={16} aria-hidden="true" /> {sharesError}
          </p>
        ) : !shares ? (
          <p className="flex items-center gap-2 text-sm" style={dim}>
            <DotSpinner size={16} /> Loading…
          </p>
        ) : shares.length === 0 ? (
          <p className="text-sm" style={dim}>
            No links are open.
          </p>
        ) : (
          <ul className="space-y-2" aria-label="Open links">
            {shares.map((share) => (
              <OpenShareRow
                key={share.id}
                share={share}
                onStopped={() => {
                  setShares((list) => list?.filter((s) => s.id !== share.id) ?? null);
                  if (created?.id === share.id) setCreated(null);
                }}
              />
            ))}
          </ul>
        )}
      </section>
    </PageFrame>
  );
}

function ShareForm({ profile, onCreated }: { profile: Profile; onCreated: (share: SetupShare) => void }) {
  const [candidates, setCandidates] = useState<SetupShareCandidates | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [chosen, setChosen] = useState<Set<string>>(new Set());
  const [chosenRows, setChosenRows] = useState<Set<string>>(new Set());
  const [includeSettings, setIncludeSettings] = useState(true);
  const [label, setLabel] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const labelId = useId();
  const labelHintId = useId();

  useEffect(() => {
    let live = true;
    setupSharesApi.getSetupShareCandidates(profile.id).then(
      (result) => {
        if (!live) return;
        setCandidates(result);
        // An address that may carry the sharer's own key waits to be chosen.
        setChosen(new Set(result.addons.filter((a) => !looksLikePersonalKey(a.manifestUrl)).map((a) => a.id)));
        setChosenRows(new Set((result.homeFolders ?? []).map((row) => row.id)));
      },
      (err: unknown) => {
        if (live) setLoadError(userMessage(err, "Couldn't load this profile's addons."));
      }
    );
    return () => {
      live = false;
    };
  }, [profile.id]);

  if (loadError) {
    return (
      <p role="alert" className="flex items-center gap-2 text-sm text-danger">
        <AlertCircle size={16} aria-hidden="true" /> {loadError}
      </p>
    );
  }
  if (!candidates) {
    return (
      <p className="flex items-center gap-2 text-sm" style={dim}>
        <DotSpinner size={16} /> Loading {profile.name}&apos;s addons…
      </p>
    );
  }

  const settingsChosen = candidates.hasSettings && includeSettings;
  const folderRows = candidates.homeFolders ?? [];
  const nothingChosen = chosen.size === 0 && chosenRows.size === 0 && !settingsChosen;

  const flip = (set: typeof setChosen) => (id: string, on: boolean) =>
    set((current) => {
      const next = new Set(current);
      if (on) next.add(id);
      else next.delete(id);
      return next;
    });
  const toggle = flip(setChosen);
  const toggleRow = flip(setChosenRows);

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (nothingChosen) {
      setError("Pick at least one addon or Home folder row, or share your TV settings.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const { share } = await setupSharesApi.createSetupShare(profile.id, {
        // In the profile's own order, whatever order they were ticked in.
        addonIds: candidates.addons.filter((a) => chosen.has(a.id)).map((a) => a.id),
        homeFolderIds: folderRows.filter((row) => chosenRows.has(row.id)).map((row) => row.id),
        includeSettings: settingsChosen,
        ...(label.trim() ? { label: label.trim() } : {}),
      });
      onCreated(share);
    } catch (err) {
      setError(userMessage(err, "Couldn't make a link. Try again."));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="max-w-2xl space-y-4" noValidate>
      <fieldset className="space-y-2">
        <legend className="text-sm font-semibold" style={{ color: "var(--text)" }}>
          Addons to share
        </legend>
        {candidates.addonsLocked ? (
          <p className="text-sm" style={dim}>
            {profile.name} uses the main profile&apos;s addons, which has a PIN. To share them, open that profile on this
            website first.
          </p>
        ) : candidates.addons.length === 0 ? (
          <p className="text-sm" style={dim}>
            {profile.name} has no addons to share.
          </p>
        ) : (
          <ul className="space-y-1.5">
            {candidates.addons.map((addon) => {
              const keyed = looksLikePersonalKey(addon.manifestUrl);
              return (
                <li key={addon.id}>
                  <label className="flex items-start gap-3 rounded-xl border px-3 py-2" style={{ borderColor: "var(--border)" }}>
                    <input
                      type="checkbox"
                      className="checkbox-control mt-0.5"
                      checked={chosen.has(addon.id)}
                      onChange={(event) => toggle(addon.id, event.target.checked)}
                    />
                    <span className="min-w-0 flex-1">
                      <span className="block text-sm font-medium" style={{ color: "var(--text)" }}>
                        {addon.name}
                      </span>
                      {keyed && (
                        <span className="mt-0.5 flex items-center gap-1 text-xs text-warning">
                          <KeyRound size={12} aria-hidden="true" /> Has your personal key. Whoever you send the link to
                          would use your account.
                        </span>
                      )}
                      {!addon.enabled && (
                        <span className="mt-0.5 block text-xs" style={hint}>
                          Turned off on your TVs
                        </span>
                      )}
                    </span>
                  </label>
                </li>
              );
            })}
          </ul>
        )}
      </fieldset>

      {folderRows.length > 0 && (
        <fieldset className="space-y-2">
          <legend className="text-sm font-semibold" style={{ color: "var(--text)" }}>
            Home folders to share
          </legend>
          <ul className="space-y-1.5">
            {folderRows.map((row) => (
              <li key={row.id}>
                <label className="flex items-start gap-3 rounded-xl border px-3 py-2" style={{ borderColor: "var(--border)" }}>
                  <input
                    type="checkbox"
                    className="checkbox-control mt-0.5"
                    aria-label={`${row.title || "Untitled row"}, ${plural(row.folderCount, "folder")}`}
                    checked={chosenRows.has(row.id)}
                    onChange={(event) => toggleRow(row.id, event.target.checked)}
                  />
                  <span className="min-w-0 flex-1">
                    <span className="block text-sm font-medium" style={{ color: "var(--text)" }}>
                      {row.title || "Untitled row"}
                    </span>
                    <span className="mt-0.5 block text-xs" style={hint}>
                      {plural(row.folderCount, "folder")}
                    </span>
                  </span>
                </label>
              </li>
            ))}
          </ul>
          <p className="text-xs" style={hint}>
            Folders that fill from your own lists are left out, since only you can see those lists. Addon addresses are
            left out too, as they can carry your keys.
          </p>
        </fieldset>
      )}

      {candidates.hasSettings && (
        <label className="flex items-start gap-3 text-sm" style={{ color: "var(--text)" }}>
          <input
            type="checkbox"
            className="checkbox-control mt-0.5"
            checked={includeSettings}
            onChange={(event) => setIncludeSettings(event.target.checked)}
          />
          <span>
            Include my TV settings
            <span className="block text-xs" style={hint}>
              How the TV looks and plays: theme, subtitles, playback. Not your API keys.
            </span>
          </span>
        </label>
      )}

      <div className="flex max-w-xs flex-col gap-1">
        <label htmlFor={labelId} className="text-xs font-semibold" style={dim}>
          Shared as
        </label>
        <input
          id={labelId}
          type="text"
          value={label}
          maxLength={60}
          onChange={(event) => setLabel(event.target.value)}
          placeholder={profile.name}
          aria-describedby={labelHintId}
          className="field-control w-full rounded-xl border px-4 py-2.5 text-sm"
          style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
        />
        <p id={labelHintId} className="text-xs" style={hint}>
          They see &ldquo;{label.trim() || profile.name} shared their Fetch setup with you&rdquo;.
        </p>
      </div>

      {error && (
        <p role="alert" className="flex items-center gap-1.5 text-sm text-danger">
          <AlertCircle size={15} aria-hidden="true" /> {error}
        </p>
      )}
      <button type="submit" disabled={busy} className="btn-primary">
        {busy ? <DotSpinner size={16} /> : <Link2 size={16} aria-hidden="true" />} Make link
      </button>
    </form>
  );
}

function CreatedLink({ share }: { share: SetupShare }) {
  const link = setupShareLink(share);
  return (
    <div
      className="max-w-2xl space-y-2 rounded-2xl border p-4"
      style={{ borderColor: "var(--border)", background: "var(--surface)" }}
      role="status"
    >
      <p className="text-sm font-semibold" style={{ color: "var(--text)" }}>
        Your link is ready
      </p>
      {link && <CopyLinkField label="Link to your setup" url={link} />}
      {share.code && (
        <p className="text-sm" style={dim}>
          Or read them the code: <span className="num font-mono font-semibold tracking-wider">{share.code}</span>
        </p>
      )}
      <p className="text-xs leading-relaxed" style={hint}>
        It works on any Fetch website for 7 days, until {formatShareExpiry(share.expiresAt)}. Anyone with the link can
        add what you picked, so send it only to people you mean to.
      </p>
    </div>
  );
}

function OpenShareRow({ share, onStopped }: { share: SetupShare; onStopped: () => void }) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [copied, setCopied] = useTransientFlag();
  const [copyError, setCopyError] = useTransientFlag(3000);
  const link = setupShareLink(share);

  const stop = async () => {
    setBusy(true);
    setError(null);
    try {
      await setupSharesApi.stopSetupShare(share.id);
      onStopped();
    } catch (err) {
      setError(userMessage(err, "Couldn't turn the link off. Try again."));
      setBusy(false);
    }
  };

  return (
    <li className="rounded-2xl border px-4 py-3" style={{ borderColor: "var(--border)", background: "var(--surface)" }}>
      <div className="flex flex-wrap items-center gap-3">
        <div className="min-w-0 flex-1 basis-56">
          <p className="text-sm font-semibold" style={{ color: "var(--text)" }}>
            {share.label}
          </p>
          <p className="mt-0.5 text-xs" style={hint}>
            {plural(share.addonCount, "addon")} ·{" "}
            {(share.homeFolderCount ?? 0) > 0 && <>{plural(share.homeFolderCount ?? 0, "folder row")} · </>}
            {share.hasSettings ? "TV settings included" : "No TV settings"} ·
            Until {formatShareExpiry(share.expiresAt)}
          </p>
        </div>
        {link && (
          <button
            type="button"
            className="btn-secondary btn-sm"
            aria-label={`Copy link for ${share.label}`}
            onClick={() => {
              copyText(link).then(() => setCopied(true)).catch(() => setCopyError(true));
            }}
          >
            {copied ? <Check size={14} aria-hidden="true" /> : <Copy size={14} aria-hidden="true" />}
            {copied ? "Copied" : "Copy link"}
          </button>
        )}
        {!confirming && (
          <button type="button" className="btn-secondary btn-sm" onClick={() => setConfirming(true)}>
            <Unlink size={14} aria-hidden="true" /> Stop sharing
          </button>
        )}
      </div>
      {copyError && (
        <p role="alert" className="mt-2 text-xs text-danger">
          Couldn&apos;t copy. Copy it from here instead: {link}
        </p>
      )}
      {confirming && (
        <ConfirmReview
          label={`Stop sharing ${share.label}?`}
          message="The link stops working at once. Anyone who already added your setup keeps what they added."
          confirmLabel="Stop sharing"
          icon={<Unlink size={14} />}
          onConfirm={() => void stop()}
          onCancel={() => setConfirming(false)}
          busy={busy}
          error={error}
        />
      )}
    </li>
  );
}
