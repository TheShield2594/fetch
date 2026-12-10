import { createContext, useContext } from "react";
import type { Profile } from "../../api";
import { useProfile } from "../../hooks/useProfile";

/**
 * The profile the TV page is setting up: the one this browser is open as, or
 * any other profile of the account this browser can read, chosen with
 * `/tv?profile=<id>`. That is how one person sets up the household's Home
 * screens, addons and settings (a kids profile can't open the TV page itself);
 * each profile's TVs pick the changes up on their next sync.
 */
export type TvProfile = {
  profile: Profile | null;
  /** True when it is the profile this browser is open as. */
  isActive: boolean;
};

export const TvProfileContext = createContext<TvProfile | null>(null);

/** The profile a TV section edits: the TV page's choice, or the open profile outside it. */
export function useTvProfile(): TvProfile {
  const chosen = useContext(TvProfileContext);
  const { profile } = useProfile();
  return chosen ?? { profile, isActive: true };
}
