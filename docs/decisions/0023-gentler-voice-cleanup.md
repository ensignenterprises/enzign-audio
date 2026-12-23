# 0023. Clean voices without cutting into words

Status: Accepted (2026-12-22)
Date: 2026-12-22

## Context

The first listen to family recordings from the 1970s and 1980s with
[ADR 0022](0022-voice-cleanup.md) went well: noise like heavy rain became light
rain. But parts of the voice were sometimes cut off.

We measured it on five readers of public-domain speech with four kinds of
synthetic damage. Two imitate portable cassette recorders: a cheap microphone
in a room, a level control that turns the hiss up in pauses, tape hiss and hum.
The others are dense crackle and a worn tape. "Cut" is the share of the voice
that stood out in the noisy recording and was turned down by more than 6 dB.

| | Cut | Cut near word edges | Noise in pauses | eSTOI | Words misheard |
| --- | ---: | ---: | ---: | ---: | ---: |
| DPDFNet-2, limit 16 dB (ADR 0022) | 9.0% | 14.2% | -16 dB | 0.637 | 21.0% |
| DPDFNet-4, limit 16 dB | 8.0% | 12.8% | -16 dB | 0.644 | 19.7% |
| DPDFNet-4, half strength, limit 30 dB | 3.7% | 7.3% | -26 dB | 0.662 | 21.2% |
| DPDFNet-8, half strength, limit 30 dB | 3.3% | 6.8% | -26 dB | 0.669 | 20.3% |

"Half strength" halves the model's reduction in dB for every frequency and
moment. The model is sure about noise by itself, and removes so much of it that
half is still plenty. It is unsure at the starts and ends of words, where half
as much makes the difference. A little more hiss stays under the words. Words
misheard is the average of two Whisper models, and differences of a point or
two are within chance.

Through the whole chain, old against new on 15 of the recordings, the noise in
pauses went from 22 to 33 dB below the voice and eSTOI from 0.612 to 0.632. The
smaller Whisper model misheard 28.4% of the words both times, and the larger
one 21.2% instead of 18.0%. That may be the price of the extra hiss under the
words. A listener who noticed missing sounds matters more here.

The warble step was too easily convinced. It took the voice near a hum tone for
waver and changed the speed of 5 of 25 steady recordings by 0.2 to 0.6%.

The volume step also bent the wave of the loudest syllables, in up to 1.5% of
the speech.

## Decision

- Turn noise down at half the model's strength in dB, by at most 30 dB.
- Use DPDFNet-4. It took 1.3 times as long as DPDFNet-2 in our program.
- Clean up to three sections at a time instead of two, on at most half of the
  processor.
- Lower the volume around loud peaks, starting about 200 ms ahead, instead of
  bending the wave.
- Correct warble only when it is 20 times as strong as noise could make it
  look, instead of 4 times. That left all 25 steady recordings alone. On the
  same recordings with an added waver of 0.54%, 0.37% was left, against 0.32%
  before.
- Repair clicks with `adeclick` at threshold 2 instead of 3. On dense crackle
  that raised the signal-to-noise ratio from 4.1 to 4.6 dB.

Everything else in ADR 0022 stays.

## Consequences

- `voiceclean.Version` is 2, so recordings are cleaned again the next time they
  are played. The old sections go when the store needs the room.
- `voice-denoise` takes one more argument, so the program and the server have
  to come from the same release. The image contains both.
- Synthetic damage is not a family tape. The next listen decides.

## Alternatives considered

- **Learning the background noise from the pauses** and removing just that. On
  its own it cut 22% of the voice, because hiss and soft speech overlap. As a
  step ahead of the model it changed the scores by less than 0.01.
- **Holding back only where the model is unsure**, and using its full strength
  elsewhere. It cut 5 to 8% of the voice, and Whisper misheard more words.
- **Finding out when someone speaks** and cleaning harder in the pauses. The
  model's own output already does that, so it gained nothing at equal cutting.
- **Playing the recording backwards through the model as well**, since word
  endings are beginnings then. It cut far more on cassette recordings, and
  taking the gentler of the two directions gained little for twice the work.
- **Restoring the treble that old microphones lost.** It did not raise the
  scores, and above the hiss there was little left to restore.
- **DPDFNet-8.** Slightly better, but it took 1.6 times as long as DPDFNet-4.
