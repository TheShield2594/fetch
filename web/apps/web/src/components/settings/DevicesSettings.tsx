import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useCallback, useEffect, useRef, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { AlertCircle, AlertTriangle, Check, LogOut, Monitor, Pencil, Tv, X } from "lucide-react";
import { api, ApiError, type Device } from "../../api";
import { ConfirmReview } from "../ConfirmReview";
import { useResource } from "../../hooks/useResource";
import { useToast } from "../../hooks/useToast";
import { DEVICE_POLL_MS, deviceCheckIn } from "../../hooks/usePolledDevices";
import { CheckInStatus } from "./CheckInStatus";
import { timeAgo } from "../../utils/timeAgo";
import { deviceKind, deviceNoun, flavorLabel } from "../../utils/deviceKind";

/** A code from the pairing hub: its eight characters and four the device adds. */
const FULL_CODE_LENGTH = 12;
/** A code this website made for a device given its address, or an older device's. */
const SHORT_CODE_LENGTH = 8;

/**
 * What a person types: letters and digits, uppercased, with a dash put back
 * after every fourth character so it reads the way the TV shows it.
 */
export function formatPairingCodeInput(raw: string): string {
  const clean = raw.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, FULL_CODE_LENGTH);
  return (clean.match(/.{1,4}/g) ?? []).join("-");
}

const codeLength = (code: string) => code.replaceAll("-", "").length;

/**
 * What is left to do on the device once its code is confirmed: it shows the
 * address it was given and signs in only when someone there says it's right.
 */
export function AcceptOnDevice({ deviceName, address }: { deviceName: string; address: string }) {
  return (
    <div role="status" className="space-y-1 rounded-xl border px-3 py-2.5 text-sm border-line-strong bg-page-1">
      <p className="font-medium text-ink">One more step on {deviceName}</p>
      <p className="leading-relaxed text-ink-dim">
        It shows an address. If it is <strong className="break-all font-mono text-ink">{address}</strong>, choose{" "}
        <strong>Sign in</strong> there. If it is any other address, choose <strong>Cancel</strong>.
      </p>
    </div>
  );
}

const INPUT =
  "h-9 w-full min-w-0 rounded-lg border px-2.5 text-sm field-control";
/** A 44px floor under a finger (WCAG 2.5.8 and Apple's minimum); a mouse keeps the compact size. */
const COARSE_TARGET = "[@media(pointer:coarse)]:min-h-11";

/**
 * The code box: confirms the code a TV is showing, which signs that TV in with
 * a token of its own. Shared by Settings and the `/pair` page a TV's QR code
 * opens.
 */
export function PairingCodeForm({
  initialCode = "",
  onPaired,
}: {
  initialCode?: string;
  /** `acceptAddress`: the device still asks for this address to be accepted (`AcceptOnDevice`). */
  onPaired: (deviceName: string, acceptAddress?: string) => void;
}) {
  const [code, setCode] = useState(() => formatPairingCodeInput(initialCode));
  const [name, setName] = useState("");
  const [saving, setSaving] = useState(false);
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  // Which field the error is about, so it sits under that one and is read with it.
  const [errorField, setErrorField] = useState<"code" | "password">("code");
  // Eight characters were typed of a code that has more on any current device.
  const [needsRest, setNeedsRest] = useState(false);
  const codeRef = useRef<HTMLInputElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);

  const passwordProblem = (message: string) => {
    setErrorField("password");
    setError(message);
    passwordRef.current?.focus();
  };

  const confirm = async (shortCode: boolean) => {
    const typed = codeLength(code);
    if (typed !== SHORT_CODE_LENGTH && typed !== FULL_CODE_LENGTH) {
      // Said, rather than a button that silently does nothing.
      setErrorField("code");
      setError(typed === 0 ? "Type the code the TV or computer shows." : `The code has 12 characters (8 on some devices); this has ${typed}.`);
      return;
    }
    if (!password) {
      passwordProblem("Type your password.");
      return;
    }
    setSaving(true);
    setError(null);
    setErrorField("code");
    setNeedsRest(false);
    try {
      const { deviceName, acceptAddress } = await api.confirmPairing({
        code,
        name: name.trim() || undefined,
        currentPassword: password,
        ...(shortCode ? { shortCode } : {}),
      });
      setPassword("");
      setCode("");
      setName("");
      // An answer with no name still signed a device in: say so rather than
      // clearing the form in silence.
      onPaired(deviceName?.trim() || name.trim() || "Your device", acceptAddress);
    } catch (err) {
      if (err instanceof ApiError && err.code === "pairing_check_needed") {
        setNeedsRest(true);
        setError("The code on the device has four more characters. Add them to the end.");
        codeRef.current?.focus();
        return;
      }
      if (err instanceof ApiError && err.code === "password_incorrect") {
        // The device wasn't touched, so the way in for an older one stays offered.
        if (shortCode) setNeedsRest(true);
        passwordProblem("That password is incorrect.");
        return;
      }
      setError(
        err instanceof ApiError && err.status === 404
          ? "That code is wrong or has expired. Check the TV or computer for the current one."
          : userMessage(err, "Couldn't confirm the code. Try again in a moment.")
      );
    } finally {
      setSaving(false);
    }
  };

  const submit = (e: FormEvent) => {
    e.preventDefault();
    void confirm(false);
  };

  return (
    <form onSubmit={submit} className="flex max-w-3xl flex-col gap-2">
      {/* Stacked on a phone, which is where a TV's QR code sends people: in one
          wrapping row the name field shrank to a few pixels ("Na"). One row
          from `sm` up, the name field taking the room the code leaves.
          On a phone the row dissolves (`contents`) so the hint and any error
          can sit straight under the code field they are about, by `order`,
          instead of under the full-width button below the name. */}
      <div data-testid="pairing-controls" className="contents sm:order-1 sm:flex sm:flex-row sm:flex-wrap sm:items-end sm:gap-2">
        {/* Labels that stay once typing starts: a placeholder alone was the
            only thing saying what each field was for. */}
        <label className="order-1 flex flex-col gap-1 sm:w-56 sm:flex-none">
          <span className="text-xs font-semibold text-ink-dim">Code on the device</span>
          <input
            ref={codeRef}
            type="text"
            value={code}
            onChange={(e) => setCode(formatPairingCodeInput(e.target.value))}
            placeholder="ABCD-EFGH-JKMN"
            autoComplete="off"
            autoCapitalize="characters"
            spellCheck={false}
            aria-describedby={error && errorField === "code" ? "pairing-code-hint pairing-code-error" : "pairing-code-hint"}
            aria-invalid={error && errorField === "code" ? true : undefined}
            className={`${INPUT} ${COARSE_TARGET} num w-full tracking-[0.12em] border-line-field text-ink bg-page-1`}
          />
        </label>
        <label className="order-4 flex flex-col gap-1 sm:min-w-[10rem] sm:flex-1">
          <span className="text-xs font-semibold text-ink-dim">
            Name <span className="font-normal text-ink-mute">(optional)</span>
          </span>
          <input
            type="text"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Living room"
            maxLength={80}
            // Beside a password, a browser would take it for the username.
            autoComplete="off"
            className={`${INPUT} ${COARSE_TARGET} w-full border-line-field text-ink bg-page-1`}
          />
        </label>
        <label className="order-5 flex flex-col gap-1 sm:min-w-[10rem] sm:flex-1">
          <span className="text-xs font-semibold text-ink-dim">Your password</span>
          <input
            ref={passwordRef}
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            autoComplete="current-password"
            maxLength={256}
            aria-required="true"
            aria-describedby={error && errorField === "password" ? "pairing-password-error" : undefined}
            aria-invalid={error && errorField === "password" ? true : undefined}
            className={`${INPUT} ${COARSE_TARGET} w-full border-line-field text-ink bg-page-1`}
          />
        </label>
        <button
          type="submit"
          disabled={saving}
          // The fields' height, so the row reads as one control.
          className={`btn-primary order-7 h-9 w-full px-4 py-0 text-sm sm:w-auto sm:flex-none ${COARSE_TARGET}`}
        >
          {saving ? <DotSpinner size={14} /> : <Check size={14} />} Sign in device
        </button>
      </div>
      <p id="pairing-code-hint" className="order-2 text-xs text-ink-mute">
        The letters and numbers the TV or computer shows, all of them. The dashes fill themselves in.
      </p>
      {error && (
        <p id={`pairing-${errorField}-error`} role="alert" className={`${errorField === "code" ? "order-3" : "order-6 sm:order-3"} flex items-center gap-1.5 text-xs text-danger`}>
          <AlertCircle size={13} /> {error}
        </p>
      )}
      {needsRest && codeLength(code) === SHORT_CODE_LENGTH && (
        // An app from before the last four can still sign in, but only on the
        // person's word: the website can't tell, and the hub's isn't enough.
        <p className="order-3 text-xs text-ink-dim">
          An older Fetch app shows only eight.{" "}
          <button type="button" disabled={saving} onClick={() => void confirm(true)} className={`underline underline-offset-2 text-accent-text ${COARSE_TARGET}`}>
            It shows only these eight
          </button>
        </p>
      )}
    </form>
  );
}

/**
 * What the TV said about itself: the build it runs, how its last sync went,
 * and who is on it. Every field is optional, so an older API (or a TV that has
 * not reported yet) shows only what it has. The one device list (#1050): what
 * the old Synced data screen showed — the build's flavour, the sync error and
 * the too-old warning (#639) — lives on this row too.
 */
function DeviceDetails({ device, minTvApp }: { device: Device; minTvApp?: string | undefined }) {
  const build = [
    device.appVersion ? `v${device.appVersion}` : null,
    device.flavor ? flavorLabel(device.flavor) : null,
  ]
    .filter((fact): fact is string => Boolean(fact))
    .join(" · ");
  const sync =
    device.lastSyncOk === true && device.lastSyncAt
      ? { tone: "ok" as const, text: `Synced ${timeAgo(device.lastSyncAt)}` }
      : device.lastSyncOk === false
        ? {
            tone: "fail" as const,
            // #1050: the error itself gets its own line, as the old overview showed it.
            text: `Last sync failed${device.lastSyncAt ? ` ${timeAgo(device.lastSyncAt)}` : ""}`,
          }
        : device.lastSyncOk === null
          ? { tone: "none" as const, text: "Hasn't synced yet" }
          : null;
  const others = (device.profiles ?? []).map((p) => p.name);
  const facts = [
    build || null,
    device.currentProfile ? `Using ${device.currentProfile.name}` : null,
    others.length > 0 ? `Profiles: ${others.join(", ")}` : null,
  ].filter((fact): fact is string => Boolean(fact));
  const failing = device.lastSyncOk === false;
  const warned = device.appTooOld === true;
  const errored = failing && Boolean(device.lastSyncError);
  if (!sync && facts.length === 0 && !warned && !errored) return null;
  return (
    <div className="mt-1 space-y-0.5 pl-[30px] text-xs text-ink-mute">
      {sync && (
        <p className={sync.tone === "fail" ? "text-danger" : sync.tone === "ok" ? "text-success" : undefined}>
          {sync.text}
        </p>
      )}
      {facts.length > 0 && <p>{facts.join(" · ")}</p>}
      {warned && (
        <p className="flex items-start gap-1.5 text-danger">
          <AlertTriangle size={13} className="mt-0.5 flex-none" aria-hidden="true" />
          <span>
            Update Fetch on this {deviceNoun(device)}{minTvApp ? ` to ${minTvApp} or newer` : ""}: this server no longer syncs with its
            version.
          </span>
        </p>
      )}
      {errored && (
        <p className="flex items-start gap-1.5 text-danger">
          <AlertTriangle size={13} className="mt-0.5 flex-none" aria-hidden="true" />
          <span className="break-words font-mono">{device.lastSyncError}</span>
        </p>
      )}
    </div>
  );
}

/** The API keeps the first 80 characters of a device name; the field says so up front. */
const MAX_DEVICE_NAME_LENGTH = 80;

/** How long a pairing is watched settling in: enough for a TV to sign in and sync, no longer. */
const PAIR_WATCH_MS = 5 * 60 * 1000;

/** #1044: a pairing being watched settle in, and how far it has got. */
type DeviceWatch = { pairedName: string; knownIds: Set<string>; deadline: number; settled: boolean };

/**
 * The device a pairing added: the row whose id wasn't in the list before, or —
 * if the list was stale — the newest one, falling back to the paired name.
 */
function findWatchedDevice(devices: Device[], watch: DeviceWatch): Device | null {
  const newestOf = (list: Device[]) =>
    list.reduce<Device | null>(
      (newest, d) => (!newest || new Date(d.createdAt) > new Date(newest.createdAt) ? d : newest),
      null
    );
  const fresh = devices.filter((d) => !watch.knownIds.has(d.id));
  return newestOf(fresh) ?? devices.find((d) => d.name === watch.pairedName) ?? newestOf(devices);
}

function DeviceRow({
  device,
  minTvApp,
  onRevoked,
  onRenamed,
  watching = false,
}: {
  device: Device;
  /** The oldest TV app this server serves, for the too-old warning. Absent from an older API. */
  minTvApp?: string | undefined;
  onRevoked: (id: string) => void;
  onRenamed: (device: Device) => void;
  watching?: boolean;
}) {
  const [confirming, setConfirming] = useState(false);
  const [revoking, setRevoking] = useState(false);
  const [editing, setEditing] = useState(false);
  const [draftName, setDraftName] = useState(device.name);
  const [renaming, setRenaming] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const revoke = async () => {
    setRevoking(true);
    setError(null);
    try {
      await api.revokeDevice(device.id);
      onRevoked(device.id);
    } catch (err) {
      setError(userMessage(err, "Could not revoke this device."));
      setRevoking(false);
    }
  };

  const startEditing = () => {
    setDraftName(device.name);
    setError(null);
    setConfirming(false);
    setEditing(true);
  };

  const rename = async (e: FormEvent) => {
    e.preventDefault();
    const name = draftName.trim();
    if (!name) return;
    if (name === device.name) {
      setEditing(false);
      return;
    }
    setRenaming(true);
    setError(null);
    try {
      const { device: updated } = await api.renameDevice(device.id, name);
      onRenamed(updated);
      setEditing(false);
    } catch (err) {
      setError(userMessage(err, "Could not rename this device."));
    } finally {
      setRenaming(false);
    }
  };

  // #1043: a computer running the desktop app is shown as one, not as a TV.
  const Icon = deviceKind(device) === "computer" ? Monitor : Tv;
  return (
    <li className="rounded-xl border px-3 py-2.5 border-line bg-page-1">
      <div className="flex items-center gap-3">
        <Icon size={18} className="flex-none text-ink-mute" aria-hidden="true" />
        {editing ? (
          <form onSubmit={rename} className="flex min-w-0 flex-1 items-center gap-1">
            <input
              // eslint-disable-next-line jsx-a11y/no-autofocus -- opened by the Rename button, so focus belongs here
              autoFocus
              value={draftName}
              onChange={(e) => setDraftName(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Escape") {
                  e.stopPropagation();
                  setEditing(false);
                }
              }}
              maxLength={MAX_DEVICE_NAME_LENGTH}
              aria-label={`New name for ${device.name}`}
              className={`${INPUT} border-line-field text-ink bg-page-1`}
            />
            <button type="submit" disabled={renaming || !draftName.trim()} aria-label="Save name" className="btn-secondary btn-sm flex-none">
              {renaming ? <DotSpinner size={14} /> : <Check size={14} />}
            </button>
            <button
              type="button"
              onClick={() => setEditing(false)}
              aria-label="Cancel renaming"
              className="tap-target rounded-lg p-1.5 hover:bg-[var(--surface-strong)] text-ink-mute"
            >
              <X size={16} />
            </button>
          </form>
        ) : (
          <>
            <div className="min-w-0 flex-1">
              <p className="truncate text-sm font-medium text-ink">{device.name}</p>
              {watching ? (
                // #1044: the new TV's first minutes, live, in place of the last-seen line.
                <CheckInStatus device={device} />
              ) : (
                <p className="text-xs text-ink-mute">
                  {device.lastSeenAt ? `Last seen ${timeAgo(device.lastSeenAt)}` : "Not seen since pairing"} · paired{" "}
                  {new Date(device.createdAt).toLocaleDateString()}
                </p>
              )}
            </div>
            <div className="flex flex-none items-center gap-1">
              <button
                type="button"
                onClick={startEditing}
                aria-label={`Rename ${device.name}`}
                className="tap-target rounded-lg p-1.5 hover:bg-[var(--surface-strong)] text-ink-mute"
              >
                <Pencil size={16} />
              </button>
              <button
                type="button"
                onClick={() => {
                  setError(null);
                  setConfirming(true);
                }}
                disabled={confirming}
                aria-label={`Revoke ${device.name}`}
                className="btn-secondary btn-sm"
              >
                Revoke
              </button>
            </div>
          </>
        )}
      </div>
      {!editing && <DeviceDetails device={device} minTvApp={minTvApp} />}
      {confirming && !editing ? (
        <ConfirmReview
          label={`Sign out ${device.name}?`}
          message={
            <>
              Sign out <strong>{device.name}</strong>? It stops syncing at once, and has to be paired again with a new
              code to come back. Other devices aren&apos;t affected.
            </>
          }
          confirmLabel="Sign out"
          icon={<LogOut size={14} />}
          onConfirm={() => void revoke()}
          onCancel={() => setConfirming(false)}
          busy={revoking}
          error={error}
        />
      ) : (
        error && <p role="alert" className="mt-1.5 text-xs text-danger">{error}</p>
      )}
    </li>
  );
}

/**
 * How a TV or a computer is signed in, said once for the empty state, the
 * "another" box and `/tv/setup`. The two apps keep it in different menus (#1043).
 */
export const PAIR_HOW_TO = (
  <>
    On a TV, open <strong>Settings → Account → Fetch website</strong>. On a computer, open <strong>Settings › Account</strong>{" "}
    in the Fetch desktop app and choose <strong>Pair with a Fetch website</strong>. Either shows a code: type it here
    (on a TV you can also scan its QR code with your phone). Each device gets its own sign-in, so signing one out
    leaves the others alone.
  </>
);

/**
 * The TV page's list: the TVs signed in to this account, each with its own
 * token. With none, the empty state holds the pairing box; with some, it sits
 * under them as "Sign in another TV".
 */
const NO_DEVICES: Device[] = [];
const fetchDevices = () => api.getDevices();

export function DevicesSettings() {
  const listed = useResource(fetchDevices, "Failed to load devices");
  const devices = listed.data?.devices ?? NO_DEVICES;
  /** The oldest TV app this server serves, shown in the too-old warning. */
  const minTvApp = listed.data?.minTvApp;
  const { setData } = listed;
  const setDevices = useCallback(
    (update: (prev: Device[]) => Device[]) => setData((prev) => prev && { ...prev, devices: update(prev.devices) }),
    [setData]
  );
  const loading = !listed.data && !listed.error;
  const error = listed.data ? null : listed.error;
  const { showToast } = useToast();
  const [confirmingAll, setConfirmingAll] = useState(false);
  const [signingOutAll, setSigningOutAll] = useState(false);
  const [allError, setAllError] = useState<string | null>(null);

  const signOutAll = async () => {
    setSigningOutAll(true);
    setAllError(null);
    try {
      const { count } = await api.revokeAllDevices();
      setDevices(() => []);
      setConfirmingAll(false);
      showToast(count === 1 ? "1 device was signed out" : `${count} devices were signed out`);
    } catch (err) {
      setAllError(userMessage(err, "Could not sign out the devices."));
    } finally {
      setSigningOutAll(false);
    }
  };

  // The pairing watch below asks again in the background. Its answer replaces
  // the list in place; a failed check is left for the next one rather than
  // swapping the list for an error card every few seconds.
  const poll = useCallback(async (live: () => boolean) => {
    try {
      const fetched = await api.getDevices();
      if (live()) setData(fetched);
    } catch {
      // The next check, or the end of the watch, settles it.
    }
  }, [setData]);

  // #1044: watch a pairing settle in. The new TV takes a minute to check in and
  // sync, so the list keeps asking — while the tab is visible — until it has
  // (or its sync failed, or five minutes pass), and its row shows the tick.
  const [watching, setWatching] = useState<DeviceWatch | null>(null);
  const watchedDevice = watching ? findWatchedDevice(devices, watching) : null;

  useEffect(() => {
    if (!watching) return;
    let cancelled = false;
    const live = () => !cancelled;
    if (!watching.settled) void poll(live);
    const timer = window.setInterval(() => {
      if (Date.now() > watching.deadline) {
        setWatching(null);
        return;
      }
      // Not while the tab is hidden, and not once the answer has arrived.
      if (!watching.settled && document.visibilityState !== "hidden") void poll(live);
    }, DEVICE_POLL_MS);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [watching, poll]);

  // The answer arrived: stop asking, keep the row's tick until the time limit ends the watch.
  useEffect(() => {
    if (!watching || watching.settled || !watchedDevice) return;
    if (Date.now() > watching.deadline) {
      setWatching(null);
      return;
    }
    const state = deviceCheckIn(watchedDevice);
    if (state === "synced" || state === "failed") setWatching({ ...watching, settled: true });
  }, [watching, watchedDevice]);

  const [accept, setAccept] = useState<{ deviceName: string; address: string } | null>(null);

  const pairForm = (
    <PairingCodeForm
      onPaired={(deviceName, acceptAddress) => {
        setAccept(acceptAddress ? { deviceName, address: acceptAddress } : null);
        showToast(acceptAddress ? `Code confirmed. Finish on ${deviceName}` : `${deviceName} is signed in`);
        setWatching({
          pairedName: deviceName,
          knownIds: new Set(devices.map((d) => d.id)),
          deadline: Date.now() + PAIR_WATCH_MS,
          settled: false,
        });
      }}
    />
  );

  // Kept until the new device has checked in, which it can only do once accepted.
  const acceptNote = accept && !(watchedDevice && watching?.knownIds.has(watchedDevice.id) === false) && (
    <AcceptOnDevice {...accept} />
  );

  return (
    <div className="space-y-4">
      {acceptNote}
      {loading ? (
        <div className="flex items-center gap-2 text-sm text-ink-dim">
          <DotSpinner size={16} /> Loading devices…
        </div>
      ) : error ? (
        // #1161: the shared retry card — a bare error leaves a dead section
        // behind. Retry goes back to the loading state and runs the load again.
        <SectionError
          message={error}
          onRetry={listed.reload}
        />
      ) : devices.length === 0 ? (
        // The empty state is where pairing happens, rather than a sentence
        // pointing somewhere else to do it.
        <div
          className="space-y-4 rounded-2xl border p-5 sm:p-6 border-line bg-surface"
        >
          <div className="flex items-start gap-4">
            <span
              aria-hidden="true"
              className="flex h-12 w-12 flex-none items-center justify-center rounded-2xl bg-surface-strong [color:rgb(var(--accent-rgb))]"
            >
              <Tv size={24} />
            </span>
            <div className="min-w-0">
              <p className="text-base font-semibold text-ink">No TV or computer is signed in yet</p>
              <p className="mt-1 text-sm leading-relaxed text-ink-dim">
                {PAIR_HOW_TO}
              </p>
            </div>
          </div>
          {pairForm}
        </div>
      ) : (
        <ul className="space-y-2" aria-label="Signed-in devices">
          {devices.map((device) => (
            <DeviceRow
              key={device.id}
              device={device}
              minTvApp={minTvApp}
              watching={watchedDevice?.id === device.id}
              onRevoked={(id) => {
                setDevices((prev) => prev.filter((d) => d.id !== id));
                showToast(`${device.name} was signed out`);
              }}
              onRenamed={(updated) => setDevices((prev) => prev.map((d) => (d.id === updated.id ? { ...d, ...updated } : d)))}
            />
          ))}
        </ul>
      )}

      {!loading && !error && devices.length > 0 && (
        <div className="space-y-2 border-t pt-4 border-line">
          <p className="text-sm font-semibold text-ink">Sign in another TV or computer</p>
          <p className="text-sm leading-relaxed text-ink-dim">{PAIR_HOW_TO}</p>
          {pairForm}
        </div>
      )}
      {/* The form stays reachable when the list can't be read. */}
      {!loading && error && pairForm}

      {/* For a TV that was lost, sold or left signed in somewhere: every
          one at once, rather than a Revoke per row. */}
      {!loading && !error && devices.length > 1 && (
        confirmingAll ? (
          <ConfirmReview
            label="Sign out all devices?"
            message={
              <>
                Sign out all {devices.length} TVs and computers? Each one stops syncing at once and has to be paired
                again with a new code. Browsers stay signed in.
              </>
            }
            confirmLabel="Sign out all devices"
            icon={<LogOut size={14} />}
            onConfirm={() => void signOutAll()}
            onCancel={() => setConfirmingAll(false)}
            busy={signingOutAll}
            error={allError}
          />
        ) : (
          <button type="button" onClick={() => setConfirmingAll(true)} className="btn-secondary btn-sm">
            <LogOut size={14} /> Sign out all devices
          </button>
        )
      )}
    </div>
  );
}
