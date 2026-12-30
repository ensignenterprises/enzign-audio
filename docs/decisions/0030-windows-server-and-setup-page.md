# 0030. A Windows server that people set up in a page

Status: Proposed
Date: 2026-12-29

## Context
The server installs only through Docker, a settings file and commands in a
terminal. The owner wants people who have never edited a settings file to be
able to run it, starting with a Windows PC, which most of them have. The app is
free, so paid code signing is out for now.

The apps already manage folders, people, devices and updates once an admin's
phone is paired. Missing are the first start, the first pairing, the settings
that only start-up flags can change (shared ebook folder, uploads, away-from-home
access) and backups. ADR 0012 turned down a pairing page on the HTTPS listener,
because that listener can be open to the network and a page there could not tell
who opened it. The vision allows an admin page, but no web app.

## Decision
- **A setup page, not a web app.** It sets up and looks after the server: name,
  folders, first pairing, people, settings, backup and update. It never plays or
  browses the library. It is plain HTML, CSS and JavaScript inside the server
  binary, loads nothing from the internet and uses the API in `api/`.
- **Only from the same PC.** The page has its own listener on `127.0.0.1`, apart
  from the one the apps use. Being on the PC is not enough to get in: another
  user, a program or a website could also call that address. The Start menu entry
  asks the server for a single-use code over the admin socket and opens the
  browser with it in the address fragment. The page trades it for a session key,
  removes it from the address and sends the key in a header with every API call.
- **No cookies.** Browsers send a cookie for `127.0.0.1` to every port there, so
  another local program could collect it. The page keeps its key in
  `sessionStorage`, which belongs to this port and this tab. Keys end with the
  server. The page itself holds no data and opens without a key. Every request
  needs the exact `Host`, which stops DNS rebinding. An `Origin`, when the browser
  sends one, must match, and requests that change something need it.
- **Three steps at first:** a name, folders, and the QR code for the first phone.
  Windows' own Music folder is suggested, never added unasked. The last step has
  the away-from-home switch, ADR 0006's sentence about relays and the choice of an
  own relay. It also says that the server looks for updates, with a switch to
  turn that off (ADR 0009).
- **The first phone** pairs as it does today. A phone paired for home use is let in
  when it uses the code, which works once and for five minutes and is shown only on
  this PC. A phone paired for use away from home waits until the person at the PC
  approves it. The page then shows which phone joined and can remove it.
- **Settings move into the database.** A start-up flag or variable still wins, and
  the page shows that setting as managed, as ADR 0014 does for folders. Docker
  installs keep working as they are.
- **It runs as the person, not as a service.** It starts when they sign in, shows a
  tray icon and can read the folders they can read, without a second account. It
  stops when they sign out. It can keep the PC awake, which people choose.
- **One download with everything it needs.** FFmpeg comes as separate LGPL
  programs with their sources, as ADR 0016 does for libmpv. The app's data lives
  outside the install folder, and CI installs, upgrades and removes the package to
  check that it stays.
- **Signed for free.** The Microsoft Store signs packages, installs updates and lets
  a package declare its firewall rule. The same server is also a download that
  Windows doesn't trust yet. Its checksums are signed with Cosign, as for the
  desktop app, and its installer asks once for permission to add the rule. The
  rule allows private networks only.
- **An update can't strand anyone,** whoever installed it. A small launcher starts
  the server and keeps the last version that worked. It first tries a new one on a
  copy of the database, without a network, with ADR 0027's checks. Only then does
  it back up the database and switch. If anything fails, the old version goes on
  and the page says so. In the download version, the launcher also fetches the
  update and checks its Cosign signature first.

## Before the first public version
- Proof that a Store package may keep and start its previous version. If it may
  not, the download ships first and the Store waits.
- The two open Windows items in roadmap M1: private permissions for the data
  folder, database and snapshots, and probing from an open file handle.
- Server tests on Windows in CI. Today only the desktop app's library engine runs
  there.
- A PC's home address can change, and a phone paired for home use then can't find
  it. The page says when it changed and offers a new code. Finding the server
  again by its pinned identity needs its own decision.
- A try on a real PC: install, restart, sleep, sign out, update and uninstall.

## Consequences
People can run a server without a terminal. We take on a second way to install,
a small web page and Windows testing. A PC that sleeps or is signed out serves
nobody, so a NAS or an always-on computer stays the better choice for a large
household.

A NAS can use the same page later. It has no screen of its own, so its page must
be reachable over the network and needs another way to prove who opens it. That
is a separate decision, and Docker stays the way to install there.

## Alternatives considered
- **Share the desktop app's library with phones.** One download instead of two,
  but the library would stop whenever the app closes, and its engine has no
  FFmpeg, network access or members (ADR 0020).
- **A native settings window.** It would need its own toolkit for Windows and
  could not be reused on a NAS.
- **A Windows service.** It runs before anyone signs in, but needs administrator
  rights and a second account that can't read people's folders.
