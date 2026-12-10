# 0003. Go modular monolith with SQLite

Status: Accepted
Date: 2026-12-10

## Context
The server must run on modest NAS hardware (x86-64 and ARM64), on Windows,
and on old laptops, with one process and no external database. Local Audio
proved Go + SQLite works but put every route in one 6,500-line package
whose handlers ran SQL directly.

## Decision
- One Go binary, organised as vertical feature packages under
  `server/internal/<feature>/`, each owning service, store and HTTP
  handlers. Shared infrastructure goes in `server/internal/platform/`.
- Features don't import each other; `internal/app` wires them through
  consumer-defined interfaces. go-arch-lint enforces this in CI.
- SQLite through `modernc.org/sqlite` (pure Go: trivial cross-compiling),
  WAL mode, foreign keys on. Goose migrations embedded in the binary, one
  ordered sequence, append-only. The database is snapshotted before migrating.
- Config precedence: defaults, then config file, then `ENZIGN_AUDIO_*`
  environment variables, then flags. Logging with `log/slog`. Errors are
  returned as RFC 9457 problem responses.
- Long-running work runs as bounded, cancellable in-process jobs, persisted
  in SQLite when they must survive restarts.

## Consequences
Features can be read, tested and deleted in isolation. Cross-compiling needs
no C toolchain. modernc is slower than cgo SQLite for heavy writes; revisit
only with measurements.
