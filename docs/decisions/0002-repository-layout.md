# 0002. One monorepo with a fixed layout

Status: Accepted
Date: 2026-12-10

## Context
The server, API contract, three native apps and optional workers change
together: a contract change touches every consumer. Local Audio's root
collected research files, mockups, launchers and machine-specific scripts.

## Decision
One repository with these top-level entries: `api/`, `server/`, `apps/`,
`shared/`, `transport/`, `workers/`, `deploy/`, `docs/`, `tests/`, `tools/`,
`.github/`, plus the root files present in the first commit. Directories are
created when their first real code lands. Adding a top-level entry needs an
ADR. `mise` is the single task runner and toolchain pin; CI calls the same
`mise` tasks. CI computes changed paths and runs only affected jobs, and an
always-run `gate` job is the single required check.

## Consequences
Contract changes are atomic across server and apps. Path-filtered CI keeps
Swift-only changes from waiting on Go jobs and the reverse. Contributors
need `mise`; it installs everything else.
