# 0008. Optional workers over one pull protocol

Status: Accepted
Date: 2026-12-10

## Context
Lyrics, narration and voice work need a GPU that a NAS lacks. Local Audio
had nine Python tools, each structured differently.

## Decision
- Workers are optional add-ons in `workers/<name>/`, all using one versioned
  HTTPS **pull** protocol defined in `api/worker/`. A worker enrolls with a
  scoped, revocable token. It heartbeats its job types, protocol version,
  model revision and capacity, then leases jobs with expiry, renewal,
  cancellation and bounded retries. Results are accepted only from the
  current lease.
- Python workers use `pyproject.toml` + uv lockfiles, with separate CPU and
  CUDA container images. Models install explicitly, never in CI.
- The core server works fully without any worker.

## Consequences
New AI features plug in without touching the core. Every worker looks the
same to agents and users.
