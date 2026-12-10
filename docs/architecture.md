# Architecture

This file describes **what exists now**. Plans live in [roadmap.md](roadmap.md),
and the reasons in [decisions/](decisions/).

## Today (foundation only)

- `api/public/openapi.yaml` defines `/api/v1/system/health` and
  `/api/v1/system/info`. The info endpoint reports the server name, version,
  supported API versions and capability flags, which apps use to check
  compatibility ([ADR 0007](decisions/0007-updates-and-releases.md)).
- `server/` is one Go binary, `enzign-audio`:
  - `cmd/enzign-audio` loads config, builds the app and serves HTTP with
    graceful shutdown.
  - `internal/platform/config` provides typed config: defaults, then
    `ENZIGN_AUDIO_*` environment variables, then flags.
  - `internal/platform/buildinfo` holds the version, stamped at build time.
  - `internal/platform/probe` reads local audio metadata with FFprobe. It
    returns duration, codec and stream details, chapters, cover presence, and
    raw and normalized tags. It limits each invocation to 15 seconds by
    default and permits only the local file protocol. Configure the executable
    with `ENZIGN_AUDIO_FFPROBE` or `-ffprobe` (default `ffprobe`).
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
