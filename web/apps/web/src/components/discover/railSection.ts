import { useEffect } from "react";
import { runtimeConfig, type TrendingMeta } from "../../api";
import { useRefreshOnReturn } from "../../hooks/useRefreshOnReturn";
import type { DiscoveryCardState, DiscoveryItem } from "./DiscoveryCard";

/** What a rail that loads itself takes from the page: what is unseen, and how a card opens and is marked. */
export type RailContext = {
  unseen: (items: TrendingMeta[]) => TrendingMeta[];
  onSelect: (item: DiscoveryItem) => void;
  cardState: (item: TrendingMeta) => DiscoveryCardState;
};

/**
 * A self-loading rail's section, asked on mount and on a profile switch unless
 * what it has is fresh, and again on coming back to the page (#1104) — the
 * page's own sections' rules. `enabled` false asks nothing.
 */
export function useLoadIfStale(loadIfStale: () => Promise<void>, enabled = true): void {
  const profileId = runtimeConfig.getProfileId();
  useEffect(() => {
    if (enabled) void loadIfStale();
  }, [profileId, enabled, loadIfStale]);
  useRefreshOnReturn(() => {
    if (enabled) void loadIfStale();
  });
}
