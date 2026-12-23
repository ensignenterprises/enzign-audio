# 0022. Clean up old speech recordings on the server

Status: Accepted (2026-12-22); cleaning steps 1, 2, 4 and 5 superseded by [ADR 0023](0023-gentler-voice-cleanup.md)
Date: 2026-12-22

## Context

Families keep recordings of relatives telling stories, often copied from old
tapes. Hiss, hum, crackle and uneven tape speed make them hard to follow. The
listener should be able to press one button in the player, wait a moment and go
on listening, without preparing files and without any change to the original.

The server already runs FFmpeg as a separate process to convert audio, and all
three players read WAV files by byte range. Kokoro narration
([ADR 0021](0021-on-device-ebook-narration.md)) put ONNX Runtime in the apps,
not on the server.

**Noise.** We compared open models that run on a CPU, may be redistributed
with an Apache-2.0 product and only turn sound down. The test was 65 seconds of
public-domain speech from one reader with synthetic tape damage: muffled
highs, hiss, hum, crackle, 1.2% speed waver and uneven volume.

| | eSTOI (clarity, higher is better) | PESQ |
| --- | ---: | ---: |
| Damaged | 0.48 | 1.04 |
| DeepFilterNet3 | 0.59 | 1.40 |
| DPDFNet-2, 16 kHz | 0.65 | 1.52 |
| DPDFNet-4, 16 kHz | 0.65 | 1.52 |
| Everything decided below, through the server | 0.62 | 1.28 |

On a worse version of the damage, the finished chain raised eSTOI from 0.31 to
0.43, and two Whisper models misheard 6 to 7 points fewer words. On the milder
version they misheard about as many as before. One reader is a small sample,
and synthetic damage is not a family tape. Treat the numbers as a reason to
prefer one model over another, not as a promise.

DeepFilterNet's last release was in August 2023.
[DPDFNet](https://github.com/ceva-ip/DPDFNet) (2026, Apache-2.0) builds on
DeepFilterNet2. A
[separate comparison](https://arxiv.org/abs/2611.13243) also rated its 48 kHz
version above RNNoise and the authors' own models on most measures. DPDFNet-4 and DPDFNet-8
cost about 1.5 and 2.5 times as much processor time as DPDFNet-2 here for
little gain.

**Crackle.** FFmpeg's `adeclick` raised the signal-to-noise ratio of speech
with synthetic clicks from 17.7 to 20.0 dB, where hiss alone allowed 23.0.

**Warble.** We found no maintained open tool that corrects tape speed for
plain speech. Slow waver and a voice's own melody look alike, so a guess can
bend a voice that was fine.

## Decision

- Add **Clean up voice** to the player for stories. The server does the work,
  so all apps get the same result. The original file is only read.
- Clean in ten-second sections, starting where the listener is, then continue
  through the rest in the background. Present the result as one WAV file of
  known length whose sections are made when they are first read. Seeking works
  at once in every player.
- For each recording, in this order:
  1. FFmpeg mixes to mono and repairs clicks at the original sample rate.
  2. Correct slow tape waver, only when a steady tone on the tape, such as
     mains hum, proves it. Waver moves a tone's phase but not its strength,
     while noise moves both, so the server can tell them apart. Otherwise the
     speed is left alone.
  3. Remove rumble below 80 Hz.
  4. Turn noise down with DPDFNet-2 at 16 kHz, by at most 16 dB. More sounds
     cleaner but starts to take faint words with it.
  5. Even out the volume, leaving pauses quiet.
- Run the model in `voice-denoise`, a small C program on ONNX Runtime that the
  server starts like FFmpeg. The server binary stays free of cgo. The Docker
  image builds the program, installs Alpine's ONNX Runtime package and includes
  the model, all pinned. Nothing is downloaded at run time.
- A server without the program or model works as before, does not report the
  `voice-cleanup` capability, and plays the original for `voice=clean`. Apps
  hide the button.
- Keep cleaned audio under the data directory, 4 GiB by default (about 37
  hours), and drop what was played longest ago first.
- Remember the choice for each story on the device, next to its saved queues.

This is not a worker under [ADR 0008](0008-optional-workers.md). It needs no
GPU, has to answer within seconds, and would otherwise need the whole worker
protocol first.

## Consequences

- The server image grows by about 110 MB (35 MB compressed), mostly ONNX
  Runtime and the 10 MB model.
- Cleaned speech has no sound above 8 kHz. Old recordings hold little there,
  but a good modern recording loses some brightness.
- A slow processor may not keep up. Two sections are cleaned at a time where
  there are at least four cores.
- Warble without a steady tone, and fast flutter, stay. Words buried in noise
  can't be brought back.
- Changing the steps means raising `voiceclean.Version`, which cleans
  recordings again the next time they are played.
- Another model with the same streaming layout only needs a new file.

## Alternatives considered

- **DeepFilterNet.** Lower scores here, no release since 2023, and its arm64
  Linux program does not run on Alpine.
- **RNNoise and FFmpeg's `afftdn`.** Much cheaper. RNNoise scored lowest on
  most measures in the comparison above. `afftdn` lowered eSTOI in our test.
- **Generative restoration** (VoiceFixer, Resemble Enhance and similar). They
  can invent sounds and change words, which is wrong for family history.
- **Cleaning on the device.** It costs battery and has to be built three
  times, and the result can't be shared between devices.
- **Cleaning the whole file first.** Simpler, but a long story would mean a
  long wait.
