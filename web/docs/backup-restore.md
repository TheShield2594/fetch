# Backups and restores

Fetch stores everything in the Postgres database run by the `db` service in
`docker-compose.yml`. Two helper scripts wrap `pg_dump`/`psql` so a backup is
one command and a restore is one command plus a confirmation. This page is the
manual for both: what each script does, in which order, and how to check how
it went — the scripts are short and worth reading too, but nothing here
depends on having read them.

Both scripts talk to the `db` service through `docker compose exec`, so
Docker Compose must already be up. Everything below is run from the
`web/` directory that holds `docker-compose.yml`.

## Taking a backup

```bash
./scripts/backup.sh
```

In order, the script:

1. Resolves the database settings — `POSTGRES_USER` and `POSTGRES_DB` from
   the environment, then from the `.env` next to `docker-compose.yml`, then
   the defaults `postgres`/`fetch` (same resolution `restore.sh` uses, and
   the same defaults `docker-compose.yml` has).
2. Makes sure `BACKUP_DIR` exists — it defaults to `./backups` — and
   `chmod 700`s it, so other local users on the host can't list it.
3. Runs `pg_dump` inside the `db` container (`docker compose exec -T db
   pg_dump -U "$POSTGRES_USER" "$POSTGRES_DB"`) and pipes the SQL straight
   through `gzip` into `backups/fetch-<timestamp>.sql.gz`.
4. `chmod 600`s the file — only you can read it.
5. Checks the dump it just wrote: the last lines of a complete `pg_dump`
   end with `PostgreSQL database dump complete`. `backup.sh` greps for that
   line before it says anything.

If the dump fails or is cut short — the database hiccupped, the disk filled
up, the script was interrupted — the partial file is deleted again, so every
file the script leaves behind is a complete dump. The dump is the whole
database: every profile's watch history and lists, plus the encrypted
credentials Fetch holds for the services you connected. The security
properties of those files (permissions, git-ignoring, what to do with
off-host copies) are described in the
[backup section of the README](../README.md#backup--restore).

## Restoring a backup

```bash
./scripts/restore.sh backups/fetch-<timestamp>.sql.gz
```

Restoring replaces the whole database with the dump's contents, so the
script asks for a typed `yes` before it starts. In order, it:

1. Refuses the file unless it exists and passes the same completeness
   checks as a fresh backup (`gunzip -t`, then the
   `PostgreSQL database dump complete` line at the end). A file that fails
   is reported as `not a complete backup from scripts/backup.sh; nothing
   was changed.`
2. Stops the Fetch services that write to the database — `api`, `addon`,
   `mdns` and `web`, only the ones that are actually running — so nothing
   is writing while the schema is dropped.
3. Replaces the database in a single transaction: it pipes
   `SET client_min_messages TO warning; DROP SCHEMA IF EXISTS public
   CASCADE; CREATE SCHEMA public;` followed by the dump's SQL into
   `psql --single-transaction -v ON_ERROR_STOP=1 -q`. If any statement
   fails, nothing is committed and the database is left exactly as it was.
4. Starts the services it stopped again. This happens even if the restore
   failed, so a bad dump costs you the restart, not the stack.

Because the whole restore is one transaction, it is safe to re-run: a failed
attempt doesn't leave a half-restored database, so you can fix the cause and
try again with the same command. It is not safe to run without a backup of
what is currently in the database — restoring overwrites it, so take
`./scripts/backup.sh` first if the current data matters at all. The same
transaction property is what makes `restore.sh` the right tool after a
migration failed halfway: it works on a schema a failed migration left
half-changed.

## Settings the scripts read

| Setting | Read by | Default | What it changes |
| --- | --- | --- | --- |
| `POSTGRES_USER` | both scripts | `postgres` | The user `pg_dump`/`psql` connect as inside the `db` container. |
| `POSTGRES_DB` | both scripts | `fetch` | The database that is dumped or replaced. |
| `BACKUP_DIR` | `backup.sh` | `./backups` | Where dumps are written. |

Both scripts look at the environment first, then at the `.env` next to
`docker-compose.yml` (parsed, not sourced), then fall back to the defaults —
the same order for every setting, so one place (`​.env`) is enough for a
normal deployment. `POSTGRES_PASSWORD` is not needed: the scripts run inside
the `db` container, where local connections don't ask for it. Point
`BACKUP_DIR` at any directory you own when you want backups somewhere else
(a mounted NAS path, say) — the `700`/`600` permissions follow the files.

## Scheduling backups

`backup.sh` is safe to run on a schedule. A nightly run at 3am, logging into
`BACKUP_DIR`:

```cron
0 3 * * * cd /path/to/fetch/web && ./scripts/backup.sh >> backups/backup.log 2>&1
```

The script keeps no history of its own, so old dumps stay until you move or
delete them. Move them off the host if you want them to survive it —
encrypted, per the README's security notes — and prune on whatever schedule
you like.

## How it went

To check the most recent backup, look at the newest file and make sure it
still validates:

```bash
ls -lt backups | head
gunzip -t backups/fetch-<timestamp>.sql.gz
gunzip -c backups/fetch-<timestamp>.sql.gz | tail -n 5
```

`gunzip -t` walks the whole gzip stream, and the tail should end in
`PostgreSQL database dump complete` — the same two checks the scripts run
themselves. `tail backups/backup.log` shows the cron runs (or any errors in
place of the timestamp line).

After a restore, the services the script stopped should be back up:

```bash
docker compose ps
```

If something failed, the script names the file or statement that did it, and
— because the restore is a single transaction — the database is unchanged;
re-running the same command after fixing the cause is the whole recovery.
