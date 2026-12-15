# Working on Enzign Archive

This file is for every contributor, human or AI agent. Read it before you
change anything. If a request conflicts with it, stop and ask; don't quietly
work around it.

## What we are building

Enzign Archive is an open-source, self-hosted home for everything you listen to
and read: music, audiobooks and stories, ebooks with narration, lyrics and
karaoke. The **server** runs on the user's NAS, home server or spare laptop.
**Native apps** (iPhone, Android, desktop) pair with it by QR code and work at
home and away. Where a streaming service allows it, we **bridge** to it
(imports, and playback through its official SDK).

Read [docs/vision.md](docs/vision.md) for scope and non-goals,
[docs/architecture.md](docs/architecture.md) for how the system works today,
and [docs/roadmap.md](docs/roadmap.md) for what's next.

## Non-negotiables

These need an accepted decision record (ADR) to change. See [docs/decisions](docs/decisions/).

1. **Privacy.** Library data (files, titles, listening history, transcripts)
   never leaves the user's devices and server, except through the features
   listed in [ADR 0009](docs/decisions/0009-privacy-and-bridges.md). Each is
   either off until the user turns it on, or explained at setup with an
   off switch. No telemetry, no analytics, no remote logging.
2. **No DRM circumvention, ever.** Bridges use official APIs and SDKs only.
3. **Contract first.** The HTTP API is defined in `api/`, and server stubs and
   app clients are generated from it. Never hand-write a request or response
   type that the contract describes.
4. **Native apps.** Swift/SwiftUI on Apple platforms; Kotlin/Compose on
   Android and desktop. No web views for app UI (sandboxed EPUB rendering is
   the one exception).
5. **License.** Apache-2.0. Add only dependencies with compatible licenses;
   GPL code may not be linked into anything we ship. Anything else needs an ADR.
6. **Updates are safe.** Server updates are signed, staged, health-checked and
   rolled back automatically on failure. Never ship a migration without a
   tested rollback path (snapshot restore).

## Where things go

| Path | Contents |
| --- | --- |
| `api/public/` | OpenAPI 3.1 contract for apps. `api/worker/` comes with the first worker. |
| `server/` | Go server. `cmd/` holds binaries; `internal/<feature>/` holds features. |
| `apps/android` | Native Android app. |
| `apps/ios` | Native iPhone and iPad app (SwiftUI). |
| `apps/desktop` | Compose Desktop app for Windows and Linux. |
| `shared/kotlin` | Kotlin code shared by Android and desktop. |
| `transport/` | The tailcat bridge embedded in the apps (Go; Android via gomobile). |
| `workers/<name>` | Optional add-ons, such as GPU lyrics and narration (not created yet). |
| `deploy/` | Install files: the server image and Compose project. |
| `docs/` | Vision, architecture, roadmap, decision records. Nothing else. |
| `tests/` | Cross-component tests and shared synthetic fixtures. |
| `tools/` | Small scripts that `mise` tasks call. No machine-specific scripts. |

Rules:

- **Create a directory only when real code goes into it.** No empty
  scaffolding, no placeholder READMEs.
- **A new top-level directory needs an ADR.**
- **Nothing goes in the repo root** except the files already there.
- **No research dumps, screenshots, mockups or logs in the repo.** Put
  research in the PR description or an ADR's context section. Test output goes
  to `out/` (gitignored).
- **No scripts for a specific machine,** NAS, IP address or person. Everything
  must work for any user from the documented install paths.

## Server rules (Go)

- **Feature packages.** Each feature lives in `server/internal/<feature>/` and
  owns everything about it: `service.go` (logic), `store.go` (SQL),
  `http.go` (handlers that implement the generated interface), plus tests.
- **Dependency direction:** features may import `internal/platform/...` and
  `internal/apigen`. A feature must not import another feature; `internal/app`
  wires cross-feature needs through small interfaces the consumer defines.
  `server/.go-arch-lint.yml` enforces this in CI; a new feature adds itself there.
- **SQL lives only in `store.go` files** and `internal/platform/db`.
  Migrations are append-only and numbered; never edit a merged migration.
- **Errors:** return typed errors from services; map them to RFC 9457 problem
  responses at the HTTP boundary. Log with `log/slog`; never log library
  content such as titles or paths at info level or above.
- **No global state** besides build info. Pass dependencies explicitly.
- **Don't edit generated files** (`*.gen.go`). Change the contract, then run `mise run gen`.

## App rules

- **One feature per folder.** Each folder holds its screens, view-model or
  state, and tests. No flat folders full of unrelated files.
- **Separate playback into queue, engine, progress and platform-control
  modules.** Exactly one component owns audible playback at a time.
- **Generated API clients only.** App code never builds URLs by hand except
  the media URLs the contract hands out.

## Size and shape

- **About 400 handwritten lines per file is the limit.** Past that, split by
  responsibility. `mise run size` reports oversized files; generated files are exempt.
- **One concept per file.** Name files after what they hold, not "utils",
  "helpers" or "misc".
- **Delete dead code.** Don't comment it out.

## Adding a feature, end to end

Do the steps that apply. Skip parts that don't exist yet: no storage step
for a feature without data, and no app step until that app exists in `apps/`.

1. If it changes scope, architecture or a non-negotiable, write an ADR first
   and get it accepted.
2. **Contract:** edit `api/public/openapi.yaml`, then run `mise run gen`.
   Changes are additive within `/api/v1`.
3. **Server:** create the feature package with a service and handlers. Embed
   its handlers in `internal/app`'s `api` struct, and add the feature to
   `server/.go-arch-lint.yml`. If it stores data, add a migration and a `store.go`.
4. **Tests:** service unit tests and an HTTP test through the generated
   router; store tests against a temp SQLite database if it stores data.
   Use synthetic fixtures only.
5. **Apps (once they exist):** regenerate clients, then build the UI in the
   feature's folder on each existing platform, or add a roadmap item for
   platforms you didn't cover.
6. **Docs:** update `docs/architecture.md` if runtime behaviour changed. Tick
   off or edit the item in `docs/roadmap.md`. Delete any doc your change makes
   stale.

## Docs rules

- `docs/architecture.md` describes **what exists now**, never plans.
- Plans go in `docs/roadmap.md` (one checklist) or an ADR. No other plan files.
- ADRs are immutable once accepted. To change a decision, write a new ADR
  that supersedes the old one, and update the old one's status line.
- A PR that makes a doc wrong must fix or delete that doc in the same PR.

## Testing

- **Tests use only generated synthetic media and data.** They never touch real
  libraries, the internet or anyone's server.
- **Every bug fix adds a test** that fails without the fix.
- **Network tests use a local relay**, never Tailscale's public relays.

## Working loop

The full suite takes 10 minutes or more locally and CI takes longer. Run it
once per task, not after every edit.

1. **While you work, run only what you touched.** `mise run check:quick` tests
   the Go packages, Gradle projects and Swift package that changed since
   `origin/main` (no `-race`, no lint, no release builds). For a narrower
   loop, run one package or one test class directly:
   - `mise run server:test-pkg ./internal/library/ -run TestScan`
   - `mise run android:unit --tests '*PairingRepositoryTest'`
   - `mise run desktop:unit --tests '*QueueTest'`
2. **At the end, run `mise run check` once.** If it fails, fix the failure and
   rerun only the failing task (such as `mise run server:test`), then run
   `mise run check` once more before you push.
3. **Push once and check CI once.** Open the PR as a draft: drafts run only the
   fast CI jobs. Mark it ready for review when the work is done; that runs the
   full matrix. Then wait for the result with one watcher (`gh pr checks
   --watch`, or your tool's PR watcher), not a polling loop. If a job fails,
   read its log, fix, and push again.
4. **Device and emulator tests run once, at the end,** and only when the change
   touches Android or iOS UI, pairing or playback (`mise run
   android:device-tests`). Never run them after each edit.
5. **Don't loop tests to prove stability** unless the task is a flake hunt.
   Then use `-count=20` (Go) or 20 Gradle reruns at most, and stop at the
   first failure: dump threads at the stall instead of rerunning.
6. **Scratch files go to `~/.cache/etmp`,** not `/tmp`: mise sets `TMPDIR`,
   `GOTMPDIR` and Java's temp dir for every task, so a small or quota-limited
   `/tmp` no longer breaks builds. Don't set them yourself.

## Commands

All commands go through [mise](https://mise.jdx.dev). It installs the pinned
toolchains.

```sh
mise install          # pinned toolchains
mise run check:quick  # fast tests for what changed; use while working
mise run check        # everything CI runs for the parts you can build locally; once, at the end
mise run gen          # regenerate code from api/ contracts
mise run server:dev   # run the server locally
mise run size         # report files over the size limit
```

## Definition of done

- `mise run check` passes, and CI's `gate` check is green.
- Generated code is regenerated and committed (CI fails on drift).
- Tests cover the change. Docs and roadmap are updated.
- The PR description says what changed, how it was verified, and whether it
  changes the API, the database or the privacy promise.

## Git

- **Branch from `main`.** Open a PR; never push to `main`. Squash-merge with a
  descriptive title.
- **One topic per PR.** Batch only small related fixes.
- **Never commit secrets, credentials, real media or personal data.**
