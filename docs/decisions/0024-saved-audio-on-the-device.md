# 0024. Keep played audio and library lists on the device

Status: Accepted (2026-12-23)
Date: 2026-12-23

## Context

The apps downloaded a track again every time it played: on repeat, in a shuffle
of the same favorites, and after skipping back. A lossless song is about 25 MB,
and a ten-hour M4B needs 6 MB of index before its first sound. Away from home
that costs mobile data and a wait each time.

Lists had the same problem. The songs page downloaded the whole catalog on every
visit, page by page, and the first screen stayed empty until the server
answered.

The owner asked for less data without lower quality. Playing the same bytes
again from the device is the only saving that costs no quality at all.

Media3 has a cache of its own. It knows nothing about ETags, so a retagged file
could be put together from two versions, and libmpv and AVPlayer would still
need another one.

## Decision

- Each app saves the audio that plays, as it arrives, in pieces of 512 KiB per
  track. It downloads only the pieces it doesn't have. Nothing is downloaded
  only to be saved.
- One reader opens tracks: `TrackReader` for Android and desktop, `MediaLoader`
  on iOS. It is the only place that opens a track at an offset.
- Pieces belong to one version of the file, named by its ETag. Before saved
  audio plays, the app asks the server whether that version is current, unless
  it asked in the last ten minutes. If the server can't be reached, saved audio
  plays anyway. Each player item stays with one version. Its requests carry
  `If-Range`. When the file changed, its pieces are deleted and the player opens
  it again.
- Saved audio is private to the app and to one saved server, in the system's
  cache folder on phones and in the app's data folder on desktop. The limit is
  2 GiB for each server. The tracks played longest ago go first, and nothing is
  saved with less than 1 GiB free. The system may delete files at any time.
  Removing the server from the app deletes its folder.
- The library inside the app and downloads ([ADR 0025](0025-offline-downloads.md))
  are not saved twice. Live conversions, which have
  no length or ETag, are not saved.

- Lists of albums, artists, books and songs carry an ETag made from their
  content, and `Cache-Control: private, no-cache`. The apps keep them, with
  covers, in up to 64 MiB for each server. A page shows the list from the last
  visit at once and asks the server whether it changed. After a change made in
  the app itself, the old list is not shown.
- Search results, listening positions, favorites, and everything about
  profiles, devices and server folders are not kept.

This is not offline listening. A listener can't choose what stays, and nothing
promises that a track is whole. That is what downloads are for.

## Consequences

- Repeats and favorites need almost no data, and a book's index is downloaded
  once. Skipping back is instant.
- Up to 2 GiB of the device is used for each server. Clearing the app's cache
  in the system settings frees it.
- Songs that haven't changed cost one small request when they start, instead
  of a download.
- Opening the app shows the library before the server answers, also without a
  connection. For a moment that can be the library of the last visit.
- An app on a server from before this change works as it did.
- Kotlin and Swift each have an implementation, with the same tests.
