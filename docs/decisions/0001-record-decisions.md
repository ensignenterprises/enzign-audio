# 0001. Record decisions as ADRs

Status: Accepted
Date: 2026-12-10

## Context
Enzign Archive replaces Local Audio, a private app that grew by bolting
features on. Its docs mixed old plans with current behaviour, and agents
acted on stale plans. Most work here will be done by AI coding agents,
which follow whatever text they find.

## Decision
Significant decisions are recorded as numbered ADRs in `docs/decisions/`.
Plans live only in `docs/roadmap.md`. `docs/architecture.md` describes only
what exists. Accepted ADRs are immutable, and new ADRs supersede old ones.

## Consequences
Agents get one place for "why" and one for "what next". Changing a settled
decision costs a short document, which is the point.
