# Architecture

This file describes **what exists now**. Plans live in [roadmap.md](roadmap.md),
and the reasons in [decisions/](decisions/).

## Today

- `api/public/openapi.yaml` defines `/api/v1/system/health` and
  `/api/v1/system/info`. Health checks that SQLite can read `server_meta`
  and returns HTTP 503 when it can't. The info endpoint reports the server name,
  version, supported API versions and capability flags, which apps use to check
  compatibility ([ADR 0007](decisions/0007-updates-and-releases.md)). It also
  reports `apiRevision`, which grows when v1 gains something the apps rely on.
  Each app holds the revision it needs. Its home page asks for a server update
  when the server is behind, and for an app update when the server has dropped
  the app's API version. A server that reports no revision counts as 0.
  `/api/v1/system/update` lets admins see and start server updates (see
  [Updates from the apps](#updates-from-the-apps)).
  Device and pairing endpoints live under `/api/v1/devices` (see
  [Pairing and remote access](#pairing-and-remote-access)).
- `server/` is one Go binary, `enzign-audio`:
  - `cmd/enzign-audio` loads config, opens `<data-dir>/enzign-audio.db`,
    builds the app and serves HTTPS on TCP and HTTP on the private admin
    socket. Shutdown cancels background scans and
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
    detected container and file identity information for playback. The fourth
    creates the `profiles` table. The fifth creates `devices` and
    `remote_identity`. The sixth adds LAN credential digests to `devices`
    and creates `lan_identity`. Its pre-upgrade snapshot preserves the
    existing tailcat pairings and identity for rollback. The seventh flags
    music tracks for regrouping. The eighth records whether each library root
    came from server settings or an app. The ninth creates `favorites`. The
    tenth creates `playlists` and `playlist_items`. The eleventh creates
    `progress` and `recents`. The twelfth adds `approved_at_ms` to `devices`
    and approves every existing device. The thirteenth adds saved playback
    queues, and the fourteenth adds spoken bookmarks. The seventeenth adds
    the filename to `ebook_reading`, the eighteenth creates
    `server_settings`, and the nineteenth adds `home_address` to `devices`.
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
    clears the install and then tries to move the snapshot to
    `<data-dir>/backups/`, named with the UTC timestamp and both versions,
    keeping the newest three. If that move fails, the snapshot stays next to
    the database as `enzign-audio.db.install-<name>`.
  - With the server stopped, `db.Restore(snapshot, dbPath)` verifies the
    snapshot, keeps the current database and sidecar files under a
    `.before-restore-` suffix (hard links, or copies), and installs the
    snapshot the same way. It refuses a target that isn't a file, and it
    supersedes a rollback left pending by an interrupted migration. The
    server and restore lock the symlink-resolved path for exclusive ownership.
  - On Unix the database files are readable only by the server's user. On
    Windows they inherit the data directory's permissions. The server makes
    that directory itself, replacing an empty one, with an access list of its
    own: the signed-in person, administrators and the system. It leaves a
    directory with other files in it alone, so that one must already be
    private. So must the folder around it.
  - The server binds its port and its admin socket before opening the
    database, so a failed bind never migrates it. A failure after migrations, such as creating the first
    admin on a full disk, leaves the database at the new version. When that
    start upgraded an existing database, restore its snapshot (see above) to
    return to the previous version. Before restarting a version that predates
    home-network HTTPS, set `-listen` or `ENZIGN_AUDIO_LISTEN` back to a
    loopback address. That version serves library and media over plain HTTP
    without device credentials.
  - `internal/apigen` holds code generated from the contract. Don't edit it.
  - `internal/system` is the first feature package: health and info.
  - `internal/library` scans configured music and spoken audio folders at
    startup and serves library browse, search and scan status under
    `/api/v1/library`.
  - `internal/uploads` accepts music and audiobook uploads in resumable chunks
    from the apps under `/api/v1/uploads`. Admins may upload by
    default. Enable member uploads with `-member-uploads` or
    `ENZIGN_AUDIO_MEMBER_UPLOADS=true`. Each file is limited to 8 GiB, with
    32 GiB reserved across unfinished uploads. The initiating profile can
    continue a transfer from the server's offset after an interruption.
    The apps retry automatically while the upload queue is open.
    Sessions live in server memory and expire after 24 hours of inactivity.
    The server stages audio in a hidden directory inside the selected root,
    validates it with FFprobe, assigns an unused filename and schedules a
    library scan. It compares each chunk with the library files of the same
    size. While one matches, its bytes stand in for the staged file, and an
    upload that matches to the end stores nothing and answers with that file
    and `existing`. A part of a multi-file audiobook matches only in
    its own folder, because the folder is the book and books can share a part.
    Ebook uploads use the shared reader shelf.
  - `internal/media` serves original, transcoded and cleaned audio under
    `/api/v1/media`. `internal/platform/voiceclean` holds the signal
    processing for cleaned speech and runs `cmd/voice-denoise`.
  - `internal/setup` is the page that people at the server's PC set it up
    with, the settings it changes, and backups (see below).
  - `internal/profiles` stores household profiles with opaque IDs, display names
    unique under Unicode case folding, timestamps, and `admin` or `member`
    roles. Profile operations preserve at least one admin once a profile exists.
    On startup, an empty profile table gets one admin. Set its display name
    with `ENZIGN_AUDIO_OWNER_NAME` or `-owner-name` (default `Owner`). The name
    is checked (1–64 characters after trimming) only when that admin is
    created; afterwards the setting is ignored and existing profiles stay
    untouched. Profile names are stored locally and omitted from logs.
    Admins list, create, rename and delete profiles under `/api/v1/profiles`;
    new profiles are members unless created as admins. Deleting a profile
    first revokes its devices (closing their connections), then deletes the
    profile and everything that references it. A device cannot delete its own
    profile. Every paired device reads its own profile at `/api/v1/me`.
  - `internal/favorites` keeps each profile's favorite tracks, albums and
    books under `/api/v1/me/favorites`. Rows hold library IDs without foreign
    keys into the catalog, so a favorite survives rescans and an unplugged
    drive. It is listed without details while its item is missing. Adding
    requires the item to be in the library. Deleting a profile deletes its
    favorites. The Android app moves favorites it had saved only on the
    phone to the server once, dropping items no longer in the library.
  - `internal/playlists` keeps each profile's ordered track lists under
    `/api/v1/me/playlists`: create, rename, delete, add at a position,
    remove one item and reorder by item ID. Items store library track IDs
    with dense positions; the same track can appear twice as separate items.
    Every edit rewrites the order in one write transaction, so concurrent
    edits apply one after another. A playlist holds at most 5000 items. A
    track missing from the library keeps its place without details. Apps play
    and shuffle the listed tracks themselves.
  - `internal/progress` keeps each profile's listening positions under
    `/api/v1/me/progress` and recently played items under `/api/v1/me/recents`.
    The player in each app records what becomes audible, wherever it was
    started: the story, the album when the whole queue is that album, or else
    the song. Plays are stored on the device first, show in recents at once,
    and reach the server when it answers.
    The expanded spoken player opens Bookmarks for the current book on
    Android, desktop and iOS.
    Add here captures the part and offset before the listener types a label
    (up to 160 characters) and note (up to 4096). The profile can edit,
    delete and revisit these positions from the apps.
    `GET /api/v1/me/bookmarks/{bookId}` lists the newest edits first.
    PUT and DELETE append a client-generated bookmark ID to that path.
    A missing part leaves its notes intact. Deleting the profile removes them.
    Each profile also has one saved queue under `/api/v1/me/queue`. PUT
    replaces it with up to 500 track IDs in playback order, the current
    index and offset, repeat mode, speed, and whether playback tracks book
    progress. Spoken queues for a single book also carry its book ID. Older
    snapshots use the presence of a book ID to determine playback mode.
    GET resolves fresh media URLs and chapters. A missing track makes the saved queue
    unavailable until it returns or the listener saves a new queue.
    A position belongs to a track or a book. A spoken position is a part of
    the book (`trackId`) and an offset within it. Each save carries the time
    the device recorded it; the newest wins, and times after the server's
    clock count as now. A save replaces the state, so playing a finished or
    hidden item again shows it again. The continue list holds unfinished,
    visible positions. Recents keep the latest play of up to 200 tracks,
    albums and books. Android and desktop save book positions locally and,
    every five seconds, upload each one recorded after the last the server
    took, so positions survive restarts and offline listening; positions
    saved before this feature go up the same way. Each app resumes from the newer
    of its own and the server's position, or from the start if the newer one
    finished the book. Recents it had saved only on the phone move up once.
    Deleting a position leaves no tombstone, so another device may save it
    again.
  - `internal/platform/caller` records who made each request: the local
    administrator, a paired device or an unauthenticated caller.
  - `internal/remote` pairs apps with profiles and authenticates LAN HTTPS
    and tailcat requests. Production use of tailcat (pinned to v0.8.0 in
    `go.mod`) stays in this package.
  - `internal/localaudio` moves a Local Audio household over
    ([ADR 0013](decisions/0013-migrate-from-local-audio.md)). With the
    server stopped, `enzign-audio import-local-audio -from <app.db> -dry-run
    [-map FROM=TO]... [-people NAME,NAME]` opens this server's database
    with `db.OpenCurrent`. It resolves symlinks, takes the server's lock,
    refuses a missing database, a pending replacement or another schema
    version, and opens SQLite read-only, so it never creates, upgrades,
    finishes replacing or changes the permissions of the database. It copies Local Audio's database
    (and its write-ahead log) into a new `<data-dir>/imports/local-audio-<time>-<random>/` for each run
    and reads only the copy read-only (`db.OpenForeign`), refusing schemas other than Local Audio
    migrations 19–22. It matches each Local Audio file to an indexed track
    by path (after the longest `-map` prefix rewrites Local Audio's container
    path; a file indexed under two roots goes to the entry of its kind), then by
    whole-file SHA-256 among unclaimed tracks of the same size, then by
    title, artist and album with durations within 2 s; each fallback takes
    only a unique candidate, and a candidate that can't be read blocks the
    content match. Names in `-people` match exactly, then ignoring ASCII case
    only, as Local Audio's usernames do. It resolves each selected admin's and
    listener's favorites, playlists (order kept), progress, bookmarks and
    recents to tracks, albums and books, turning a book position into a
    track and offset only when that track belongs to the same book. It prints account names, counts and suggested
    `ENZIGN_AUDIO_LIBRARY` lines from how Local Audio classified its files
    (one line per root or separately mounted folder, split by top-level
    folder only when music and spoken files mix), and writes items it can't carry over to
    `unmatched.csv` (mode 0600, cells that look like formulas prefixed with
    `'`). The dry run writes nothing to either database.

    Without `-dry-run` the same command opens the database with
    `db.OpenCurrentWritable` (same lock and refusals, but read-write, and it
    still never migrates), builds the same plan, and refuses to go on if
    `server_meta` already records an import, unless given `-replace`. It saves
    `enzign-audio-before-import.db` (a `VACUUM INTO` copy, mode 0600) in the
    run folder, then writes everything in one transaction. Each selected
    person becomes a profile through `profiles.EnsureTx`: a profile with the
    same name (as uniqueness compares names) is reused, a Local Audio admin
    is promoted to admin, and nobody is demoted. Admins go first, because a
    member needs an admin. It writes favorites (one a profile already has
    stays as it is);
    playlists with albums and books expanded into their tracks in play order
    (`library.TrackOrder`), names fitted to 100 characters and items capped at
    `playlists.MaxItems`; progress as a track position, or for a book as a part
    and offset, with the part's duration and the rate clamped to 0.25–4 (the
    newest position wins); and recents, newest first, adding new ones only
    while the profile has fewer than `progress.MaxRecents`, so it never
    pushes out history the profile already had. Positions in a whole album, which this server
    doesn't keep, go to `unmatched.csv`. Spoken bookmarks enter the same
    transaction with their labels, notes and part offsets. Text exceeding
    the app limits is shortened only in the app copy. Editing an imported
    bookmark keeps the edited copy on replacement alongside the reimported
    original. A copy of all
    matched bookmarks, including music, goes to `bookmarks.json` (mode 0600) in the run folder as the first part of
    the export archive. Last, it records the import under
    `server_meta` key `local_audio_import`, with the rows it inserted (rows
    a profile already had are not listed). `-replace` first deletes exactly
    those rows, keeping profiles, their paired devices and earlier rows, and
    refuses to drop anyone the earlier import carried over. Before opening
    for writing, the command refuses a `-from` that is this server's own
    database under another name. `db.OpenCurrent` and
    `db.OpenCurrentWritable` check read-only that the version and every
    table's columns match what the embedded migrations create (built in an
    in-memory database), so a foreign file is never opened for writing or
    switched to WAL.
    Before opening the import transaction, a real run writes a private
    `local-audio.zip` in the run folder. It needs the whole Local Audio data
    directory mounted read-only, including `voices/` and `books/` beside
    `app.db`. Missing or redirected audio and mismatched voice hashes stop
    the import. The ZIP is published only when complete and stays available
    if the following transaction fails. Dry runs skip this archive.
    The ZIP contains a versioned `manifest.json` with selected profile names
    and source IDs, schema version and counts. Each exported table has a
    JSON Lines file with base64 for binary fields. Shared data includes books
    and revisions, pronunciations, narration metadata, timings and generated
    chapter audio for ready tracks. Narrations using an excluded owner’s
    custom voice are omitted. Recordings in the media library remain in place. Reading
    positions, annotations and practice history follow the selected accounts.
    Custom voice metadata, reference audio and samples include selected
    owners and legacy voices without an owner. All remain disabled pending
    consent. The ZIP excludes logins and sessions. The separate database
    copy contains sensitive account data. Keep the whole run folder private.
    Bookmarks are staged and appear as `bookmarks.json` only after the
    transaction commits. The command prints each person's role after the
    import (an existing admin stays one), the rows they now have from it, and
    an `enzign-audio pair -profile NAME` line for each.
  - `internal/apiclient` holds the Go client generated from the contract's
    `devices` and `profiles` operations, used by the admin subcommands. Don't edit it.
  - `internal/app` wires features into the generated router.
  - Handlers map typed service errors to RFC 9457 responses using the shared
    API schema. The HTTP layer also uses that schema for bad requests,
    unmatched routes, unsupported methods and unexpected failures. A handler
    panic returns a generic 500 if the headers are still pending, or aborts
    an already committed response.
  - JSON responses to GET requests are gzipped for clients that accept it,
    from 1 KiB up. Media, covers and responses to other methods, which can hold
    a new credential, are not. The engine inside an app never compresses.
  - Library lists (albums, artists, books, songs and story folders) carry an
    ETag made from their content, and a matching `If-None-Match` gets 304. The
    apps keep these lists and show the last ones at once while they ask
    ([ADR 0024](decisions/0024-saved-audio-on-the-device.md)).
  - Responses carry a server-generated `X-Request-ID`. The info request log
    records that ID, method (nonstandard methods as `other`), route pattern,
    status (0 and `aborted` for a request aborted before any response),
    response body bytes and duration. Raw paths appear only at debug level. Request bodies and query
    strings are excluded at every log level.
- On Linux (amd64 and arm64), the outbound privacy test starts the server with
  a temporary database and a loopback listener. A kernel filter fails the
  server process if it tries to open or connect a socket during startup or
  while serving the tested routes. The filter also applies to FFprobe and
  FFmpeg. With remote access still enabled, the test creates a home-only
  pairing over the admin socket and redeems it over pinned HTTPS. With FFmpeg
  and FFprobe available, it verifies that scans index synthetic
  music and spoken audio, that those items can be browsed and searched, and
  that original and transcoded playback complete under the filter.
  The test first verifies the filter with a deliberate socket attempt. It
  skips when the kernel cannot apply the filter, except in CI, where that
  fails the test.
- `mise run fixtures` uses FFmpeg to generate synthetic audio under
  `out/fixtures/`. Probe integration tests generate the same files in a
  temporary directory and skip when FFmpeg or FFprobe is unavailable.
- `server/embedded` is the same engine as a library for the apps, and
  `cmd/enzign-engine` wraps it for desktop. See
  [On-device library](#on-device-library).
- `transport/` is a separate Go module, the tailcat bridge the apps embed
  ([ADR 0015](decisions/0015-away-from-home-access.md)). `bridge` serves one
  server's tailcat address on an ephemeral `127.0.0.1` port. It forwards
  only requests whose `Host` is that listener and whose path starts with a
  random 256-bit prefix, strips the prefix and forwarding headers, and
  streams responses unbuffered. Other requests get 404 and never use the
  tunnel. It refuses addresses without a server key or relay, and relay
  nodes that skip TLS verification. Opening a stream through the tunnel
  times out after 15 seconds. When that fails, or a forwarded request fails
  without the caller cancelling it, the bridge replaces its tailcat client
  with a new one for the same key, so it reconnects after the server
  restarts. `mobile` exposes it to Android and iOS through
  gomobile. `tools/build-transport.sh` builds the AAR for arm64, armv7 and
  x86_64, or the iOS device and simulator xcframework, with tailcat's
  release build tags and `ts_omit_ssh`; the Android Gradle build and the
  iOS CI job run it. An app can hold only one Go runtime, so the same
  library also holds the on-device engine. `mise run transport:check` lints and tests it,
  including a relay-only stream with seeks over a loopback DERP relay.
- CI installs FFmpeg and runs the server checks (format, vet, lint,
  architecture rules, generated-code drift, tests) when server, API, or
  fixture sources change. It builds and smoke-tests the Docker image (see
  [Running in Docker](#running-in-docker)) when server, deploy or fixture
  sources change. Draft runs report a separate `draft gate` that can
  be cancelled when the PR becomes ready. The required `gate` still checks
  failed or cancelled jobs on full runs, even on the same commit. Each eligible
  platform job checks for a passing marker keyed by the Git objects for its
  inputs and CI definitions. A cache hit completes the job without the build,
  tests or packaging. Draft Android checks, full Android checks, each desktop
  runner and the two iOS jobs have separate markers. Desktop tag builds always
  build and upload their release packages.
- `apps/android` is a Kotlin/Compose app (`com.ensignenterprises.audio`,
  Android 10 and newer). A phone without a paired server opens a welcome
  page. Connect opens pairing, where the user can scan a QR code or paste an
  invite link. Play music on this phone opens the
  [on-device library](#on-device-library), and Read books the local
  bookshelf. Neither needs a server.
  No server yet? opens the NAS install steps.
  Sign in to Spotify and Sign in to Apple Music open those services' pages
  (see [Streaming services](#streaming-services)), which More also lists once
  a server is paired. A build without a service's keys leaves it out. The app uses the
  generated Kotlin client to redeem the invite and browse
  albums, artists, tracks and spoken books. Search opens the matching album or book.
  Cover illustrations are drawn locally from titles. `mise run gen` regenerates the app client from the
  OpenAPI contract. `mise run android:check` checks generation drift,
  ktlint, detekt and unit tests, then builds the release bundle and device
  tests. Contract, fixture and app changes run these checks in CI.
  `mise run check` includes them when an Android SDK is configured.
  `mise run android:apk` builds the debug-signed APK. The profile row in More
  opens a picker. Tap a member to switch, unlock the device to switch to an
  admin, or long-press a profile to remove it from the app. Admins open
  Household from More to manage profiles and devices. Invites display a QR
  code on a screen that blocks screenshots and hand the link to the system
  share sheet only when tapped.
- Release builds sign when `ANDROID_KEYSTORE_PATH`,
  `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`
  are all set, build unsigned when none are, and fail when only some are.
  R8 shrinks and obfuscates release builds; `app/proguard-rules.pro` keeps
  the generated API models and the Spotify and Apple Music JSON models that
  Moshi reads by reflection. The More screen
  links to the public privacy policy, and draft Play listing art lives in
  `apps/android/store/`.
  `ANDROID_VERSION_CODE` and `ANDROID_VERSION_NAME` override the default
  version. Run `android-release` manually from `main` or push a `v*` tag.
  The `android-beta` environment must allow both the `main` branch and
  `v*` tags and requires reviewer approval before signing. The workflow
  decodes the upload keystore into the runner's temporary directory, builds
  the bundle, checks the signer matches the upload key, deletes the keystore
  and uploads the `.aab` and R8's `mapping.txt` as workflow artifacts. Its versionCode is the workflow
  run number. When the `android-beta` environment holds
  `PLAY_SERVICE_ACCOUNT_JSON`, `tools/play-upload.sh` then releases the bundle
  to Google Play's internal testing track through the Play Developer API.
  The script can only target the internal track, and afterwards logs the
  track's releases and version codes. Without the secret, the step only logs a
  notice.

## Shared Compose apps

Android and desktop compile the same feature folders in
`shared/kotlin/src/main/kotlin` and the generated Kotlin Retrofit client in
`apps/android/app/src/generated/kotlin`. Their Gradle projects include the shared
directory directly. It contains welcome, library and search, artist and story
shelves, tracks and folders, favorites, playlists, recent plays, continue
listening, artwork, theme, the player, the local reader, and profile and
Household screens. It also holds the pairing repository, routing and listening
state. Shared labels and icons are Kotlin strings and Compose vectors.

Platform adapters provide credential and preference storage, document selection,
image decoding, back navigation, sharing, and playback. The shared player builds
queues and renders state through a playback engine interface. Android's
Media3 service and desktop's libmpv engine each own audible playback on their
platform. Android retains camera pairing, the tailcat bridge, its system media
session and notification, screen-lock authentication, and the Spotify and
Apple Music integrations.

## Desktop

`apps/desktop` is the Windows and Linux Compose JVM host. The library uses a
navigation rail in wider windows, bottom tabs in smaller windows, and Escape
to go back. Desktop redeems home links over pinned HTTPS. The self-signed LAN
certificate uses Enzign Audio as its issuer so Java can parse it. The IP address
and public-key pin remain the identity checks. People switch between their
saved profiles with one click and can remove one from its context menu. Admins
can create home or away invites in Household and copy the link. Windows stores
one DPAPI file per pairing under LocalAppData. Linux uses Secret Service via
`secret-tool`. The old home pairing moves into the new store on first launch.

One worker serializes queue commands and advances when a track ends. libmpv
reads through JNA stream callbacks over the paired HTTPS client, which
validates partial responses on byte seeks. No listening port is opened.
Linux publishes MPRIS playback state and metadata on the session bus. Windows
registers available media keys during library playback or while a narration
session is open. Desktop imports TXT, EPUB and PDF books through a native file dialog, with copies,
reading positions and typography settings stored locally in the app's data
directory.

The CI gate includes unsigned Windows MSI and Linux AppImage jobs for
desktop changes. Both packages include the corresponding player source.
CI previews use version `0.1.<run number>`. A `vX.Y.Z` tag runs
`desktop-release`, which builds both packages as `X.Y.Z` and publishes them as
a GitHub release under names that stay the same, with signed checksums. The
website and README link to `releases/latest/download/<name>`.

The MSI installs into `%LOCALAPPDATA%\Enzign Archive`. Its uninstaller, which
also runs during an upgrade, deletes that whole folder, so the app keeps its
data in `%LOCALAPPDATA%\Enzign Audio`. CI installs and removes the MSI to check
that the data stays. See the [install instructions](../README.md#desktop-app) and
[player provenance](decisions/0016-desktop-packages.md).

## iPhone and iPad

`apps/ios` is a universal SwiftUI app (`com.ensignenterprises.audio`, shown
as Enzign Archive, iOS 17 and newer). `apps/ios/project.yml` is an XcodeGen
spec; the Xcode project is generated and not committed. Its logic lives in
the `apps/ios/EnzignKit` Swift package, which imports no Apple UI or media
frameworks: the client generated by swift-openapi-generator
(`mise run ios:gen`), pairing links, the pinned home server's certificate
check, home-or-away routing, the queue and chapters, book positions and the
upload queue, and the reader's text rules. `mise run ios:check` checks the
generated client for drift and runs the package's tests on Linux, through
Docker when no Swift toolchain is installed.

The app matches Android's features: QR scanning or a pasted (or opened)
`enzign-audio://pair` link, owner approval for tailcat pairings, shelves of
albums and stories, artists, search, recents and continue listening,
favorites, playlists, an admin's library folders with first-run setup, and
the local reader. More opens a picker for up to eight saved profiles.
Each pairing has its own device-only Keychain item, readable after the first
unlock. Existing single pairings carry over with their saved book positions
and setup settings. A small local index keeps profile names, roles, server
labels and the active pairing. A switch stops playback and closes the old
connection, including its tailcat bridge. Switching to an admin profile
uses the iPhone or iPad screen lock. Only the active pairing polls for
approval or uploads book progress. Removing a pairing in the picker
removes it from this device. Reader imports and streaming sign-ins are
device-wide. Imported books are excluded from backups. Play history,
pending reading notes, spoken positions, per-story cleanup choices and the
last shared book ID use backup-excluded Application Support files. The app
moves existing preferences on startup and on access and removes the old
value only after the file is in place.

Admins open More › Household to manage profiles and approve, dismiss or
revoke devices. An invite can be home-only for five minutes or work at
home and away for five minutes, one hour or one day when the server has
remote access enabled. The app shows a QR code and countdown, checks for
new devices waiting for approval, and passes the link to the system share
sheet on request. It keeps the invite in memory while the screen is open.

Home requests go through URLSession with a delegate that accepts the server
only when its leaf certificate's SubjectPublicKeyInfo hashes to the pin, the
certificate is in date and it names the server's IP address. The tailcat
bridge comes from `tools/build-transport.sh out/ios/Transport.xcframework`.
AVQueuePlayer reads media through a resource loader that fetches byte ranges on
the same routes and sessions, so media gets the pin and credential too. The
app asks the server for originals AVFoundation plays (MP3, AAC and ALAC in
MP4, FLAC, WAV, AIFF, CAF); anything else arrives as transcoded AAC, which
is downloaded to a temporary file before it plays. Playback continues in the
background with lock-screen and headphone controls, pauses for calls and
when headphones are unplugged, and saves book positions every five seconds.
More › Connection shows whether the pairing can connect away from home,
which route requests use, and when each route last worked or failed, with a
short reason such as a timeout or a tunnel that could not reach the server.
It holds no addresses or credentials.
More, and a button on the pairing screen before any server is paired, open
the Spotify and Apple Music pages when the build includes them (see
[Streaming services](#streaming-services)).

When the app, contract, bridge or fixtures change, CI runs package checks
on Linux. A hosted macOS runner builds the bridge, archives the unsigned
Release app for devices and runs unit tests on an iPhone simulator.
Kokoro links ONNX Runtime statically. CI rejects an archive that also
embeds the runtime as a separate framework.
`ios-release` archives the app, signs it with cloud-managed certificates
through the App Store Connect API key in the `ios-beta` environment and
uploads it to TestFlight, when run by hand from `main` or on a `v*` tag
([0018](decisions/0018-ios-beta-releases.md)). Its build number is the run
number. A tag sets the version; builds from `main` use `MARKETING_VERSION` in
`apps/ios/project.yml`. After tagging a release, raise the version on `main`
above the tag, or TestFlight hides newer test builds.

`store-screenshots`, also run by hand, takes the store pictures without
signing. `tools/store-screenshots/library.py` makes synthetic media and runs a
throwaway server with it. The `EnzignArchiveScreenshots` UI test target then
walks the app on iPhone and iPad simulators, and `android.py` does the same on
an Android emulator. The pictures are kept as artifacts for three days.

`App/Resources/PrivacyInfo.xcprivacy` declares no tracking and no collected
data, and the reasons for the system APIs that the app and its Go and ONNX
libraries call. After archiving, CI runs `tools/ios-privacy-check.sh`, which
fails if the built app uses such an API without declaring it.

## Licenses in the apps

More ends with the privacy policy and Open-source licenses on all three apps.
The list shows `NOTICE`, `LICENSE`, `shared/licenses/go-modules.txt` and the
narration files' own licenses, all bundled at build time. `mise run licenses`
writes the Go list from the modules compiled into the apps and refuses GNU
licenses. `mise run transport:check` fails when the list is out of date. A
Kotlin or Swift library is added to `NOTICE` by hand.

## On-device library

Without a server, or next to one, each app can keep its own music and
audiobooks ([ADR 0020](decisions/0020-one-engine-and-shared-apps.md)). Play
music on this device, on the first screen and in the profile picker, opens
it. It appears in the picker as On this device, beside any saved servers,
and switching to it needs no screen lock.

The app runs the server's own Go code and talks to it with the same
generated client. Shelves, search, artists, playlists, favorites, recents,
continue listening and bookmarks are the server's features on a separate
SQLite database with one profile. On Android and iOS the engine runs inside
the app's process. Desktop starts `enzign-engine`, which prints its
connection as one line of JSON and ends when the app closes its input. The
engine listens on a random port on `127.0.0.1` over HTTPS with a pinned key.
It accepts one bearer credential, made anew at each start, passed to the app
in memory and never saved. It has no pairing, relay or remote access. On iOS
the app reopens the port when it returns to the foreground, since the system
can close a suspended app's socket.

Add music uses the upload API to copy chosen files into the app's private
storage, under `library/Music` or `library/Audiobooks`. A chosen folder brings
the audio inside it and keeps its subfolders, which hold books and untagged
albums together. Files chosen together as an audiobook become one book. A
spoken pick goes into a folder named after what was picked, so choosing the
same folder again adds only what is new. The originals stay untouched. The
files and database are left out of backups, and deleting the app deletes them.
Uploads to a server choose files and folders the same way. An import is refused when the device can't play its format,
because the engine has no FFmpeg to convert it: Android refuses ALAC and WMA,
and iOS refuses Ogg and WMA. Desktop plays every format the reader below knows.

What is still to be added is saved as `adding.json` in the library's folder,
and adding goes on when the library next opens. Android keeps access to picked
files with persisted URI permissions, for up to 500 at a time (a folder takes
one), and iOS with bookmarks. Files past that limit, or gone by then, have to be
chosen again. Adding stops when less than 200 MB would stay free, until the user
tries again. It has no background service: iOS allows it about half a minute
after the app is left, and keeps the screen on while Add music shows.

On iOS a connected computer and the Files app show the app's Documents folder
(`UIFileSharingEnabled`). Add music lists the audio there and moves it into the
library as music or audiobooks, deleting each file once the library has it. The
rest of a book's folder joins it when it is added later. A folder copied anew
counts as another book, even under the same name.
The app keeps nothing else in that folder. The empty library and Add music
explain how to copy music from a computer.

`probe.Native` reads durations, tags, chapters and covers in-process from
MP3, AAC, MP4, FLAC, Ogg Vorbis and Opus, WAV and AIFF files. Tests hold it to
FFprobe's results on the same synthetic files. Protected files are refused.
Songs use a ReplayGain tag when they have one and are not measured. There are
no audio levels in the player and no voice cleanup.

Album and book pages can delete imported files with
`DELETE /api/v1/library/tracks/{trackId}`. Only this library allows that; a
server answers 403. Deleting On this device in the profile picker deletes its
files, playlists and saved places. If the engine can't start, the app keeps
the entry and offers to try again.

iOS may move an app's storage on an update. The engine finds its folders by
kind and repoints the catalog, so IDs, playlists and positions survive.

## Offline downloads

Albums, stories and playlists of a paired server have a Download button on all
three apps ([ADR 0025](decisions/0025-offline-downloads.md)). More > Downloads
lists what is kept, its size and what is still arriving, and removes it.

Each saved server has a folder with `index.json`, the audio files, and the
server's answers for the details and covers. File names are hashes on Android
and desktop and encoded IDs on iOS. Android keeps it in the app's private files,
desktop in the app's data directory, and iOS in Application Support, left out of
backups. Removing the server from the app, or a 401 from it, deletes the folder.

On Android and desktop, `DownloadedAnswers` is the first interceptor of the
connection's HTTP client. It answers requests for downloaded audio from the
file, with byte ranges, the saved ETag and `If-Range`, so Media3 and libmpv play
it like a stream. It answers saved details and covers only when the request
fails, the tunnel reports 502 or 504, or the server answers 404, as after an
album moved to Stories. On iOS `SavedAnswers` does that for the
API client, and AVPlayer opens the audio file itself. Requests for a cleaned
voice, and iOS's request for a converted copy, still go to the server.

One file downloads at a time while the app runs. It asks for the format the
device's player would. An unfinished file continues with `Range` and `If-Range`
when the server still has that version. A response without a length counts as
complete when it ends without an error. After a failed try the queue waits 5
seconds, then twice as long each time up to two minutes, and starts at once when
the network changes. While the server answers its health check, a track that it
refuses, or that breaks off three times without progress, is set aside for five
minutes so that the others arrive. So is one that doesn't fit, until there is
more room than it had used.
Phones wait for an unmetered connection unless Download on mobile data is on;
turning it off stops the file that is arriving. Downloads stop while less than
200 MiB would be left free, checked every 16 MiB. A track the server answers 404
for is marked as gone, and the rest still plays.

When a library opens, the app asks the server again what each saved collection
holds, adds new tracks, tries tracks marked as gone again if the server lists
them, and deletes files that no collection names any more. The index and each
audio file reach the disk before they get their final names. If the index can't
be read, nothing is saved or deleted until it can.

## Library

Configure roots with repeatable `-library` flags, for example
`-library 'music=/media/Music' -library 'spoken=/media/Audio Books'`.
`ENZIGN_AUDIO_LIBRARY` accepts the same `kind=PATH` entries, one per line.
Flags replace the environment list. Relative paths resolve from the server's
working directory. Configure separate directories for each root.

Admins can also add and remove roots from an app
([ADR 0014](decisions/0014-library-folders-from-apps.md)). `library_roots.source`
records whether a root came from start-up settings (`config`, shown as
managed and not removable from apps) or from an app (`owner`, kept across
restarts). A configured path takes over an app-added root with the same path
and drops app-added roots inside or around it. Scans of an app-added root
refuse a path that now passes through a symbolic link.
`GET /api/v1/library/roots` lists roots with their kind, whether they are
managed and whether the server can read them, plus `setupNeeded` when there
are none. `POST` adds a readable folder that does not overlap another root and
starts or queues a scan; `DELETE /library/roots/{rootId}` removes an
app-added root and its catalog entries. `GET /api/v1/library/folders` lists
visible subfolder names, never files, inside the starting places: the server
user's home, the system's drive and mount folders (including the container's
`/library` mount), and the folder holding each start-up root. Paths are
resolved through symbolic links and must stay inside a starting place without
passing through a hidden folder; anything else returns 404. These operations require the local administrator or a device
paired to an admin profile.

The scanner walks each root through an open directory handle and skips hidden
entries, symlinks and non-audio extensions. It opens files relative to that
handle. On Linux and macOS with `/dev/fd` available, FFprobe reads the open
file through `/dev/fd/3`. On other systems, and when `/dev/fd` is unavailable,
the open file is FFprobe's standard input, read with the `fd` protocol of
FFmpeg 6 or later. FFprobe never opens a path. On Windows the scanner rejects
configured roots with a reparse point in any path component.

The scanner identifies a track by its configured root and relative path.
Its opaque ID stays the same across rescans, remounts and restarts while
that path stays in the catalog. A rename or move adds a track at the new
path and makes the old entry eligible for removal. The catalog stores
tags, duration, codec, container, chapters and cover presence. Incremental
scans reuse metadata when file identity, size, modification time and change
time are unchanged. A full scan probes every audio candidate. The startup
scan refreshes catalog rows from older versions so they can be played.

By default the server starts another incremental scan six hours after the
last scan finishes. Set `ENZIGN_AUDIO_SCAN_INTERVAL` or `-scan-interval`
to a duration such as `30m` or `12h` (minimum one minute). Set it to `0`
to disable periodic scans. Startup scans, folder changes, manual scans
and retries for unavailable folders still work. Those retries take priority
over the periodic interval and can delay the next scan by up to ten minutes.
Periodic scheduling resumes once the folders return or retries run out.
Scheduled scans keep the
same large-removal safeguards as startup scans.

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
configuration removes its catalog entries on startup, and removing an
app-added root removes them at once.

Music groups by album artist and album tags. Without an album artist, tracks
with the same album tag in one folder form one album even when their track
artists differ; `CD1` or `Disc 2` subfolders count as their parent folder. Such
an album shows "Various Artists" when its tracks name more than one artist.
Tracks without an album tag group by folder.
Each M4B file is a separate story, including inside a subfolder. Other
spoken files in the same immediate folder form one book with multiple
playable parts. The server checks the track title, filename and collection
title for a complete calendar date, in that order. It recognizes year-first
and US month-first numeric dates such as 2023-12-31 and 1-2-2024, plus
English month names such as April 2, 2024 and 2 Apr 2024. Dated stories
and parts sort oldest first, before undated entries. For ties and undated
entries, the shelf uses title order and playback uses disc and track tags,
then natural filename order, so Part 2 plays before Part 10. The same
order determines a multipart book's title and credits from its first file.
Chapter times are relative to the file.

An admin can move a track, an album or a story to the other shelf with
`PUT /api/v1/library/placements/{kind}/{itemId}`. The files stay where they
are and keep their track IDs, so favorites and playlists still find them. A
single track becomes a story of its own, because recordings that share a
folder with songs are seldom parts of one story. An album becomes one story
with its tracks as parts. `library_placements` stores the choice by library
folder and path, and every scan applies it. Moving something back restores its
usual grouping under the same ID, with everyone's favorites and positions.
New and renamed files go to their folder's shelf, even next to files that were
moved. An album with files in several library folders becomes one story for each.
The apps offer **Move to Stories** in the music player and on albums, and
**Move to Music** on stories. From the player, the recording goes on as a story
in the same place, where **Clean up voice** is available.

When a folder has two or more playable books, each
book summary carries the folder name and location. The Stories shelf shows
one card for the folder. Opening it loads the folder's separate books in
playback order from `GET /api/v1/library/story-folders/{rootId}`. Each row
updates from local saves while the screen is open. Detail search matches story
titles, credits and chapters. Continue uses the whole folder and picks the
most recently played unfinished story, then the first unfinished story after
the last finished one, then the first story. Selecting a story resumes its
saved file and offset. When it ends, playback saves completion for that story
and resumes the next story at its saved file and offset if it is unfinished.
Favorites and bookmarks refer to each book ID. If a bookmarked part is
missing from a partial queue, the player loads the book to reach it. Continue Listening shows the
folder name alongside the part title. The detail screen loads positions in batches
using the `bookIds` filter on `GET /api/v1/me/progress`.

Albums, artists and books have paged lists. Album and book details include
their ordered files and opaque IDs that persist across rescans. The apps can
filter those complete details by title and credits, including chapter titles
for stories. Artist detail filters before paging with
`GET /api/v1/library/artists/{artistId}/tracks`. Search matches word prefixes
in NFC-normalized titles, artist names and collection titles. The full player
links album and artist credits to their library details and spoken credits
to the story and its author group. Ordinary library requests keep absolute
paths, filenames and raw metadata private.

After a scan finishes, run `enzign-audio duplicates -data-dir DIR` against
the running server to check for possible copies. The command calls
`GET /api/v1/library/duplicates` through the private admin socket. Only
administrators can read the report. It includes absolute server paths,
so keep the output private. Each line is a JSON object. Empty output on
success means no candidates.

Adjacent rows with the same byte count and duration in milliseconds
belong to a group, even across folders or different filenames. This
compares catalog values without reading the original media. Different
songs can match, and retagging or transcoding can hide a copy. Verify
the audio before acting. The report never changes or deletes files.
The command times out after 30 minutes. Discard partial output if it exits
with an error. If the catalog changes during paging, run it again.

`GET /api/v1/library/music` pages through indexed audio by track ID.
The default is music. Set `kind=spoken` for each part's order within its
story and each story's order within its immediate folder. Pass `nextAfter`
as `after` to continue even if earlier rows disappear. The apps add
`bulk=true` to load a whole list in few requests: a page then has up to
1,000 items, or about 2 MiB if they have many chapters, so that the apps can
keep each answer.
Members can browse relative folder names beneath each opaque root ID. This
reads the index only. Admin controls for choosing server folders stay separate.
The Songs tab lists music across all library roots. Play all and Shuffle all
queue the full search result after loading every page. Recents is available
in Library and More. In the expanded music player and on artist pages,
Shuffle this artist gathers every page of songs credited to that artist,
skips spoken files and duplicate IDs, and starts with a different song
when possible from the player. The new queue replaces the previous one.
All apps have More → Tracks and folders for music and Stories → Folders for
spoken audio. Folder play includes descendants. Music shuffle uses the
filtered selection and starts with the first item in the shuffled order.
Spoken shuffle keeps each story's parts in order.
Android and desktop show an initial page of music while loading the rest and
offer sorting by title, artist, album or duration. Android and desktop
album pages also offer Shuffle. Queue handoff supports up to 500 tracks.

Android and desktop follow the system light or dark theme by default. More → Warm
theme saves the warm dark palette on this device across app restarts.

The book list and detail API read credits from a representative part's
indexed tags. Author falls back to the collection artist. Narrator, Read By and
Performer supply the narrator. Series names and positions accept series,
series-part, series-index and MP4 movement tags. Series are grouped by
name and author. The Stories tab loads the remaining pages for the Authors,
Narrators and Series lists. Series positions sort numerically,
including zero and fractional entries, with unnumbered books last.
Ties retain the server's date order.
Books without a matching credit remain available under All.

`POST /api/v1/library/scans` starts or joins a scan and returns HTTP 202 and
a `Location` for status. Pass `?full=true` when starting a full scan.
The response's `full` flag
indicates what is actually running when a request joins an earlier scan.
`levelledTracks` counts music files refreshed with gain information.

On Android and desktop, admins can select **Full scan and measure loudness** in
Library folders. Scans read ReplayGain track tags for new and changed
music. The server measures untagged songs one at a time using FFmpeg's
EBU R128 filter on the verified open file. This reads the whole song,
with a ten-minute deadline per file, so a large library can take a while.
Failures leave the song playable without a gain. A full scan refreshes
existing files too, reusing gain when the identity and timestamps match.
Folder additions may wait for a running scan.

The server stores attenuation in the existing normalized tags and
returns it as optional `gainDb` in track details. Media3, AVQueuePlayer and libmpv apply it
when playing music, including a saved queue. Measured
songs target −18 LUFS. Attenuation is limited to 24 dB, with no boost
for quiet tracks. Spoken audio, unmeasured tracks and device volume are
unchanged. Start a new queue to pick up updated values.

Scan status reports discovered candidates while the walk runs, catalog changes as each
batch commits, and unavailable roots. It lists roots held back from pruning
in `suspectRoots` with their opaque IDs and the previous and discovered
counts. A scan that finds a root unavailable, as when the server starts
before the storage holding it is mounted, is repeated after 30 seconds, then
at doubling intervals up to 10 minutes, eight times at most; a scan that
finds every root resets this. The server keeps the latest 16 scan statuses in memory. Scan
requests require the local administrator or a device paired to an admin
profile.

## Playback

Album tracks, book parts and search results include a server-relative
`mediaUrl`. GET streams the selected audio. HEAD returns representation
headers without starting FFmpeg. GET and HEAD accept an omitted or zero
`Content-Length`. A nonzero length or any `Transfer-Encoding` returns 400
and closes the HTTP/1.x connection after the response.

Shelves, collection details and the player on all three apps request local artwork
from `GET /api/v1/library/covers/{kind}/{itemId}` by album, book or track ID.
For a collection the server chooses the first track with embedded art in
playback order, or the first track if none has art. It tries the embedded
picture on that file, then looks beside it for cover, folder or front images
in JPEG or PNG format. The catalog's `hasCover` still describes embedded art.
The server verifies the audio file before serving either type of cover.
After retagging an audio file, rescan to refresh its identity. The server
prepares two covers at a time, rejects images over 12 MiB or 12 million
pixels, removes metadata
and makes JPEGs of 768, 384 and 192 pixels on the longest edge from one read of
the original. It keeps up to 256 MiB of them in `covers/` in the data directory,
named by hashes. `size` asks for the smallest that has enough pixels. A response
has an ETag and may be kept for a day.

The apps ask for the size they show. They keep up to 64 MiB of
covers for each saved server in the device's cache folder and check one again
after a day. Removing the server from the app deletes them. Android and desktop
keep a 16 MiB memory cache for the connected library, and iOS 64 MiB. All draw a
tile when art is missing. On iOS the lock screen shows the same artwork.
The apps remember up to 512 missing covers for a minute. Connection failures can
retry on the next load.

The expanded music player on all three apps seeks on a wave of the whole song.
Tap or drag anywhere on it. The bar being heard moves with the music. The apps
build it from `GET /api/v1/library/tracks/{trackId}/waveform`, one minute at a
time, starting with the minute being heard. They keep the last 12 songs in
memory only. The server checks the indexed file and uses one separate FFmpeg
slot for up to 12 seconds. Each request covers a minute of 50 ms mono RMS
levels with two seconds of overlap on either side. Without analysis, in the
on-device library and for songs over 20 minutes the plain seek bar shows
instead, and playback is unaffected. Streaming services never feed this
display. The response is private and uncached.

Selecting an album track queues its album in order at that track.
Selecting an audiobook part queues the book. The full player offers a queue,
chapter seeks, spoken playback speed and skip controls. Music can repeat one
track or the whole queue. Use + on an album track or long-press it on iOS
to play it next or append it to a music queue. The full player can add the
song being played to a playlist. The queue menu moves or
removes tracks. Android and desktop require shuffle off for reordering.
On iOS an edit keeps the displayed order and turns shuffle off. The engine can pause after 5, 10, 15, 30, 45 or 60
minutes or at the end of the current chapter or track. The app saves the
last 40 selected collections, favorites and audiobook resume points in private
preferences scoped to the pairing. These stay on the device.

Each pairing keeps the last music and spoken queues separately on the
device, including their playback order, position, speed and repeat mode.
After a relaunch the most recent queue is paused. Resuming a spoken queue
after at least five minutes rewinds up to five seconds. Changing queues
preserves the other position. The server's explicit queue handoff remains
separate. The full player shows remaining queue time at the selected speed,
offers larger driving controls and can save an audiobook bookmark against
the current book, part and position with one tap while connected.

The players target up to two minutes of audio ahead and prepare one
successor. Actual buffering depends on the decoder, memory and connection.
Android also keeps the last minute, so skipping back needs no download. It opens
a next track that the server converts only once the current one is loaded: the
server drops a live conversion that nobody reads for 30 seconds, so one opened
early would stop when its turn comes.
A connection can end while a paused player or a prepared track waits. When
the player reads on, the app opens the file again at the same byte, and what is
already buffered covers the gap. `If-Range` keeps another version of the file
from continuing the old one. The app then opens the track again.

The apps save audio as it plays and read it from the device the next time
([ADR 0024](decisions/0024-saved-audio-on-the-device.md)). Pieces of 512 KiB are
kept for each track and version, up to 2 GiB for each saved server, and only
missing pieces are downloaded. A `HEAD` request with `If-None-Match` checks a
saved track when it starts, at most every ten minutes. Without a connection,
saved pieces play unchecked. The oldest tracks go first when the limit is
reached. Live conversions and the library inside the app are not saved.
On stalls and transient network errors the players retry from the current
position with a bounded delay and stop automatic retries after three
attempts without sustained progress. Pausing or replacing the queue cancels
pending retries. On phones a lost audio route pauses playback.

On iOS the resource loader first resumes a dropped request at its last byte,
up to four times without progress, before AVPlayer sees an error. AVPlayer
reports MP3, FLAC and ADTS tracks as finished when their requests keep
failing, so the engine treats an end after a failed load as an interruption
and reconnects at that position. Once the current track is 30 seconds ahead
or fully loaded, iOS downloads the next one to a temporary file, unless it is
over an hour long or known to be over 100 MiB. It keeps the last four completed downloads.

AVPlayer also reports some intact files as finished at once, such as 32-bit
FLAC or an MP3 with other data in front, and rejects others. When a track ends
within two seconds of starting and before a tenth of its cataloged length, or
AVFoundation can't decode it, iOS reopens it once with `formats=mp4:aac` and
keeps doing so for that track until the app restarts. AAC already in MP4 matches that request, so it
comes back unconverted and an unplayable one is still skipped.

Android does the same when Media3 can't read or decode a track, and when the
phone has no decoder for its audio, which Media3 would play in silence. A
conversion that is still being made can't be opened further in, so a track that
fails halfway starts again. The saved queue keeps asking for the conversion. If
that fails too, playback pauses.

In Stories each iOS destination occupies its own list row. **Play series**
loads the complete series in volume order, even during a search. It starts
with the most recently played unfinished volume or the first unplayed one,
skips finished volumes and replays from the start if all are finished.
The apps request up to four book details at a time before replacing playback.

On Android and desktop, an admin's app reads the server's library folders. When the
server has none, it offers first-run setup to pick music and audiobook folders
with a browser of folders on the server, which can be skipped once per
pairing. More › Library folders adds and removes folders and starts a scan.
Member profiles see neither.

Owners can share a dedicated folder with every paired profile by setting
`-ebook-dir` or `ENZIGN_AUDIO_EBOOK_DIR` to an absolute directory path.
Sharing is disabled by default. Use a folder containing only books the
whole household can read. The server exposes original files, including
any embedded metadata, and derives display titles from filenames.

`GET /api/v1/ebooks` lists nonempty TXT, EPUB and PDF files directly in
that folder. It skips dotfiles, symbolic links and subfolders. Each request
reads the folder again. Pages sort by title and contain at most 100 items.
The ID depends on the filename, size and modification time. Refresh the
list after changing files. `GET /api/v1/ebooks/{ebookId}/content` opens the
selected file under the folder handle and streams its bytes as an attachment.
The server does not parse or execute book content. As with audio, it aborts
stalled writes after 30 seconds and interrupts transfers on revocation.
A short read aborts the response. The generated Android client streams
the download so a large book need not fit in memory.

Admins can upload a TXT, EPUB or PDF with `POST /api/v1/ebooks`. The folder
must be writable and support hard links. Publishing a complete file never
replaces an existing name. The default Compose install leaves sharing off.
To enable it, set `EBOOK_DIR` in `.env` to a dedicated folder under `/library`.

To share the current ready books from a Local Audio export, run
`enzign-audio import-ebooks -from /path/local-audio.zip -ebook-dir /path/books`.
Every paired profile can then read the restored text. Existing files are
skipped, so an interrupted import can be retried. Keep the original archive
for earlier revisions, voices, audio and personal history.

The welcome screen and Stories open the device shelf. A local import saves
extracted text on the device, with its position, highlights and notes.
Removing a copy leaves the original alone. Android keeps the shelf in a
private SQLite database excluded from backups. Each shelf holds 100 books.
Readers accept up to 8 MiB of UTF-8 text from a source file up to 32 MiB,
including unprotected EPUBs and selectable PDFs. Android reads large
local books in chunks to fit SQLite’s cursor window. They reflow text and
do not render embedded media or run scripts. Scans need OCR elsewhere.

Both shelves render generated covers and spines on wooden shelves, group
numbered volumes, and show started books in Continue reading. Opening a
book shows a title page with chapter count and progress.

A shared book is downloaded once. The app keeps its extracted text in that
server's cache folder, which goes when the server is removed. GET and PUT on
`/api/v1/me/ebooks/{ebookId}` load and save chapter, block, word offset,
percentage and up to 100 annotated highlights per profile and file version.
The existing offset field holds the zero-based word index within the block.
Percentage comes from the word count. Migration 15 provides the stored state.
When a file is copied again under the same name its ID changes, and the
server moves the place and highlights to the new ID. A stale revision returns
409. The apps keep each place on the device until the server takes it, along
with the state it was changed from. When a book opens and another device has
saved since, only what each device changed is merged: the furthest place wins
if both moved, and a note edited on both keeps both texts. PDF text extraction
can split paragraphs differently on different devices.

The same request carries up to 100 bookmarks, each a chapter, block and word.
A save without them, from an app that predates them, keeps the stored ones. An
older server doesn't send the field. The apps then keep a shared book's
bookmarks on the device and hand them over once the server knows them.

The bookcase is drawn from the photographs in `shared/assets/bookshelf`, which
all three apps ship. `BookPose` (one in Kotlin, one in Swift) works out where
each side of a book lies in perspective while it leaves the shelf and opens, and
which sides face away and aren't drawn.

The reader renders blocks lazily and restores the saved word. Page buttons, and
Page Up and Page Down on desktop, move one screen, keep a line in view and carry
on into the next chapter without moving the narration. Text size runs from 14 to
48. Initial layout
reports leave the saved place intact, and on iOS a drag can interrupt
restoration. Tapping the text shows or hides the controls and never moves the
place. Holding it offers to read aloud from there or to add a highlight or note.

A jump to a chapter, bookmark, highlight or a place on the book slider leaves
the saved place behind, with a button that leads back to it. The place moves on
once the reader has read a few pages there, or starts the narration. While the
narration plays, a jump moves the narration and with it the place. The page
count of a chapter and the minutes left are estimates from its text, because
only the paragraphs near the screen are laid out. The line guide dims all but
two lines, and the page buttons move it down the page first.

Search runs on the device. Inside a book it finds words and phrases, and the
closest passages when nothing matches exactly. The magnifier on either bookshelf
searches the titles and text of all books, imported and shared, and opens the
passage without moving the saved place. For that each book's words are kept as
numbers in a cache file, written the first time the search sees the book. New
shared books are downloaded for it one after another while the search is open.
On a metered connection the app asks first, unless downloads may use mobile data.

Narration follows the spoken word until the reader
scrolls away. Android, iOS, Windows and Linux bundle a SHA-256-pinned
Kokoro-82M q8 model and 28 English voices. ONNX Runtime CPU generates
audio in memory. Synthesis works offline for local and shared books.

In **Text and voice**, the voice list has **Add custom voice**. It accepts a 5–30 second reading or an audio
file. The microphone permission is requested only when recording starts.
Android and iOS can import a Voice Memos M4A or WAV. Desktop accepts PCM WAV.
The editor lets the reader listen, try again, and hear a different sentence
before saving. One speaker in a quiet room works best. English narration
approximates the speaker's tone and pitch, with the reader controlling pace.
Saving needs the reader to confirm that the voice is theirs or used with
permission ([ADR 0029](decisions/0029-custom-narration-voices.md)). Voices
belong to the device, so every profile on it can use them.

The build verifies the two pinned Inno-Kokoro inputs. `tools/kokoro_voice.py`
adds 16 kHz feature extraction, pitch and spectral measurements and assembly
of the 510 × 256 style table. The separate enrollment graph runs locally when
creating a voice. Playback reuses the bundled Kokoro model, timing and
streaming pipeline. Each device stores the name and generated table under a
random ID. Neither the sample nor the table is sent to the library server.
Recordings stay in memory on Android and desktop. iOS removes its temporary
recording after decoding or cancellation, and at the next launch if the app
died first. On iOS, Core Audio decodes the
recording in small blocks of 16 kHz mono audio. Imported originals stay untouched.
Removing a voice deletes the saved profile. Android and iOS exclude profiles
from app backups. Treat the profile like a recording because it can generate
speech in the speaker's likeness.

A paragraph is read as one passage, also when the book stores it as printed
lines, while places and highlights keep the stored block and word numbers.
`tools/kokoro_sounds.py` builds the dictionaries: CMUdict and the
LibriSpeech lexicon in everyday American sounds, and the English (UK) MFA
lexicon for British voices. `tools/kokoro-english.tsv` holds the relaxed small
words, abbreviations and words with two sounds, and ships with the apps. The
narrators in Kotlin and Swift add numbers, marks and context, and share the
fixture `tests/fixtures/kokoro-pronunciation.tsv`. Text is spoken in pieces of
whole sentences. The silence the model puts around a piece is removed, and every
rest is set from the punctuation. One audio output stays open for the whole
reading, with up to a minute prepared ahead across paragraphs and chapters. A
slow device starts to speak only when it is a few seconds ahead.
The end-of-chapter sleep timer stops before the next chapter plays. The
duration output maps phonemes back to the reader's word offsets. The native
playback head drives the highlight and progress.
[ADR 0028](decisions/0028-natural-pacing-for-narration.md)

The voice picker also offers installed offline system voices. Kokoro hands over
to them for passages in another language, on a critically hot phone, and when it
fails or keeps running out of ready audio. Starting a different book or
selecting a voice retries transient failures. Android offers Kokoro only when its 64-bit native runtime loads on
arm64-v8a or x86_64. ARMv7 installations use offline system voices.
Linux uses installed Flite voices. The reader estimates timing for system
voices without word events. Build tasks check the model and voice hashes and
build the native CPU runtime with telemetry disabled. Android and desktop
reuse the pinned ONNX Runtime Java bindings and JNI. The Android runtime
includes the NNAPI entry point required by the JNI loader. Narration uses
the default CPU provider. [ADR 0021](decisions/0021-on-device-ebook-narration.md)

The bookshelf offers **Continue listening** for the most recently opened
unfinished book. Shared shelves remember the last opened book ID per
pairing on this device among loaded books. Opening a cover also offers
listening directly. When bundled English voices are available the reader
prefers Heart, then Michael, and offers all voices in settings. An explicit
voice selection takes precedence.

Narration continues when leaving the reader. On Android a media playback
foreground service supplies the media session and keeps the CPU awake
during speech. On iOS narration shares the spoken-audio session and
lock-screen controls with the library player. On desktop, Linux MPRIS and
Windows media keys target the active narration session. A connection or
profile change stops desktop narration before the replacement library
player takes over. Switching to music leaves the reading session paused at its word and
hands media controls to the player. On iOS the two sources share one bar
above the library tabs. iOS 26.1 and newer use a tab view accessory and
earlier versions reserve space in the selected tab. The controls pause,
resume and skip sentences,
and the app can reopen the active book. Readers can set narration speed
and a sleep timer. Word progress is saved periodically during speech and
on pauses, chapter changes, backgrounding and leaving the page. A narration
seek supersedes any pending scroll save. Shared highlights stay in the open
reading session, and a detached narration bookmark applies only to the
server revision it came from.

Media3 plays the original audio from the API's relative media URL, including
byte-range requests for seeking. The service uses the same client and
route as the library client, at home or through the tunnel. It owns the player and presents Android
media controls during foreground playback, including when the screen
locks. On all apps, More → Save queue
captures its current order, including shuffle. More → Resume saved queue
starts that order with shuffle off on a device paired to the same profile.
Saving leaves the source device playing. The sleep timer stays on its device.
`mise run android:device-tests` exercises
Media3 with synthetic audio on a dedicated emulator or test phone.
Playback opens the indexed file through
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
Android requests `mp4:aac` for ALAC and WMA, and for tracks it failed to play,
and sends a best-effort
`POST /library/prewarm/{trackId}` for the next such item in play order.
It prepares only ALAC and WMA. The server allows one background encode within the two encoder slots.
It skips busy requests and stops work on shutdown or after two hours.
A live request can cancel preparation to reclaim an encoder slot. Live
streams abandon their cache copy if the volume cannot keep up.
Completed live and prepared AAC copies support byte ranges
and ETags. Players may still lack precise seeking in fragmented MP4.
The server reopens and verifies the original for each hit.

`-transcode-cache-mib` or `ENZIGN_AUDIO_TRANSCODE_CACHE_MIB` sets the
temporary audio budget (default 512 MiB, maximum 65536, zero disables).
It includes partial files. The server keeps up to 128 unnamed files on the
data volume and evicts the least recently used idle copies first. They
disappear on restart. When the filesystem cannot unlink open files or a
copy cannot fit, live streaming still works.

With `quality=high` the server sends a prepared 256 kbit/s AAC copy of a
lossless track above 400 kbit/s if it has one, and otherwise what it would send
without it ([ADR 0026](decisions/0026-smaller-copies-away-from-home.md)).
`POST /library/prewarm/{trackId}?quality=high` asks for a copy. The server makes
one at a time and keeps them in `high-quality/` in the data directory, across
restarts. `-high-quality-cache-mib` or `ENZIGN_AUDIO_HIGH_QUALITY_CACHE_MIB` sets
the limit (default 2048, maximum 1048576, zero makes none). Android and iOS add
the parameter on the tunnel route, unless **Save data away from home** is off
in More, and name the next track of the queue. `If-Range` keeps a playing song in
the version it started with.

`mp4:aac` enables live AAC-LC in fragmented MP4 at 256 kbit/s for lossless tracks
and 192 for others. This output streams
without a fixed length, validators or seeking. Configure FFmpeg with
`ENZIGN_AUDIO_FFMPEG` or `-ffmpeg` (default `ffmpeg`). Two concurrent
transcodes are allowed. A GET that needs a third returns 503 with
`Retry-After: 1`. A write that is blocked for 30 seconds aborts a transcode. An
original or a cached copy waits for 30 minutes, because players stop reading
when they have enough audio. A disconnect,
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

FFmpeg decodes past damaged packets, so a song with a glitch plays on, and a
file that was cut short plays as far as it goes. It also reports success after
a read error, or on a ruined file after a moment of sound, and a player would
take that for the whole track. A transcode shorter than its cataloged length
therefore counts as complete only if the server can read the file to its end
and the result is at least two seconds or a tenth of that length. Otherwise the
response is aborted. Only full-length transcodes are cached. Waveforms still stop at the first error.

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

### Cleaned speech

The full player offers **Clean up voice** for stories when `GET
/api/v1/system/info` lists the `voice-cleanup` capability. The story pauses and
the app asks `POST /api/v1/media/tracks/{trackId}/voice` about a position three
seconds earlier until the server answers that it is ready. Then the player
opens the same media URL with `voice=clean` there. Ready covers the start of
the file as well, which players read before they seek. **Keep listening** plays
the original until then. Turning it off returns to the original in place. The app
remembers the choice for each story and pairing on the device. When the server
can't clean a recording, the original goes on playing. A saved choice can
be turned off even while offline. On Android and iOS, if the cleaned stream
fails or stalls, the player reopens a complete local download of that part
at the same position. The next selection still uses the saved preference.

`voice=clean` returns 16 kHz mono WAV with a fixed length, a strong ETag and
byte ranges. The server cleans ten-second sections as they are read, up to three
at a time on half of the processor, and goes on through the rest of the recording in the background.
Sections being listened to come first. A section takes in the audio around it,
so that neighbors join without a seam. The first request for a recording reads
all of its packets for the exact length and measures three 20-second
stretches for volume and tape speed.

FFmpeg mixes to mono and repairs clicks. The server then corrects slow tape
waver if a steady tone such as mains hum proves it, removes rumble, runs
`voice-denoise` with the DPDFNet-4 model and evens out the volume. Noise is
turned down by at most 30 dB. Sound that the model would only partly remove,
such as the starts and ends of words, is turned down half as much in dB. Loud
peaks lower the volume around them instead of being clipped. The original is
only read, and a changed file gets 409 as elsewhere
([ADR 0022](decisions/0022-voice-cleanup.md) and
[0023](decisions/0023-gentler-voice-cleanup.md)).

Cleaned sections stay in `voice/` in the data directory across restarts, named
by hashes. If they can't be written, such as on a full disk, listeners still
hear them but nothing is cleaned ahead for a minute. `-voice-cache-mib` or `ENZIGN_AUDIO_VOICE_CACHE_MIB` sets the limit
(default 4096, minimum 64, maximum 1048576, zero turns cleaning off). The
sections played longest ago go first. `ENZIGN_AUDIO_VOICE_DENOISER` and
`ENZIGN_AUDIO_VOICE_MODEL` (or `-voice-denoiser` and `-voice-model`) name the
program and the model. The Docker image sets both. Without them the server
leaves out the capability and `voice=clean` plays the original.

## Streaming services

[ADR 0017](decisions/0017-streaming-sign-in-in-apps.md) lets the apps sign in
to Spotify and Apple Music on the device, with or without a paired server. The
device talks to the service directly; nothing about the account reaches the
user's server or us. A build without a service's keys hides it and still
builds. The release workflows leave Spotify out of `v*` tag builds, the ones
offered to the public, because it admits only accounts on the publisher's
tester list. Those builds include Apple Music.

### Spotify

- **Keys.** Only the publisher's public client ID: `SPOTIFY_CLIENT_ID` in the
  environment or the Gradle property `spotify.clientId` on Android, and the
  `SPOTIFY_CLIENT_ID` build setting on iOS (Info.plist
  `EnzignSpotifyClientID`). There is no client secret. Both apps use the
  redirect URI `com.ensignenterprises.audio://spotify/callback`; Android can
  override it with `SPOTIFY_REDIRECT_URI` (`spotify.redirectUri`), for example
  for an https App Link. Android fails the build on a malformed ID or redirect,
  and without an ID omits App Remote and disables the redirect receiver. The
  release workflows read `SPOTIFY_CLIENT_ID` from a GitHub Actions variable;
  `ios-release` fails on a malformed one.
- **Sign-in.** OAuth 2.0 Authorization Code with PKCE (S256), in a Custom Tab
  on Android and an `ASWebAuthenticationSession` on iOS, asking only for
  `playlist-read-private`, `playlist-read-collaborative` and
  `user-library-read` for library access. iOS also requests
  `app-remote-control` for Spotify playback. A redirect is accepted only for the open sign-in: it
  must match the redirect URI and carry that sign-in's random `state`.
  Returning to the app without a redirect cancels the sign-in. iOS registers
  no URL type for the callback scheme, so only the sign-in session receives it.
- **Tokens.** On Android the access and refresh tokens are sealed with
  AES-256-GCM under a key held in the Android Keystore, in one file in the
  app's no-backup storage, with the file name bound in. On iOS they are one
  Keychain item, readable after first unlock and only on this device. The apps
  refresh the access token a minute before it expires, or when Spotify answers
  401, and save rotated refresh tokens. A refused refresh, an unreadable store
  or Sign out deletes them (on Android also the Keystore key). Android's
  sign-out can clear credentials while a network refresh is still pending.
- **Library.** The Spotify page lists the user's playlists, liked songs and
  saved albums from the Web API, 50 at a time, with Spotify's own titles,
  artwork and explicit labels, and ends with an Open Spotify (or Get Spotify
  free) link. Artwork comes only from Spotify's CDN hosts. Android keeps
  library data and artwork out of any persistent cache. Spotify content stays
  on its own page and is never mixed into the server's shelves.
- **Playback on Android.** Tapping an item asks the installed Spotify app to
  play it through the App Remote SDK, which the build downloads from Spotify's
  GitHub release and checks against a pinned SHA-256. App Remote connects on
  the first tap, and the Spotify app asks the user once to allow it. Accounts
  that can't play on demand (Spotify Free), phones without the Spotify app,
  and failed connections get a message instead, and the item opens in
  Spotify. The page shows what Spotify is playing, with play and pause only.
- **Playback on iOS.** Tapping an item connects to the installed Spotify app
  through the pinned Spotify iOS App Remote SDK with the device's OAuth token.
  If control is unavailable, the item opens in Spotify or on open.spotify.com.
  Existing users can sign out and back in to grant the new control scope.

### Apple Music

- **iOS** uses MusicKit. Apple signs the developer token for the bundle ID
  itself once the MusicKit App Service is enabled on the App ID, so no key is
  in the app, the repo or CI. The page shows only when the build setting
  `APPLE_MUSIC_ENABLED` is `YES` (Info.plist `EnzignAppleMusicEnabled`;
  `ios-release` sets it from the `APPLE_MUSIC_ENABLED` variable). It asks for
  Media & Apple Music access, lists the user's library playlists and albums
  and the songs in each, and plays them with `ApplicationMusicPlayer`,
  explaining a missing subscription, denied access or an App ID without
  MusicKit. A bar under the list follows each tap
  (`AppleMusicPlayback.swift`): starting, playing, or why it failed with
  Apple's error code and a retry. A start that isn't playing after 15 seconds
  counts as failed.
- **Android** uses Apple's MusicKit for Android SDK, which Apple ships only
  behind an Apple Developer sign-in and which may not be republished. Given
  `APPLE_MUSICKIT_SDK_DIR` (or the Gradle property `appleMusic.sdkDir`), a
  folder holding its `MediaPlayback-*.aar` and `MusicKitAuth-*.aar`,
  `settings.gradle.kts` includes the `apps/android/applemusic` module, which
  carries the AARs, AppCompat and Gson, and the manifest and theme fixes for
  Apple's sign-in screen. The app then compiles `src/appleMusic`, the only code
  that calls the SDK; otherwise `src/withoutAppleMusic` reports it
  unavailable. The build also needs `APPLE_MUSIC_DEVELOPER_TOKEN`
  (`appleMusic.developerToken`), a MusicKit developer token, and fails when
  only one of the two is set. `android-release` downloads the AARs from the
  latest release of a private repository and signs a 180-day token with
  `tools/musickit-token.sh` from the MusicKit key in the `android-beta`
  environment, so the key never reaches the build or the app. A release must
  be rebuilt before its token expires.
- **Android sign-in** goes through the Apple Music app, which returns a Music
  User Token. It is sealed like Spotify's tokens. MusicKit saves its own
  unsealed copy in the app's private preferences when it makes a player, which
  backups and phone-to-phone transfers leave out. Both are deleted on sign-out
  or when Apple answers 403. The page lists library playlists and albums, and
  the songs in each, from the Apple Music API, 100 at a time, following only
  Apple's own `next` paths, and plays a catalogue album, playlist or list of
  songs with MusicKit's in-app player. Items with no catalogue ID play only in
  the Apple Music app. MusicKit reports errors only to a listener
  (`MusicKitEvents.kt`); the bar under the list shows them the same way as on
  iOS, after at most 20 seconds.
- **Inside a playlist or album**, both apps list its songs and, when there is
  more than one, its artists, with a search over both. Play starts all of it.
  Playlists also offer Shuffle, which leaves the saved playlist unchanged.
  iOS asks MusicKit to shuffle songs and turns shuffle off for ordinary Play.
  Android shuffles all pages before taking up to 300 playable songs.
  A tapped song plays on through the playlist. An artist's page plays only that
  artist's songs. The queue starts at the tapped song, so there is nothing
  before it to go back to. On Android it holds at most 300 songs, because
  MusicKit asks Apple for all of them in one request. A shared credit
  ("Ana & Ben") is listed as written and also counts for Ana if the playlist
  credits Ana alone.

- **Catalog search** works even with no saved music. Opening Apple Music and
  submitting a term searches for up to 25 songs. iOS uses MusicKit and checks
  catalog playback entitlement separately from loading the library.
  Android asks Apple for the listener's storefront, then searches it with
  only the developer token. MusicKit reports missing or expired subscriptions
  at sign-in or playback. A tap plays one result. Search terms stay in memory.
  No streaming audio enters the app's download, analysis or narration paths.
- **Disconnect** on iOS clears playback, searches and library state and
  remembers the choice locally. The listener can separately revoke the
  system permission in Settings. Android also clears playback when a user
  token is rejected. It shows an update reminder in the last 30 days of the
  developer token and still offers sign-out after expiry.

### One player at a time

On Android, `playback/AudibleOwner.kt` records which component last claimed
the speaker. The Media3 player claims it when asked to play, Spotify when it
starts playing and MusicKit before it starts; each pauses when another claims
it. While a streaming page is closed, Android's audio focus does the same job.
On iOS the library player, reader, Apple Music and Spotify remote pause
other playback when taking control. Spotify playback runs in Spotify.

## Pairing and remote access

The listener determines how a request is authenticated.

- The **HTTPS listener** uses HTTP/1.1 over TLS and defaults to
  `127.0.0.1:8090`. To pair a phone on
  the home network, bind to the server's LAN IP with `-listen` or
  `ENZIGN_AUDIO_LISTEN`. For example, on a server whose LAN IP is
  `192.168.1.10`, use `-listen 192.168.1.10:8090`. A wildcard bind such
  as `0.0.0.0:8090` or `[::]:8090` requires an IP or `auto` in
  `-lan-advertise` or `ENZIGN_AUDIO_LAN_ADVERTISE`. The advertised URL
  uses that IP and the bound port. Choose an IP the apps can reach. The
  server makes no outbound discovery
  requests. With a wildcard bind, `-lan-advertise auto` finds the IP: that of
  a network card with a router, never that of a VPN. Asking for it sends
  nothing. The server looks again every 30 seconds and moves its certificate
  and new codes to a new address.
  The pin stays the same. A phone paired only for home use keeps looking at
  the old address, so the setup page says that it needs a new code. Apps
  verify the pinned identity and send the device's credential as
  `Authorization: Bearer <credential>` on every ordinary request.
- **`<data-dir>/admin.sock`** acts as the local administrator
  ([ADR 0012](decisions/0012-local-admin-socket.md)). Its path is absolute.
  On Unix its mode is 0600, and the server holds `admin.sock.lock` while
  running. Startup fails if another server holds the lock or if the path
  is occupied by something other than a socket. A leftover socket can be
  replaced. On Windows access depends on the data directory's permissions.
- The **tailcat main listener** admits node keys bound to devices. Every
  request checks the current device row and profile, as on HTTPS. Members
  can browse and play. Managing devices or profiles and starting a scan
  requires an admin. Deleting a profile deletes its devices.

`enzign-audio pair PROFILE`, `enzign-audio devices`,
`enzign-audio approve DEVICE-ID`, `enzign-audio revoke DEVICE-ID`,
`enzign-audio profiles`, `enzign-audio add-profile NAME [-admin]`,
`enzign-audio rename-profile PROFILE NEW-NAME` and
`enzign-audio delete-profile PROFILE -yes` use the admin socket. PROFILE is
a display name (ignoring case); the profile commands also accept a profile
ID, but `pair` does not. Each takes
`-data-dir` (default `ENZIGN_AUDIO_DATA_DIR`, then `data`). Pair friends and
family with member profiles; a device paired with an admin profile can
administer the server. Use
`enzign-audio pair PROFILE -home-only` for a home-network QR while
remote access is enabled. `pair -valid DURATION` keeps a tailcat code open
for 5 minutes to 24 hours (whole minutes). With `-remote=false` or
`ENZIGN_AUDIO_REMOTE=false`, all new pairings are home-only.

**Setup page** ([ADR 0030](decisions/0030-windows-server-and-setup-page.md)).
`enzign-audio setup` asks over the admin socket for a code and prints the
page's address with it. The first code starts a listener on a free port of
`127.0.0.1`; before that nothing listens. The code is in the address
fragment, works once and expires after two minutes. The page trades it for a
key, keeps that in `sessionStorage` and sends it as a bearer token. Keys end
with the server. A request with the key acts as the local administrator, but
only for the operations the page uses. The
listener refuses any other `Host`, any other `Origin` and changes without an
`Origin`. The page is static files in `internal/setup/page/web`, without outside
resources. It takes its API addresses from `operations.gen.js`, which
`mise run gen` writes. Only the server program includes the page. The engine inside the apps
leaves it out.

The page can change away-from-home access, the relay, member uploads, the
ebook folder and, on Windows, whether the PC stays awake. These take effect at
once, last across restarts and are stored as JSON in
`server_settings`. An older server refuses a database that has this table, so
it can't ignore a choice such as turning away-from-home access off. A start-up flag or variable wins,
and the page can't change that setting. Paired devices, admins included, can't
use these operations. In a container the page can't be reached, because the
container has its own loopback address.

**Windows** ([ADR 0030](decisions/0030-windows-server-and-setup-page.md)).
`cmd/enzign-tray` runs the server for the signed-in person. It starts
`enzign-audio.exe` with `-lan-advertise auto` on port 4533, starts it again
when it ends, and shows an icon with Open, Show log and Quit. Open runs
`enzign-audio setup -open`, which opens the browser. The program stops the
server by closing its standard input (`-stop-with-stdin`), so the server can
finish. A Windows job object ends the server if the program itself is killed.
Signing out waits up to four seconds for the server, and a sign-out that is
called off starts it again. The server runs even if Windows refuses the icon.
One copy runs per sign-in session. A second start opens the page, and `-quit`
stops the first.

`deploy/windows/build.ps1` makes the installer with Inno Setup. It installs for
one person, without administrator rights, in `%LOCALAPPDATA%\Programs\Enzign
Archive Server`, and starts at sign-in. It asks Windows for permission once, to
add a firewall rule for this person's copy of the server alone, on port 4533 and
private networks. Data and logs are in
`%LOCALAPPDATA%\Enzign Archive Server`, which uninstalling keeps.
`server/ffmpeg/build.sh` builds FFmpeg from its signed release with only
local files, audio decoders, zlib and the AAC encoder. The installer carries that
source archive. Speech cleanup isn't part of the Windows server. The
`server-windows` workflow installs, uses, upgrades and removes it on every
server change.

**Approval.** A device that redeems a tailcat code is pending
([ADR 0015](decisions/0015-away-from-home-access.md)). Every request from a
pending device, by key or LAN credential, gets 403 with the problem type
`device-pending-approval`. `enzign-audio devices` shows each device's status,
whether it can connect away from home (only tailcat devices can) and, for
tailcat devices, a fingerprint of its key (`XXXX-XXXX-XXXX-XXXX`)
that the redemption response also returns. An admin approves with
`enzign-audio approve DEVICE-ID` or `POST /api/v1/devices/{id}/approval`;
approving twice succeeds. Revoking a pending device dismisses it. A pending
device not approved within 24 hours is ignored everywhere and deleted when
the next device pairs, which also frees its key. Home-only redemptions are
approved at once. When a saved invitation still looks pending after 24 hours,
the apps check the server before discarding it. A refusal discards it at once,
and so do eight checks in a row without an answer, about four minutes, because
a tunnel can't tell a dismissed device from a server that is away. A device
already approved while the app was closed can still connect. Switching to a pending profile
still requires the same device verification.

**Pairing.** An admin creates a code for a profile. Codes are 128 random
bits, expire after five minutes (tailcat codes optionally up to 24 hours)
and allow five wrong attempts. The server
allows at most three pairings at a time. A home-only QR carries the HTTPS
origin, an ID that selects the pending pairing, its code and a TLS public
key pin. The pin is the unpadded base64url SHA-256 digest of the leaf
certificate's DER SubjectPublicKeyInfo. The app verifies it before sending
the code. A tailcat QR carries a pairing-only tailcat address and the code.
The server binds the app's node key to the profile on successful redemption
and returns the main tailcat address. The pairing-only tailcat listener
stays open for ten seconds after the code is consumed so its response can
arrive.

The HTTPS redemption endpoint authenticates by the one-time code.
The response contains the LAN origin, pin and a random 256-bit bearer
credential for a home-only pairing. Tailcat redemption returns the same
LAN fields when the server advertises a non-loopback IP. The app can use
those fields whenever it can reach that address. A dual-transport pairing
uses one device row. Existing tailcat devices can keep using their keys.
To add LAN access for one of those devices, revoke it and pair it again.
SQLite stores the SHA-256 digest of the credential
and the server discloses the credential only in the redemption response.
Device names and pairing secrets are omitted from request logs.

Android checks the certificate's public-key pin and IP address in the TLS
handshake before sending the QR code. For a tailcat link it creates a
device key, starts the bridge to the pairing address, redeems the code and
closes that bridge. It saves the home connection, main tailcat address and
device key as one record encrypted with an Android Keystore key in the
app's private directory excluded from backup.

Android and desktop save up to eight separate pairings. An index records
which one is active and caches the profile name and role from `/me` and a
server label. Older installs keep their existing pairing and its local
data. Adding a profile keeps the current pairing active until redemption
succeeds. Switching stops playback, closes the old connection and bridge,
and opens the selected pairing. Both apps follow the pairing's local
favorites, recents, book positions and setup choices. Book progress still
waiting to upload is sent when its pairing next becomes active. Local
reader books and streaming sign-ins belong to the device.

Only the active pending pairing shows its fingerprint and checks for
approval, every five seconds at first and backing off to once a minute.
A dismissed or expired device gets no answer through the tunnel. The app
drops a pending pairing after 24 hours and drops a pairing when its server
returns 401. Other saved profiles are available from the pairing screen.
Removing a saved profile in the picker leaves its server device intact.
Admins can approve or dismiss waiting devices and revoke access in
Household. That screen matches waiting devices by fingerprint. Home-only
invites last five minutes. When remote access is enabled, home-and-away
invites can also last one hour or one day. The invite stays in memory while
its screen is open and is never logged. Android 17 and newer ask for
local-network access when the user starts pairing or resumes using a
paired server.

Library and media requests address `https://paired-server.invalid`, and
the app's HTTP client sends each one home or away. With both routes, it
first sends the bearer credential to the pinned home server's health
endpoint, with a 1.5-second connect timeout, and uses the home server if it
answers. Otherwise it starts the bridge to the main tailcat address and uses
that. A GET or HEAD that fails at home is retried once through the tunnel.
A 502 from the bridge or a tunnel failure closes the bridge and resets route
selection. A network change also closes the bridge and rechecks home. The
next request routed away opens a fresh bridge, with a short delay after
rapid failures. While away, the app rechecks home in the background at
most once a minute. The credential is never sent through the tunnel. The
bridge runs in the app's process, and during playback, Media3's foreground service keeps
the process and its network running.

**Restart and revocation.** The TLS key persists in `lan_identity` and
the server reissues the self-signed leaf certificate with the configured
LAN IP on startup. The pin survives restarts and IP changes. The app needs
the new origin if the address changes. The `remote_identity` table stores
the tailcat server key, the pre-shared key and the selected public region.
Tailcat addresses embed the relay endpoint. Keeping the database and relay
settings preserves the address across restarts. Revoking a device deletes its row, invalidates
both credentials and cancels active requests and streams. For tailcat it
also closes the device's connections and drops its key two seconds later,
unless the key has been paired again. A tailcat device revoking itself can
finish sending its response before its connections close.

**Privacy.** Home-only pairing and use make no tailcat connections.
The app opens a tunnel only for a tailcat pairing that the home server
doesn't answer. With
remote access enabled, tailcat starts on demand when creating a tailcat
pairing or in the background at startup when a device still has a tailcat
key. Startup retries use intervals from five seconds to five minutes.
Tailcat uses Tailscale's public relays by default. It refuses to start if
`TS_DEBUG_ADDR` would log secret addresses, `TS_DEBUG_USE_DERP_ADDR` would
override the relay, or `TS_DEBUG_USE_DERP_HTTP` would disable relay TLS.
The in-process relay tests run entirely on loopback. HTTP
request bodies are capped at 64 KiB except for ebook reading state (1 MiB),
ebook uploads (32 MiB), and audio upload chunks (8 MiB). Each listener
allows 30 seconds to read a request. Audio chunks get a rolling 20-second
read deadline on listeners that support it.

### Self-hosted relay

By default the server uses Tailscale's public DERP relays. To use your own
relay, run Tailscale's [`derper`][derper] on a host your server and devices
can reach on TCP 443 (DERP over TLS) and UDP 3478 (STUN). Give it a certificate
valid for the advertised DNS name, issued by a CA trusted by
the server and each device. Follow the upstream setup for certificate
issuance and renewal. Tailcat clients use their own node keys, so tailnet
membership verification with `derper -verify-clients` is unsuitable for them.
A relay operator can see connection metadata and bandwidth usage. The relay
carries encrypted tunnel traffic.

Start Enzign Archive with the relay's address, for example:

```sh
enzign-audio -derp-host derp.example.net
```

Use `-derp-port` and `-stun-port` if the same host serves those protocols
on different ports from the defaults. The environment equivalents are
`ENZIGN_AUDIO_DERP_HOST`, `ENZIGN_AUDIO_DERP_PORT`, and
`ENZIGN_AUDIO_STUN_PORT`. Flags override the corresponding variables.
Supply a DNS name without a URL scheme or port. Port values must be in
1–65535. The server validates settings before startup and uses upstream
DERP TLS verification for the configured hostname. A custom address
contains only that relay, so relay
failure can interrupt connections until it comes back.

To change the advertised host or either port, or to switch between public
and custom relays, restart Enzign Archive with the new settings. Devices save
the relay in their main address. Revoke their old registrations locally
(`enzign-audio devices`, then `enzign-audio revoke DEVICE-ID`) and pair them
again to pick up the new address. Keeping the advertised name and ports
allows DNS changes and certificate renewals without re-pairing, as long as
the name stays valid and trusted. Removing the custom settings reuses any
previously saved public region.

[derper]: https://github.com/tailscale/tailscale/tree/main/cmd/derper

### Local network lab

Run `mise run netlab` on Linux with `ip` (iproute2), `nft`, util-linux
(`unshare`, `nsenter`, `mount`), OpenSSL, FFmpeg, FFprobe and curl. The
kernel must allow user and network namespaces, veth, bridges, nftables and
NAT. Unprivileged user namespaces let the lab run without root. Install
the pinned Go toolchain and populate its module cache (for example, by
running `mise run server:check`) before running the lab offline.

The lab builds the production server and uses separate private Linux
network namespaces for the server, a stand-in app and their NAT routers.
A local DERP/STUN fixture uses a generated CA trusted only by the test
processes. The lab first verifies rejection of an untrusted certificate
and a trusted certificate issued for a different hostname. Then the stand-in
app redeems a pairing QR payload over the real API, finds generated audio
in the library, streams it and checks four HTTP Range seeks byte for byte.
`Client.DiscoPing` must show a direct endpoint with ordinary NATs and a
relay with UDP blocked. Strict NAT on either the phone router alone or
both routers must still carry traffic, and the lab reports the observed
path. Each case also checks playback after restarting the server with the
same pairing and relay settings. Logs and synthetic data stay under `out/netlab/`.
The lab bridge is disconnected from the host network.

## Running in Docker

`deploy/Dockerfile` builds a static server binary (no cgo) into an Alpine
image with FFmpeg, FFprobe, `voice-denoise` with ONNX Runtime and its model,
curl and time zone data, for `linux/amd64` and `linux/arm64`. FFmpeg comes from
`server/ffmpeg/build.sh`, as in the Windows installer, because Alpine's package
brings GPL video encoders and DVD decryption. Its license and source, and the
licenses of the Go libraries, are in `/usr/local/share/enzign-audio`. The image runs as UID 10001, keeps state in `/data` and
listens on `0.0.0.0:4533`. Its health check calls `/api/v1/system/health`
over the admin socket with curl, because the HTTPS port answers 401 to
anything but a paired device.

`deploy/compose.yaml` is the Compose project `enzign-archive` with one
service, `server`. It runs as `APP_UID:APP_GID` with a read-only root
filesystem, a tmpfs `/tmp`, all capabilities dropped, `no-new-privileges`
and `restart: always`, so the server starts with Docker even if the host
stopped its containers while shutting down. It mounts `ENZIGN_DATA` at `/data` and
`LIBRARY_SHARE` writable at `/library`, and refuses to start if either
folder is missing. `EBOOK_DIR` names the shared ebook folder under `/library`. The container listens on `APP_PORT` (default 4533),
published only on `LAN_IP`, and advertises `LAN_IP`. Pairing codes
therefore point apps at `https://LAN_IP:APP_PORT`. `LIBRARY_ROOTS` becomes
`ENZIGN_AUDIO_LIBRARY`, with paths under `/library`.
`deploy/compose.local-audio.yaml` adds `LOCAL_AUDIO_DATA` read-only at
`/import/local-audio`. `deploy/.env.example` documents every setting.

`mise run deploy:smoke` builds the image, starts the Compose project on
loopback with synthetic audio, and checks health, the 401 on the HTTPS
port, a home-only pairing through `docker compose exec` whose pin matches
the served key, a library scan, an FFmpeg transcode and a cleaned story. CI runs it, and
also builds the arm64 image, when server, deploy or fixture files change.

### Install on a NAS

[deploy/README.md](../deploy/README.md) has the steps to install, update, back
up and restore a server.

`server-release` publishes `ghcr.io/ensignenterprises/enzign-archive` for amd64
and arm64 ([0007](decisions/0007-updates-and-releases.md)). A push to `main`
that changes the server or `deploy/` publishes `0.2.0-dev.<run number>` and
moves `beta`. A `v1.2.3` tag publishes `1.2.3` and moves `stable`. The workflow
publishes only commits on `main`. It runs `deploy:smoke` first, attaches an SBOM
and build provenance, signs the image with Cosign under its own identity and
only then moves the channel, never to an older version.

`enzign-audio backup [FILE]` copies the database of a running server with
SQLite's `VACUUM INTO` over a separate read-only connection, checks the copy,
makes it readable only by the server's user and names it once it is complete. Without a file name it goes to
`<data-dir>/backups/`; pruning old snapshots never removes it. `enzign-audio
restore FILE` needs the server stopped. It adds the changes from a `-wal` file
beside the backup, upgrades a copy to make sure the file is this server's
database, refuses one from a newer version, and keeps the replaced database as
[Today](#today) describes. The next start upgrades an older backup.

To run an image built from source, use `mise run deploy:image` for this
machine's architecture. For another one, pass the platform, move the file with
`docker save` and `docker load`, and set `IMAGE=enzign-archive:local`:

```sh
docker buildx build --platform linux/arm64 -f deploy/Dockerfile \
  -t enzign-archive:local --load server
docker save enzign-archive:local | gzip > enzign-archive.tar.gz
```

The admin subcommands run inside the container as the service's user, which
owns the admin socket, such as `docker compose exec server enzign-audio
revoke DEVICE-ID`. To rescan the library, run
`docker compose exec server curl -fsS -X POST --unix-socket /data/admin.sock http://admin/api/v1/library/scans`.
The data folder must be on a local disk, because the admin socket doesn't work
on a network share.

### Updates from the apps

`updater` in `deploy/compose.yaml` runs `cmd/enzign-updater`, a second image
(`--target updater`) with the Docker and Cosign command-line tools
([0027](decisions/0027-updater-for-docker-installs.md)). It runs only while
`COMPOSE_PROFILES` in `.env` has `updates`. It mounts the Docker socket and the
Compose folder read-only, and has no network port. The server reaches it through
`updater.sock` in the `updater-socket` volume, which only `APP_UID` can open and
the server mounts read-only. `internal/platform/updateipc` has the messages,
`internal/updates` is the server's side and `internal/updater` does the work.

- **Checking.** Reading the status starts a check if the last one is over six
  hours old. The channel is the tag of `IMAGE`: `beta` or `stable`. The updater
  resolves it at GHCR to a digest and reads the version from the image's labels,
  checking every document against its digest. `cosign verify` then requires a
  signature by `server-release.yml` from `main` for beta, or from the tag
  `v<version>` for stable. A version older than one trusted before is refused.
- **Installing.** Pull by digest, stop the server, `enzign-audio backup` to
  `<data-dir>/backups/before-update-<time>.db`, and give the new image the name in
  `IMAGE`. A trial container (`<project>-trial`, no ports, remote access off)
  must answer with the right version, list albums and, if the old version could,
  serve part of a track. Then `docker compose up -d` starts the real one.
- **Undoing.** On any failure the old image gets its name back, its `enzign-audio
  restore` puts the backup back and the old version starts. The order matters: a
  restore tries the backup out with the migrations of the version that runs it,
  and `docker compose up` by anyone else must start the old one. `updater.json` in the
  `updater-state` volume records the phase before each change, and the server
  container's last start. An updater that was cut off undoes the update when it
  starts again, unless the server has started since. Then people may have used
  it, so it stays, with its data. Until the update ends, Docker's restart policy
  for the stopped server is `no`, so a reboot can't start it in between.
- **Afterwards.** It keeps one previous image and three backups, and replaces its
  own container with the updater of the same version (`updater-<version>`).

The updater never edits `compose.yaml` or `.env`, and refuses to update while
they hold changes that aren't applied to the image. A release that needs new
Compose settings must also run without them.

In the apps, admins get an Update button on the home page and under More >
Updates. It updates the server, follows it through the restart, and on Android
then starts Google Play's in-app update. On iOS the page opens TestFlight.
Desktop apps update the server only. `tests/deploy/updater.sh` updates a real
server from a local registry: a good version, one that ruins the database, one
whose updater is killed halfway, and one that someone finishes by hand.

### Move from Local Audio

Start the server once so it creates its
database and scans the library, and wait for the scan to finish
(`docker compose logs server`). Then stop Local Audio
(`docker compose stop` in its folder, never `down`) and this server, and
run the import as a one-off container with Local Audio's data mounted
read-only (the image's entry point is `enzign-audio`, so the subcommand
follows the service name). `/media` is where Local Audio saw the library; repeat `-map`
for each Local Audio folder:

```sh
docker compose stop server
docker compose -f compose.yaml -f compose.local-audio.yaml run --rm server \
  import-local-audio -from /import/local-audio/app.db \
  -map /media=/library -people 'Name One,Name Two' -dry-run
```

Check `-people` before retiring any files. Accounts you leave out lose
their place in the export, including personal notes, practice history,
owned voices and their generated narrations. Keep the original data
privately until everyone has verified what they need.
Read the counts and `unmatched.csv` in
the newest `ENZIGN_DATA/imports/local-audio-<time>-<random>/`. When they look right, run the
same command without `-dry-run`. It writes everything or nothing, never
touches Local Audio's files, and refuses to run a second time. The real
run (not the dry run) also keeps `enzign-audio-before-import.db` in its
run folder. Keep that rollback snapshot and back up `local-audio.zip`
and `bookmarks.json` privately before retiring any Local Audio files.
The ZIP is unencrypted and may include personal voice recordings.
To redo the
import, run it again with `-replace` and the same `-people`. It deletes
the favorites, playlists, positions and recents the earlier import
added, including any changes people made to them since, so use it only
before anyone has used the server. What a profile had before the import
stays. To go back to Local Audio, stop this server and start Local Audio
again.

To pair everyone, run `docker compose up -d`, then the
`enzign-audio pair -profile NAME` line the import printed for each person,
prefixed with `docker compose exec server` (add `-home-only` for
home-network access only). Each person scans their QR once, and their
favorites, playlists, positions and recents are already there.

### Starting after a reboot

Docker starts containers once, when it starts. If the data folder, the
library or the LAN address is not ready at that moment, as on a NAS whose
storage mounts late, the start fails and Docker does not try again.
`deploy/nas-update.sh` covers this and updates an existing install. Put it
in a folder with the new `compose.yaml` on the host and run
`sudo bash nas-update.sh`. It finds the install from the `enzign-archive`
Compose project, keeps the replaced `compose.yaml` beside the new one, downloads
the image named in `.env` (or loads `enzign-archive.tar.gz` from `docker save`
when it is next to the script) and restarts the server. It also writes
`/etc/enzign-archive/start-after-boot.sh` and runs it at boot through the
systemd unit `enzign-archive-start.service`, or a root `@reboot` crontab
line without systemd. That job runs beside the rest of the boot and waits up
to 15 minutes for Docker, the data folder, each library root's folder (a
share's mount point can exist before its volume mounts) and the LAN address,
then runs `docker compose up -d`. On Docker 29.6, a start that failed because
the LAN address was missing leaves the container without its network, and later
starts succeed without one: the server reports healthy but no device can reach
it. The job recreates a server or updater container that runs without its
network or published port. It tries again after a failed start, and stays until
the server has kept its network for two minutes, for up to 15 minutes. It leaves
a server alone that the updater stopped for an update, and starts the updater first then. systemd also runs the job
when Docker itself starts again later. The updater makes the same check when it
starts the server. `sudo bash nas-update.sh --boot-job` only replaces this job,
without an update or a restart. The script
ends with a status report: recent boots, the container's state, restart
policy, last start error and network, Docker's start messages, the port's users,
paired devices, remote access and scan lines from the log, and other Compose
projects, which it never changes. `sudo bash nas-update.sh --status` prints
only the report. Its Uploads section checks the mount and tests write access
to each configured music and spoken root as the container user. For an
existing read-only install, update Enzign Archive’s Compose file and grant
`APP_UID:APP_GID` write access to roots that should accept uploads.
`MEMBER_UPLOADS=true` in Compose’s `.env` enables member audio uploads.
Running the updater again is safe.

The server snapshots the database before
migrating (see [Today](#today)). `docker compose stop` stops the server and
keeps everything in place until Docker next starts, as after a reboot, when
`restart: always` starts it again. `docker compose down` removes the
container but leaves the data and library folders untouched.

## Planned shape (summary)

See the ADRs for details: native apps that reach the server through a tailcat
loopback bridge in `transport/` ([0006](decisions/0006-connectivity-tailcat.md)) and optional
workers ([0008](decisions/0008-optional-workers.md)). Move each into
"Today" as it lands.
