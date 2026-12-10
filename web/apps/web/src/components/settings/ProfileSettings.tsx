import { userMessage } from "../../utils/userMessage";
import { useEffect, useId, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { Link } from "react-router";
import { KeyRound, Monitor, Pencil, Plus, ShieldAlert, Users } from "lucide-react";
import { SectionError } from "../SectionError";
import { api, notifyServiceWorkerToInvalidateApiCache, runtimeConfig, type Profile } from "../../api";
import { useProfile } from "../../hooks/useProfile";
import { useToast } from "../../hooks/useToast";
import { ProfileAvatar } from "../ProfileAvatar";
import { ProfileBadges } from "../profile/ProfileBadges";
import { ProfileSheet } from "../profile/ProfileSheet";
import { readableHere } from "../../utils/setupShare";
import { CreateProfileFlow } from "../profile/CreateProfileFlow";
import { SelectField } from "../SelectField";
import { IDLE_LOCK_CHOICES, setIdleLockMinutes, useIdleLockMinutes } from "../../hooks/useIdleLock";

/**
 * One profile: its picture large, its name, what it is (in use, primary,
 * kids, PIN) and one labelled way in. Everything else is in the sheet.
 */
function ProfileCard({
  profile,
  isActive,
  isPrimary,
  onEdit,
}: {
  profile: Profile;
  isActive: boolean;
  isPrimary: boolean;
  onEdit: () => void;
}) {
  return (
    <li
      className="flex items-center gap-4 rounded-2xl border p-4"
      style={{ borderColor: isActive ? "rgb(var(--accent-rgb) / 0.45)" : "var(--border)", background: "var(--surface)" }}
    >
      <ProfileAvatar profile={profile} size="lg" />
      <div className="min-w-0 flex-1">
        <p className="truncate text-base font-semibold" style={{ color: "var(--text)" }}>{profile.name}</p>
        <ProfileBadges profile={profile} isActive={isActive} isPrimary={isPrimary} className="mt-1.5" />
      </div>
      {/* Any profile's TV can be set up from the one in use; a kids profile can't open the TV page itself. */}
      {!isActive && readableHere(profile) && (
        <Link
          to={`/tv?profile=${encodeURIComponent(profile.id)}`}
          className="btn-secondary btn-sm flex-none"
          aria-label={`Set up ${profile.name}'s TV`}
        >
          <Monitor size={14} aria-hidden="true" /> Set up TV
        </Link>
      )}
      <button type="button" onClick={onEdit} className="btn-secondary btn-sm flex-none" aria-label={`Edit ${profile.name}`}>
        <Pencil size={14} aria-hidden="true" /> Edit
      </button>
    </li>
  );
}

/**
 * How long a PIN profile stays open on this browser without use. Per browser,
 * not per profile: it is about whether this computer is shared.
 */
function IdleLockSetting() {
  const minutes = useIdleLockMinutes();
  const id = useId();
  // The section above it is the account's ("every profile"); this one choice
  // is the browser's, and says so where it sits (#1164).
  return (
    <div className="flex flex-wrap items-center gap-3">
      <p className="w-full text-xs" style={{ color: "var(--text-mute)" }}>
        <span className="font-semibold" style={{ color: "var(--text-dim)" }}>Applies to: </span>
        This browser only
      </p>
      <label htmlFor={id} className="text-sm" style={{ color: "var(--text-dim)" }}>
        Lock PIN profiles on this browser after
      </label>
      <SelectField
        id={id}
        value={String(minutes)}
        onChange={(e) => setIdleLockMinutes(Number(e.target.value))}
        className="rounded-xl px-3 py-2 text-sm font-medium"
      >
        {IDLE_LOCK_CHOICES.map((choice) => (
          <option key={choice} value={choice}>
            {choice === 0 ? "Never (stay open 12 hours)" : `${choice} minutes of inactivity`}
          </option>
        ))}
      </SelectField>
    </div>
  );
}

/** "Alex", "Alex and Sam", "Alex, Sam and Jo". */
function joinNames(names: string[]): string {
  if (names.length <= 1) return names[0] ?? "";
  return `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`;
}

/**
 * On the website a kids profile can switch into any grown-up profile that has
 * no PIN (#1149). A PIN can only be set from inside its own profile, so this
 * stays in view, naming the open profiles, until each has one (or there is no
 * kids profile any more), rather than being a one-off prompt.
 */
function UnprotectedProfilesNotice({
  unprotected,
  activeProfileId,
  onSwitch,
  onSetPin,
}: {
  unprotected: Profile[];
  activeProfileId: string | undefined;
  onSwitch: () => void;
  onSetPin: (id: string) => void;
}) {
  const names = joinNames(unprotected.map((p) => p.name));
  const active = unprotected.find((p) => p.id === activeProfileId);
  return (
    <div
      data-testid="unprotected-profiles-notice"
      className="flex flex-wrap items-start gap-3 rounded-xl border p-3 text-sm"
      style={{ borderColor: "var(--border)", background: "var(--bg-1)", color: "var(--text-dim)" }}
    >
      <ShieldAlert size={16} aria-hidden="true" className="mt-0.5 flex-none text-warning" />
      <p className="min-w-0 flex-1">
        A kids profile can switch into <strong style={{ color: "var(--text)" }}>{names}</strong> on this website, because{" "}
        {unprotected.length === 1 ? "it has" : "they have"} no PIN. Switch to each and set a PIN in its profile sheet.
      </p>
      {active ? (
        <button type="button" onClick={() => onSetPin(active.id)} className="btn-secondary btn-sm flex-none">
          <KeyRound size={14} aria-hidden="true" /> Set a PIN for {active.name}
        </button>
      ) : (
        <button type="button" onClick={onSwitch} className="btn-secondary btn-sm flex-none">
          <Users size={14} aria-hidden="true" /> Switch profile
        </button>
      )}
    </div>
  );
}

export function ProfileSettings() {
  const { profile: activeProfile, setProfile: setActiveProfile, openSwitcher } = useProfile();
  const [profiles, setProfiles] = useState<Profile[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const { showToast } = useToast();
  // A failed load can be tried again (#1161): each attempt re-runs the effect.
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    void (async () => {
      try {
        const { profiles: fetched } = await api.getProfiles();
        setProfiles(fetched);
      } catch (err) {
        setError(userMessage(err, "Failed to load profiles"));
      } finally {
        setLoading(false);
      }
    })();
  }, [attempt]);

  // Back to the loading state, then a fresh attempt (#1161).
  const retry = () => {
    setLoading(true);
    setError(null);
    setAttempt((n) => n + 1);
  };

  const handleUpdated = (updated: Profile) => {
    setProfiles((prev) => prev.map((p) => (p.id === updated.id ? updated : p)));
    if (activeProfile?.id === updated.id) setActiveProfile(updated);
  };

  const handleDeleted = (id: string) => {
    setProfiles((prev) => prev.filter((p) => p.id !== id));
    setEditing(null);
    showToast("Profile deleted");
    if (activeProfile?.id === id) {
      // The profile we were using is gone. Forget it and take the app back to
      // the "Who's watching?" picker that can't be dismissed (the path a
      // locked profile takes). The closable switcher left the deleted id in
      // storage, so closing it had every request fail with "Profile not found".
      runtimeConfig.clearProfileId();
      void notifyServiceWorkerToInvalidateApiCache();
      window.dispatchEvent(new Event("fetch:profile-locked"));
    }
  };

  // Grown-up profiles a kids profile could switch into on this website (#1149).
  const hasKids = profiles.some((p) => p.parental?.isKidsProfile);
  const unprotected = hasKids ? profiles.filter((p) => !p.parental?.isKidsProfile && !p.hasPin) : [];

  const editingIndex = profiles.findIndex((p) => p.id === editing);
  const editingProfile = editingIndex >= 0 ? profiles[editingIndex] : undefined;

  return (
    <div className="space-y-5">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        {activeProfile ? <>You&apos;re watching as <strong>{activeProfile.name}</strong>. </> : null}
        Each profile keeps its own watch history, lists and stats. Paired TVs pick up changes here on their next sync.{" "}
        {activeProfile && (
          <Link to="/profile" className="font-medium text-accent-text underline-offset-2 hover:underline">
            See {activeProfile.name}&apos;s profile
          </Link>
        )}
      </p>

      <div className="flex flex-wrap gap-2">
        <button type="button" onClick={openSwitcher} className="btn-secondary">
          <Users size={16} /> Switch profile
        </button>
        {/* Only once the list is in: a profile made before it arrived would be
            overwritten by the older list, or hidden behind its error. */}
        {!adding && !loading && !error && (
          <button type="button" onClick={() => setAdding(true)} className="btn-secondary">
            <Plus size={16} /> Add profile
          </button>
        )}
      </div>

      {!loading && !error && unprotected.length > 0 && (
        <UnprotectedProfilesNotice
          unprotected={unprotected}
          activeProfileId={activeProfile?.id}
          onSwitch={openSwitcher}
          onSetPin={setEditing}
        />
      )}

      {profiles.some((p) => p.hasPin) && <IdleLockSetting />}

      {adding && (
        <div className="rounded-2xl border p-5" style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}>
          <CreateProfileFlow
            title="Add a profile"
            subtitle="Its own history, lists and stats, here and on every paired TV."
            headingTag="h3"
            currentProfileName={activeProfile?.name}
            // The user is in a grown-up profile here, so the Kids step is
            // always offered (#1148).
            allowKids
            onCreated={(created) => {
              setProfiles((prev) => [...prev, created]);
              showToast(`Added ${created.name}`);
              // A kids profile is made for its limits, not to be switched
              // into: close the form and open the new profile's sheet on
              // the Parental controls / Kids rules sections (#1148).
              if (created.parental?.isKidsProfile) {
                setAdding(false);
                setEditing(created.id);
              }
            }}
            onEntered={(created) => {
              setAdding(false);
              setActiveProfile(created);
            }}
            onDone={() => setAdding(false)}
            onCancel={() => setAdding(false)}
          />
        </div>
      )}

      {loading ? (
        <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
          <DotSpinner size={16} /> Loading profiles…
        </div>
      ) : error ? (
        // #1161: the shared retry card, as Stats and History already use — a
        // bare error leaves a dead section behind.
        <SectionError message={error} onRetry={retry} />
      ) : (
        <ul aria-label="Profiles" className="grid gap-3 xl:grid-cols-2">
          {profiles.map((profile, index) => (
            <ProfileCard
              key={profile.id}
              profile={profile}
              isActive={activeProfile?.id === profile.id}
              // The oldest profile is the primary one, as on the TV.
              isPrimary={index === 0}
              onEdit={() => setEditing(profile.id)}
            />
          ))}
        </ul>
      )}

      {editingProfile && (
        <ProfileSheet
          key={editingProfile.id}
          profile={editingProfile}
          isActive={activeProfile?.id === editingProfile.id}
          isPrimary={editingIndex === 0}
          isOnlyProfile={profiles.length === 1}
          otherGrownUps={profiles.filter((p) => p.id !== editingProfile.id && !p.parental?.isKidsProfile).length}
          onUpdated={handleUpdated}
          onDeleted={handleDeleted}
          onSwitch={openSwitcher}
          onClose={() => setEditing(null)}
        />
      )}
    </div>
  );
}
