import { Prisma } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import { prisma } from "./prisma.js";
import { isSealedDocument, openDocument, sealDocument } from "./sealed-document.js";
import { sealCollections } from "./profile-collections.js";
import { publicArtworkUrl } from "./public-artwork.js";
import { openProviderKeys, sealProviderKeys, sealedProviderKeys } from "./provider-keys.js";
import {
  SECRET_CONTEXT,
  decryptSecret,
  encryptIfPlaintext,
  isEncryptedSecret,
  isSecretEncryptionAvailable,
  kvSecretContext,
  secretKeyRootName,
  secretLookupKey,
} from "./secret-box.js";
import { invalidateKv } from "./kv.js";
import { TMDB_API_KEY_KV } from "./tmdb-client.js";
import { OMDB_API_KEY_KV } from "./omdb.js";
import { RPDB_API_KEY_KV } from "./rpdb.js";
import { AI_CONFIG_KEY } from "./ai.js";
import { AI_IMAGE_CONFIG_KEY } from "./owner-keys.js";
import { VAPID_KEYS_KV } from "./push.js";

// `decryptSecret` reads a plaintext row back unchanged, so the app is correct
// the moment it deploys — but a row nobody re-saves stays plaintext forever,
// and a plaintext row in a dump is exactly what this was for. So every boot
// sweeps the credential-bearing rows and encrypts the ones still in the clear.
//
// It doubles as the one place a rotated API_TOKEN gets named out loud. Every
// read path degrades quietly on its own (an undecryptable key reads as "not
// configured"), which is right at request time and useless as a diagnosis —
// the operator would see integrations drop one at a time with no common cause.
// One startup error naming every affected credential is that cause.

/** KV rows that hold a credential rather than a preference. */
export const SECRET_KV_KEYS = [
  TMDB_API_KEY_KV,
  OMDB_API_KEY_KV,
  RPDB_API_KEY_KV,
  AI_CONFIG_KEY,
  VAPID_KEYS_KV,
] as const;

type Sweep = { encrypted: number; unreadable: string[] };

/**
 * Encrypts still-plaintext credentials in place and reports any that the
 * current key cannot open. Never throws: a deployment with an unreadable
 * credential has to keep starting, since re-entering it means reaching the
 * Settings page this would otherwise have blocked.
 */
export const encryptStoredSecrets = async (logger: FastifyBaseLogger): Promise<Sweep> => {
  const sweep: Sweep = { encrypted: 0, unreadable: [] };

  if (!isSecretEncryptionAvailable()) {
    logger.warn(
      "API_TOKEN is not set, so stored credentials (API keys, Trakt tokens, webhook and add-on URLs) are being kept in plaintext"
    );
    return sweep;
  }

  /** One column's worth of work: encrypt if plaintext, flag if unopenable. */
  const visit = async (
    context: string,
    label: string,
    stored: string,
    persist: (value: string) => Promise<unknown>
  ): Promise<void> => {
    if (isEncryptedSecret(stored)) {
      if (decryptSecret(context, stored) === null) sweep.unreadable.push(label);
      return;
    }
    await persist(encryptIfPlaintext(context, stored)!);
    sweep.encrypted += 1;
  };

  // Each account's AI and image-generation provider configs are credentials too, under their own keys.
  const kvRows = await prisma.kV.findMany({
    where: {
      OR: [
        { key: { in: [...SECRET_KV_KEYS] } },
        { key: { startsWith: `${AI_CONFIG_KEY}:` } },
        { key: { startsWith: `${AI_IMAGE_CONFIG_KEY}:` } },
      ],
    },
  });
  for (const row of kvRows) {
    await visit(kvSecretContext(row.key), row.key, row.value, async (value) => {
      await prisma.kV.update({ where: { key: row.key }, data: { value, updatedAt: new Date() } });
      invalidateKv(row.key);
    });
  }

  for (const token of await prisma.traktToken.findMany()) {
    await visit(SECRET_CONTEXT.traktAccessToken, "Trakt access token", token.accessToken, (value) =>
      prisma.traktToken.update({ where: { id: token.id }, data: { accessToken: value } })
    );
    await visit(SECRET_CONTEXT.traktRefreshToken, "Trakt refresh token", token.refreshToken, (value) =>
      prisma.traktToken.update({ where: { id: token.id }, data: { refreshToken: value } })
    );
  }

  // A channel's URL is a credential too: for Discord and generic webhooks it
  // is the only one.
  for (const channel of await prisma.notificationChannel.findMany()) {
    if (channel.token !== null) {
      await visit(
        SECRET_CONTEXT.notificationChannelToken,
        `Notification channel token (${channel.name})`,
        channel.token,
        (value) => prisma.notificationChannel.update({ where: { id: channel.id }, data: { token: value } })
      );
    }
    await visit(SECRET_CONTEXT.notificationChannelUrl, `Notification channel URL (${channel.name})`, channel.url, (value) =>
      prisma.notificationChannel.update({ where: { id: channel.id }, data: { url: value } })
    );
  }

  // An addon's URL also needs its lookup key, which is what keeps the same
  // addon from being installed twice; both are written together.
  for (const addon of await prisma.profileAddon.findMany()) {
    const context = SECRET_CONTEXT.profileAddonManifestUrl;
    if (isEncryptedSecret(addon.manifestUrl)) {
      const plain = decryptSecret(context, addon.manifestUrl);
      if (plain === null) {
        sweep.unreadable.push(`Add-on URL (${addon.name})`);
      } else if (addon.manifestUrlKey === null) {
        await prisma.profileAddon.update({
          where: { id: addon.id },
          data: { manifestUrlKey: secretLookupKey(context, plain) },
        });
      }
      continue;
    }
    await prisma.profileAddon.update({
      where: { id: addon.id },
      data: { manifestUrl: encryptIfPlaintext(context, addon.manifestUrl)!, manifestUrlKey: secretLookupKey(context, addon.manifestUrl) },
    });
    sweep.encrypted += 1;
  }

  // Logos came after addresses, so they have their own pass. The copy in the cached manifest goes.
  for (const addon of await prisma.profileAddon.findMany({ where: { logo: { not: null } }, select: { id: true, name: true, logo: true, manifest: true } })) {
    if (isEncryptedSecret(addon.logo!)) continue;
    const manifest = addon.manifest;
    await prisma.profileAddon.update({
      where: { id: addon.id },
      data: {
        logo: encryptIfPlaintext(SECRET_CONTEXT.profileAddonLogo, addon.logo!)!,
        ...(manifest !== null && typeof manifest === "object" && !Array.isArray(manifest) ? { manifest: { ...manifest, logo: null } } : {}),
      },
    });
    sweep.encrypted += 1;
  }

  for (const connection of await prisma.profileConnection.findMany()) {
    await visit(
      SECRET_CONTEXT.profileConnectionCredentials,
      `${connection.provider} sign-in`,
      connection.credentials,
      (value) => prisma.profileConnection.update({ where: { id: connection.id }, data: { credentials: value } })
    );
  }

  // A profile's synced API keys: one this key can't open reaches no device until a device saves its keys again.
  for (const document of await prisma.profileDocument.findMany({ where: { kind: "provider-keys" } })) {
    const keys = openProviderKeys(document.document);
    if (keys === null) {
      sweep.unreadable.push("A profile's synced API keys");
      continue;
    }
    // Saved while this server had no encryption key (development): sealed now, like the rest.
    // The version stays, since nothing a device would merge has changed.
    const sealed = sealedProviderKeys(document.document);
    if (sealed !== null && !isEncryptedSecret(sealed)) {
      await prisma.profileDocument.update({
        where: { profileId_kind: { profileId: document.profileId, kind: "provider-keys" } },
        data: { document: sealProviderKeys(keys) },
      });
      sweep.encrypted += 1;
    }
  }

  // TV settings and Home folders, read one at a time since each can be large.
  // Written only over the version read, and without moving it: a save made
  // meanwhile is already sealed, and nothing a device would merge has changed.
  for (const { profileId } of await prisma.profileDocument.findMany({ where: { kind: "tv-settings" }, select: { profileId: true } })) {
    const row = await prisma.profileDocument.findUnique({ where: { profileId_kind: { profileId, kind: "tv-settings" } } });
    if (!row) continue;
    if (isSealedDocument(row.document)) {
      if (openDocument(SECRET_CONTEXT.profileTvSettings, row.document) === undefined) sweep.unreadable.push("A profile's TV settings");
      continue;
    }
    const { count } = await prisma.profileDocument.updateMany({
      where: { profileId, kind: "tv-settings", version: row.version },
      data: { document: sealDocument(SECRET_CONTEXT.profileTvSettings, row.document) },
    });
    sweep.encrypted += count;
  }
  for (const { profileId } of await prisma.profileCollections.findMany({ select: { profileId: true } })) {
    const row = await prisma.profileCollections.findUnique({ where: { profileId } });
    if (!row) continue;
    if (isSealedDocument(row.collections)) {
      if (openDocument(SECRET_CONTEXT.profileCollections, row.collections) === undefined) sweep.unreadable.push("A profile's Home folders");
      continue;
    }
    const { count } = await prisma.profileCollections.updateMany({
      where: { profileId, version: row.version },
      data: { collections: sealCollections(row.collections) },
    });
    sweep.encrypted += count;
  }

  // Approved titles' pictures from anywhere but public artwork hosts are no
  // longer kept (lib/kids-rules.ts), and reading leaves them out; this takes
  // them out of the stored rules too.
  for (const profile of await prisma.profile.findMany({
    where: { kidsRules: { not: Prisma.DbNull } },
    select: { id: true, kidsRules: true, kidsRulesUpdatedAt: true },
  })) {
    const stored = profile.kidsRules;
    if (!stored || typeof stored !== "object" || Array.isArray(stored) || !Array.isArray(stored.approvedTitles)) continue;
    let dropped = false;
    const approvedTitles = stored.approvedTitles.map((title) => {
      if (!title || typeof title !== "object" || Array.isArray(title)) return title;
      const cleaned = { ...title };
      for (const key of ["poster", "background"]) {
        const address = cleaned[key];
        if (typeof address !== "string" || publicArtworkUrl(address) !== null) continue;
        cleaned[key] = null;
        dropped = true;
      }
      return cleaned;
    });
    if (!dropped) continue;
    await prisma.profile.updateMany({
      where: { id: profile.id, kidsRulesUpdatedAt: profile.kidsRulesUpdatedAt },
      data: { kidsRules: { ...stored, approvedTitles } },
    });
  }

  // Two-factor secrets are only ever written encrypted, so there is nothing to
  // encrypt here — but one the current key can't open locks its account out of
  // codes (recovery codes still work), and that belongs in the same report.
  const totpAccounts = await prisma.account.findMany({
    where: { totpSecret: { not: null } },
    select: { username: true, totpSecret: true },
  });
  for (const account of totpAccounts) {
    if (account.totpSecret && decryptSecret(SECRET_CONTEXT.accountTotpSecret, account.totpSecret) === null) {
      sweep.unreadable.push(`Two-factor secret (${account.username})`);
    }
  }

  if (sweep.encrypted > 0) {
    logger.info(
      { count: sweep.encrypted },
      "Encrypted stored credentials that were still in plaintext from before encryption at rest"
    );
  }

  if (sweep.unreadable.length > 0) {
    logger.error(
      { credentials: sweep.unreadable },
      `${sweep.unreadable.length} stored credential(s) cannot be decrypted, which means ${secretKeyRootName()} has changed since they were saved. ` +
        `Restore the previous ${secretKeyRootName()}, or re-enter these from Settings — they are unusable until you do. ` +
        "TV settings and Home folders can't be re-entered over: `fetch forget-unreadable` clears them, and a TV or computer that has them saves them again. " +
        "To change the key without losing them, use `fetch rotate-key` (README, \"Secrets at rest\")."
    );
  }

  return sweep;
};

/**
 * `fetch forget-unreadable`: deletes the TV settings and Home folders the
 * current key can't open, for a server whose old key is gone for good. Each
 * profile then has none, as before its first save, which is where a TV or
 * computer that still has its own copy sends it.
 */
export const forgetUnreadableDocuments = async (): Promise<{ settings: number; collections: number }> => {
  const forgotten = { settings: 0, collections: 0 };
  for (const { profileId } of await prisma.profileDocument.findMany({ where: { kind: "tv-settings" }, select: { profileId: true } })) {
    const row = await prisma.profileDocument.findUnique({ where: { profileId_kind: { profileId, kind: "tv-settings" } } });
    if (!row || openDocument(SECRET_CONTEXT.profileTvSettings, row.document) !== undefined) continue;
    forgotten.settings += (await prisma.profileDocument.deleteMany({ where: { profileId, kind: "tv-settings", version: row.version } })).count;
  }
  for (const { profileId } of await prisma.profileCollections.findMany({ select: { profileId: true } })) {
    const row = await prisma.profileCollections.findUnique({ where: { profileId } });
    if (!row || openDocument(SECRET_CONTEXT.profileCollections, row.collections) !== undefined) continue;
    forgotten.collections += (await prisma.profileCollections.deleteMany({ where: { profileId, version: row.version } })).count;
  }
  return forgotten;
};
