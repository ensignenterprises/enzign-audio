# 0004. OpenAPI 3.1 contract, generated code

Status: Accepted
Date: 2026-12-10

## Context
Local Audio's hand-written web client drifted from the server (for example,
a Go field missing from its TypeScript type). We will have one Go server and
Swift and Kotlin clients. Native media players need plain HTTP Range requests.

## Decision
- `api/public/openapi.yaml` (OpenAPI 3.1) is the source of truth for the app
  API, under `/api/v1`. Worker endpoints get their own contract in `api/worker/`.
- Generate the Go server interface with oapi-codegen (strict server, std
  `net/http`), Swift with Apple's swift-openapi-generator, and Kotlin with
  OpenAPI Generator (JVM, OkHttp). Pin every generator: Go tools as `tool`
  directives in `server/go.mod`, other generators in `mise.toml`.
- Swift and Kotlin generation becomes required in CI when the first app lands
  (roadmap M3). Until then, the contract has only the Go consumer.
- Generated code is committed, and CI fails when regenerating changes it.
- Within v1, changes are additive only; CI runs a breaking-change check
  against the last release once one exists.
- Media endpoints are ordinary GET/HEAD routes supporting Range, If-Range and
  ETag, with 200/206/416 responses, described in the contract.
- Use a portable schema subset (Kotlin's 3.1 support is beta): every schema
  construct must generate and compile in all three languages before use.

## Consequences
Server and apps can't silently disagree. Contract edits regenerate three
codebases, so contract changes are reviewed carefully. Connect/protobuf was
rejected: media would still need plain HTTP endpoints.
