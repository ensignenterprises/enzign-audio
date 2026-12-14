# 0013. Migrate households from Local Audio

Status: Accepted
Date: 2026-12-14

## Context
Local Audio is the server Enzign Archive replaces (roadmap M5). The owner's
household runs it on a NAS, and moving must not lose anyone's account,
favorites, playlists or listening progress. The owner runs the move with
one command on the server machine. This record inventories Local Audio's
features and records the owner's keep, improve or cut decisions. It maps
Local Audio's per-person data onto Enzign Archive, decides how sign-in and
tracks carry over, and orders what we must build before the household
switches. Facts below come from Local Audio's `master` branch (migrations
00001–00022).

### Local Audio at runtime
| Item | Value |
| --- | --- |
| Install | `scripts/nas-setup.sh`: a 10-stage wizard on the owner's PC. It builds the image, copies it over SSH, and runs `scripts/nas-install.sh` (sudo) on the NAS. That script makes the folders, loads the images and runs `docker compose up`. `scripts/nas-update.sh` handles later updates. |
| Containers | Compose project `local-audio`: `app` (Go, read-only rootfs, internal network only) and `proxy` (Caddy), published on `LAN_IP:APP_PORT` (default 4533). |
| Database | SQLite (modernc, goose migrations) at `<APP_DATA>/app.db`, mounted at `/data`. Default `APP_DATA` is `/volume1/docker/local-audio/data`. |
| Library roots | `MEDIA_ROOT` mounted read-only at `/media`. Optional `LOCAL_AUDIO_MEDIA_ROOTS` (`name\|path\|mode\|watch\|kind;…`, container paths), plus `/stories` and `/incoming`. Each root is a `library_root` row (`id`, `path`, `kind`). |
| Track identity | `asset(root_id, rel_path)` with random IDs. `asset_hash` holds a whole-file SHA-256 (`file_sha256_v1`). Per-person rows point at **logical** IDs: `recording`, `release`, `spoken_edition`, plus `book` for ebooks. |

### Accounts and sign-in
| Local Audio | Detail |
| --- | --- |
| `app_user.role` | `admin`, `listener` (household member, password set once at first sign-in) or `guest` (throwaway, deleted after 12 h). |
| Passwords | Argon2id (`golang.org/x/crypto/argon2.IDKey`). 16-byte random salt and the raw 32-byte hash are stored as BLOBs, with per-row `argon2_time/memory/threads/keylen` (current values 1, 64 MiB, 4, 32). `password_registered=0` means a listener who never set a password; that row's hash is random filler. `must_change_password` flags weak passwords. |
| Sessions | Cookie token. `session` stores its hash, a CSRF token and a 30-day expiry. |
| Enzign Archive | No passwords at all. A device pairs to a profile by QR (ADR 0006, ADR 0012), and roles are `admin` and `member`. |

## Decision

### Sign-in: don't carry passwords
Old hashes could be verified (the parameters are stored per row and the
library is one we already use), but Enzign Archive has no password sign-in
to verify them against. Adding one only for migration would build a second
authentication surface for a one-time event. So:

- The migration creates one **profile** per `admin` and `listener` account,
  with the same display name and role (`listener` → `member`). Guests and
  their data are skipped.
- Password hashes, salts and sessions are **not copied**.
- At the end, the script prints how to pair each person, using
  `enzign-audio pair <name>` over the admin socket. Each person scans their
  QR once on their phone, and their history is already there. That is the
  same effort as signing in once.

### Data mapping
Keys: `user_id` → new `profile_id`. Media IDs → Enzign track, album or book
IDs through track matching (below).

| Local Audio table | Fields that matter | Enzign Archive target | Status |
| --- | --- | --- | --- |
| `app_user` | `username`, `role`, `theme`, `created_at_ms` | `profiles` (`display_name`, `role`, `created_at_ms`). Theme → app setting. | Profiles exist. Member creation needs an API (build plan 1). |
| `favorite` | `media_kind` ∈ recording/release/spoken_edition, `created_at_ms` | favorites per profile: track, album, book | Missing (build plan 2) |
| `playlist`, `playlist_item` | owner `user_id`, `name`, `ordinal` (dense, unique), `media_kind` | playlists owned by a profile, ordered items. Local Audio has no sharing. | Missing (build plan 3) |
| `playback_progress` | `position_ms`, `duration_ms`, `state`, `playback_rate`, `hidden`, `finished_at_ms`, `updated_at_ms` | progress per profile and track or book. A spoken edition's global position becomes (track, offset) through `edition_asset.global_start_ms`. | Missing (build plan 4) |
| `bookmark` | `position_ms`, `label`, `note` | spoken bookmarks, mapped the same way as progress | Missing (build plan 5) |
| `play_history` | one row per item, `played_at_ms` (latest play only, no counts) | recents per profile | Missing (build plan 4) |
| `play_queue` | `items_json` (kind, id, …), `idx`, `position_ms` | Not migrated: a queue is short-lived and the apps rebuild it. | Skip |
| `book`, `book_revision`, `book_progress`, `book_annotation`, `narration*` | Ebooks are stored **inside** the database (content BLOBs), with word-based progress and highlights | Exported to an archive file next to the new database, imported when server-side ebooks land (after the switch). | Deferred |
| `voice` (custom) and its files | owner, consent note, reference transcript, `reference.wav`, sample | Copied into the export archive with their files, imported by Voice Lab (after the switch). | Deferred |
| `learn_attempt`, `learn_settings` | music-practice history | Export archive only. Learn Music is cut. | Archive |
| `lyrics`, `sound_analysis` | worker output keyed by asset | Not migrated; workers recompute lyrics. | Skip |
| `guest_block`, `account_access_request`, `user_edit`, organizer tables | admin and library state | Not migrated. Optional report of `user_edit` overrides. | Skip |

### Track matching
1. **Roots.** Turn each old `library_root.path` (container path) into a host
   path with the old Compose mounts (`/media` → `MEDIA_ROOT`,
   `/stories` → `STORIES_ROOT`). The owner's NAS keeps one library share
   with a folder per kind (music, stories, books). The importer reads how
   Local Audio classified each top-level folder (its assets' music or
   spoken kind) and prints the matching `ENZIGN_AUDIO_LIBRARY` lines
   (`music=` or `spoken=`), so the owner doesn't sort folders by hand.
2. **Path match.** Old `root + rel_path` → absolute path → the Enzign
   `library_tracks` row whose root contains it, with `relative_path` under
   that root. This covers nested roots (a Stories folder inside Music).
3. **Fallback, content.** For assets that don't match by path, look up the
   old `asset_hash` SHA-256. Hash only Enzign tracks of the same
   `size_bytes` that nothing else matched, and take a unique hit.
4. **Fallback, tags.** Same normalized title, artist and album, with
   duration within 2 s, and a single candidate only.
5. **Logical items.** A `recording` maps through its preferred
   `recording_asset`. A `release` maps to the Enzign album that holds most
   of its matched tracks. A `spoken_edition` maps to the Enzign book that
   holds its `edition_asset` files.

**Unmatched report** (`unmatched.csv` in the run folder, local only): owner
profile, kind (favorite, playlist item, progress or bookmark), old media
kind and ID, old root name and `rel_path`, title, and the strategy tried.
Playlist items that don't match are dropped, and the list keeps its order.

### How it runs
- Enzign Archive runs in **Docker on the same NAS**, with its own Compose
  project and data folder, on Local Audio's port (4533). The two don't run
  at the same time. Both mount the library read-only.
- One command inside the Enzign Archive container:
  `enzign-audio import-local-audio --from <path>/app.db` (name to be
  settled), with Local Audio's data folder mounted read-only. Enzign
  Archive's server must be stopped and its library scanned.
- `--people` takes the list of accounts to keep. Other accounts and their
  data are skipped.
- It copies the old database with SQLite's backup API and reads only the
  copy. **It never writes or deletes anything of Local Audio's.** The
  cutover only stops Local Audio's containers (`docker compose stop`), so
  going back means stopping Enzign Archive and starting them again.
- On the new side it uses the normal snapshot and restore path. All
  imported data goes in one transaction, so a failure leaves nothing
  behind. It refuses a second run unless given `--replace`, which is only
  safe before anyone starts using Enzign Archive.
- `--dry-run` prints the counts and the unmatched report without writing.

### Feature parity
Local Audio's capabilities, taken from its API routes and web UI, compared
with Enzign Archive's server and Android app on `main`. Parity means the
same capability in a native app, not the same screens. **The owner
decided the verdicts on 2026-12-14.** Anything that holds household data
that must carry over is kept or improved, even when its UI is redone.

Today: **has**, **partial** or **missing**.

| Area | Local Audio feature | Today | Verdict | Reason |
| --- | --- | --- | --- | --- |
| Accounts | Admin and listener accounts | partial: profiles have no API | keep | Every person keeps their own data (member role). |
| Accounts | Password sign-in, sessions, CSRF, backoff | has, better: QR pairing | improve | Pairing replaces passwords and works away from home. |
| Accounts | Invites, access requests, recovery codes | partial: admin `pair` command | improve | A new pairing QR replaces invites and resets. |
| Accounts | Profile list and delete | partial: no API | keep | Admins need it. |
| Accounts | Guest mode and guest blocks | missing | cut | Throwaway accounts with no data to keep. A short-lived pairing covers visitors. |
| Settings | Theme per person (light, dark, warm) | missing | improve | Follow the system theme, with an optional warm theme. |
| Browse | Albums, artists, spoken books, search | has | keep | Already there. |
| Browse | Track list, filters on long lists | partial | keep | Large libraries need filter and sort. |
| Browse | Music folder browse | missing | keep | Messy libraries are easiest to browse by folder. The roadmap's "shuffle by folder" needs it. |
| Browse | Authors and narrators (people), series order | partial: books grouped, no series order | improve | Series in order, author pages. |
| Browse | Similar songs, style categories (sound worker) | missing | cut | Needs a PC worker. Quality is unverified and it is rarely used. |
| Artwork | Embedded and sidecar covers, placeholders | partial: titles drawn on the device | improve | Serve real covers and keep generated ones as fallback. |
| Playback | Range streaming, AAC transcode | has | keep | Already there. |
| Playback | Transcode cache cap, prewarm | partial | keep | Needed for long ALAC or WMA files on phones. |
| Playback | Loudness levelling (EBU R128) | missing | keep | Mixed libraries jump in volume. |
| Playback | Queue: play next, add, edit | partial | keep | Basic control. |
| Playback | Shuffle | has | keep | Already there. |
| Playback | Repeat (off, all, one) | missing | keep | Basic control. |
| Playback | Speed | has | keep | Already there. |
| Playback | Skip −15 / +30 s for spoken audio | has | keep | Already there. |
| Playback | Sleep timer (minutes, end of chapter) | missing | keep | Widely used for bedtime stories. |
| Playback | Lock screen and media keys | has (Media3) | keep | Already there. |
| Playback | Queue saved on the server, resumed on another device | missing | improve | Continue on another device, from a native app. |
| Playback | Next-song preload | partial: ExoPlayer | keep | Check gapless playback on real albums. |
| Playback | Keyboard shortcuts | n/a | cut | Web-only. The desktop app gets native media keys. |
| Your data | Favorites (song, album, story) | partial: on the device only | improve | Store on the server so they survive a new phone. Migrated. |
| Your data | Playlists (create, add, remove, delete, play all) | missing | improve | Add reorder. Migrated. |
| Your data | Spoken progress, finished, hidden | partial: on the device only | improve | Sync on the server across devices. Migrated. |
| Your data | Spoken bookmarks with label and note | missing | keep | Migrated. |
| Your data | Recents (play history) | missing | keep | Home screen "continue". Migrated. |
| Books | Upload and read TXT, EPUB, PDF in the browser | partial: TXT on the device only | improve | Books stored on the server, native EPUB reader. After the switch. |
| Books | Reader progress, bookmarks, highlights, notes | partial: on the device only | keep | Migrated from the export archive. After the switch. |
| Books | GPU narration jobs, read-along sync | missing | keep | Core of the vision ("ebooks with narration"). After the switch. |
| Books | Pronunciation overrides | missing | keep | Needed for narration of names. After the switch. |
| Books | Live narration (Kokoro on the NAS, device voices as fallback) | missing | improve | On-device text-to-speech first. After the switch. |
| Books | Voice Lab: own and AI voices for owned books | missing | improve | Generate on the person's phone or PC, not the NAS or a browser. See [Voice Lab](#voice-lab). |
| Lyrics | Karaoke lyrics from a GPU worker | missing | keep | In the vision. Rebuilt on the worker protocol (ADR 0008). After the switch. |
| Workers | Send to PC, PC jobs and runners pages | missing | improve | Workers pull jobs themselves (ADR 0008). Admins see status only. |
| Admin | Scan now, scan interval, scan status | partial: startup scan and API | keep | Needed for new music. |
| Admin | Edit metadata and covers (stored as overrides) | missing | keep | Fixes bad tags without writing to files. |
| Admin | Organizer: import proposals, quarantine, file moves | missing | cut | Writing into the library is the riskiest code. Owners organize files themselves. |
| Admin | Duplicate report (SHA-256) | missing | keep | Report only. |
| Admin | Privacy diagnostics page | partial: CI outbound test | cut | The server makes no outbound calls by design, and CI proves it. |
| Admin | AI Lab benchmark | n/a | cut | Development tool, not a product feature. |
| Learn | Learn Music lessons, practice history | missing | cut | History is kept in the export archive only. |
| Ops | Live updates over SSE | n/a | cut | Native apps refresh on demand. Scan progress already polls. |
| Ops | Health, request log, pre-migration backups | has | keep | Already there. |
| Ops | NAS install wizard and updates | missing | improve | Docker on the NAS. Signed, staged updates (ADR 0007). Needs `deploy/`. |
| Reach | Home network only | has, better: tailcat | keep | Works away from home. |

### Voice Lab
The owner wants people to hear books they own read in their own voice or
in other AI voices. Local Audio did this on a GPU PC driven from a web
page. Enzign Archive does it in the native apps, on the person's own
device. The NAS only stores and serves the results.

**Where generation runs.** Local Audio's engine spike measured the cloning
models at 5–8 GB of GPU memory and 0.25–2.4× real time on a desktop GPU.
That is out of reach for phones, so:

| Device | Does | Why |
| --- | --- | --- |
| Phone (Android, iOS) | Records the voice sample and the consent statement. Plays stock AI voices live while reading. Short previews (one paragraph) of a cloned voice where the phone can manage it. | Small text-to-speech models (about 80 M parameters, for example Kokoro) run near real time on recent phones. Cloning models don't fit. |
| PC (desktop app) | Generates whole books in a cloned or stock voice, chapter by chapter. Can be paused and resumed. Uploads finished audio and word timings to the server for that profile. | Has the GPU or CPU time. The audio then plays on every device without the PC. |
| Server (NAS) | Stores voices, consent records and generated audio, and serves them. Doesn't generate. | NAS CPUs are too slow, and generation stays on the person's devices. |

**Models and runtimes.** Engines are pinned by revision and their licenses
are checked again when adopted. Nothing GPL is linked into what we ship
(AGENTS.md non-negotiable 5).

| Candidate | Use | License (model weights) | Note |
| --- | --- | --- | --- |
| Kokoro-82M | Stock voices, live narration on phone and PC | Apache-2.0 | Many phonemizers fall back to espeak-ng (GPL-3.0). Use a non-GPL phonemizer or run espeak-ng as a separate process. |
| Qwen3-TTS 0.6B / 1.7B Base | Cloning on PC | Apache-2.0 | Best word accuracy in the spike. Slower than real time. |
| Chatterbox, Chatterbox Turbo | Cloning on PC | MIT | Faster than real time, about 7 GB GPU memory. Has a built-in watermark. |
| F5-TTS v1 | Not used | CC-BY-NC-4.0 | Non-commercial weights don't fit Apache-2.0 distribution. |
| XTTS-v2 | Not used | Coqui Public Model License | Non-commercial. |
| Runtimes | ONNX Runtime (MIT), sherpa-onnx (Apache-2.0) on phones. ONNX Runtime or PyTorch (BSD) on PC. Core ML on Apple devices. | | Models download on the device. They are not bundled in the app. |

**Storage.** A voice is a reference recording (about 10–30 s WAV), its
transcript, the engine and revision, and the consent recording. Generated
books are AAC at about 64 kbit/s, roughly 30 MB per hour of audio, with
word timings. All of it lives in the server's data folder under the
owning profile, and is counted and listed per profile so the owner can
see and delete it.

**Consent safeguards.**
- A person can clone **only their own voice**. They record it on their own
  paired device, together with a short consent statement read aloud. The
  server keeps the statement with the voice and checks that both
  recordings come from the same speaker. Without that, the voice isn't
  created.
- A cloned voice **belongs to one profile**. Admins can't create, use or
  export one for someone else.
- Sharing a voice with another profile needs the owner's explicit grant
  for each profile, and the owner can revoke it at any time. Without a
  grant, other profiles don't see the voice.
- **Deleting a voice** removes the reference recording, the consent
  recording and model state from the server and devices. The owner chooses
  whether audio already generated with it is kept or deleted.
- Voices and generated audio never leave the person's devices and server
  (ADR 0009). They are never uploaded to a cloud model.
- Custom voices imported from Local Audio stay disabled until their owner
  records the consent statement in Enzign Archive.

**When.** After the switch, following server-side ebooks and narration. It
holds no data that blocks the switch (old voices wait in the export
archive). It needs the narration pipeline, and for whole books it needs
the desktop app.

### Build plan
Only `keep` and `improve` items. Each item is one draft PR unless it says
otherwise. Size: S < 300 lines, M 300–1,000, L > 1,000 (handwritten, tests
included).

**Before the switch**

| # | PR | Size |
| --- | --- | --- |
| 1 | Member profiles: contract, admin socket commands, pairing a member's device, profile list and delete | M |
| 2 | Favorites stored on the server (track, album, book). Android moves its local favorites over. | M |
| 3 | Playlists: create, rename, delete, add, remove, reorder, play and shuffle | L |
| 4 | Progress on the server (position, rate, finished, hidden) and recents. Android syncs and adds "continue". | L |
| 5 | Spoken bookmarks, series order, author pages | M |
| 6 | Player: repeat, queue editing, sleep timer (minutes and end of chapter), queue resume on another device | M |
| 7 | Browse: track list, folder browse, shuffle by library, album, playlist or folder, sort and filter, theme setting | M |
| 8 | Covers: serve embedded and sidecar art, with generated fallback | M |
| 9 | Loudness levelling: measure during scans, apply gain in the player | M |
| 10 | Library admin: scan interval and status in the app, metadata and cover overrides, duplicate report, transcode cache cap | M |
| 11 | Importer, part 1: read-only Local Audio reader (synthetic fixture databases) and track matcher with the unmatched report | M |
| 12 | Importer, part 2: `import-local-audio` with dry run, one transaction, refusal to rerun, and the export archive (ebooks, voices, learn history) | M |
| 13 | Docker on the NAS: image, Compose (own project and data folder, port 4533), runbook in `architecture.md` | M |
| — | Cutover (owner): dry run, stop Local Audio (`stop`, never `down` or delete), import, start Enzign Archive on 4533, pair each person. The owner retires Local Audio's files by hand later. | owner |

**After the switch**

| # | PR | Size |
| --- | --- | --- |
| 14 | Worker protocol (`api/worker/`) and worker status for admins | L |
| 15 | Lyrics and karaoke with the first GPU worker | L |
| 16 | Server-side ebooks: import TXT, EPUB and PDF, native reader, progress and annotations synced, ebooks loaded from the export archive | L, two PRs |
| 17 | Narration: GPU jobs, read-along sync, pronunciation overrides, on-device live narration | L, two PRs |
| 18 | Voice Lab, part 1: voices and consent records on the server, ownership, sharing grants, deletion, import of old voices (disabled) | M |
| 19 | Voice Lab, part 2: recording and consent on phones, stock and preview voices on the device | L |
| 20 | Voice Lab, part 3: whole-book generation in the desktop app, uploading audio and timings | L |

PRs 1–4 come first because every later screen and the importer depend on
them.

## Consequences
- Nobody types a password again. Each person scans one QR instead.
- Per-person features are built for every household, not only for the
  migration. The importer only fills them.
- The cuts (guest mode, the organizer, similar songs, AI Lab, privacy
  diagnostics, keyboard shortcuts, SSE, Learn Music) remove about a third
  of Local Audio's surface. None of them holds data that has to carry over
  beyond the export archive.
- Ebooks, custom voices and learn history wait in the export archive, so
  that file must be kept until their features import it.
- Local Audio is stopped before the import, so nothing played in it is
  left behind.
- Voice Lab needs model downloads on the person's device, and the desktop
  app for whole books.
- The importer must follow Local Audio's schema as of migration 00022. A
  newer source database is refused.

## Answers from the owner (2026-12-14)
- Local Audio's data is still in `/volume1/docker/local-audio/data`.
- The library is one share with a folder per kind (music, stories, books).
  The importer derives the roots from Local Audio's own labels.
- Enzign Archive takes port 4533, and Local Audio is stopped, not run beside it.
- The owner will send the list of accounts to keep (`--people`).
