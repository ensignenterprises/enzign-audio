# 0028. Read books aloud without halts

Status: Accepted (2026-12-25)
Date: 2026-12-25

Replaces the "chunks", "pronunciation" and "playback" parts of
[ADR 0021](0021-on-device-ebook-narration.md). The model, the runtime, the
bundled voices and the privacy rules stay as they are.

## Context

The owner heard two faults in read aloud: the natural voices stop in the middle
of a sentence, and the voice sounds robotic. We rendered public-domain books
with the shipped code and model, and measured the sound.

- **Halts.** Kokoro surrounds every piece it speaks with about 0.3 s of silence
  before and 0.5 s after. We cut text at 140 tokens wherever that fell, played
  that silence, and opened a new audio device for each piece. "The epoch of …
  incredulity" had 0.9 s of silence in it.
- **Printed lines.** Every line of a file was a passage of its own. In plain text
  and PDF files with printed lines, the voice stopped every six or seven words,
  and a third of those stops were inside a phrase.
- **Rhythm.** Kokoro learned from text in which small words are relaxed ("it was
  the best"). Our dictionary stressed each of them ("IT WAS the BEST"). Only 44%
  of running words had the sounds and stresses the model was trained on. Hyphens
  became dashes, so "three-and-twenty" had two pauses.
- **The system voice.** One letter outside a to z, as in "Cæsar", sent the whole
  paragraph to it. So did two late pieces in a row, and on iPhone any change of
  headphones.

## Decision

**Keep Kokoro.** The best small model with a usable license, Phonon 31M, wins
about 56% of blind comparisons against it, and its makers confirm that it drops
and doubles words in dialogue. Supertonic, NeuTTS and Piper have licenses we
can't use. The 8-bit file stays too: it is faster than the full one on some
phones and slower on others, so only measurements on our own devices could
justify a change.

**Join lines into passages.** The narrator reads a paragraph as one passage, even
when the book stores it as several lines, and drops page numbers between them.
This happens while reading. Stored books, saved places and highlights keep their
block and word numbers. System voices read the same passages.

**Plan by sentence.** A piece holds whole sentences, up to 180 tokens. A single
sentence can have 280. A longer one is divided at the punctuation nearest its
middle, and at a word only when it has none. Speech starts with the first
sentence, or its first clause when that is long.

**Set every rest ourselves.** The silence around a piece is removed, and each
pause is set from the punctuation: at most 260 ms at a comma, 350 to 450 at the
end of a sentence, 650 between paragraphs and 1000 around a heading. When the
model rests for over 150 ms between two words with nothing between them, it is
shortened to 90. Rests shrink as the reading speed grows. Without the halts Heart
would read 199 words a minute, against about 155 in audiobooks, so 1x asks the
model for 0.9 of its own speed: about 185 words for Heart and 173 for Michael.

**Say words the way the voices learned them.** The dictionary build applies our
own rules for everyday American speech, and `tools/kokoro-english.tsv` lists the
relaxed small words, abbreviations and words with two sounds. All three apps read
that file. The public-domain LibriSpeech lexicon adds 134,000 names and older
words. Misaki's dictionaries stay out, because nobody has said where they come
from. We compared against them to find the rules and copied nothing.

**Play one stream, prepared ahead.** One audio output stays open for the whole
reading. The voice prepares up to 60 s ahead, in bursts. A device that needs
more than 0.3 s for a second of speech first gets up to 6 s ahead, because a
wait after the first sentence sounds like a halt. The voice hands over to a
system voice only when the listener has waited more than 8 s in total and a
quarter as long as the voice has spoken, when the model fails, when the phone is
critically hot, or for another language. A passage in a language that no
installed voice reads stays with the natural voice if it uses Latin letters.
Otherwise reading stops there and says why. On iPhone, work with the screen off
stays under 60% of one processor core once 15 s are ready, because iOS ends apps
that use more than 80% for a minute.

## Consequences

| | Before | After |
| --- | ---: | ---: |
| Longest silence between two words without punctuation | 930 ms and a device restart | 155 ms |
| Pieces cut inside a phrase, in two books of printed lines | 32% and 38% | 0 and 1 of about 1,000 |
| Running words with the sounds the model learned, American | 44% | 93% |
| The same for British voices | 33% | 90% |
| Highlight against the sound (median) | 50 ms late | 5 ms early |
| Words that speech recognition got wrong, Heart | 2.3% | 1.2% |
| The same for Michael | 4.3% | 2.4% |

- The rules exist in Kotlin and in Swift. Both must pass
  `tests/fixtures/kokoro-pronunciation.tsv`, and on 10,000 lines of real books
  they gave identical results.
- The dictionary file grows from 2.7 to 5.6 MB, and covers all but 0.15% of the
  words in eleven novels. The apps now search the file
  itself instead of loading it into a map, which needs less memory than before.
- Preparing a minute ahead spends some battery on speech that nobody hears when
  the reader stops early. A stop, a seek or a new speed ends the synthesis that is
  running, so nobody waits for speech they won't hear.
- A paragraph takes its line breaks from guesses about line length, so a poem or
  an unusual list can run together.
- These are measurements of sound, not of taste. The owner's ear on a real phone
  decides whether the voice still sounds robotic. If it does, the next step is to
  try Phonon 31M as a second voice.
