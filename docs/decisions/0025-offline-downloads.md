# 0025. Offline downloads are files each app keeps for itself

Status: Proposed
Date: 2026-12-24

## Context
People want a server's albums, stories and playlists on a plane or in a car
without signal. The apps already have an on-device library
([0020](0020-one-engine-and-shared-apps.md)), and a cache of recent answers may
drop anything when it needs room. A download is a promise: it stays until the
person removes it, and it belongs to one profile on one server.

## Decision
- **Own files, own index.** Each app keeps a folder for each saved server with
  an index, the audio, and the server's answers for the details and covers of
  what was chosen. It is separate from any cache and never evicted.
- **Answered underneath the app.** The connection to a server looks in that
  folder first for audio, and for details and covers when the server can't be
  reached. The pages, the queue and the players work as they do online. iOS
  plays the audio file itself.
- **Not the on-device library.** Importing downloads there would lose the
  server's IDs, and with them progress, favorites and playlists.
- **What is saved is what plays.** A download asks for the same format as that
  device's player, so formats it can't decode arrive converted. A cleaned voice
  is not downloaded.
- **One file at a time, resumed by ETag,** while the app runs or plays. Phones
  wait for Wi-Fi unless the person allows mobile data.
- **The server stays in charge.** Contents follow the server at each start.
  Removing a server from the app, or losing access to it, deletes its downloads.

## Consequences
Listening positions already save on the device and upload later, so offline
listening needs nothing new. Large downloads need the app open or playing.
Background transfer would need a foreground service on Android, and on iOS a
background session that can't use the tunnel's in-app bridge. A file edited on
the server keeps its downloaded version until the download is removed. Someone
whose access was revoked keeps downloaded files until their app next reaches
the server.
