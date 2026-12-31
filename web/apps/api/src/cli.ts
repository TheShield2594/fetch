/**
 * `fetch`: recovery commands for the server's operator, run inside the API
 * container where the database is reachable:
 *
 *   docker compose exec api fetch reset-password <username>
 *   docker compose exec api fetch reset-2fa <username>
 *   docker compose exec api fetch clear-pin <profile>
 *   docker compose exec api fetch accounts
 *   docker compose exec api fetch addon-key
 *   docker compose exec api fetch forget-unreadable
 *   docker compose run --rm api fetch rotate-key --old <key> --new <key>
 *
 * They exist because a forgotten admin password or profile PIN otherwise
 * needed the database edited by hand: nothing on the website can reset the
 * admin's password, and nobody can open a profile whose PIN is lost. Someone
 * with a shell on the server already controls everything these commands touch.
 * `addon-key` is the odd one out: it prints the add-on service's
 * `FETCH_ADDON_KEY`, which is derived from `API_TOKEN` and so is only to be had
 * where that token is (#637). `rotate-key` moves every stored credential onto a
 * new encryption key, which is otherwise a matter of re-entering them all (#638).
 * Documented in docs/troubleshooting.md.
 */
import { pathToFileURL } from "node:url";
import { deriveAddonKey } from "@fetch/shared";
import { printable } from "./lib/printable.js";
import { prisma } from "./lib/prisma.js";
import {
  clearProfilePin,
  generateTemporaryPassword,
  isValidPassword,
  PASSWORD_ERROR,
  removeTotp,
  setTemporaryPassword,
} from "./lib/account-admin.js";
import { recordAccountEvent } from "./lib/account-events.js";
import { secretKeyRoot } from "./lib/secret-box.js";
import { forgetUnreadableDocuments } from "./lib/secret-migration.js";
import { RotationError, rotateStoredSecrets } from "./lib/secret-rotation.js";
import { MIN_API_TOKEN_LENGTH } from "./lib/startup-config.js";
import { UUID_V4_PATTERN } from "./lib/types.js";

const USAGE = `Usage: fetch <command> [options]

Commands:
  accounts                         List accounts and their profiles.
  addon-key                        Print FETCH_ADDON_KEY, the add-on service's
                                   credential, for .env. It is derived from
                                   API_TOKEN and changes when that does.
  reset-password <username>        Give an account a temporary password. It is
      [--password <password>]      signed out of every browser (not its TVs)
                                   and asked for a new password at its next
                                   sign-in. Without --password a random one is
                                   made and printed.
  reset-2fa <username>             Turn off an account's two-factor sign-in,
                                   for a lost authenticator with no recovery
                                   codes left. Its password is unchanged; it
                                   can turn two-factor on again in Settings.
  clear-pin <profile>              Remove a profile's PIN. <profile> is its id,
      [--account <username>]       or its name, in quotes if it has a space
                                   ("Kids Room"). Add --account when two
                                   accounts have a profile of that name.
  rotate-key --old <key>           Re-encrypt every stored credential from the
      --new <key>                  key they are under now (FETCH_SECRET_KEY, or
                                   API_TOKEN if that is unset) to a new one, in
                                   one transaction. Then set FETCH_SECRET_KEY
                                   to the new key. Stop the API first. See the
                                   README, "Secrets at rest".
  forget-unreadable                Delete the TV settings and Home folders that
                                   can't be decrypted because the key changed
                                   and the old one is lost. Everything readable
                                   is left alone. Put the old key back instead
                                   if you still have it.
`;

class UsageError extends Error {}

/** What each command accepts. Anything else is refused before it runs. */
const COMMANDS: Record<string, { args: number; argName?: string; options: string[] }> = {
  accounts: { args: 0, options: [] },
  "addon-key": { args: 0, options: [] },
  "reset-password": { args: 1, argName: "a username", options: ["password"] },
  "reset-2fa": { args: 1, argName: "a username", options: [] },
  "clear-pin": { args: 1, argName: "a profile id or name", options: ["account"] },
  "rotate-key": { args: 0, options: ["old", "new"] },
  "forget-unreadable": { args: 0, options: [] },
};

/** `--name value` options and the positional arguments around them. */
export const parseArgs = (argv: string[]) => {
  const positional: string[] = [];
  // No prototype: `--__proto__ x` would otherwise set the object's prototype
  // rather than a key, and slip past the unknown-option check below.
  const options: Record<string, string> = Object.create(null) as Record<string, string>;
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]!;
    if (arg === "--help" || arg === "-h") {
      options.help = "true";
    } else if (arg.startsWith("--")) {
      const name = arg.slice(2);
      const value = argv[i + 1];
      if (value === undefined || value.startsWith("--")) throw new UsageError(`--${name} needs a value`);
      // An empty value (`--account ""`) would read as the option being absent
      // and drop the scope it was meant to add.
      if (!value.trim()) throw new UsageError(`--${name} needs a value`);
      options[name] = value;
      i += 1;
    } else {
      positional.push(arg);
    }
  }
  return { positional, options };
};

const listAccounts = async (out: (line: string) => void) => {
  const accounts = await prisma.account.findMany({
    orderBy: { createdAt: "asc" },
    include: { profiles: { orderBy: { createdAt: "asc" }, select: { id: true, name: true, pinHash: true } } },
  });
  if (accounts.length === 0) {
    out("No accounts yet. Open the website to create the admin account.");
    return;
  }
  for (const account of accounts) {
    out(`${account.username}${account.isAdmin ? " (admin)" : ""}${account.totpSecret ? " [2FA]" : ""}`);
    for (const profile of account.profiles) {
      out(`  ${printable(profile.name)}${profile.pinHash ? " [PIN]" : ""}  ${profile.id}`);
    }
  }
};

// Printed alone on its line, so `fetch addon-key` can be captured by a script;
// the explanation goes to stderr.
const printAddonKey = (out: (line: string) => void) => {
  const apiToken = process.env.API_TOKEN;
  if (!apiToken) throw new UsageError("API_TOKEN is not set, so there is no add-on key to derive.");
  console.error("Set this as FETCH_ADDON_KEY in the .env next to docker-compose.yml, then run");
  console.error("`docker compose up -d addon`. It changes whenever API_TOKEN does.");
  out(deriveAddonKey(apiToken));
};

const resetPassword = async (username: string | undefined, chosen: string | undefined, out: (line: string) => void) => {
  if (!username) throw new UsageError("reset-password needs a username");
  const account = await prisma.account.findUnique({ where: { username: username.trim().toLowerCase() } });
  if (!account) throw new UsageError(`No account is called "${username}". Run "fetch accounts" to list them.`);
  if (chosen !== undefined && !isValidPassword(chosen)) throw new UsageError(PASSWORD_ERROR);

  const password = chosen ?? generateTemporaryPassword();
  await setTemporaryPassword(account.id, password);
  await recordAccountEvent(account.id, "password_reset", { detail: "From the server" });
  out(`${account.username} has a temporary password and has been signed out of every browser.`);
  out("Their access tokens are deleted and single sign-on is unlinked.");
  out("Their TVs stay signed in; they can sign those out in Settings → Account.");
  out("Their profiles' Stremio addon and calendar addresses, shared links, webhook key and unused invites have stopped");
  out("working. They can make new ones in Settings, and in each list's sharing options.");
  if (chosen === undefined) out(`Temporary password: ${password}`);
  out("They'll be asked to choose a new one when they sign in.");
};

const resetTwoFactor = async (username: string | undefined, out: (line: string) => void) => {
  if (!username) throw new UsageError("reset-2fa needs a username");
  const account = await prisma.account.findUnique({ where: { username: username.trim().toLowerCase() } });
  if (!account) throw new UsageError(`No account is called "${username}". Run "fetch accounts" to list them.`);
  if (!account.totpSecret && !account.totpPendingSecret) {
    out(`${account.username} doesn't use two-factor sign-in. Nothing to do.`);
    return;
  }
  await removeTotp(account.id);
  await recordAccountEvent(account.id, "totp_disabled", { detail: "From the server" });
  out(`Turned off two-factor sign-in for ${account.username}. They sign in with their password alone now,`);
  out("and can turn two-factor on again in Settings → Account.");
};

const clearPin = async (target: string | undefined, accountName: string | undefined, out: (line: string) => void) => {
  if (!target) throw new UsageError("clear-pin needs a profile id or name");
  const account = accountName
    ? await prisma.account.findUnique({ where: { username: accountName.trim().toLowerCase() } })
    : null;
  if (accountName && !account) throw new UsageError(`No account is called "${accountName}".`);

  const matches = await prisma.profile.findMany({
    where: {
      ...(UUID_V4_PATTERN.test(target) ? { id: target } : { name: { equals: target.trim(), mode: "insensitive" } }),
      ...(account ? { accountId: account.id } : {}),
    },
    include: { account: { select: { username: true } } },
  });
  if (matches.length === 0) throw new UsageError(`No profile matches "${target}". Run "fetch accounts" to list them.`);
  if (matches.length > 1) {
    const where = matches.map((profile) => `  ${printable(profile.name)} (${profile.account?.username ?? "no account"})  ${profile.id}`);
    throw new UsageError(`More than one profile matches "${target}". Use its id, or add --account:\n${where.join("\n")}`);
  }
  const profile = matches[0]!;
  if (!profile.pinHash) {
    out(`${printable(profile.name)} has no PIN. Nothing to do.`);
    return;
  }
  await clearProfilePin(profile.id);
  if (profile.accountId) await recordAccountEvent(profile.accountId, "pin_cleared", { detail: `${profile.name}, from the server` });
  out(`Removed the PIN from ${printable(profile.name)}. Set a new one in Settings → Profile.`);
};

const rotateKey = async (oldKey: string | undefined, newKey: string | undefined, out: (line: string) => void) => {
  if (!oldKey || !newKey) throw new UsageError("rotate-key needs both --old and --new.");
  if (oldKey === newKey) throw new UsageError("--old and --new are the same key. Nothing to do.");
  if (newKey.length < MIN_API_TOKEN_LENGTH) {
    throw new UsageError(`--new must be at least ${MIN_API_TOKEN_LENGTH} characters. Generate one with \`openssl rand -hex 32\`.`);
  }
  // The point of a separate key is that the admin bearer can change without it.
  if (process.env.API_TOKEN && newKey === process.env.API_TOKEN) {
    throw new UsageError("--new is API_TOKEN. Give the encryption key its own value: `openssl rand -hex 32`.");
  }
  const current = secretKeyRoot();
  if (current !== null && current !== oldKey && current !== newKey) {
    console.error("Note: --old is not the key this container is configured with; using --old as given.");
  }

  let report;
  try {
    report = await rotateStoredSecrets(oldKey, newKey);
  } catch (error) {
    if (error instanceof RotationError) {
      const list = error.unreadable.map((label) => `  ${printable(label)}`).join("\n");
      throw new UsageError(list ? `${error.message}\n${list}` : error.message);
    }
    throw error;
  }
  out(`Re-encrypted ${report.reencrypted} stored credential row(s) under the new key.`);
  out("Now set FETCH_SECRET_KEY to the new key in the .env next to docker-compose.yml, and run");
  out("`docker compose up -d`. Until you do, the API can't read them. API_TOKEN, add-on URLs and");
  out("profile unlocks are unaffected.");
};

const forgetUnreadable = async (out: (line: string) => void) => {
  // Without a key nothing encrypted opens, readable or not.
  if (secretKeyRoot() === null) throw new UsageError("Neither FETCH_SECRET_KEY nor API_TOKEN is set, so nothing can be read.");
  const { settings, collections } = await forgetUnreadableDocuments();
  if (settings + collections === 0) {
    out("Every profile's TV settings and Home folders can be read. Nothing to do.");
    return;
  }
  out(`Deleted what couldn't be read: TV settings for ${settings} profile(s), Home folders for ${collections}.`);
  out("Open Fetch on a TV or computer that has them and it saves its own copy again.");
};

export const run = async (argv: string[], out: (line: string) => void = console.log): Promise<number> => {
  try {
    const { positional, options } = parseArgs(argv);
    const [command, ...rest] = positional;
    if (!command || options.help) {
      out(USAGE);
      return command || options.help ? 0 : 1;
    }
    // Each command's options and arguments, checked before anything is read
    // or written: a misspelt option, or a profile name with a space left
    // unquoted, must be refused rather than run as if it weren't there —
    // `clear-pin Kids Room` would otherwise clear the PIN on "Kids".
    const spec = COMMANDS[command];
    if (!spec) throw new UsageError(`Unknown command "${command}".\n\n${USAGE}`);
    const unknown = Object.keys(options).filter((name) => !spec.options.includes(name));
    if (unknown.length > 0) {
      throw new UsageError(`${command} doesn't take ${unknown.map((name) => `--${name}`).join(", ")}.\n\n${USAGE}`);
    }
    if (rest.length !== spec.args) {
      throw new UsageError(
        rest.length > spec.args
          ? `${command} takes ${spec.args === 0 ? "no arguments" : "one argument"}; got ${rest.length}. Put a name with spaces in quotes: "Kids Room".`
          : `${command} needs ${spec.argName}.`
      );
    }
    switch (command) {
      case "accounts":
        await listAccounts(out);
        return 0;
      case "addon-key":
        printAddonKey(out);
        return 0;
      case "reset-password":
        await resetPassword(rest[0], options.password, out);
        return 0;
      case "reset-2fa":
        await resetTwoFactor(rest[0], out);
        return 0;
      case "rotate-key":
        await rotateKey(options.old, options.new, out);
        return 0;
      case "forget-unreadable":
        await forgetUnreadable(out);
        return 0;
      default:
        await clearPin(rest[0], options.account, out);
        return 0;
    }
  } catch (error) {
    if (error instanceof UsageError) {
      console.error(error.message);
      return 2;
    }
    console.error(error instanceof Error ? error.message : error);
    return 1;
  } finally {
    await prisma.$disconnect();
  }
};

// Run when executed (`node dist/cli.js`), not when imported by a test.
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exitCode = await run(process.argv.slice(2));
}
