# Vision

## The product

**Enzign Archive is the one place for everything you listen to and read**, running
on hardware you own.

- **Your music:** browse, shuffle, playlists, favorites, gapless playback,
  offline downloads, lyrics, and karaoke with vocals removed.
- **Your stories and books:** audiobooks with chapters, bookmarks and saved
  progress; an ebook reader that can read aloud with natural voices,
  highlighting along; pronunciation fixes.
- **Anywhere:** iPhone, Android and desktop apps pair by QR code and work at
  home and away, with no account and no router setup.
- **Your household:** profiles for family and friends, each with their own
  progress, favorites and playlists.
- **Bridges:** import playlists from Spotify and Apple Music and match them
  to songs you own; play through official SDKs where allowed; send books to
  Kindle; free sources like Project Gutenberg, LibriVox and podcasts.
- **Smart extras on your own hardware:** generated lyrics, sound analysis,
  tidy-up suggestions for messy files, duplicate detection. Optional GPU
  add-ons do the heavy work.
- **Easy to keep current:** one Update button for the app, or the app and
  the server, with automatic rollback if anything goes wrong.

## Principles

1. **Yours.** Your library and history stay on your hardware
   ([ADR 0009](decisions/0009-privacy-and-bridges.md)). No ads, no tracking.
2. **Simple to run.** One install, one Update button, no command line after
   setup.
3. **Native and fast.** Each platform gets a real native app.
4. **Lean core, optional extras.** The server runs well on a modest NAS.
   Heavy AI features are add-ons.
5. **Honest bridges.** We connect to other services only in ways they allow.

## Non-goals

- A cloud service or hosted accounts run by us.
- Circumventing DRM, ripping streams, or downloading protected media.
- Social features, public sharing, or federation.
- A web app UI. The server may serve an admin page later, but the apps are native.
- Video. This is an audio and reading product.
- Replacing a full ebook-management suite. We read and narrate books; we
  don't edit them.
