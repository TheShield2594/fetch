import type { FastifyPluginAsync, FastifyReply } from "fastify";
import { resolveProfileParam } from "../lib/profile.js";
import { requireProfileId } from "../lib/request-profile.js";
import { getProfileDocument } from "../lib/profile-document.js";
import { loadHomeRowContext, mergeHomeLayout, readStoredRows, MAX_HOME_ROWS, MAX_ROW_KEY_LENGTH } from "../lib/home-layout.js";
import { isTmdbNotConfiguredError } from "../lib/tmdb-errors.js";
import {
  AiAnswerError,
  AiNotConfiguredError,
  ArtworkLookupError,
  MAX_COVER_FOLDERS,
  MAX_INSTRUCTION_LENGTH,
  MAX_NEW_ROWS,
  NEW_ROWS_REQUEST_ID_PATTERN,
  MAX_NEW_ROW_DESCRIPTION,
  MAX_SUGGESTED_TITLE,
  NewRowError,
  applyDraft,
  createProposedRows,
  suggestFolderCovers,
  suggestHomeLayout,
  suggestTvSettings,
} from "../lib/ai-assistant.js";
import { applyAssistantChanges, assistantField, checkAssistantValue } from "@fetch/shared/tv-settings-assistant";
import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import {
  ImageGenerationNotConfiguredError,
  ImageProviderError,
  ImageQuotaError,
  generateFolderCovers,
} from "../lib/image-generation.js";
import { TILE_SHAPES, type TileShape } from "../lib/cover-images.js";
import { MAX_DESCRIBED_ROWS, suggestHomeFolders, type FolderRowSummary } from "../lib/folder-assistant.js";

/**
 * The website's AI helpers (lib/ai-assistant.ts, lib/folder-assistant.ts): a
 * Home layout, Home folders and TV display settings from a request in plain
 * words, and cover artwork for Home folders.
 * All only suggest; the
 * website saves through the usual documents once the person keeps the result.
 *
 * Each call is a paid request to the account's own provider, so they are
 * rate limited well below the rest of the API.
 */

const AI_RATE_LIMIT = { rateLimit: { max: 10, timeWindow: "1 minute" } };

const layoutBodySchema = {
  type: "object",
  properties: {
    instruction: { type: "string", maxLength: MAX_INSTRUCTION_LENGTH },
    // The order as the page has it, unsaved edits included, so the suggestion builds on it.
    rows: {
      type: "array",
      maxItems: MAX_HOME_ROWS,
      items: {
        type: "object",
        required: ["key"],
        properties: {
          key: { type: "string", maxLength: MAX_ROW_KEY_LENGTH },
          hidden: { type: "boolean" },
          title: { type: "string", maxLength: 300 },
        },
      },
    },
    // The page's pinned rows, in pin order, and hero rows, by row key, unsaved edits included.
    // Left out when the page can't change them, so the AI isn't offered them.
    pinned: { type: "array", maxItems: MAX_HOME_ROWS, items: { type: "string", maxLength: MAX_ROW_KEY_LENGTH } },
    hero: { type: "array", maxItems: MAX_HOME_ROWS, items: { type: "string", maxLength: MAX_ROW_KEY_LENGTH } },
  },
} as const;

// `rules` is checked by checkProposedRules, as a hand-made Discover source and smart list are.
const newRowsBodySchema = {
  type: "object",
  required: ["rows"],
  properties: {
    requestId: { type: "string", pattern: NEW_ROWS_REQUEST_ID_PATTERN },
    rows: {
      type: "array",
      minItems: 1,
      maxItems: MAX_NEW_ROWS,
      items: {
        type: "object",
        required: ["title", "rules"],
        properties: {
          title: { type: "string", minLength: 1, maxLength: MAX_SUGGESTED_TITLE },
          description: { type: "string", maxLength: MAX_NEW_ROW_DESCRIPTION },
          rules: { type: "object" },
        },
      },
    },
  },
} as const;

const foldersBodySchema = {
  type: "object",
  properties: {
    instruction: { type: "string", maxLength: MAX_INSTRUCTION_LENGTH },
    // The folder rows as the page has them, unsaved edits included, so the suggestion builds on them.
    rows: {
      type: "array",
      maxItems: MAX_DESCRIBED_ROWS,
      items: {
        type: "object",
        required: ["id", "title"],
        properties: {
          id: { type: "string", minLength: 1, maxLength: 300 },
          title: { type: "string", maxLength: 300 },
          // A folder's title alone, as a page from before folder edits sends it, or with its id and sources in words.
          folders: {
            type: "array",
            maxItems: 50,
            items: {
              anyOf: [
                { type: "string", maxLength: 300 },
                {
                  type: "object",
                  required: ["title"],
                  properties: {
                    id: { type: "string", minLength: 1, maxLength: 300 },
                    title: { type: "string", maxLength: 300 },
                    sources: { type: "array", maxItems: 30, items: { type: "string", maxLength: 300 } },
                  },
                },
              ],
            },
          },
        },
      },
    },
  },
} as const;

const tvSettingsBodySchema = {
  type: "object",
  required: ["instruction"],
  properties: {
    instruction: { type: "string", minLength: 1, maxLength: MAX_INSTRUCTION_LENGTH },
    // The page's unsaved values for the settings the assistant may change, so it builds on them.
    values: {
      type: "object",
      maxProperties: 100,
      additionalProperties: { type: ["string", "number", "boolean"] },
    },
  },
} as const;

const generateBodySchema = {
  type: "object",
  required: ["title", "shape"],
  properties: {
    title: { type: "string", minLength: 1, maxLength: 300 },
    shape: { type: "string", enum: TILE_SHAPES },
    rowTitle: { type: "string", maxLength: 300 },
  },
} as const;

const coversBodySchema = {
  type: "object",
  required: ["folders"],
  properties: {
    rowTitle: { type: "string", maxLength: 300 },
    folders: {
      type: "array",
      minItems: 1,
      maxItems: MAX_COVER_FOLDERS,
      items: {
        type: "object",
        required: ["id", "title"],
        properties: {
          id: { type: "string", minLength: 1, maxLength: 300 },
          title: { type: "string", minLength: 1, maxLength: 300 },
        },
      },
    },
  },
} as const;

const sendAiFailure = (reply: FastifyReply, error: unknown, log: (error: unknown) => void) => {
  if (error instanceof AiNotConfiguredError) {
    return reply.code(409).send({ error: "Set up an AI provider in Settings › AI recommendations first.", code: "ai_not_configured" });
  }
  if (isTmdbNotConfiguredError(error)) {
    return reply.code(409).send({ error: "Finding artwork needs a TMDB key.", code: "tmdb_not_configured" });
  }
  if (error instanceof ArtworkLookupError) {
    return reply.code(502).send({ error: error.message, code: "tmdb_failed" });
  }
  if (error instanceof AiAnswerError) {
    return reply.code(502).send({ error: error.message, code: "ai_bad_answer" });
  }
  // The provider's own reply isn't echoed: see callAiProvider.
  log(error);
  return reply.code(502).send({ error: "The AI provider couldn't be reached or answered with an error.", code: "ai_failed" });
};

const aiAssistantRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfileParam);
  // Someone helping from another account would be spending this account's AI
  // key; only the profile's own account asks its provider.
  app.addHook("preHandler", async (request, reply) => {
    if (request.helpChangeSessionId) {
      return reply.code(403).send({ error: "The AI helpers aren't available while helping someone.", code: "help_session" });
    }
  });

  app.post<{
    Params: { id: string };
    Body: {
      instruction?: string;
      rows?: { key: string; hidden?: boolean; title?: string }[];
      pinned?: string[];
      hero?: string[];
    } | null;
  }>(
    "/profiles/:id/home-layout/assistant",
    { schema: { body: layoutBodySchema }, config: AI_RATE_LIMIT },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const instruction = request.body?.instruction?.trim() ?? "";
      const [stored, context] = await Promise.all([
        getProfileDocument(profileId, "home-layout"),
        loadHomeRowContext(profileId),
      ]);
      let rows = mergeHomeLayout(readStoredRows(stored?.document), context);
      // The page's draft, but only as an arrangement of rows this profile has.
      const draft = request.body?.rows;
      if (draft && draft.length > 0) rows = applyDraft(rows, draft);
      if (rows.length === 0) {
        return reply.code(409).send({ error: "This profile has no Home rows to arrange yet.", code: "no_rows" });
      }
      try {
        // Pins and hero rows only as keys of rows this profile has.
        const keys = new Set(rows.map((row) => row.key));
        const { pinned, hero } = request.body ?? {};
        const pins = pinned && hero ? { pinned: pinned.filter((k) => keys.has(k)), hero: hero.filter((k) => keys.has(k)) } : null;
        return await suggestHomeLayout(profileId, rows, instruction, context.folderTitles, pins);
      } catch (error) {
        return sendAiFailure(reply, error, (e) => request.log.warn(e, "AI Home layout suggestion failed"));
      }
    }
  );

  // The new rows a suggestion proposed (#1649), made once the person confirms
  // them: smart lists on this profile, which Home shows as `list:` rows. The
  // page places them in its unsaved layout; Save layout keeps that order.
  app.post<{
    Params: { id: string };
    Body: { requestId?: string; rows: { title: string; description?: string; rules: Record<string, unknown> }[] };
  }>(
    "/profiles/:id/home-layout/assistant/rows",
    { schema: { body: newRowsBodySchema }, config: AI_RATE_LIMIT },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      try {
        const rows = await createProposedRows(profileId, request.body.rows, request.log, request.body.requestId);
        return reply.code(201).send({ rows });
      } catch (error) {
        if (error instanceof NewRowError) return reply.code(400).send({ error: error.message, code: "invalid_row" });
        if (isTmdbNotConfiguredError(error)) {
          return reply.code(409).send({ error: "New rows are filled from TMDB, which needs a TMDB key.", code: "tmdb_not_configured" });
        }
        throw error;
      }
    }
  );

  // Home folders from a request in plain words: new folder rows, and folders
  // for rows the page has, for the page to put in as an unsaved edit. Nothing
  // is saved here; the page's Save keeps them.
  type SentFolderRow = { id: string; title: string; folders?: (string | { id?: string; title: string; sources?: string[] })[] };
  app.post<{ Params: { id: string }; Body: { instruction?: string; rows?: SentFolderRow[] } | null }>(
    "/profiles/:id/collections/assistant",
    { schema: { body: foldersBodySchema }, config: AI_RATE_LIMIT },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const instruction = request.body?.instruction?.trim() ?? "";
      const rows: FolderRowSummary[] = (request.body?.rows ?? []).map((row) => ({
        id: row.id,
        title: row.title.trim() || "Folder row",
        folders: (row.folders ?? []).flatMap((folder) => {
          const sent = typeof folder === "string" ? { title: folder } : folder;
          const title = sent.title.trim();
          if (!title) return [];
          return [{ ...(sent.id ? { id: sent.id } : {}), title, ...(sent.sources ? { sources: sent.sources } : {}) }];
        }),
      }));
      try {
        return await suggestHomeFolders(profileId, rows, instruction);
      } catch (error) {
        return sendAiFailure(reply, error, (e) => request.log.warn(e, "AI Home folders suggestion failed"));
      }
    }
  );

  // Display settings from a request in plain words (#1648): returned as changes
  // for the page to apply as an unsaved edit; nothing is saved here.
  app.post<{ Params: { id: string }; Body: { instruction: string; values?: Record<string, string | number | boolean> } }>(
    "/profiles/:id/tv-settings/assistant",
    { schema: { body: tvSettingsBodySchema }, config: AI_RATE_LIMIT },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const instruction = request.body.instruction.trim();
      if (!instruction) return reply.code(400).send({ error: "Say what to change.", code: "no_instruction" });
      const stored = await getProfileDocument(profileId, "tv-settings");
      const saved = (stored?.document && typeof stored.document === "object" ? stored.document : {}) as TvSettingsDocument;
      // The page's draft, but only values of settings the assistant may change, as the form takes them.
      const draft = Object.entries(request.body.values ?? {}).flatMap(([id, value]) => {
        const field = assistantField(id);
        const checked = field ? checkAssistantValue(field, value) : undefined;
        return checked === undefined ? [] : [{ id, value: checked }];
      });
      try {
        return await suggestTvSettings(profileId, applyAssistantChanges(saved, draft), instruction);
      } catch (error) {
        return sendAiFailure(reply, error, (e) => request.log.warn(e, "AI TV settings suggestion failed"));
      }
    }
  );

  // Original covers for a folder from the account's image-generation provider
  // (#1647): a few choices, each kept only if a save of the folders uses it.
  app.post<{ Params: { id: string }; Body: { title: string; shape: TileShape; rowTitle?: string } }>(
    "/profiles/:id/collections/cover-images/generate",
    { schema: { body: generateBodySchema }, config: AI_RATE_LIMIT },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const title = request.body.title.trim();
      if (!title) return reply.code(400).send({ error: "The folder needs a name first.", code: "no_title" });
      try {
        return await generateFolderCovers(profileId, title, request.body.shape, request.body.rowTitle?.trim() || null);
      } catch (error) {
        if (error instanceof ImageGenerationNotConfiguredError) {
          return reply.code(409).send({
            error: "Set up an image-generation provider in Settings › AI recommendations first.",
            code: "image_generation_not_configured",
          });
        }
        if (error instanceof ImageQuotaError) return reply.code(429).send({ error: error.message, code: "image_quota" });
        if (error instanceof ImageProviderError) {
          request.log.warn({ err: error }, "Generating a folder cover failed");
          return reply.code(502).send({ error: error.message, code: "image_generation_failed" });
        }
        throw error;
      }
    }
  );

  app.post<{ Params: { id: string }; Body: { rowTitle?: string; folders: { id: string; title: string }[] } }>(
    "/profiles/:id/collections/cover-suggestions",
    { schema: { body: coversBodySchema }, config: AI_RATE_LIMIT },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      try {
        const covers = await suggestFolderCovers(profileId, request.body.folders, request.body.rowTitle?.trim() || null);
        return { covers };
      } catch (error) {
        return sendAiFailure(reply, error, (e) => request.log.warn(e, "AI folder cover suggestion failed"));
      }
    }
  );
};

export default aiAssistantRoutes;
