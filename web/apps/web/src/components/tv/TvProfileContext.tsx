import { createContext, useContext } from "react";
import type { Profile } from "../../api";
import { useProfile } from "../../hooks/useProfile";

/**
 * The profile the TV page is setting up: the one this browser is open as, or
 * a kids profile a grown-up chose (`/tv?profile=<id>`). Kids profiles can't
 * open the TV page themselves (KidsGate), so this is how their Home, addons
 * and settings get set up on the website; the TV picks them up on its next
 * sync like any other change.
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
