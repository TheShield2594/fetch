import { type Profile, runtimeConfig } from "../api";

/** "Wednesday 16 December": when a shared setup's link stops working. */
export const formatShareExpiry = (iso: string): string => {
  const date = new Date(iso);
  return Number.isNaN(date.getTime())
    ? "in a week"
    : date.toLocaleDateString(undefined, { weekday: "long", day: "numeric", month: "long" });
};

/**
 * Whether this browser can read or change the profile without asking for its
 * PIN: it has none, or it is the one open here (whose PIN was given when it was
 * opened). Asking the server for any other PIN profile is refused, and that
 * refusal locks the open profile too, so it isn't offered (as in
 * components/help/CopySetupSection.tsx).
 */
export const readableHere = (profile: Profile): boolean =>
  !profile.hasPin || profile.id === runtimeConfig.getProfileId();

/** A kids profile can't share a setup, and isn't one to import into. */
export const isKidsProfile = (profile: Profile): boolean => profile.parental?.isKidsProfile === true;

/** Leaves for another website: the visitor's own Fetch website, from a shared setup's page. */
export const goToWebsite = (url: string): void => {
  window.location.assign(url);
};
