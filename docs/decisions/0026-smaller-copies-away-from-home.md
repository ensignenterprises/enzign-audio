# 0026. Smaller copies of lossless music away from home

Status: Accepted (2026-12-24)
Date: 2026-12-24

## Context

A four-minute lossless song is about 25 MB. Away from home it travels over
mobile data and often through a relay, where it costs money, battery and
patience. As 256 kbit/s AAC it is under 8 MB. That rate is generally taken to
sound the same as the original to nearly every listener. We did not run a
listening test of our own.

The server could already convert, but only live. A live conversion has no
length and can't be searched, and iOS has to receive all of it before it plays.
On a NAS that is a wait of many seconds before each song.

The owner asked for less data without losing quality, and approved this as the
default away from home, with a switch for the original.

## Decision

- Away from home, the apps add `quality=high` to requests for tracks. **Save
  data away from home** turns that off, on each device. It is on by default.
  At home nothing changes: everyone hears the original.
- The server answers with a finished copy if it has one, and otherwise with
  the original. Asking never delays a song.
- The apps name the next two tracks of the queue when a song starts, and the
  server makes copies of them in the background, one at a time. The first song
  of a queue is therefore usually the original.
- Downloads are always the original.
- A copy is an ordinary MP4 with its index first: 256 kbit/s AAC-LC, stereo, at
  up to 48 kHz. It has a length, an ETag and byte ranges like an original.
- Only lossless tracks above 400 kbit/s get copies. MP3, AAC and other lossy
  files are always sent as they are, because converting them again would lower
  their quality.
- A song never changes between the original and the copy while it plays, also
  when someone leaves or comes home. The request says which one it goes on in.
- Copies stay in `high-quality/` in the data directory, named by hashes, up to
  2 GiB. The ones played longest ago go first.
- Live conversions of ALAC and WMA for Android use 256 kbit/s for lossless
  tracks and 192 for others, up from 128.

## Consequences

- Most songs of a queue need about a third of the data away from home.
- The server encodes in the background while someone listens away from home,
  with one thread at a time.
- Joining a queue, skipping quickly or a slow server means more originals, not
  waiting.
- An older server ignores the parameter and sends originals.
