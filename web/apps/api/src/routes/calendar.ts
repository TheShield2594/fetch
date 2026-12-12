import type { FastifyPluginAsync } from "fastify";
import { getCalendar } from "../lib/calendar.js";
import { resolveProfile } from "../lib/profile.js";
import { getSpoilerProtection } from "../lib/settings.js";
import { ownerForRequest } from "../lib/integration-owner.js";
import { requireProfileId } from "../lib/request-profile.js";
import { stringQuery } from "../lib/request-schema.js";

/*
 * A year and a month: the month grid pages twelve months either way and asks
 * for each from the day before its first (see CalendarPage), so the earliest
 * month it offers starts up to ~397 days ago.
 */
const MAX_START_OFFSET_DAYS = 400;

/** A UTC midnight for a real `YYYY-MM-DD` day, or null. */
const parseStart = (value: string): Date | null => {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return null;
  const [y, m, d] = match.slice(1).map(Number) as [number, number, number];
  const date = new Date(Date.UTC(y, m - 1, d));
  return date.getUTCFullYear() === y && date.getUTCMonth() === m - 1 && date.getUTCDate() === d ? date : null;
};

const calendarRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  /*
   * `days` days from `start` (YYYY-MM-DD, default today), both ends inclusive.
   * The window is at most 92 days long — the website's longest agenda, 90 days,
   * asked from the reader's yesterday with a day's margin at the far end — and
   * starts no more than ~13 months
   * either side of today:
   * the month grid pages back through what has aired as well as forward.
   */
  app.get<{ Querystring: { days?: string; start?: string } }>("/calendar", { schema: { querystring: stringQuery("days", "start") } }, async (request, reply) => {
    const days = Math.min(Math.max(Number(request.query.days) || 30, 1), 92);
    const today = new Date();
    today.setUTCHours(0, 0, 0, 0);
    let start = today;
    if (request.query.start !== undefined) {
      const parsed = parseStart(request.query.start);
      if (!parsed) return reply.code(400).send({ error: "start must be a YYYY-MM-DD date" });
      const offsetDays = Math.round((parsed.getTime() - today.getTime()) / 86_400_000);
      if (Math.abs(offsetDays) > MAX_START_OFFSET_DAYS) {
        return reply.code(400).send({ error: `start must be within ${MAX_START_OFFSET_DAYS} days of today` });
      }
      start = parsed;
    }
    const spoilerProtection = await getSpoilerProtection(await ownerForRequest(request));
    const calendar = await getCalendar(requireProfileId(request), { start, days }, spoilerProtection, request.log);
    return { calendar };
  });
};

export default calendarRoutes;
