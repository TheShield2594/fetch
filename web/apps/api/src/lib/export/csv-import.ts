/** POST /import/csv (#1436): watch history from a CSV of imdbId,type,watchedAt rows (season and episode optional). */

import type { WatchEventType } from "@prisma/client";
import type { FastifyReply, FastifyRequest } from "fastify";
import { batchUpsertWatchEvents, type WatchEventInput } from "../batch-watch-events.js";
import { boundedInt, MAX_EPISODE, MAX_IMPORT_ROWS, MAX_SEASON, tooManyRowsMessage } from "../import-validation.js";
import { requireProfileId } from "../request-profile.js";
import { parseCsv } from "./csv.js";
import { normalizeImdbId, parseDate } from "./format.js";

export async function importCsv(request: FastifyRequest<{ Body: { csv?: unknown } | null }>, reply: FastifyReply) {
  const profileId = requireProfileId(request);
  const body = request.body;
  if (!body || typeof body.csv !== "string" || !body.csv.trim()) {
    return reply.code(400).send({ error: "csv is required" });
  }

  const [headerRow, ...rest] = parseCsv(body.csv);
  if (!headerRow) {
    return reply.code(400).send({ error: "No rows found in CSV" });
  }
  const rows = [headerRow, ...rest];

  const header = headerRow.map((h) => h.trim().toLowerCase());
  const col = (name: string) => header.indexOf(name);
  const imdbIdCol = col("imdbid");
  const typeCol = col("type");
  const seasonCol = col("season");
  const episodeCol = col("episode");
  const watchedAtCol = col("watchedat");

  if (imdbIdCol === -1 || typeCol === -1 || watchedAtCol === -1) {
    return reply.code(400).send({
      error: "CSV header must include at least: imdbId,type,watchedAt (season,episode optional)",
    });
  }

  const dataRows = rows.slice(1);
  if (dataRows.length > MAX_IMPORT_ROWS) {
    return reply.code(413).send({ error: tooManyRowsMessage("CSV rows"), code: "too_many_rows" });
  }

  let imported = 0;
  let skipped = 0;
  const watchEventInputs: WatchEventInput[] = [];

  for (const row of dataRows) {
    if (row.length === 0 || row.every((cell) => cell.trim() === "")) continue;

    const imdbId = normalizeImdbId(row[imdbIdCol]);
    const rawType = row[typeCol]?.trim().toLowerCase();
    const watchedAt = parseDate(row[watchedAtCol]?.trim());

    if (!imdbId || (rawType !== "movie" && rawType !== "episode") || !watchedAt) {
      skipped += 1;
      continue;
    }

    const rawSeason = seasonCol !== -1 ? row[seasonCol]?.trim() : "";
    const rawEpisode = episodeCol !== -1 ? row[episodeCol]?.trim() : "";
    const season = rawSeason ? boundedInt(rawSeason, 0, MAX_SEASON) : null;
    const episode = rawEpisode ? boundedInt(rawEpisode, 0, MAX_EPISODE) : null;
    if ((rawSeason && season === null) || (rawEpisode && episode === null)) {
      skipped += 1;
      continue;
    }

    const type = rawType as WatchEventType;
    const seriesImdbId = type === "episode" ? imdbId : null;

    watchEventInputs.push({ type, imdbId, seriesImdbId, season, episode, watchedAt });
    imported += 1;
  }

  await batchUpsertWatchEvents(profileId, watchEventInputs, request.log);

  return reply.code(200).send({ status: "imported", summary: { imported, skipped } });
}
