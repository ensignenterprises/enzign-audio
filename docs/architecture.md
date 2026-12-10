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
    the library catalog and its SQLite FTS5 search index. The third adds
    detected container and file identity information for playback, and
    household profiles and device credentials.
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
  - `internal/media` serves original and transcoded audio under `/api/v1/media`.
  - `internal/household` manages profiles, roles and device credentials.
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
  while serving the tested routes. The filter also applies to FFprobe and FFmpeg. With
  FFmpeg and FFprobe available, the test verifies that scans index synthetic
  music and spoken audio, that those items can be browsed and searched with a
  locally issued credential, and that original and transcoded playback
  complete under the filter.
  The test first verifies the filter with a deliberate socket attempt. It
  skips when the kernel cannot apply the filter, except in CI, where that
  fails the test.
- `mise run fixtures` uses FFmpeg to generate synthetic audio under
  `out/fixtures/`. Probe integration tests generate the same files in a
  temporary directory and skip when FFmpeg or FFprobe is unavailable.
- CI installs FFmpeg and runs the server checks (format, vet, lint,
  architecture rules, generated-code drift, tests) when server, API, or
  fixture sources change. An always-run `gate` job is the required check.

## Household access

With the server stopped, run
`enzign-audio admin create --name 'Household Admin' --device-name 'Setup Terminal'`
on the server. Use the same `--data-dir` or `ENZIGN_AUDIO_DATA_DIR` as the
server. The command takes the same exclusive database lock as the server
and creates the first administrator and its device in one transaction. It
prints the bearer credential to standard output before committing and rolls
back if output fails. With the server stopped, run `enzign-audio household list`
to find profile and device IDs in JSON. To replace a lost credential, use
`enzign-audio device issue --profile ID --name 'Device Name'` with the
profile ID from that listing.

The server defaults to plain HTTP on `127.0.0.1:8090`. Binding to a
non-loopback address requires `-insecure-lan-http` or
`ENZIGN_AUDIO_INSECURE_LAN_HTTP=1`. The server warns at startup because
network traffic, including bearer credentials, is unencrypted. The HTTP
server allows up to 30 seconds to read a request, including its body.

Send device credentials in the `Authorization: Bearer` header. Health and
system info are public. All other `/api/v1` requests require a valid device
credential. Administrators manage profiles through `/api/v1/profiles`, list
and revoke devices through `/api/v1/devices`, and start library scans.
Members can browse and search the catalog and check scan status.
Requests without a valid device get HTTP 401. Members get HTTP 403 on
administrator operations.

The server stores a SHA-256 hash of each credential and checks the profile's
current role on each request. Administrator writes recheck the role and
credential in the transaction that performs the write or starts the scan.
If either has changed and no longer grants access, the write returns HTTP 403.
A device has a human-readable name and a last-seen timestamp refreshed at
most once per minute when SQLite can accept the write immediately.
Revocation blocks subsequent requests and keeps the device visible in the
administrator's list. Deleting a profile also deletes its device credentials.
SQLite rejects deletions, demotions, and revocations that would leave the
household without an active administrator credential. The API returns HTTP
409 for these conflicts.

## Library

Configure roots with repeatable `-library` flags, for example
`-library 'music=/media/Music' -library 'spoken=/media/Audio Books'`.
`ENZIGN_AUDIO_LIBRARY` accepts the same `kind=PATH` entries, one per line.
Flags replace the environment list. Relative paths resolve from the server's
working directory. Configure separate directories for each root.

The scanner walks each root through an open directory handle and skips hidden
entries, symlinks and non-audio extensions. It opens files relative to that
handle. On Linux and macOS with `/dev/fd` available, FFprobe reads the open
file through `/dev/fd/3`. On other systems, and when `/dev/fd` is unavailable,
the scanner checks that the input path names the opened file before and after
FFprobe runs. On Windows it rejects configured roots with a reparse point
in any path component at scan start. An ancestor junction swapped in and
restored between the path checks can still redirect a probe.

The scanner identifies a track by its configured root and relative path.
Its opaque ID stays the same across rescans, remounts and restarts while
that path stays in the catalog. A rename or move adds a track at the new
path and makes the old entry eligible for removal. The catalog stores
tags, duration, codec, container, chapters and cover presence. Incremental
scans reuse metadata when file identity, size, modification time and change
time are unchanged. A full scan probes every audio candidate. The startup
scan refreshes catalog rows from older versions so they can be played.

The scanner reads directory entries in batches, uses indexed lookups for
the prior catalog rows in each batch, and commits at most 128 candidates
at a time. Set concurrent probes with `ENZIGN_AUDIO_LIBRARY_WORKERS` or
`-library-workers` (default 2, range 1–8). A short FFprobe health check runs
at the start of each scan. If it fails, the scan ends before writing to the
catalog. An FFprobe exit status of 1 for an input is treated as invalid
media. A file the server isn't permitted to read is counted as skipped and
keeps its existing catalog entry. The scanner marks cataloged files with the current scan generation.
After a root is walked successfully, it removes tracks absent from the
generation or confirmed to be invalid audio, then removes empty albums,
artists and books. A missing or unreadable root, a root replaced during the
scan, a failed walk or a probe tool failure prevents pruning for that root.
Earlier batch commits and removals from successful roots remain visible.

If a successful walk finds fewer audio candidates than half the tracks
previously cataloged in that root, the scanner preserves its catalog
entries from pruning. This covers empty share mount points and missing
nested mounts. The administrator can confirm intentional removals by
starting a scan with `?acceptLargeRemovals=true`. Removing a root from the
configuration removes its catalog entries on startup.

Music groups by album artist and album tags, using the track artist when the
album artist is absent and the folder when album information is incomplete.
Spoken files group by their immediate folder, with each M4B indexed as its
own book. Tracks and parts sort by disc and track numbers, then by relative
filename. Chapter times are relative to the file. Albums, artists and books
have paged lists. Album and book details include their ordered files and
opaque IDs that persist across rescans. Search matches word prefixes in
NFC-normalized titles, artist names and collection titles. The API keeps
filesystem paths and raw metadata private.

`POST /api/v1/library/scans` starts or joins a scan and returns HTTP 202 and
a `Location` for status. Pass `?full=true` when starting a full scan. Status
reports discovered candidates while the walk runs, catalog changes as each
batch commits, and unavailable roots. It lists roots held back from pruning
in `suspectRoots` with their opaque IDs and the previous and discovered
counts. The server keeps the latest 16 scan statuses in memory.

## Playback

Album tracks, book parts and search results include a server-relative
`mediaUrl`. GET streams the selected audio. HEAD returns representation
headers without starting FFmpeg. Playback opens the indexed file through
`os.Root`, checks the opened file's identity and timestamps against the
catalog, and checks size, modification time and the filesystem change
token where available before and after each read. Missing files return 404.
A changed file or a row awaiting refresh returns 409 before streaming starts.
An edit during streaming aborts the response.

Original audio supports conditional requests using a strong ETag and
Last-Modified. It supports one byte range per GET, returning 206 with
Content-Range or 416 with `Content-Range: bytes */<size>` for unsatisfiable
ranges, including a zero-length suffix. Requests for multiple ranges receive
the full original. If-Range requires a single matching strong ETag. HTTP dates
and repeated If-Range fields select the full original. If-Match and
If-None-Match accept ETag lists across field lines. HEAD ignores Range.

Omit `formats` to request the original or list playable container and codec
pairs, such as `?formats=mp4:aac,mp3:mp3`. For FFprobe's shared MOV/MP4
demuxer, major brands `M4A `, `M4B `, `mp41`, `mp42`, `isom`, and `iso2`
through `iso9` identify MP4. The `qt  ` brand identifies QuickTime (`mov`).
An unrecognized or missing brand falls back to transcoding when the client
supports it. When the original is unsupported,
`mp4:aac` enables live AAC-LC in fragmented MP4. This output streams
without a fixed length, validators or seeking. Configure FFmpeg with
`ENZIGN_AUDIO_FFMPEG` or `-ffmpeg` (default `ffmpeg`). Two concurrent
transcodes are allowed. A GET that needs a third returns 503 with
`Retry-After: 1`. Both original and transcoded streams have a rolling
30-second write deadline. A blocked write aborts the response. A disconnect,
timed-out write or source edit cancels FFmpeg and releases the transcode slot.
On Unix, cancellation kills the process group.

FFmpeg reads the verified open file directly, with no copy, via `/dev/fd/3`
on Linux and macOS where available. While it runs, the server checks the file
every 250 ms and before every output write; an in-place edit kills FFmpeg and
aborts the response, so a player never receives a complete track built from
changed bytes. A transcode whose output makes no progress for the write
timeout is cancelled even if a write is blocked below the HTTP layer, and
transcoding requires HTTP/1.1 or newer, because an HTTP/1.0 client would read
an aborted stream as complete.

Edit detection relies on file metadata (size, modification time, change
time and identity). A writer that changes bytes without updating any of these,
such as a second write through an already-dirty shared memory mapping, is not
detected. An atomic save that renames a new file over the track interrupts
active playback of the old file, because it changes the old file's change
time; this is the cost of catching same-size in-place edits.
On Windows and systems without that descriptor path, FFmpeg needs the seekable
`fd` protocol to read its inherited standard input. FFmpeg accepts only the
local input protocol in use and only standalone audio containers. Its
diagnostic output is discarded.

## Planned shape (summary)

See the ADRs for details: native apps that reach the server through a tailcat
loopback bridge ([0006](decisions/0006-connectivity-tailcat.md)), a separate
updater ([0007](decisions/0007-updates-and-releases.md)) and optional
workers ([0008](decisions/0008-optional-workers.md)). Move each into
"Today" as it lands.
