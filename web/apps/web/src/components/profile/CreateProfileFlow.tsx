import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useCallback, useEffect, useId, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, ArrowRight, Check } from "lucide-react";
import { isValidPinFormat, MAX_PIN_LENGTH, MIN_PIN_LENGTH, PIN_FORMAT_ERROR } from "@fetch/shared/pin";
import { api, type Profile, runtimeConfig } from "../../api";
import { SECTION_TITLE } from "../typography";
import { ProfileAvatar } from "../ProfileAvatar";
import { AvatarPicker, type AvatarChoice } from "./AvatarPicker";
import { PinField } from "./PinField";

/**
 * Starts a request flow and returns whether it is still the one that counts.
 * A flow is overtaken by the next one, by closing the surface it started on,
 * or by leaving the form it started from; its late answer must then change
 * nothing.
 */
export type StartFlow = () => () => boolean;

/** A flow tracker for a caller that has none of its own: overtaken by the next flow or by unmounting. */
function useOwnFlows(): StartFlow {
  const flow = useRef(0);
  useEffect(() => () => {
    flow.current += 1;
  }, []);
  return useCallback(() => {
    flow.current += 1;
    const id = flow.current;
    return () => flow.current === id;
  }, []);
}

const LABEL_CLASS = "block text-xs font-semibold";
const INPUT_CLASS = "w-full rounded-xl border px-4 py-3 text-sm field-control";
const INPUT_STYLE = { borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" };

/**
 * Switches this browser into `profile`: checks its PIN (or its absence) for a
 * profile token, then makes it the active one. Resolves to false when the flow
 * was overtaken meanwhile, in which case nothing changed.
 *
 * POST /profiles mints no profile token, and the cookie (if any) holds the
 * previous profile's. Without a fresh one, the first request as a
 * PIN-protected profile 401s and drops the user straight back to "Who's
 * watching?" to type the PIN they set a second ago. The token comes back as an
 * HttpOnly cookie the API sets, so the page never holds it.
 */
async function enterNewProfile(profile: Profile, pin: string, isCurrent: () => boolean): Promise<boolean> {
  try {
    await api.verifyProfile(profile.id, pin || undefined);
  } catch {
    // The profile exists either way; worst case the shell asks for the PIN
    // once. A previous profile's token is signed for that profile and opens
    // nothing here.
  }
  if (!isCurrent()) return false;
  runtimeConfig.setProfileId(profile.id);
  return true;
}

// Worded like the sheet's Parental controls switch (#1148).
const KIDS_STEP_DESC = "Titles up to parental guidance on the TV; you can change the limits next.";

/**
 * Making a profile, the one way it is done everywhere: "Who's watching?", the
 * first run, and Settings → Profiles.
 *
 * A name, a picture and colour, an optional Kids step, and an optional PIN
 * typed twice. Then, unless this is the household's first profile (which is
 * entered at once, as there is nobody else to be), it asks whether to switch
 * to the new profile now.
 */
export function CreateProfileFlow({
  title,
  subtitle,
  headingTag: Heading = "h2",
  startFlow: startFlowProp,
  enterImmediately = false,
  currentProfileName,
  allowKids = false,
  onCreated,
  onEntered,
  onDone,
  onCancel,
}: {
  title: string;
  subtitle: string;
  headingTag?: "h1" | "h2" | "h3" | undefined;
  startFlow?: StartFlow | undefined;
  /** Skip the question and switch straight in: the first profile on a new install. */
  enterImmediately?: boolean | undefined;
  /** Who the browser is now, for "Stay as …". */
  currentProfileName?: string | undefined;
  /**
   * Offer the Kids step (#1148). Only where a grown-up profile already exists:
   * the server answers 409 for a kids profile with no grown-up (#980), and the
   * household's first profile can't be one.
   */
  allowKids?: boolean | undefined;
  /** The profile exists. Called before the switch question, so a list can show it at once. */
  onCreated?: ((profile: Profile) => void) | undefined;
  /** The browser has switched into the new profile. */
  onEntered: (profile: Profile) => void;
  /** Answered "not now": the profile exists, nothing else changed. */
  onDone?: (() => void) | undefined;
  onCancel?: (() => void) | undefined;
}) {
  const ownFlows = useOwnFlows();
  const startFlow = startFlowProp ?? ownFlows;
  const [name, setName] = useState("");
  const [look, setLook] = useState<AvatarChoice>({ avatarColorHex: null, avatarId: null });
  const [pin, setPin] = useState("");
  const [confirmPin, setConfirmPin] = useState("");
  const [kids, setKids] = useState(false);
  const [creating, setCreating] = useState(false);
  const [entering, setEntering] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [created, setCreated] = useState<Profile | null>(null);
  const nameId = useId();
  const pinId = useId();
  const pinHintId = useId();
  const confirmId = useId();
  const kidsId = useId();

  const wantsPin = pin.length > 0;
  const pinsMatch = !wantsPin || pin === confirmPin;

  const submit = async (e?: FormEvent) => {
    e?.preventDefault();
    const trimmedName = name.trim();
    if (!trimmedName || creating) return;
    if (wantsPin && !isValidPinFormat(pin)) {
      setError(`${PIN_FORMAT_ERROR}.`);
      return;
    }
    if (!pinsMatch) {
      setError("The two PINs don't match. Type the same PIN in both.");
      return;
    }

    const isCurrent = startFlow();
    setCreating(true);
    setError(null);
    try {
      const { profile } = await api.createProfile({
        name: trimmedName,
        pin: pin || undefined,
        // The API applies the kids preset itself (parseProfileAttributes), so
        // the one flag is all a kids profile needs (#1148).
        ...(kids ? { parental: { isKidsProfile: true } } : {}),
        ...(look.avatarId ? { avatarId: look.avatarId } : {}),
        ...(look.avatarColorHex ? { avatarColorHex: look.avatarColorHex } : {}),
      });
      if (!enterImmediately) {
        if (!isCurrent()) return;
        onCreated?.(profile);
        setCreated(profile);
        return;
      }
      // Closed, cancelled or overtaken meanwhile: the profile exists, but the
      // user has moved on, so the active profile and its token stay as they are.
      if (await enterNewProfile(profile, pin, isCurrent)) onEntered(profile);
    } catch (err) {
      if (isCurrent()) setError(userMessage(err, "Could not create the profile."));
    } finally {
      setCreating(false);
    }
  };

  const switchNow = async () => {
    if (!created) return;
    const isCurrent = startFlow();
    setEntering(true);
    try {
      if (await enterNewProfile(created, pin, isCurrent)) onEntered(created);
    } finally {
      setEntering(false);
    }
  };

  if (created) {
    return (
      <div className="space-y-5 text-center">
        <div className="flex justify-center">
          <ProfileAvatar profile={created} size="xl" />
        </div>
        <div>
          <Heading className={SECTION_TITLE} style={{ color: "var(--text)" }}>{created.name} is ready</Heading>
          <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-mute)" }}>
            Switch to {created.name} now?{created.hasPin ? " The PIN you just set opens it from now on." : ""}
          </p>
        </div>
        <div className="flex flex-col gap-2 sm:flex-row">
          <button type="button" onClick={() => onDone?.()} className="btn-secondary btn-lg flex-1">
            {currentProfileName ? `Stay as ${currentProfileName}` : "Not now"}
          </button>
          <button type="button" onClick={() => void switchNow()} disabled={entering} className="btn-primary btn-lg flex-1">
            {entering ? <DotSpinner size={16} /> : <ArrowRight size={16} />} Switch to {created.name}
          </button>
        </div>
      </div>
    );
  }

  const preview = { name: name.trim() || "?", ...look };

  return (
    <form onSubmit={submit} className="space-y-5">
      <div>
        <Heading className={SECTION_TITLE} style={{ color: "var(--text)" }}>{title}</Heading>
        <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-mute)" }}>{subtitle}</p>
      </div>

      <div className="flex items-center gap-4">
        <ProfileAvatar profile={preview} size="lg" />
        {/* Visible labels rather than placeholders, which vanished on the first keystroke. */}
        <div className="min-w-0 flex-1">
          <label htmlFor={nameId} className={LABEL_CLASS} style={{ color: "var(--text)" }}>Profile name</label>
          <input
            id={nameId}
            autoFocus
            type="text"
            value={name}
            maxLength={40}
            onChange={(e) => setName(e.target.value)}
            className={`mt-1.5 ${INPUT_CLASS}`}
            style={INPUT_STYLE}
          />
        </div>
      </div>

      <AvatarPicker value={look} onChange={setLook} />

      {allowKids && (
        // The same switch the sheet's Parental controls section uses, so a
        // child's profile is one step here rather than create, Edit, toggle
        // (#1148). The server applies the kids preset to it.
        <label
          htmlFor={kidsId}
          className="flex cursor-pointer items-start gap-3 rounded-xl border p-4 transition-colors hover:bg-[var(--surface-strong)]"
          style={{ borderColor: "var(--border)", background: "var(--surface)" }}
        >
          <input
            id={kidsId}
            type="checkbox"
            role="switch"
            checked={kids}
            onChange={(e) => setKids(e.target.checked)}
            className="switch-control mt-0.5"
          />
          {/* The title sits directly under the label so jsx-a11y's label rule
              can see it — SwitchRow clears the same check through its
              conditional description — and the description stacks beneath. */}
          <span className="block text-sm font-medium" style={{ color: "var(--text)" }}>
            Kids profile
            <span className="mt-0.5 block text-xs font-normal" style={{ color: "var(--text-mute)" }}>{KIDS_STEP_DESC}</span>
          </span>
        </label>
      )}

      <div className="space-y-3">
        <div>
          <label htmlFor={pinId} className={LABEL_CLASS} style={{ color: "var(--text)" }}>
            PIN <span className="font-normal" style={{ color: "var(--text-mute)" }}>(optional)</span>
          </label>
          <p id={pinHintId} className="mt-0.5 text-xs" style={{ color: "var(--text-mute)" }}>
            {MIN_PIN_LENGTH}–{MAX_PIN_LENGTH} digits. Asked for whenever someone opens this profile, here and on the TV.
          </p>
          <div className="mt-2">
            {/* The same 4–8 digit rule the API enforces and the TV keypad asks
                for, checked on submit so the message says "digits" rather than
                the browser's generic one. */}
            <PinField
              id={pinId}
              label="PIN"
              value={pin}
              onChange={(next) => {
                setPin(next);
                if (!next) setConfirmPin("");
              }}
              onReject={() => setError(`${PIN_FORMAT_ERROR}.`)}
              describedBy={pinHintId}
              autoComplete="new-password"
            />
          </div>
        </div>
        {wantsPin && (
          <div>
            <label htmlFor={confirmId} className={LABEL_CLASS} style={{ color: "var(--text)" }}>Type the PIN again</label>
            <div className="mt-2 flex items-center gap-3">
              <PinField
                id={confirmId}
                label="Type the PIN again"
                value={confirmPin}
                onChange={setConfirmPin}
                length={pin.length}
                invalid={confirmPin.length === pin.length && !pinsMatch}
                autoComplete="new-password"
              />
              {confirmPin.length === pin.length && pinsMatch && pin.length >= MIN_PIN_LENGTH && (
                <Check size={18} className="flex-none text-success" aria-label="PINs match" />
              )}
            </div>
          </div>
        )}
      </div>

      {error && (
        <p role="alert" className="flex items-start gap-2 text-sm text-danger"><AlertCircle size={16} className="mt-0.5 flex-none" /> {error}</p>
      )}
      <div className="flex gap-2">
        {onCancel && (
          <button type="button" onClick={onCancel} className="btn-secondary btn-lg flex-1">
            Cancel
          </button>
        )}
        <button type="submit" disabled={creating || !name.trim()} className="btn-primary btn-lg flex-1">
          {creating ? <><DotSpinner size={16} /> Creating…</> : <>Create <ArrowRight size={16} /></>}
        </button>
      </div>
    </form>
  );
}
