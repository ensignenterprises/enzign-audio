# 0014. Choose library folders from the apps

Status: Proposed
Date: 2026-12-13

## Context
Library roots come only from the repeatable `-library kind=PATH` flag or the
`ENZIGN_AUDIO_LIBRARY` variable, read at start-up. That suits a NAS container
or a service file. It does not suit an owner who installed the server with
an installer and has never edited a command line. They need to pick their
music and audiobook folders from the phone they already paired. The phone
cannot see the server's disks, so picking a folder means listing folder
names on the server over the API. That reveals part of the server's
filesystem and changes what is indexed, so it needs clear limits. Headless
installs must keep working exactly as they do now.

## Decision
- **Two sources of roots, one table.** `library_roots.source` is `config`
  for roots from the flag or variable, and `owner` for roots added from an
  app. At start-up the server makes every configured root a `config` row
  and deletes `config` rows that are no longer configured, as before. It
  keeps `owner` rows. Existing rows become `config` in the migration.
- **Start-up settings win.** A configured path that matches an app-added
  root takes over that row; with the same kind it keeps its catalog, and
  with a different kind the old row is replaced. An app-added root inside or
  around a configured root, compared as written and with links resolved, is
  dropped, so no files are indexed twice. Apps list `config` roots as
  managed and cannot remove them. The flag and variable behave as before.
- **Admins only.** Listing, adding and removing roots and browsing folders
  require `caller.IsAdmin()`: the local admin socket or a device paired to
  an admin profile. Members and the unauthenticated TCP listener get 403.
  The check reads the caller's role on each request, so it keeps holding
  when households gain member profiles.
- **The folder browser stays inside starting places.** The starting places
  are the server user's home folder, the system's drive and mount folders
  that exist (`/mnt`, `/media`, `/run/media/USER`, `/srv` and the container
  media mount `/library` on Linux, `/Volumes` on macOS, drive letters on
  Windows), and the folder holding each start-up root, so container and
  NAS installs can add folders beside their configured ones. A start-up
  root directly under the filesystem root offers only itself. A request is
  cleaned, must be lexically inside a place, then has symbolic links
  resolved and must still be inside a place. No folder below the place may
  be hidden (a name starting with a dot, such as `~/.ssh`). Anything else,
  including a missing path or a file, gets the same 404. The browser returns only the
  names of visible subfolders, never files or contents, at most 1,000 per
  folder. Links to folders are listed only when their target stays inside a
  place. Unreadable folders get 403.
- **Adding a root** follows the same path rules, requires a readable folder,
  stores the resolved path and rejects a folder equal to, inside or
  containing another root (409). Each scan, and each folder listing,
  checks again that no folder on the stored path has become a symbolic
  link, so a link swapped in later cannot move it outside the starting
  places. It starts a scan, or queues one after the
  running scan. Removing an app-added root deletes its catalog entries in
  one transaction; a running scan skips writes to a removed root.
- **Setup needed.** `GET /library/roots` reports `setupNeeded` when no root
  exists, so an admin's app can offer first-run setup.

## Consequences
An owner can set up and change folders from the phone without touching the
server, and headless installs are unchanged. A paired admin device can now
list folder names under the starting places and choose what the server
reads; a stolen admin phone should be revoked as before. Paths and folder
names go only to admin devices and never leave the household (ADR 0009).
Media mounted elsewhere, with no start-up root beside it, still needs the
flag or variable; a setting to add starting places can come later.
