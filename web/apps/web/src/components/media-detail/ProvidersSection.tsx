import { ExternalLink, MonitorPlay } from "lucide-react";
import type { WatchProvider, WatchProviders } from "../../api";
import { KICKER } from "../typography";

type ProviderGroup = { label: string; entries: { provider: WatchProvider; withAds: boolean }[] };

/** Drops a provider already listed earlier in the same group. */
function dedupe(entries: { provider: WatchProvider; withAds: boolean }[]) {
  const seen = new Set<number>();
  return entries.filter(({ provider }) => {
    if (seen.has(provider.id)) return false;
    seen.add(provider.id);
    return true;
  });
}

/*
 * The tiers TMDB reports, in the order a viewer would reach for them: what a
 * subscription already covers, what costs nothing (with or without ads),
 * then what costs money for this one title (#1114).
 */
export function providerGroups(providers: WatchProviders): ProviderGroup[] {
  const groups: ProviderGroup[] = [
    { label: "Stream", entries: dedupe(providers.flatrate.map((provider) => ({ provider, withAds: false }))) },
    {
      label: "Free",
      entries: dedupe([
        ...providers.free.map((provider) => ({ provider, withAds: false })),
        ...providers.ads.map((provider) => ({ provider, withAds: true })),
      ]),
    },
    { label: "Rent", entries: dedupe((providers.rent ?? []).map((provider) => ({ provider, withAds: false }))) },
    { label: "Buy", entries: dedupe((providers.buy ?? []).map((provider) => ({ provider, withAds: false }))) },
  ];
  return groups.filter((group) => group.entries.length > 0);
}

/** "United Kingdom" for `GB`, where the browser can name it; the code itself if not. */
function regionName(region: string): string {
  try {
    return new Intl.DisplayNames(undefined, { type: "region" }).of(region) ?? region;
  } catch {
    return region;
  }
}

export function ProvidersSection({ providers, loading }: { providers: WatchProviders | null; loading: boolean }) {
  // Reserve the section's space while the bundle loads — rendering null and
  // then appearing pushed everything below it down a beat after the panel
  // opened. Sized to the real chip row: 26px = py-1 + text-xs line height.
  if (loading) {
    return (
      <div>
        <h3 className={`mb-2 flex items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
          <MonitorPlay className="h-3.5 w-3.5" /> Where to Watch
        </h3>
        <div className="flex flex-wrap gap-2">
          {[1, 2, 3].map((i) => (
            <div key={i} className="skeleton h-[26px] w-24 rounded-full" />
          ))}
        </div>
      </div>
    );
  }

  if (!providers) return null;
  const groups = providerGroups(providers);
  if (groups.length === 0) return null;

  return (
    <div>
      <div className="mb-2 flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
        <h3 className={`flex items-center gap-2 ${KICKER}`} style={{ color: "var(--text-mute)" }}>
          <MonitorPlay className="h-3.5 w-3.5" /> Where to Watch
          {providers.region && (
            <span className="font-normal normal-case tracking-normal" data-testid="providers-region">
              in {regionName(providers.region)}
            </span>
          )}
        </h3>
        {providers.link && (
          <a
            href={providers.link}
            target="_blank"
            rel="noopener noreferrer"
            className="inline-flex items-center gap-1 text-xs underline-offset-2 hover:underline"
            style={{ color: "var(--text-dim)" }}
          >
            See all on TMDB
            <ExternalLink aria-hidden="true" className="h-3 w-3" />
            <span className="sr-only">(opens in a new tab)</span>
          </a>
        )}
      </div>
      <div className="space-y-2.5">
        {groups.map((group) => (
          <div key={group.label} className="flex flex-wrap items-center gap-2">
            <span className="w-12 flex-none text-xs font-semibold" style={{ color: "var(--text-mute)" }}>
              {group.label}
            </span>
            <ul className="flex min-w-0 flex-1 flex-wrap gap-2" aria-label={group.label}>
              {group.entries.map(({ provider, withAds }) => (
                <li
                  key={provider.id}
                  title={withAds ? `${provider.name} (with ads)` : provider.name}
                  className="flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs"
                  style={{ background: "var(--surface-strong)", color: "var(--text-dim)" }}
                >
                  {provider.logo ? (
                    <img src={provider.logo} alt="" className="h-4 w-4 rounded" />
                  ) : (
                    <MonitorPlay className="h-3.5 w-3.5" style={{ color: "var(--text-mute)" }} />
                  )}
                  {provider.name}
                  {withAds && <span style={{ color: "var(--text-mute)" }}>· with ads</span>}
                </li>
              ))}
            </ul>
          </div>
        ))}
      </div>
    </div>
  );
}
