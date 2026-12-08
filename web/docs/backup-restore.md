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

## Upgrading from Postgres 16

The `db` service moved from Postgres 16 to Postgres 19. A new major version
can't open the old one's data files, and Postgres 18 and later also keep their
data in a different place, so `docker-compose.yml` now puts the database in a
new volume, `postgres-data`. The old `pgdata` volume is left as it was. After
the update the stack starts on an **empty** database until you copy your data
across. Nothing is lost: until you delete it, `pgdata` still holds everything.

### If you haven't updated yet

1. Take a backup on the old version: `./scripts/backup.sh`.
2. Update `docker-compose.yml`, then `docker compose pull && docker compose up -d`.
   Postgres 19 starts on the new, empty volume and the migrations create an
   empty schema.
3. Restore the backup into it: `./scripts/restore.sh backups/fetch-<timestamp>.sql.gz`.

### If the stack already runs on Postgres 19

Start a Postgres 16 container on the old volume, and copy straight from it into
the new database. Here `<project>` is your Compose project name, which is the
folder name unless you set one (`docker volume ls` shows `<project>_pgdata`).

```bash
docker compose stop api addon mdns web
docker run -d --name fetch-pg16 --network <project>_fetch \
  -v <project>_pgdata:/var/lib/postgresql/data postgres:16
docker compose exec db sh -c '
  export PGPASSWORD="$POSTGRES_PASSWORD"
  pg_dump -h fetch-pg16 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f /tmp/fetch.sql &&
  { echo "SET client_min_messages TO warning; DROP SCHEMA IF EXISTS public CASCADE; CREATE SCHEMA public;";
    cat /tmp/fetch.sql; } |
  psql --single-transaction -v ON_ERROR_STOP=1 -q -U "$POSTGRES_USER" -d "$POSTGRES_DB" &&
  rm /tmp/fetch.sql && echo "Copied."'
docker compose start api addon mdns web
docker rm -f fetch-pg16
```

As with `restore.sh`, the copy is one transaction: if it fails, the new
database is unchanged and you can run it again. `POSTGRES_PASSWORD` must be the
same one the old database was created with, which it is unless you changed it
in `.env` since.

### Afterwards

Once the app shows your data, take a fresh `./scripts/backup.sh`. When you
no longer want the way back, delete the old volume: `docker volume rm <project>_pgdata`.
To go back instead, put the previous `docker-compose.yml` back and
`docker compose up -d`. Postgres 16 reopens `pgdata` as it was, without
anything written since the update.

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
