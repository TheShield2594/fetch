import { useEffect, useId, useState } from "react";
import { AlertCircle, Copy } from "lucide-react";
import { api, ApiError, type Profile, runtimeConfig } from "../../api";
import { ConfirmReview } from "../ConfirmReview";
import { DotSpinner } from "../DotSpinner";
import { SelectField } from "../SelectField";
import { isOwnAddonManifestUrl } from "../../utils/ownAddon";
import { userMessage } from "../../utils/userMessage";

/**
 * Whether this browser can read the profile's addons and settings without
 * asking for its PIN: it has none, or it is the one open here (whose PIN was
 * given when it was opened). Asking the server for any other PIN profile is
 * refused, and that refusal locks the open profile too, so it isn't offered.
 */
const readableHere = (profile: Profile) => !profile.hasPin || profile.id === runtimeConfig.getProfileId();

/**
 * The profile whose addons `profile` runs: its own, or the main profile's (the
 * account's oldest, first as the server lists them) when it uses those.
 */
const addonsOwnerOf = (profile: Profile, all: Profile[]): Profile => {
  const main = all[0];
  return profile.usesPrimaryAddons && main ? main : profile;
};

/**
 * The helper's own profile's addons and TV settings, onto the helped one.
 *
 * In this order: the helper's addons, then the TV's (only to keep its own
 * Fetch addon, which is that profile's lists and nobody else's), then the
 * whole list replaced; then the helper's settings, the TV's version, and the
 * settings saved over it. The helper's own Fetch addon is left out: on
 * someone else's TV it would show the helper's lists.
 */
export async function copySetup(
  fromProfileId: string,
  toProfileId: string,
  /** Where the TV profile's addons are kept: the main profile's id when it shares them. */
  toAddonsProfileId: string = toProfileId,
  /** Where the helper's profile's addons are kept, the same way. */
  fromAddonsProfileId: string = fromProfileId,
): Promise<{ addons: number }> {
  const { addons: mine } = await api.getTvAddons(fromAddonsProfileId);
  const { addons: theirs } = await api.getTvAddons(toAddonsProfileId);
  const keep = theirs.filter((addon) => isOwnAddonManifestUrl(addon.manifestUrl, toAddonsProfileId));
  const copied = mine.filter((addon) => !isOwnAddonManifestUrl(addon.manifestUrl, fromAddonsProfileId));
  await api.replaceTvAddons(
    toAddonsProfileId,
    [...keep, ...copied].map((addon) => ({
      manifestUrl: addon.manifestUrl,
      enabled: addon.enabled,
      name: addon.name,
    })),
  );

  const { settings } = await api.getTvSettings(fromProfileId);
  const save = async () => {
    const { version } = await api.getTvSettings(toProfileId);
    await api.saveTvSettings(toProfileId, settings, version);
  };
  try {
    await save();
  } catch (err) {
    // The TV saved in between (412): this is a replace, so take its new
    // version and save over it once more.
    if (!(err instanceof ApiError && err.status === 412)) throw err;
    await save();
  }
  return { addons: copied.length };
}

export function CopySetupSection({
  profile,
  addonsProfileId = profile.id,
  deviceName,
  disabled,
  onCopied,
}: {
  /** The TV's profile, which is replaced. */
  profile: { id: string; name: string };
  /** Where its addons are kept: the main profile's id when it shares them. */
  addonsProfileId?: string;
  deviceName: string;
  disabled: boolean;
  onCopied: () => void;
}) {
  const [profiles, setProfiles] = useState<Profile[] | null>(null);
  const [allProfiles, setAllProfiles] = useState<Profile[]>([]);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [fromId, setFromId] = useState("");
  const [confirming, setConfirming] = useState(false);
  const [copying, setCopying] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState("");
  const selectId = useId();

  useEffect(() => {
    let live = true;
    api.getProfiles().then(
      ({ profiles: list }) => {
        if (!live) return;
        const mine = list.filter((p) => p.id !== profile.id);
        // Readable here with the addons it runs: a profile using a main
        // profile's addons needs that one's PIN passed too.
        const usable = (p: Profile) => readableHere(p) && readableHere(addonsOwnerOf(p, list));
        setAllProfiles(list);
        setProfiles(mine);
        const active = mine.find((p) => p.id === runtimeConfig.getProfileId() && usable(p));
        setFromId((active ?? mine.find(usable))?.id ?? "");
      },
      (err: unknown) => {
        if (live) setLoadError(userMessage(err, "Couldn't load your profiles."));
      },
    );
    return () => {
      live = false;
    };
  }, [profile.id]);

  const from = profiles?.find((p) => p.id === fromId) ?? null;

  const run = async () => {
    if (!from) return;
    setCopying(true);
    setError(null);
    setDone("");
    try {
      await copySetup(from.id, profile.id, addonsProfileId, addonsOwnerOf(from, allProfiles).id);
      setConfirming(false);
      setDone(`Copied. ${deviceName} picks up your addons and settings in a few seconds.`);
      onCopied();
    } catch (err) {
      setError(userMessage(err, "Couldn't copy your setup. Nothing may have changed, or only the addons did."));
    } finally {
      setCopying(false);
    }
  };

  if (loadError) {
    return (
      <p role="alert" className="flex items-center gap-2 text-sm text-danger">
        <AlertCircle size={16} aria-hidden="true" /> {loadError}
      </p>
    );
  }
  if (!profiles) {
    return (
      <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
        <DotSpinner size={16} /> Loading your profiles…
      </div>
    );
  }
  if (profiles.length === 0) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        You have no profile of your own to copy from.
      </p>
    );
  }

  const usable = (p: Profile) => readableHere(p) && readableHere(addonsOwnerOf(p, allProfiles));
  const lockedCount = profiles.filter((p) => !usable(p)).length;

  return (
    <div className="space-y-3">
      <p className="max-w-prose text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        Give {profile.name} the same addons and TV settings as one of your profiles. Their watch history and lists stay
        as they are.
      </p>
      <div className="flex flex-wrap items-end gap-2">
        <div className="flex min-w-[14rem] flex-col gap-1">
          <label htmlFor={selectId} className="text-xs font-semibold" style={{ color: "var(--text-dim)" }}>
            Copy from
          </label>
          <SelectField
            id={selectId}
            value={fromId}
            onChange={(event) => {
              setFromId(event.target.value);
              setConfirming(false);
            }}
            disabled={disabled || copying}
            className="w-full rounded-xl px-4 py-2.5 text-sm"
            wrapperClassName="w-full"
            chevronSize={16}
          >
            {fromId === "" && <option value="">Choose a profile</option>}
            {profiles.map((p) => (
              <option key={p.id} value={p.id} disabled={!usable(p)}>
                {readableHere(p)
                  ? usable(p)
                    ? p.name
                    : `${p.name} (uses ${addonsOwnerOf(p, allProfiles).name}'s addons, which has a PIN)`
                  : `${p.name} (has a PIN)`}
              </option>
            ))}
          </SelectField>
        </div>
        {!confirming && (
          <button
            type="button"
            className="btn-secondary disabled:opacity-50"
            disabled={disabled || !from}
            onClick={() => {
              setDone("");
              setError(null);
              setConfirming(true);
            }}
          >
            <Copy size={16} aria-hidden="true" /> Copy my setup
          </button>
        )}
      </div>
      {lockedCount > 0 && (
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          To copy from a profile with a PIN, open that profile on this website first.
        </p>
      )}
      {confirming && from && (
        <ConfirmReview
          className="space-y-3 rounded-xl border p-3"
          label={`Replace ${profile.name}'s setup?`}
          message={
            <>
              This replaces every addon and TV setting {profile.name} has on {deviceName} with yours from{" "}
              <strong>{from.name}</strong>. What they have now can&apos;t be brought back from here.
            </>
          }
          confirmLabel="Replace their setup"
          icon={<Copy size={14} />}
          onConfirm={() => void run()}
          onCancel={() => setConfirming(false)}
          busy={copying}
          disabled={disabled}
          error={error}
        />
      )}
      <p aria-live="polite" className="text-xs text-success">
        {done}
      </p>
    </div>
  );
}
