import { type ReactNode, useCallback, useContext, useEffect, useRef, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router";
import { AlertCircle, ArrowLeft, ArrowRight, Check, CheckCircle2, ChevronLeft, Monitor, Tv } from "lucide-react";
import { DotSpinner } from "../components/DotSpinner";
import { api, type Device } from "../api";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { PairingCodeForm } from "../components/settings/DevicesSettings";
import { MediaServersSettings } from "../components/settings/MediaServersSettings";
import { HomeRowsPreview } from "../components/tv/HomeRowsPreview";
import { ProviderKeysSettings } from "../components/tv/ProviderKeysSettings";
import { TvAddonsSettings } from "../components/tv/TvAddonsSettings";
import { TvSettingsForm } from "../components/tv/TvSettingsForm";
import { KICKER, SECTION_TITLE } from "../components/typography";
import { ProfileContext } from "../hooks/useProfile";
import { timeAgo } from "../utils/timeAgo";

export type TvSetupStepId = "pair" | "sources" | "metadata" | "experience";

/**
 * The steps of `/tv/setup`, in the order the TV's and the desktop app's own
 * first run asks them (Server, Sources, Metadata, Experience), so the website
 * can finish what was started on the remote, or do it all from a phone.
 */
export const TV_SETUP_STEPS: { id: TvSetupStepId; label: string; title: string }[] = [
  { id: "pair", label: "Pair", title: "Pair your TV or computer" },
  { id: "sources", label: "Sources", title: "Sources" },
  { id: "metadata", label: "Metadata", title: "Metadata and accounts" },
  { id: "experience", label: "Experience", title: "Experience and look" },
];

/** The step a `?step=` names; anything else starts at the beginning. */
export function setupStepFrom(param: string | null): TvSetupStepId {
  return TV_SETUP_STEPS.find((step) => step.id === param)?.id ?? "pair";
}

/** How often the Pair step asks whether a device has checked in. */
export const DEVICE_POLL_MS = 5000;

/**
 * What kind of device it is, from the build it last reported: the desktop app
 * reports `desktop`, the TV app its `full` or `playstore` build. Null until it
 * has reported once.
 */
export function deviceKind(device: Pick<Device, "flavor">): "tv" | "computer" | null {
  if (!device.flavor) return null;
  return device.flavor === "desktop" ? "computer" : "tv";
}

export type DeviceCheckIn = "waiting" | "seen" | "synced" | "failed";

/** Where a device is in its first minutes: not heard from, heard from, synced, or its sync failed. */
export function deviceCheckIn(device: Pick<Device, "lastSeenAt" | "lastSyncOk">): DeviceCheckIn {
  if (device.lastSyncOk === true) return "synced";
  if (device.lastSyncOk === false) return "failed";
  return device.lastSeenAt ? "seen" : "waiting";
}

/** The devices, asked again every few seconds while `active`, so a tick appears when one checks in. */
function usePolledDevices(active: boolean) {
  const [devices, setDevices] = useState<Device[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  // Settles into state only while `live()` says the asker still wants it.
  const load = useCallback((live: () => boolean = () => true) => {
    return api.getDevices().then(
      ({ devices: fetched }) => {
        if (!live()) return;
        setDevices(fetched);
        setError(null);
      },
      (err: unknown) => {
        if (live()) setError(err instanceof Error ? err.message : "Couldn't load your devices.");
      }
    );
  }, []);

  useEffect(() => {
    if (!active) return;
    let cancelled = false;
    const live = () => !cancelled;
    void load(live);
    // Modest, and not while the tab is hidden: a TV takes a few seconds to
    // finish signing in, and nobody is watching for its tick in the background.
    const timer = window.setInterval(() => {
      if (document.visibilityState !== "hidden") void load(live);
    }, DEVICE_POLL_MS);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [active, load]);

  return { devices, error, reload: load };
}

function CheckInStatus({ device }: { device: Device }) {
  const state = deviceCheckIn(device);
  if (state === "synced") {
    return (
      <span className="flex items-center gap-1.5 text-xs font-medium text-success">
        <CheckCircle2 size={14} aria-hidden="true" /> Seen and synced
        {device.lastSyncAt ? ` ${timeAgo(device.lastSyncAt)}` : ""}
      </span>
    );
  }
  if (state === "failed") {
    return (
      <span className="flex items-center gap-1.5 text-xs text-danger">
        <AlertCircle size={14} aria-hidden="true" /> Its last sync failed{device.lastSyncError ? `: ${device.lastSyncError}` : ""}
      </span>
    );
  }
  return (
    <span className="flex items-center gap-1.5 text-xs" style={{ color: "var(--text-mute)" }}>
      <DotSpinner size={14} />
      {state === "seen" && device.lastSeenAt ? `Seen ${timeAgo(device.lastSeenAt)}, syncing…` : "Waiting for it to check in…"}
    </span>
  );
}

const KIND_LABEL = { tv: "TV", computer: "Computer" } as const;

function PairStep({ active }: { active: boolean }) {
  const { devices, error, reload } = usePolledDevices(active);
  const [justPaired, setJustPaired] = useState<string | null>(null);

  return (
    <div className="space-y-5">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        On the TV or computer, open <strong>Settings → Account → Fetch website</strong>. It shows a code: type it here,
        or scan its QR code with your phone. Each device gets its own sign-in.
      </p>
      <PairingCodeForm
        onPaired={(name) => {
          setJustPaired(name);
          void reload();
        }}
      />

      <div className="space-y-2">
        <h3 className={KICKER} style={{ color: "var(--text)" }}>Your devices</h3>
        {/* Polite, so the tick is read out when a device checks in. */}
        <div aria-live="polite">
          {error && devices === null ? (
            <p role="alert" className="flex items-center gap-2 text-sm text-danger">
              <AlertCircle size={16} /> {error}
            </p>
          ) : devices === null ? (
            <p className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}>
              <DotSpinner size={16} /> Looking for your devices…
            </p>
          ) : devices.length === 0 ? (
            <p className="text-sm" style={{ color: "var(--text-dim)" }}>
              None yet. Once the code is confirmed, the device shows up here with a tick when it has synced.
            </p>
          ) : (
            <ul className="space-y-2" aria-label="Paired devices">
              {devices.map((device) => {
                const kind = deviceKind(device);
                const Icon = kind === "computer" ? Monitor : Tv;
                return (
                  <li
                    key={device.id}
                    className="flex items-start gap-3 rounded-xl border px-3 py-2.5"
                    style={{
                      borderColor: device.name === justPaired ? "var(--border-strong)" : "var(--border)",
                      background: "var(--bg-1)",
                    }}
                  >
                    <Icon size={18} className="mt-0.5 flex-none" style={{ color: "var(--text-mute)" }} aria-hidden="true" />
                    <div className="min-w-0 flex-1 space-y-0.5">
                      <p className="truncate text-sm font-medium" style={{ color: "var(--text)" }}>{device.name}</p>
                      <p className="text-xs" style={{ color: "var(--text-mute)" }}>
                        {[kind ? KIND_LABEL[kind] : "TV or computer", device.appVersion ? `App ${device.appVersion}` : null]
                          .filter(Boolean)
                          .join(" · ")}
                      </p>
                      <CheckInStatus device={device} />
                    </div>
                  </li>
                );
              })}
            </ul>
          )}
        </div>
      </div>
    </div>
  );
}

function SubHeading({ children, blurb }: { children: ReactNode; blurb?: ReactNode }) {
  return (
    <div>
      <h3 className={KICKER} style={{ color: "var(--text)" }}>{children}</h3>
      {blurb && <p className="mt-1 text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>{blurb}</p>}
    </div>
  );
}

function SourcesStep() {
  return (
    <div className="space-y-6">
      <section className="space-y-3">
        <SubHeading
          blurb={
            <>
              Addons are where the device finds catalogs and streams. To start, <strong>Add this server&apos;s
              addon</strong> brings your lists and Fetch&apos;s own catalogs in as Home rows; stream addons are added
              by their manifest address. Debrid services sign in on each addon&apos;s own configure page.
            </>
          }
        >
          Addons
        </SubHeading>
        <TvAddonsSettings />
      </section>
      <section className="space-y-3 border-t pt-5" style={{ borderColor: "var(--border)" }}>
        <SubHeading
          blurb={
            <>
              Plex, Jellyfin or Emby, signed in here: these are the website&apos;s connections — what you watch
              there is marked watched here, and the other way round. The device signs in to its own server
              separately, for browsing and playing there:{" "}
              <Link to="/tv/setup?step=metadata" className="text-accent-text underline underline-offset-2 hover:decoration-2">
                Sign in on the device
              </Link>
              .
            </>
          }
        >
          Media servers
        </SubHeading>
        <MediaServersSettings />
      </section>
    </div>
  );
}

/** The sign-ins a device keeps to itself, and why each can't be done from here. */
const ON_DEVICE_SIGN_INS: { name: string; where: string; why: string }[] = [
  {
    name: "Trakt and Simkl",
    where: "Settings → Tracking on the device",
    why: "Each device signs in with its own code: two devices sharing one sign-in would sign each other out.",
  },
  {
    name: "Debrid services",
    where: "Each addon's configure page",
    why: "The key lives in the addon's own address, set up on the addon's site. Sources has a Configure button for each.",
  },
  {
    name: "Media servers",
    where: "Settings → Sources → Media servers on the device",
    why: "The device browses and plays from its own server sign-in, which the website does not hand out.",
  },
];

function MetadataStep() {
  return (
    <div className="space-y-6">
      <section className="space-y-3">
        <SubHeading
          blurb={
            <>
              Typed in once here instead of with a remote. They&apos;re stored encrypted and only ever given to your
              paired devices, which pick them up on their next sync; this page can replace or remove a key but never
              shows it. The website&apos;s own TMDB key, for artwork and search here, is in{" "}
              <Link to="/settings?section=tmdb" className="text-accent-text underline underline-offset-2 hover:decoration-2">
                Settings → TMDB
              </Link>
              .
            </>
          }
        >
          API keys for your devices
        </SubHeading>
        <ProviderKeysSettings />
      </section>
      <section className="space-y-3 border-t pt-5" style={{ borderColor: "var(--border)" }}>
        <SubHeading blurb="These stay on the device, so finish them there.">Sign in on the device</SubHeading>
        <ul className="space-y-2">
          {ON_DEVICE_SIGN_INS.map((item) => (
            <li key={item.name} className="rounded-xl border px-3 py-2.5" style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}>
              <p className="text-sm font-medium" style={{ color: "var(--text)" }}>{item.name}</p>
              <p className="text-xs" style={{ color: "var(--text-dim)" }}>{item.where}</p>
              <p className="mt-0.5 text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>{item.why}</p>
            </li>
          ))}
        </ul>
      </section>
    </div>
  );
}

function ExperienceStep() {
  return (
    <div className="space-y-6">
      <section className="space-y-3">
        <SubHeading blurb="Essential keeps the TV's settings to the ones most people change; Advanced shows all of them.">
          Mode and theme
        </SubHeading>
        <TvSettingsForm section="appearance" />
      </section>
      <section className="space-y-3 border-t pt-5" style={{ borderColor: "var(--border)" }}>
        <SubHeading blurb="What Home opens on, top to bottom.">Home rows</SubHeading>
        <HomeRowsPreview />
      </section>
    </div>
  );
}

const HEADING_ID = "tv-setup-step-title";

/**
 * `/tv/setup`: a TV or computer set up from the website, step by step, as its
 * own first run would: pair it, then its sources, metadata keys and look. Each
 * step is its own address (`?step=sources`), can be skipped, and edits the
 * open profile's settings with the same panels as the TV page.
 */
export function TvSetupPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const navigate = useNavigate();
  const stepId = setupStepFrom(searchParams.get("step"));
  const index = TV_SETUP_STEPS.findIndex((step) => step.id === stepId);
  const step = TV_SETUP_STEPS[index]!;
  const isLast = index === TV_SETUP_STEPS.length - 1;
  const profileName = useContext(ProfileContext)?.profile?.name;
  const [done, setDone] = useState<ReadonlySet<TvSetupStepId>>(() => new Set());
  const [skipped, setSkipped] = useState<ReadonlySet<TvSetupStepId>>(() => new Set());

  // A step change moves focus to its heading, so a screen reader hears where
  // it is and the keyboard starts at the top of it; arriving by link doesn't.
  const headingRef = useRef<HTMLHeadingElement>(null);
  const firstRender = useRef(true);
  useEffect(() => {
    if (firstRender.current) {
      firstRender.current = false;
      return;
    }
    headingRef.current?.focus();
  }, [stepId]);

  const goTo = (id: TvSetupStepId) => setSearchParams({ step: id });

  const leave = (outcome: "done" | "skipped") => {
    const mark = (set: ReadonlySet<TvSetupStepId>, add: boolean) => {
      const next = new Set(set);
      if (add) next.add(stepId);
      else next.delete(stepId);
      return next;
    };
    setDone((current) => mark(current, outcome === "done"));
    setSkipped((current) => mark(current, outcome === "skipped"));
    if (isLast) navigate("/tv");
    else goTo(TV_SETUP_STEPS[index + 1]!.id);
  };

  const position = `Step ${index + 1} of ${TV_SETUP_STEPS.length}`;

  return (
    // One column of forms, walked top to bottom: capped like a measure rather
    // than stretched across a wide screen.
    <PageFrame className="max-w-3xl space-y-5">
      <Link
        to="/tv"
        className="inline-flex items-center gap-1 rounded-lg py-1 text-sm font-medium text-accent-text focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
      >
        <ChevronLeft size={16} /> TV
      </Link>
      <PageHeader
        title="Set up your TV or computer"
        className=""
        summary={<p>The same four steps as the device&apos;s own first run. Skip any of them, and come back to them later.</p>}
      />

      <nav aria-label="Setup steps">
        <ol className="grid grid-cols-4 gap-1.5 sm:gap-2">
          {TV_SETUP_STEPS.map((s, i) => {
            const current = s.id === stepId;
            const finished = done.has(s.id);
            const wasSkipped = skipped.has(s.id);
            return (
              <li key={s.id} className="min-w-0">
                <Link
                  to={`/tv/setup?step=${s.id}`}
                  aria-current={current ? "step" : undefined}
                  className="flex min-w-0 flex-col gap-1.5 rounded-lg py-1 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                >
                  <span
                    aria-hidden="true"
                    className={`h-1.5 w-full rounded-full transition-colors ${i <= index || finished ? "bg-accent-500" : ""}`}
                    style={i <= index || finished ? undefined : { background: "var(--surface-strong)" }}
                  />
                  <span
                    className={`flex min-w-0 items-center gap-1 text-xs ${current ? "font-semibold" : "font-medium"}`}
                    style={{ color: current ? "var(--text)" : "var(--text-mute)" }}
                  >
                    {finished && <Check size={12} className="flex-none text-success" aria-hidden="true" />}
                    <span className="truncate">{s.label}</span>
                    {wasSkipped && <span className="sr-only"> (skipped)</span>}
                    {finished && <span className="sr-only"> (done)</span>}
                  </span>
                </Link>
              </li>
            );
          })}
        </ol>
      </nav>

      <section
        aria-labelledby={HEADING_ID}
        className="glass-panel content-in rounded-2xl border p-5 shadow-e1 sm:p-6"
        style={{ borderColor: "var(--border)", background: "var(--surface)" }}
      >
        <header className="mb-5 space-y-1">
          <p className="text-xs font-medium" style={{ color: "var(--text-mute)" }}>{position}</p>
          <h2 id={HEADING_ID} ref={headingRef} tabIndex={-1} className={`focus:outline-none ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
            {step.title}
          </h2>
          {stepId !== "pair" && (
            <p className="text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>
              <span className="font-semibold" style={{ color: "var(--text-dim)" }}>Applies to: </span>
              {profileName ? `This profile (${profileName}), on every device it's used on` : "This profile, on every device it's used on"}
            </p>
          )}
        </header>
        {stepId === "pair" && <PairStep active />}
        {stepId === "sources" && <SourcesStep />}
        {stepId === "metadata" && <MetadataStep />}
        {stepId === "experience" && <ExperienceStep />}
      </section>

      <div className="flex flex-wrap items-center gap-2">
        {index > 0 && (
          <button type="button" onClick={() => goTo(TV_SETUP_STEPS[index - 1]!.id)} className="btn-secondary">
            <ArrowLeft size={16} /> Back
          </button>
        )}
        <span className="flex-1" />
        <button type="button" onClick={() => leave("skipped")} className="btn-secondary">
          {isLast ? "Skip and finish" : "Skip this step"}
        </button>
        <button type="button" onClick={() => leave("done")} className="btn-primary">
          {isLast ? (
            <>
              <Check size={16} /> Finish
            </>
          ) : (
            <>
              Next <ArrowRight size={16} />
            </>
          )}
        </button>
      </div>
    </PageFrame>
  );
}
