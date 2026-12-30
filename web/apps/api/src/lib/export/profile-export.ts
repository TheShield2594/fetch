/** Writing one profile's backup (#1436). */

import { Prisma } from "@prisma/client";
import { prisma } from "../prisma.js";
import { openDocument } from "../sealed-document.js";
import { SECRET_CONTEXT } from "../secret-box.js";
import { withoutAddressSettings } from "../tv-settings-addresses.js";
import { PROFILE_VIEW_SELECT } from "../profile-view.js";
import { toKidsRulesView } from "../kids-rules.js";
import { isRecord } from "../import-validation.js";
import { droppedSeriesKey } from "../dropped-shows.js";
import { readStoredRows } from "../home-layout.js";
import { EXPORT_VERSION, type ExportPayload, type ExportRating, withoutSourceAddresses } from "./format.js";

/**
 * The active profile's backup, as `GET /export` returns it. The account export
 * (`GET /export/account`) holds one of these for each profile it covers, read
 * through `client` (a transaction, so every read sees one snapshot) and with
 * the profile's kids rules.
 */
export const buildProfileExport = async (
  profileId: string,
  client: Prisma.TransactionClient = prisma,
  options: { kidsRules?: boolean } = {}
): Promise<ExportPayload> => {
  const droppedPrefix = droppedSeriesKey(profileId, "");

  const [
    profile,
    lists,
    watchEvents,
    seriesProgress,
    ratingRows,
    playbackRows,
    collectionsRow,
    tagRows,
    droppedRows,
    documentRows,
  ] = await Promise.all([
    client.profile.findUnique({ where: { id: profileId }, select: PROFILE_VIEW_SELECT }),
    client.list.findMany({
      where: { profileId },
      include: { items: true },
      orderBy: { createdAt: "asc" },
    }),
    client.watchEvent.findMany({ where: { profileId }, orderBy: { watchedAt: "asc" } }),
    client.seriesProgress.findMany({ where: { profileId } }),
    client.rating.findMany({ where: { profileId } }),
    client.playbackProgress.findMany({ where: { profileId }, orderBy: { pausedAt: "asc" } }),
    client.profileCollections.findUnique({ where: { profileId } }),
    client.tag.findMany({ where: { profileId }, include: { items: true }, orderBy: { name: "asc" } }),
    client.kV.findMany({ where: { key: { startsWith: droppedPrefix } }, select: { key: true, updatedAt: true } }),
    client.profileDocument.findMany({
      where: { profileId, kind: { in: ["tv-settings", "home-layout"] } },
      select: { kind: true, document: true },
    }),
  ]);

  const ratings: ExportRating[] = ratingRows.map((row) => ({
    imdbId: row.imdbId,
    type: row.type,
    season: row.type === "season" || row.type === "episode" ? row.season : undefined,
    episode: row.type === "episode" ? row.episode : undefined,
    rating: row.rating,
    note: row.note,
    ratedAt: row.ratedAt.toISOString(),
  }));

  const documentOf = (kind: string) => documentRows.find((row) => row.kind === kind)?.document;
  const storedSettings = documentOf("tv-settings");
  // Undefined: the encryption key changed since they were saved. The rest of the
  // backup is still worth having, so the file says what is missing from it.
  const tvSettings = storedSettings === undefined ? null : openDocument(SECRET_CONTEXT.profileTvSettings, storedSettings);
  const collections = collectionsRow ? openDocument(SECRET_CONTEXT.profileCollections, collectionsRow.collections) : null;
  const unreadable = [
    ...(tvSettings === undefined ? (["tvSettings"] as const) : []),
    ...(collections === undefined ? (["collections"] as const) : []),
  ];
  const homeRows = readStoredRows(documentOf("home-layout"));

  const payload: ExportPayload = {
    version: EXPORT_VERSION,
    exportedAt: new Date().toISOString(),
    profile: {
      name: profile?.name ?? "Default",
      ...(profile
        ? {
            settings: {
              avatarColorHex: profile.avatarColorHex,
              avatarId: profile.avatarId,
              profileBackgroundId: profile.profileBackgroundId,
              webTheme: profile.webTheme,
              usesPrimaryAddons: profile.usesPrimaryAddons,
              usesPrimaryPlugins: profile.usesPrimaryPlugins,
              isKidsProfile: profile.isKidsProfile,
              maxRating: profile.maxRating,
              allowUnrated: profile.allowUnrated,
              ...(options.kidsRules && profile.kidsRules != null
                ? { kidsRules: toKidsRulesView(profile.kidsRules, profile.kidsRulesUpdatedAt) ?? undefined }
                : {}),
            },
          }
        : {}),
    },
    collections: Array.isArray(collections) ? withoutSourceAddresses(collections) : [],
    lists: lists.map((list) => ({
      id: list.id,
      name: list.name,
      description: list.description ?? null,
      kind: list.kind,
      // How the list is sorted everywhere it is read (#1190).
      sortMode: list.sortMode,
      items: list.items.map((item) => ({
        type: item.type,
        imdbId: item.imdbId,
        addedAt: item.addedAt.toISOString(),
        position: item.position ?? null,
      })),
    })),
    watchEvents: watchEvents.map((event) => ({
      type: event.type,
      imdbId: event.imdbId,
      seriesImdbId: event.seriesImdbId,
      season: event.season,
      episode: event.episode,
      watchedAt: event.watchedAt.toISOString(),
      plays: event.plays,
      note: event.note,
    })),
    seriesProgress: seriesProgress.map((sp) => ({
      seriesImdbId: sp.seriesImdbId,
      lastSeason: sp.lastSeason,
      lastEpisode: sp.lastEpisode,
      lastWatchedAt: sp.lastWatchedAt.toISOString(),
    })),
    ratings,
    playback: playbackRows.map((row) => ({
      type: row.type,
      imdbId: row.imdbId,
      season: row.season,
      episode: row.episode,
      progress: row.progress,
      positionSeconds: row.positionSeconds,
      durationSeconds: row.durationSeconds,
      pausedAt: row.pausedAt.toISOString(),
    })),
    tags: tagRows.map((tag) => ({
      name: tag.name,
      createdAt: tag.createdAt.toISOString(),
      items: tag.items.map((item) => ({ type: item.type, imdbId: item.imdbId, createdAt: item.createdAt.toISOString() })),
    })),
    droppedShows: droppedRows.map((row) => ({
      imdbId: row.key.slice(droppedPrefix.length),
      droppedAt: row.updatedAt.toISOString(),
    })),
    // No credentials and no addresses: a backup gets copied around, and an address can hold a login.
    tvSettings: isRecord(tvSettings) ? withoutAddressSettings(tvSettings as Prisma.JsonObject) : null,
    homeLayout: homeRows.length > 0 ? { rows: homeRows } : null,
    ...(unreadable.length > 0 ? { unreadable } : {}),
  };
  return payload;
};
