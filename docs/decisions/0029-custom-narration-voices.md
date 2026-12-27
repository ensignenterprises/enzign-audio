# 0029. Custom narration voices made on the device

Status: Proposed
Date: 2026-12-26

Replaces the consent safeguards in [ADR 0013](0013-migrate-from-local-audio.md#voice-lab)
for voices that are made and used on one device. Those safeguards still apply to
voices kept on the server or shared between people, which we haven't built.

## Context

ADR 0013 planned cloned voices as a server feature: a voice is stored on the
server, can be shared, and needs a spoken consent statement from the same
speaker. A small encoder can now turn 5 to 30 seconds of speech into a voice for
the Kokoro model already in the apps, without a server. Two rules stand in the
way:

- ADR 0013 allows only your own voice, recorded in the app. People also want to
  hear a book in the voice of someone in their family, from a recording they have.
- AGENTS.md allows only Apache-2.0 and compatible dependencies. The speaker
  encoder is CC BY-SA 3.0, which allows commercial use but asks for credit and
  for the same license on adapted versions of it.

## Decision

**A voice stays on the device that made it.** The recording is dropped after the
voice is made. The name and voice profile are saved in private storage, left out
of backups, and never sent to a server. There is no sharing or export.

**People may record or import.** Before saving, the person ticks "This is my
voice, or I have this person's permission." Every new recording asks again. We
can't check the answer, so the app says it plainly and keeps voices on the device.

**Voices belong to the device, not to a profile,** like the books in the reader
(ADR 0019). Anyone using the app on a shared tablet can choose or delete them.

**We bundle the encoder under its own license.** `voice.onnx` ships as a separate
data file with its credits and license, and our adapted version of it stays under
CC BY-SA 3.0. The exception covers this file only. Our code stays Apache-2.0.

## Consequences

- Anyone who reuses our adapted encoder must follow CC BY-SA 3.0. NOTICE and the
  licenses screen say so.
- Each app grows by about 43 MB.
- The privacy policy and store listings must mention the microphone.
- A voice has to be made again on each device.
- Sharing voices, or keeping them on the server, needs ADR 0013's safeguards or a
  new decision.
