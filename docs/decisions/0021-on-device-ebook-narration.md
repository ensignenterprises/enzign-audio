# 0021. On-device ebook narration with Kokoro

Status: Accepted (2026-12-18)
Date: 2026-12-17

## Context

The ebook reader already reads aloud, highlights the current word, saves a
word index and responds to media controls after the reader closes. Local Audio
used Kokoro-82M on a CPU with word timing from the model. Enzign Archive should
offer that quality on iPhone and iPad, Android, and Windows and Linux desktop,
including for people who use the local shelf without a paired server.
[Reader architecture](../architecture.md#playback) ·
[Local Audio narration](https://github.com/Rainbowcastle25/local-audio/blob/1d82f3e6e76206f1863dff478f4ba717dc9d7405/docs/live-narration.md)

## Decision

### Model and runtime

Use Kokoro-82M v1.0 from `onnx-community/Kokoro-82M-v1.0-ONNX`, pinned to
`1939ad2a8e416c0acfeecc08a694d14ef25f2231`. Qualify `model_quantized.onnx` (q8)
as the first release candidate and use `model.onnx` (FP32) as the quality and
compatibility reference. Test FP32 for release if q8 fails quality or operator
coverage, subject to the owner's package size decision. Sizes below are the
published files in decimal MB, before packaging or adding durations.
[Pinned model card](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/blob/1939ad2a8e416c0acfeecc08a694d14ef25f2231/README.md) ·
[ONNX files](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/tree/1939ad2a8e416c0acfeecc08a694d14ef25f2231/onnx)

| Export | Size | Role |
| --- | ---: | --- |
| `model.onnx` (FP32) | 325.5 MB | Reference for audio, timings and CPU portability |
| `model_fp16.onnx` | 163.2 MB | Test CPU operator support, speed and audio quality on each target |
| `model_quantized.onnx` (q8) | 92.4 MB | First candidate. It uses quantized convolutions, matrix multiplies and ONNX Runtime-specific operators |
| `model_q8f16.onnx` | 86.0 MB | Smaller mixed-precision option with both FP16 and quantized-operator compatibility to prove |
| `model_q4.onnx` / `model_q4f16.onnx` | 305.2 / 154.6 MB | Uses 4-bit matrix multiplies. At these sizes, qualify q8 first |

The downloaded q8 and FP32 files matched the published SHA-256 values
`fbae9257e1e05ffc727e951ef9b9c98418e6d79f1c9b6b13bd59f5c9028a1478` and
`8fbea51ea711f2af382e88c833d9e288c6dc82ce5e98421ea61c058ce21a34cb`, respectively.

Quantization changes numeric results. Listen for changes in cadence, sibilants,
pitch and artifacts on the same text and voices, and compare duration output
and word alignment. The export card offers listening samples. Measure compute
and working memory on the actual packages. A published Core ML conversion
reports that reducing the precision of the phase accumulation and audio tail
can hurt sound quality. [ONNX Runtime quantization guide](https://onnxruntime.ai/docs/performance/model-optimizations/quantization.html) ·
[Mixed-precision Core ML conversion](https://github.com/laishere/kokoro-coreml#design-notes)

The upstream and conversion cards list Apache-2.0. The stock voices are
embedding tensors published with the model under the repository-wide model
license, with no separate terms listed for these voice files. Preserve the
Apache license, upstream credits and the training-audio attributions listed
by the publisher, plus ONNX Runtime's MIT license and third-party notices.
[Original model card and attributions](https://huggingface.co/hexgrad/Kokoro-82M#creative-commons-attribution) ·
[Original voice inventory](https://huggingface.co/hexgrad/Kokoro-82M/blob/main/VOICES.md) ·
[ONNX voice files](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/tree/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices) ·
[ONNX Runtime license](https://github.com/microsoft/onnxruntime/blob/v1.32.0/LICENSE) ·
[ONNX Runtime notices](https://github.com/microsoft/onnxruntime/blob/v1.32.0/ThirdPartyNotices.txt)

Use the ONNX Runtime CPU execution provider as the common baseline. The same
patched graph, tokenizer and voice vectors can serve all three clients when
their native builds support the graph's operators. FP32 uses ONNX opset 20.
The q8 graph additionally requires kernels such as `DynamicQuantizeLSTM`
from the `com.microsoft` domain. Test actual platform builds before trimming
operators or enabling a different provider. The sizes here are stock runtime
artifacts for budgeting, measured independently of app packaging.

| Platform | Native integration | Runtime size reference |
| --- | --- | --- |
| iOS | Build a CPU `onnxruntime.xcframework` from the pinned Microsoft source and expose the C API or the upstream Objective-C wrapper to Swift with a local Swift package. Keep iOS 17 support. | Budget 10–25 MB compressed for a device slice pending a signed build. The range uses the native libraries below as a proxy. The official docs list `onnxruntime-objc` via CocoaPods, but the old Microsoft SwiftPM repository was unavailable during research. [Apple build guide](https://onnxruntime.ai/docs/build/ios.html) · [Framework build script](https://github.com/microsoft/onnxruntime/blob/v1.32.0/tools/ci_build/github/apple/build_apple_framework.py) · [Objective-C API](https://onnxruntime.ai/docs/get-started/with-obj-c.html) |
| Android | Use the `onnxruntime-android` Java API from Kotlin. Package the runtime for each supported ABI and test a 16 KB page-size build. | The v1.32.0 AAR is 59.3 MB for four ABIs. Its arm64 runtime and JNI libraries are 13.8 MB compressed in the AAR and 36.4 MB extracted. Measure the actual Play split. [Android AAR](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/) · [Android page-size guidance](https://developer.android.com/guide/practices/page-sizes) |
| Windows and Linux | Use the JVM `onnxruntime` Java API from Compose Desktop. Package the JNI libraries for the target OS so each installer carries one OS's binaries. | The v1.32.0 multi-platform JAR is 55.7 MB. Its x64 Linux entries are 12.8 MB compressed and 34.9 MB extracted. Windows x64 entries are 7.1 MB compressed and 20.7 MB extracted. [JVM JAR](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.32.0/) |

**Performance evidence.** Real-time factor (RTF) is compute time divided by
generated audio time. Values below 1 can keep up on average. The phones below
have no verified CPU benchmark for the proposed build. App-level time to
first audio also includes pronunciation and playback setup.

| Device | Evidence and planning assumption |
| --- | --- |
| Recent iPhone | A custom Core ML conversion averages about 0.059 RTF on iPhone 16 Pro. The MLX port reports about 0.30 RTF warm on iPhone 13 Pro. These show that faster-than-real-time playback is plausible on Apple silicon with other runtimes. The first device check must establish the CPU baseline and screen-locked behavior. [Core ML measurements](https://github.com/laishere/kokoro-coreml#ios) · [MLX measurements](https://github.com/mlalma/kokoro-ios) |
| Mid-range Android | Start with a planning estimate around 1.0 RTF for a Pixel 9a-class device. Another team's Android ONNX RFC gives this estimate and leaves hardware verification open. A physical Galaxy S24 Ultra test reported 1.25 s to first PCM for q8 CPU and 0.29 mean generator RTF for a specialized QNN pipeline. That flagship result uses a different stack, including an eSpeak frontend, and cannot predict mid-range CPU throughput. [Pixel 9a estimate](https://github.com/elizaOS/eliza/issues/7666) · [S24 Ultra measurements](https://github.com/cedgeremek/kokoro-offline-tts-android#measured-on-a-real-s24-ultra) |
| Laptop CPU | On a power-limited Linux Core i7-11800H (17% Intel P-state limit, turbo off), inference with two ORT v1.32.0 CPU threads took 1.23–1.26 RTF for q8 and 1.63–1.66 for FP32 and FP16. This used Heart at 1×, three synthetic sentences with 27–113 input tokens, and medians from a warm session. A four-thread probe on two of the sentences gave 0.79 for q8 and 0.97–0.98 for FP32 with worker spinning enabled. Local Audio measured 0.22–0.25 RTF for FP32 and 0.26 for int8 on four 2.1 GHz Xeon cores with its export. Expect real-time synthesis on a normally powered and cooled laptop, then check the margin and sustained behavior in packaged builds. [Local Audio measurements](https://github.com/Rainbowcastle25/local-audio/blob/1d82f3e6e76206f1863dff478f4ba717dc9d7405/docs/live-narration.md#measurements-this-container-4-xeon-cores--21-ghz-no-gpu) |

Ship binaries built with `onnxruntime_USE_TELEMETRY=OFF` and Windows telemetry
disabled. Reuse a prebuilt library only when its build configuration can be
verified. Disable telemetry through the runtime API as well. Test with
network access blocked after the book is on the device, and check that the
runtime attempts no connections. Keep text, phonemes, generated audio and
timing diagnostics out of release logs. [ADR 0009](0009-privacy-and-bridges.md) ·
[ORT build flags](https://github.com/microsoft/onnxruntime/blob/v1.32.0/tools/ci_build/build.py) ·
[ORT C API](https://github.com/microsoft/onnxruntime/blob/v1.32.0/include/onnxruntime/core/session/onnxruntime_c_api.h) ·
[ORT Java telemetry API](https://github.com/microsoft/onnxruntime/blob/v1.32.0/java/src/main/java/ai/onnxruntime/OrtEnvironment.java)

### English pronunciation

Compile a pinned CMUdict revision into a compact local lookup and map ARPAbet
to Kokoro's American-English Misaki symbol set. CMUdict's 3.6 MB text dictionary
has permissive redistribution terms. Keep its notice. Map stressed vowels to
`ˈ` or `ˌ` before the vowel, handle unstressed `AH0` as schwa, and use Kokoro's
single symbols for diphthongs and affricates (`EY` → `A`, `CH` → `ʧ`). Test the
whole phone inventory against the pinned vocabulary. Misaki's repo and dataset
card say Apache-2.0. Its maintainer describes the gold files as derived from
unnamed local IPA datasets and the silver files as transformed eSpeak NG
output. The two later redistribution questions have no maintainer answer as
of this proposal. Leave gold and silver out of the package until their input
sources and redistribution terms are documented. [CMUdict license](https://github.com/cmusphinx/cmudict/blob/master/LICENSE) ·
[CMUdict phone inventory](https://github.com/cmusphinx/cmudict/blob/master/cmudict.phones) ·
[Misaki phones](https://github.com/hexgrad/misaki/blob/main/EN_PHONES.md) ·
[Misaki license](https://github.com/hexgrad/misaki/blob/main/LICENSE) ·
[Misaki dataset card](https://huggingface.co/datasets/hexgrad/misaki) ·
[Maintainer's provenance explanation](https://github.com/hexgrad/misaki/issues/51#issuecomment-2660526214) ·
[Open provenance question](https://github.com/hexgrad/misaki/issues/113)

Use one pronunciation specification and fixture set, implemented in shared
Kotlin for Android and desktop and in Swift for iOS. Normalize apostrophes,
quotes and Unicode on a copy that retains the source ranges. Expand common
titles, dotted initials, cardinal and ordinal numbers, decimals and currency.
Use a small contextual table for common heteronyms and function words, then
CMUdict alternatives in stable order. Handle inflections and compounds through
known stems. Use context-sensitive letter-to-sound rules for unknown names,
with deterministic stress and letter-name spelling as the last resort when
the rules have no usable output. Keep sentence punctuation and spaces that
the model accepts for prosody. Route passages outside supported English to
an available local system voice. The Apache-2.0 Kotlin port provides an example
of letter and vowel rules in Kokoro's alphabet. Use its rule code selectively
with attribution if useful. [Kotlin port license](https://github.com/alexsobolev/kokoro-tts-kotlin/blob/main/LICENSE) ·
[Letter rules](https://github.com/alexsobolev/kokoro-tts-kotlin/blob/main/infra/src/main/kotlin/net/alexsobolev/tts/infra/g2p/LetterPhonemeRules.kt) ·
[Port dependencies and design](https://github.com/alexsobolev/kokoro-tts-kotlin#g2p-grapheme-to-phoneme)

### Word timing and playback

The pinned FP32, FP16 and q8 ONNX graphs declare `waveform` as their only
output. In all three, `/encoder/Gather_output_0` feeds the alignment
`CumSum`. Local Audio exposed that same tensor from the `kokoro-onnx` export
as `duration`. Add a release preparation task under `tools/` that checks the
input SHA-256, asserts the graph and the `CumSum` input, adds a named INT64
`duration` output through an identity, runs the ONNX checker and records the
patched graph's checksum. Pin the patch tool version and the voice pack and
vocabulary hashes. The task can work offline from supplied inputs. Ordinary
tests use local synthetic assets. The ONNX community graph takes `input_ids`
where Local Audio's export takes `tokens`. Its `style` and `speed` inputs are
FP32. Use the matching `.bin` pack's length-indexed 256-float row, with the
index bounded to 509 as in `kokoro-js`. The graph checker is Apache-2.0 and
runs at build time. The Linux smoke test on synthetic text produced one
duration per input token and 600 samples per predicted frame. Adding the
output left the waveform identical to the corresponding published graph on
the sampled inputs. [Local Audio graph patch](https://github.com/Rainbowcastle25/local-audio/blob/1d82f3e6e76206f1863dff478f4ba717dc9d7405/tools/speechd/speechd/engine.py) ·
[ONNX checker license](https://github.com/onnx/onnx/blob/v1.23.2/LICENSE) ·
[Kokoro ONNX token and style layout](https://github.com/hexgrad/kokoro/blob/main/kokoro.js/src/kokoro.js) ·
[Upstream timestamp implementation](https://github.com/hexgrad/kokoro/blob/main/kokoro/pipeline.py)

Assign each vocalized token to the existing chapter, block and word index
before changing the text. Keep the mapping through expansions. For example,
`Dr.` retains one displayed index when spoken as “doctor,” and the two
displayed numbers in `$12.50` retain their respective indices through “twelve
dollars” and “fifty cents.” Punctuation and separators can consume model
frames without creating a displayed word. Wrap the input with token `0` at
both ends. The duration vector includes both boundary tokens. Prefix-sum the
frames at 600 PCM samples per frame (25 ms at 24 kHz). Bound timestamps
to the actual PCM length and keep them monotonic after the lead correction.
Local Audio subtracted three frames and measured median absolute start
differences of 15–20 ms against an independent aligner. Verify the same
correction before adopting it for each release graph. Reject mismatched
lengths, invalid durations or empty audio before queuing. Keep silent words
without an artificial playback event. [Local Audio alignment measurements](https://github.com/Rainbowcastle25/local-audio/blob/1d82f3e6e76206f1863dff478f4ba717dc9d7405/docs/live-narration.md#measurements-this-container-4-xeon-cores--21-ghz-no-gpu)

Keep PCM and word boundaries together and emit highlights and bookmarks from
the native playback head, accounting for output buffering and sample-rate
conversion. In shared Kotlin, the Kokoro `Narrator` adapter emits the existing
UTF-16 character offsets through `speak` so `ReaderNarration` keeps its
document positions. On iOS, give `ReaderNarrator` a PCM-backed speech engine
alongside its existing `AVSpeechSynthesizer` engine, with boundaries routed
through the same position and media-control callbacks. Use the measured
boundaries for Kokoro, bypassing the legacy estimated-timing loop. Pause,
resume, seek, rate changes, book or profile switches, and interruptions
invalidate queued audio and callbacks from the prior request. Keep the same
progress schema and audibility arbitration with the library player.
[Kotlin narrator interface](../../shared/kotlin/src/main/kotlin/com/ensignenterprises/audio/reader/Narrator.kt) ·
[Kotlin narration session](../../shared/kotlin/src/main/kotlin/com/ensignenterprises/audio/reader/ReaderNarration.kt) ·
[Swift narration session](../../apps/ios/App/Reader/ReaderNarrator.swift)

Synthesize sentence-sized chunks off the UI thread. Use a short opening
clause on play or seek when a natural break permits it. Very short inputs can
hurt prosody, so merge short fragments where it helps and split long passages
at clause or word boundaries before 500 phoneme tokens. Never truncate a
sentence to fit. Keep one active synthesis and one ready chunk ahead of
the playback head, capped by audio seconds and memory. Use the model's speed
input and measure at the reader's allowed rates, including fast speeds that
shrink the prefetch window. Reuse the Android media playback foreground
service, the iOS spoken-audio session and desktop media controls. Prefetch
stops on pause, sleep timer or loss of ownership. Drop the model on memory
pressure and keep only a small in-memory PCM buffer. For an unsupported
device, failed session, severe thermal pressure or repeated underruns, stop
Kokoro and continue from the last audible word using an available offline
system voice. Surface the change once for that session. If none is installed,
pause at the saved word and show that an offline voice is needed. On Linux, an installed Flite voice can serve as an offline fallback.
[Voice length guidance](https://huggingface.co/hexgrad/Kokoro-82M/blob/main/VOICES.md) ·
[Apple background playback category](https://developer.apple.com/documentation/avfaudio/avaudiosession/category-swift.struct/playback) ·
[Android foreground media service](https://developer.android.com/media/media3/session/background-playback)

### Delivery and scope

Bundle one verified graph, the vocabulary, pronunciation data and all 28
Kokoro v1.0 English voices (20 US and eight UK) in each signed app distribution.
The voice packs total 14.62 MB. The British voices use the English (UK) MFA
dictionary v3.1.0 under CC BY 4.0. Select variants by the published weights,
map MFA's phones to Kokoro's British inventory, and project CMUdict's stress
onto the result. Words outside the British dictionary use the shared
CMUdict and native-rule fallback. The Misaki British gold and silver
lexicons have the same unresolved provenance as the American ones.
[English (UK) MFA dictionary and license](https://github.com/MontrealCorpusTools/mfa-models/tree/153c48994616c26baf491817f117f11f380e0c9d/dictionary/english/uk_mfa/v3.1.0)

Offer the bundled voices alongside system
choices and remember the selection on the device. Keep the model and voice
data in read-only package storage. Android maps the uncompressed model from
the installed package. Synthesized book audio stays in memory.
[Voice inventory](https://huggingface.co/hexgrad/Kokoro-82M/blob/main/VOICES.md) ·
[Per-voice file sizes](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/tree/1939ad2a8e416c0acfeecc08a694d14ef25f2231/voices)

Bundling makes narration available on first use with the book on the device,
even on an unpaired install with no internet. FP32 adds about 344 MB of
uncompressed assets with the lexicon and voices, before the runtime.
q8 adds about 111 MB. Measure compressed downloads, installed size, and
update and installation headroom on each platform. Apple's iOS upload cap is
4 GB uncompressed overall, with a separate 500 MB limit for the total
`__TEXT` sections in a Mach-O binary for the app's deployment target. Google Play
lists a 500 MB compressed base module limit for app bundles and a cellular
install prompt above 200 MB. Its legacy APK publishing cap is 100 MB. Check
actual Play per-device splits and the thinned iOS archive before rollout.
[Apple build size limits](https://developer.apple.com/help/app-store-connect/reference/app-uploads/maximum-build-file-sizes/) ·
[Google Play size limits](https://support.google.com/googleplay/android-developer/answer/9859372?hl=en)

Keep the first batch to live narration of English ebooks on all three native
apps. Leave voice mixing, dialogue voices, editable pronunciations, rendered
chapters and stored timings for later. Start the batch with the build-time
graph patch and one hardware probe per platform. Then land the shared
pronunciation rules, streaming adapters, voice picker and fallback behavior
on all three apps together. Update the architecture and roadmap when the
batch ships. Bundled delivery and device inference keep model work in the apps
and leave existing reader progress on its current API. The
[ADR 0008 worker protocol](0008-optional-workers.md) remains available for
separate offline generation features.

## Consequences

- **Android runtime coverage.** Android builds ONNX Runtime for arm64-v8a
  and x86_64. ARMv7 keeps the existing app and transport support and uses
  offline system voices for narration. The app offers Kokoro only when it
  can load the native runtime in the current process.

- **Measure the full session on hardware.** Keep at least 25% headroom
  at normal playback speed (p95 RTF ≤ 0.75 on supported devices), and use an
  initial warm first-audio target of 1.5 s. Record cold start separately.
  Measure p50 and p95 startup and synthesis, underruns, peak memory, battery
  and thermal behavior during a 30-minute read with the screen locked on an
  iPhone 16-class phone, Pixel 9a-class Android phone and x64 laptop (Windows
  and Linux). Also check a device at each mobile support floor. Treat the
  targets as release criteria for enabling natural voices. If CPU performance
  cannot meet them, qualify a faster execution path or use a local system
  voice on that class of hardware. Mention any platform gap in the roadmap.
- **Keep repeatable tests small.** Use shared synthetic text and golden tests
  for normalization, phones, stresses, source indices and pronunciation
  fallback. Use a tiny generated ONNX graph in CI that returns deterministic
  float PCM and INT64 durations with the same input and output names. Test
  frame math, silent words, position updates, punctuation, playback ownership
  and cancellation under seek, rate changes and simulated interruptions.
  Exercise the full graph on release builds separately to compare audio with
  the unmodified export, verify frame counts at several rates and check word
  starts against independently annotated synthetic utterances. Run the
  existing app tests and device/playtest passes once for the full batch.
- **Acceptance.** The owner approved bundled delivery and all 28 English
  voices on 2026-12-18, including the larger install.

## Alternatives considered

- **Core ML or MLX on iOS.** Profile the ONNX Runtime Core ML provider if
  needed. Its supported-op partitions and dynamic shapes determine how much
  of this graph runs on accelerators. Direct Core ML with a separate
  conversion is the next option if CPU is too slow. A seven-stage Apache-2.0
  prototype reports an 80 MB model set and roughly 0.059 RTF on an iPhone 16
  Pro. It benchmarks precomputed phonemes and specialized compute placement.
  `KokoroSwift` (MIT, MLX-based) reports about 0.30 RTF warm on an iPhone 13
  Pro and exposes token timing. The current `KokoroSwift` and `MisakiSwift`
  packages require iOS 18 and include MLX dependencies. The `kokoro-ios`
  manifest comments out eSpeak, while `MisakiSwift` carries the Misaki gold
  and silver data. Direct Core ML ships a second model format, with separate
  output-parity and screen-locked playback tests. [ORT Core ML provider](https://onnxruntime.ai/docs/execution-providers/CoreML-ExecutionProvider.html) ·
  [Core ML benchmark](https://github.com/laishere/kokoro-coreml#ios) ·
  [Core ML license](https://github.com/laishere/kokoro-coreml/blob/main/LICENSE) ·
  [KokoroSwift numbers](https://github.com/mlalma/kokoro-ios) ·
  [KokoroSwift license](https://github.com/mlalma/kokoro-ios/blob/main/LICENSE) ·
  [KokoroSwift manifest](https://github.com/mlalma/kokoro-ios/blob/main/Package.swift) ·
  [MisakiSwift manifest](https://github.com/mlalma/MisakiSwift/blob/main/Package.swift) ·
  [MisakiSwift data](https://github.com/mlalma/MisakiSwift/tree/main/Sources/MisakiSwift/Resources) ·
  [MisakiSwift license](https://github.com/mlalma/MisakiSwift/blob/main/LICENSE) ·
  [MLX Swift license](https://github.com/ml-explore/mlx-swift/blob/main/LICENSE)
- **Reuse a full phonemizer.** Misaki's eSpeak fallback and the Python
  `phonemizer` bring GPL-3.0 code. The Apache-2.0 `kokoro-js` wrapper invokes
  eSpeak NG through `phonemizer.js`. MIT-licensed `piper-phonemize` links
  eSpeak NG, as does the Piper path in packaged Sherpa-ONNX Kokoro builds.
  Sherpa also has a prephonemized/lexicon input path, but using that API
  does not establish that the binaries omit eSpeak. Direct ONNX Runtime and
  native G2P avoid those dependencies. [eSpeak license](https://github.com/espeak-ng/espeak-ng/blob/master/COPYING) ·
  [Python phonemizer license](https://github.com/bootphon/phonemizer/blob/master/LICENSE) ·
  [Misaki fallback](https://github.com/hexgrad/misaki#english-usage) ·
  [Kokoro JS package](https://github.com/hexgrad/kokoro/blob/main/kokoro.js/package.json) ·
  [Kokoro JS phonemizer](https://github.com/hexgrad/kokoro/blob/main/kokoro.js/src/phonemize.js) ·
  [Phonemizer.js backend](https://github.com/xenova/phonemizer.js) ·
  [Piper license](https://github.com/rhasspy/piper-phonemize/blob/master/LICENSE.md) ·
  [Piper linkage](https://github.com/rhasspy/piper-phonemize/blob/master/CMakeLists.txt) ·
  [Sherpa license](https://github.com/k2-fsa/sherpa-onnx/blob/master/LICENSE) ·
  [Sherpa's Piper dependency](https://github.com/k2-fsa/sherpa-onnx/blob/v1.12.30/cmake/piper-phonemize.cmake) ·
  [Sherpa Kokoro input paths](https://github.com/k2-fsa/sherpa-onnx/blob/master/sherpa-onnx/csrc/offline-tts-kokoro-impl.h)
- **Use a neural G2P for rare words.** DeepPhonemizer code is MIT, but the
  README links pretrained checkpoints without separate checkpoint terms there.
  OpenPhonemizer code and checkpoint metadata say BSD-3-Clause-Clear. It
  learned to approximate eSpeak output with a published CC BY-SA 4.0 training
  dataset. The project is unmaintained and has optional GPL components in a
  separate repository. Either candidate would need a pinned checkpoint with
  reviewed redistribution and training data terms, native export,
  Kokoro phone mapping and quality tests. Native rules and spelling give a
  simpler fallback for the first batch, at the cost of occasional wrong
  guesses on unfamiliar names. [DeepPhonemizer license](https://github.com/as-ideas/DeepPhonemizer/blob/main/LICENSE) ·
  [DeepPhonemizer checkpoints](https://github.com/as-ideas/DeepPhonemizer#pretrained-models) ·
  [OpenPhonemizer project](https://github.com/NeuralVox/OpenPhonemizer) ·
  [OpenPhonemizer license](https://github.com/NeuralVox/OpenPhonemizer/blob/main/LICENSE) ·
  [OpenPhonemizer weights](https://huggingface.co/openphonemizer/ckpt) ·
  [OpenPhonemizer training data](https://huggingface.co/datasets/mrfakename/ipa-phonemes-word-pairs)
- **Fetch the model from a paired server.** Reuse the authenticated pairing
  route with a generated API and verify the app's pinned hash before storing
  the pack. This reduces the app download but adds roughly one pack's worth
  of bytes to the server image before compression, about 331 MB for FP32 or
  98 MB for q8, plus one copy on each device that fetches it. It would require
  pairing and reaching the server before first use, then work offline from
  that copy. The server serves static files and performs no inference.
- **Offer a separate download.** Store-managed asset delivery or an optional
  model pack can keep the initial install smaller. Either makes first use
  depend on obtaining the pack and introduces a second availability state.
  Any app-initiated third-party download would require an approved privacy
  decision, be off by default, and explain the destination and download size
  before opt-in. Bundling keeps updates on the existing signed app release
  path and works for desktop and sideloaded mobile builds. [ADR 0009](0009-privacy-and-bridges.md) ·
  [Play Asset Delivery](https://developer.android.com/guide/playcore/asset-delivery)
