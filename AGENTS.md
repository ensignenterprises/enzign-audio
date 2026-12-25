# Working on Enzign Archive

An open-source, self-hosted home for music, audiobooks, ebooks with narration,
and lyrics. A Go **server** runs on the user's NAS or spare computer. **Native
apps** (iPhone, Android, desktop) pair with it by QR code. This file is for
every contributor, human or AI. If a request conflicts with it, stop and ask.

Read when relevant: [vision](docs/vision.md) (scope and non-goals),
[architecture](docs/architecture.md) (how it works today),
[roadmap](docs/roadmap.md) (what's next), [decisions](docs/decisions/) (ADRs).

## Non-negotiables

Changing one needs an accepted ADR first.

1. **Privacy.** Library data (files, titles, listening history, transcripts)
   never leaves the user's devices and server, except through the features in
   [ADR 0009](docs/decisions/0009-privacy-and-bridges.md). No telemetry,
   analytics or remote logging.
2. **No DRM circumvention.** Bridges use official APIs and SDKs only.
3. **Contract first.** `api/` defines the HTTP API. Server stubs and app
   clients are generated from it; never hand-write a type or URL it describes.
   Changes are additive within `/api/v1`.
4. **Native apps.** SwiftUI on Apple; Kotlin/Compose on Android and desktop. No
   web views for app UI, except sandboxed EPUB rendering.
5. **License.** Apache-2.0 with compatible dependencies only; never link GPL
   code into anything we ship. Credit new Kotlin and Swift dependencies in
   `NOTICE`, which the apps show.
6. **Updates are safe.** Server updates are signed, staged, health-checked and
   rolled back on failure. No migration without a tested rollback path.

## Where things go

- A new top-level directory needs an ADR. Nothing new goes in the repo root.
- `docs/` holds the vision, architecture, roadmap and ADRs, nothing else.
  `architecture.md` describes what exists now. Plans go in `roadmap.md` or an
  ADR. When the maintainer says they tested or decided something, or reports a
  bug that proves it, update that roadmap line in the same session. Accepted ADRs are never rewritten; supersede them.
- No research dumps, screenshots or logs in the repo. Test output goes to
  `out/` (gitignored).
- Nothing tied to one machine, NAS, IP address or person.
- `shared/kotlin` is compiled by both the Android and desktop Gradle projects.

## Server rules

- Each feature lives in `server/internal/<feature>/`: `service.go` (logic),
  `store.go` (SQL), `http.go` (handlers), plus tests.
- Features never import each other. `internal/app` connects them through small
  interfaces the consumer defines. Add a new feature to `internal/app`'s `api`
  struct and to `server/.go-arch-lint.yml`, which CI enforces.
- SQL lives only in `store.go` files and `internal/platform/db`. Never edit a
  merged migration; add a new numbered one.
- Services return typed errors, mapped to RFC 9457 problems at the HTTP
  boundary. Never log titles, paths or other library content at info or above.
- Don't edit `*.gen.go`. Change the contract, then run `mise run gen` and commit
  the result.

## App rules

- A user-facing feature lands on Android, desktop and iOS in the same batch:
  once in shared Compose, once in SwiftUI. A gap is allowed only when the
  roadmap names it.
- Exactly one component owns audible playback at a time. Keep queue, engine,
  progress and platform controls in separate modules.

## Size and shape

About 400 handwritten lines per file; `mise run size` lists files over it. Split
by responsibility.

## Testing

- Use synthetic media and data only. Tests never touch real libraries, the
  internet or anyone's server.
- Network tests use a local relay, never Tailscale's public relays.
- Every bug fix adds a test that fails without it.

## Working loop

Work ships in batches: one theme, one branch from `main`, one PR.

```sh
mise install          # pinned toolchains
mise run check:quick  # what changed since origin/main; use while working
mise run server:test-pkg ./internal/library/ -run TestScan
mise run android:unit --tests '*PairingRepositoryTest'
mise run desktop:unit --tests '*QueueTest'
mise run server:dev   # run the server locally
```

1. Build the whole batch with quick tests, then get one review of the full diff.
2. Push once and let CI run every platform. Run `mise run check` (everything CI
   can run locally) only when CI is unavailable.
3. If a job fails, rerun that job's task locally, fix it, and push again.
4. After CI is green, run `mise run android:device-tests` once if the batch
   touches app UI, pairing or playback.
5. Hunting a flake: at most 20 repeats, and dump threads at the first stall.

Scratch files go to `~/.cache/etmp`. mise already points `TMPDIR`, `GOTMPDIR`
and Java there because a small `/tmp` broke builds; don't override it.

## Definition of done

CI's `gate` check is green, a PR that makes a doc wrong fixes it, and the PR
says what changed, how it was verified, and whether it affects the API, the
database or the privacy promise. Squash-merge; never push to `main`. Never
commit secrets, real media or personal data.
