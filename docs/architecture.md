# Architecture

This file describes **what exists now**. Plans live in [roadmap.md](roadmap.md),
and the reasons in [decisions/](decisions/).

## Today (foundation only)

- `api/public/openapi.yaml` defines `/api/v1/system/health` and
  `/api/v1/system/info`. Health checks that SQLite can read `server_meta`
  and returns HTTP 503 when it can't. The info endpoint reports the server name,
  version, supported API versions and capability flags, which apps use to check
  compatibility ([ADR 0007](decisions/0007-updates-and-releases.md)).
- `server/` is one Go binary, `enzign-audio`:
  - `cmd/enzign-audio` loads config, opens `<data-dir>/enzign-audio.db`,
    builds the app and serves HTTP. It closes the database on shutdown.
  - `internal/platform/config` provides typed config: defaults, then
    `ENZIGN_AUDIO_*` environment variables, then flags.
  - `internal/platform/buildinfo` holds the version, stamped at build time.
  - `internal/platform/probe` reads local audio metadata with FFprobe. It
    returns duration, codec and stream details, chapters, cover presence, and
    raw and normalized tags. It limits each invocation to 15 seconds by
    default and permits only the local file protocol. Configure the executable
    with `ENZIGN_AUDIO_FFPROBE` or `-ffprobe` (default `ffprobe`).
  - `internal/platform/db` opens SQLite through the pure-Go modernc driver
    with WAL, foreign keys, full synchronization, a busy timeout and immediate
    write transactions. Goose applies embedded, numbered SQL migrations at
    startup. The first migration creates `server_meta`.
  - Before upgrading an existing schema, the server writes a standalone SQLite
    snapshot to `<data-dir>/backups/` with the UTC timestamp and both migration
    versions in its name, and records it in a `migration-in-progress` marker.
    It stops startup if it can't save the snapshot. If a migration fails, the
    server moves the snapshot back into place (no extra disk space needed) and
    exits at the previous version. If the server stops mid-migration, the next
    start rolls back to the marked snapshot first. After a successful
    migration it clears the marker and, as best-effort housekeeping, keeps the
    newest three snapshots.
  - With the server stopped, `db.Restore(snapshot, dbPath)` verifies the
    snapshot and installs a copy with one rename, keeping the replaced
    database and its sidecar files under a `.before-restore-` suffix. It works
    when the current database is damaged, and the database path never goes
    missing. It refuses a target that isn't a file. The server and restore
    lock the symlink-resolved path for exclusive ownership.
  - On Unix the database files are readable only by the server's user. On
    Windows they inherit the data directory's permissions, so that directory
    must be private.
  - The server binds its port before opening the database, so a failed start
    never migrates it.
  - `internal/apigen` holds code generated from the contract. Don't edit it.
  - `internal/system` is the first feature package: health and info.
  - `internal/app` wires features into the generated router.
- `mise run fixtures` uses FFmpeg to generate synthetic audio under
  `out/fixtures/`. Probe integration tests generate the same files in a
  temporary directory and skip when FFmpeg or FFprobe is unavailable.
- CI installs FFmpeg and runs the server checks (format, vet, lint,
  architecture rules, generated-code drift, tests) when server, API, or
  fixture sources change. An always-run `gate` job is the required check.

## Planned shape (summary)

See the ADRs for details: native apps that reach the server through a tailcat
loopback bridge ([0006](decisions/0006-connectivity-tailcat.md)), a separate
updater ([0007](decisions/0007-updates-and-releases.md)) and optional
workers ([0008](decisions/0008-optional-workers.md)). Move each into
"Today" as it lands.
