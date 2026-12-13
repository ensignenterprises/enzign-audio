# 0010. Apache-2.0 and permanent identifiers

Status: Accepted
Date: 2026-12-10

## Context
The project is published by ENZIGN ENTERPRISES LLC as open source, with apps
in the App Store and Google Play. Some identifiers can never change after
the first store release.

## Decision
- License: Apache-2.0. Copyright notices name ENZIGN ENTERPRISES LLC.
  Contributions are accepted under the same license (inbound = outbound).
- Product name: Enzign Archive (renamed from Enzign Audio on 2026-12-13,
  because it covers books as well as audio). Repository:
  `ensignenterprises/enzign-audio`. The rename changed only the name people
  see; the repository, module, package, application ID and environment
  variable identifiers below keep `audio`.
- Go module root: `github.com/ensignenterprises/enzign-audio/server`.
- App identifiers, following the company domain `ensignenterprises.com`:
  iOS bundle ID and Android application ID `com.ensignenterprises.audio`.
  Do not change these after the first store upload.
- Environment variables use the `ENZIGN_AUDIO_` prefix.

## Consequences
Store-safe licensing with a patent grant. Others may build closed forks;
that was accepted as the cost of broad adoption.
