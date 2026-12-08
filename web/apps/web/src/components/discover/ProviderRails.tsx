import { useCallback, useEffect } from "react";
import { api, runtimeConfig, type TrendingMeta, type UserPreferences } from "../../api";
import { useDiscoverSection } from "../../hooks/useDiscoverSection";
import { useRefreshOnReturn } from "../../hooks/useRefreshOnReturn";
import { regionLabel } from "../../utils/locales";
import { DiscoverRail } from "./DiscoverRail";
import type { DiscoveryCardState, DiscoveryItem } from "./DiscoveryCard";
import { interleave } from "./interleave";

/*
 * "On <service>" rails (#1298): one for each streaming service the account
 * chose in Settings (at most three), films and shows mixed, from what the
 * service carries in the account's streaming region.
 *
 * None are chosen until someone chooses, and then the only request this adds
 * is the preferences read: no `/streaming` call is made for a service nobody
 * asked for. Each rail loads, fails and retries on its own, and one with
 * nothing unseen in it — a service with no titles in the region, or every
 * title watched — draws nothing.
 */

/** The rail's share of the page: what is unseen, and how a card opens and is marked. */
export type RailContext = {
  unseen: (items: TrendingMeta[]) => TrendingMeta[];
  onSelect: (item: DiscoveryItem) => void;
  cardState: (item: TrendingMeta) => DiscoveryCardState;
};

type StreamingChoice = { region: string; providers: { key: string; name: string }[] };

const NONE_CHOSEN: StreamingChoice = { region: "", providers: [] };

/** The chosen keys, named from the catalog; a key the catalog no longer has is left out. */
const choiceFrom = (prefs: UserPreferences): StreamingChoice => {
  const names = new Map((prefs.availableProviders ?? []).map((p) => [p.key, p.name]));
  return {
    region: prefs.region,
    providers: (prefs.streamingProviders ?? []).flatMap((key) => {
      const name = names.get(key);
      return name ? [{ key, name }] : [];
    }),
  };
};

/** Asked on mount and on a profile switch unless fresh, and again on coming back to the page. */
function useLoadIfStale(loadIfStale: () => Promise<void>, enabled = true) {
  const profileId = runtimeConfig.getProfileId();
  useEffect(() => {
    if (enabled) void loadIfStale();
  }, [profileId, enabled, loadIfStale]);
  useRefreshOnReturn(() => {
    if (enabled) void loadIfStale();
  });
}

function ProviderRail({ provider, region, unseen, onSelect, cardState }: RailContext & {
  provider: StreamingChoice["providers"][number];
  region: string;
}) {
  const key = provider.key;
  const section = useDiscoverSection<TrendingMeta[]>(
    `dash:provider:${key}`,
    [],
    useCallback(async () => {
      const [films, shows] = await Promise.all([api.getStreaming(key, "movie"), api.getStreaming(key, "series")]);
      return interleave(films.metas ?? [], shows.metas ?? []);
    }, [key]),
  );
  useLoadIfStale(section.loadIfStale);

  return (
    <DiscoverRail
      title={`On ${provider.name}`}
      reason={region ? `Popular in ${regionLabel(region)}` : "Popular on the service"}
      what={`what's on ${provider.name}`}
      items={unseen(section.value)}
      loading={section.loading && section.value.length === 0}
      failed={section.failed && section.value.length === 0}
      onRetry={() => void section.load()}
      onSelect={onSelect}
      cardState={cardState}
    />
  );
}

export function ProviderRails(context: RailContext) {
  // The account's choice, read with the rest of its preferences. A failed
  // read draws no rails, as no choice would: there is nothing to retry for.
  const choice = useDiscoverSection<StreamingChoice, UserPreferences>(
    "dash:streaming-choice",
    NONE_CHOSEN,
    useCallback(() => api.getPreferences(), []),
    { apply: (prefs, set) => set(choiceFrom(prefs)) },
  );
  useLoadIfStale(choice.loadIfStale);
  const { region, providers } = choice.value;

  return (
    <>
      {providers.map((provider) => (
        <ProviderRail key={provider.key} provider={provider} region={region} {...context} />
      ))}
    </>
  );
}
