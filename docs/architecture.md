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
    `ENZIGN_AUDIO_*` environment variables, then flags. The listen address
    must be an IP literal and numeric port, so binding never needs DNS.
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
  - Every replacement of the database file is a pending install: a prepared
    file is placed next to the database, `<db>.install` records it durably,
    and then one rename swaps it in. If the server stops partway, the next
    start finishes the swap before opening SQLite, so a crash can't leave a
    half-replaced database or block startup.
  - Before upgrading an existing schema, the server snapshots it (SQLite
    `VACUUM INTO`) as such a pending install and stops startup if it can't.
    If a migration fails, or the server stops mid-migration, the install
    rolls the database back to the snapshot; moving a file on the same
    filesystem needs no free space. After a successful migration the server
    clears the install and moves the snapshot to `<data-dir>/backups/`, named
    with the UTC timestamp and both versions, keeping the newest three.
  - With the server stopped, `db.Restore(snapshot, dbPath)` verifies the
    snapshot, keeps the current database and sidecar files under a
    `.before-restore-` suffix (hard links, or copies), and installs the
    snapshot the same way. It refuses a target that isn't a file, and it
    supersedes a rollback left pending by an interrupted migration. The
    server and restore lock the symlink-resolved path for exclusive ownership.
  - On Unix the database files are readable only by the server's user. On
    Windows they inherit the data directory's permissions, so that directory
    must be private.
  - The server binds its port before opening the database, so a failed start
    never migrates it.
  - `internal/apigen` holds code generated from the contract. Don't edit it.
  - `internal/system` is the first feature package: health and info.
  - `internal/app` wires features into the generated router.
  - Handlers map typed service errors to RFC 9457 responses using the shared
    API schema. The HTTP layer also uses that schema for bad requests,
    unmatched routes, unsupported methods and unexpected failures. A handler
    panic returns a generic 500 if the headers are still pending, or aborts
    an already committed response.
  - Responses carry a server-generated `X-Request-ID`. The info request log
    records that ID, method (nonstandard methods as `other`), route pattern,
    status (0 and `aborted` for a request aborted before any response),
    response body bytes and duration. Raw paths appear only at debug level. Request bodies and query
    strings are excluded at every log level.
- On Linux (amd64 and arm64), the outbound privacy test starts the server with
  a temporary database and a loopback listener. A kernel filter fails the
  server process if it tries to open or connect a socket during startup or
  while serving the tested routes. The test first verifies the filter with a
  deliberate socket attempt. It skips when the kernel cannot apply the
  filter, except in CI, where that fails the test.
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
