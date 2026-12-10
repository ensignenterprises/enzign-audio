# Architecture

This file describes **what exists now**. Plans live in [roadmap.md](roadmap.md),
and the reasons in [decisions/](decisions/).

## Today

- `api/public/openapi.yaml` defines `/api/v1/system/health` and
  `/api/v1/system/info`. Health checks that SQLite can read `server_meta`
  and returns HTTP 503 when it can't. The info endpoint reports the server name,
  version, supported API versions and capability flags, which apps use to check
  compatibility ([ADR 0007](decisions/0007-updates-and-releases.md)).
- `server/` is one Go binary, `enzign-audio`:
  - `cmd/enzign-audio` loads config, opens `<data-dir>/enzign-audio.db`,
    builds the app and serves HTTP. Shutdown cancels background scans and
    waits for them within the HTTP shutdown deadline before closing SQLite.
    Database operations from a scan stalled on the filesystem keep the
    canceled context even if the filesystem call returns after shutdown.
  - `internal/platform/config` provides typed config: defaults, then
    `ENZIGN_AUDIO_*` environment variables, then flags. The listen address
    must be an IP literal and numeric port, so binding never needs DNS.
  - `internal/platform/buildinfo` holds the version, stamped at build time.
  - `internal/platform/probe` reads local audio metadata with FFprobe. It
    returns duration, codec and stream details, chapters, cover presence, and
    raw and normalized tags. It limits each invocation to 15 seconds by
    default and permits only the local file protocol and standalone audio
    containers. Configure the executable with `ENZIGN_AUDIO_FFPROBE` or
    `-ffprobe` (default `ffprobe`).
  - `internal/platform/db` opens SQLite through the pure-Go modernc driver
    with WAL, foreign keys, full synchronization, a busy timeout and immediate
    write transactions. Goose applies embedded, numbered SQL migrations at
    startup. The first migration creates `server_meta`. The second creates
    the library catalog and its SQLite FTS5 search index.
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
  - `internal/library` scans configured music and spoken audio folders at
    startup and serves library browse, search and scan status under
    `/api/v1/library`.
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
  while serving the tested routes. The filter applies to FFprobe, too. With
  FFmpeg and FFprobe available, the test verifies that scans index synthetic
  music and spoken audio and that those items can be browsed and searched.
  The test first verifies the filter with a deliberate socket attempt. It
  skips when the kernel cannot apply the filter, except in CI, where that
  fails the test.
- `mise run fixtures` uses FFmpeg to generate synthetic audio under
  `out/fixtures/`. Probe integration tests generate the same files in a
  temporary directory and skip when FFmpeg or FFprobe is unavailable.
- CI installs FFmpeg and runs the server checks (format, vet, lint,
  architecture rules, generated-code drift, tests) when server, API, or
  fixture sources change. An always-run `gate` job is the required check.

## Library

Configure roots with repeatable `-library` flags, for example
`-library 'music=/media/Music' -library 'spoken=/media/Audio Books'`.
`ENZIGN_AUDIO_LIBRARY` accepts the same `kind=PATH` entries, one per line.
Flags replace the environment list. Relative paths resolve from the server's
working directory. Configure separate directories for each root.

The scanner walks each root through an open directory handle and skips hidden
entries, symlinks and non-audio extensions. It opens files relative to that
handle. On Linux, macOS and other Unix systems, FFprobe reads the open file
through `/dev/fd/3`. On Windows it reads the file's path, and the probe fails
unless that path names the opened file both before and after FFprobe runs.
The scanner stores each file's root, relative path, size, modification time,
available filesystem change token, tags, duration, codec, chapters and cover
presence. Incremental scans skip files whose size, modification time and
available change token are unchanged. Unix change tokens include inode and
change time. A full scan probes every audio candidate.

The scanner discovers files across all roots before probing and commits
results in short transactions of at most 128 files. Set concurrent probes
with `ENZIGN_AUDIO_LIBRARY_WORKERS` or `-library-workers` (default 2, range
1–8). Once indexing finishes across the roots, the scanner prunes confirmed
missing tracks and unused collections. A failed walk preserves the previous
index for that root. A previously indexed root with no audio candidates is
reported as unavailable, as are missing or unreadable roots. Removing a root
from the configuration removes its catalog entries on startup.

Music groups by album artist and album tags, using the track artist when the
album artist is absent and the folder when album information is incomplete.
Spoken files group by their immediate folder, with each M4B indexed as its
own book. Tracks and parts sort by disc and track numbers, then by relative
filename. Chapter times are relative to the file. Albums, artists and books
have paged lists. Album and book details include their ordered files and
opaque IDs that persist across rescans. Content fingerprints use the file
size, duration and a hash of up to 64 KiB from each end. They let the scanner
preserve track IDs across unambiguous renames and cross-root moves, along
with the IDs of single-file M4B books and albums moved as a group to a new
location. Matching from an unexpectedly empty root also requires matching
filesystem identity, so a duplicate on another root cannot claim its IDs
while the share is offline. Search matches word prefixes in NFC-normalized
titles, artist names and collection titles. The API keeps filesystem paths
and raw metadata private.

`POST /api/v1/library/scans` starts or joins a scan and returns HTTP 202 and
a `Location` for status. Pass `?full=true` when starting a full scan. Status
reports discovered candidates while the walk runs, catalog changes as each
batch commits, and unavailable roots. The server keeps the latest 16 scan
statuses in memory. Scan requests are intended for the local administrator.
The server defaults to `127.0.0.1:8090` and currently accepts requests
without profiles or roles.

## Planned shape (summary)

See the ADRs for details: native apps that reach the server through a tailcat
loopback bridge ([0006](decisions/0006-connectivity-tailcat.md)), a separate
updater ([0007](decisions/0007-updates-and-releases.md)) and optional
workers ([0008](decisions/0008-optional-workers.md)). Move each into
"Today" as it lands.
