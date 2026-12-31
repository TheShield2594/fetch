import type { FastifyPluginAsync } from "fastify";
import { resolveProfile } from "../lib/profile.js";
import { requireProfileId } from "../lib/request-profile.js";
import { clearProfileData } from "../lib/export/clear-data.js";
import { exportAccount } from "../lib/export/account-export.js";
import { importAccount, previewAccountImport } from "../lib/export/account-import.js";
import { importCsv } from "../lib/export/csv-import.js";
import { buildProfileExport } from "../lib/export/profile-export.js";
import { importIntoProfile } from "../lib/export/profile-import.js";
import { withBackupSlot } from "../lib/work-slots.js";

// How often; how many at once is `withBackupSlot`'s.
const BACKUP_RATE_LIMIT = { config: { rateLimit: { max: 30, timeWindow: "1 minute" } } };

const exportRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get("/export", BACKUP_RATE_LIMIT, async (request, reply) =>
    withBackupSlot(request, reply, () => buildProfileExport(requireProfileId(request)))
  );

  app.post<{ Body: { history?: unknown; ratings?: unknown } | undefined }>("/data/clear", async (request, reply) =>
    clearProfileData(request, reply)
  );

  // No body schema: the body is an export file, which the importer reads and
  // explains in its own words, as the account and CSV imports below do.
  app.post<{ Body: unknown }>("/import", BACKUP_RATE_LIMIT, async (request, reply) =>
    withBackupSlot(request, reply, async () => {
      const result = await importIntoProfile(request, requireProfileId(request), request.body);
      if (!result.ok) return reply.code(result.status).send(result.body);
      return reply.code(200).send({ status: "imported", summary: result.summary });
    })
  );

  app.get("/export/account", BACKUP_RATE_LIMIT, async (request, reply) =>
    withBackupSlot(request, reply, () => exportAccount(request))
  );
  app.post<{ Body: unknown }>("/import/account/preview", BACKUP_RATE_LIMIT, async (request, reply) => previewAccountImport(request, reply));
  app.post<{ Body: unknown }>("/import/account", BACKUP_RATE_LIMIT, async (request, reply) =>
    withBackupSlot(request, reply, () => importAccount(request, reply))
  );
  app.post<{ Body: { csv?: unknown } | null }>("/import/csv", BACKUP_RATE_LIMIT, async (request, reply) =>
    withBackupSlot(request, reply, () => importCsv(request, reply))
  );
};

export default exportRoutes;
