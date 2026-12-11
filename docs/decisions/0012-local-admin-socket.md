# 0012. Administer the server through a local socket

Status: Accepted
Date: 2026-12-10

## Context
Pairing (ADR 0006) starts when an admin creates a QR code. The first admin
profile is created at startup, but no device is paired yet, so no app can
prove it acts for an admin. The server usually runs headless on a NAS or
home server that the owner reaches over SSH or a container shell. Printing a
code into the server log would let anyone who reads logs pair as admin. A
pairing page on the loopback HTTP port needs a web UI and stops being local
once the listen address is the LAN or a reverse proxy sits in front.

## Decision
- **The server listens on `<data-dir>/admin.sock`,** a Unix domain socket
  (also available on Windows 10 and later). Every request on it acts as the
  local administrator. Only the server's user can reach it: the data
  directory is private and the socket is mode 0600 on Unix.
- **`enzign-audio pair`, `enzign-audio devices` and `enzign-audio revoke`**
  are subcommands of the server binary. They call the public API contract
  over that socket with a generated Go client, so the socket adds no second
  API. `pair` prints the QR code in the terminal.
- **Each request has a caller:** the local administrator (socket), a paired
  device (the tailcat listener, with its profile's role) or an
  unauthenticated caller (the TCP listener). Device and pairing endpoints
  require an admin, so the TCP listener cannot use them. The TCP listener
  otherwise stays as it is until home-network mode adds credentials.
- **Remote access starts only when it is used.** The server starts tailcat
  when an admin creates the first pairing code, or at startup once a device
  is paired. A server that has never paired a device makes no outbound
  connections. `pair` shows ADR 0006's one-sentence relay explanation, and
  `-remote=false` turns remote access off.

## Consequences
The owner pairs the first phone with one command and no new UI. Paired admin
apps later use the same endpoints over tailcat. Anyone who can act as the
server's user, or read its data directory, is an administrator, which matches
the access they already have to the database. Containers must publish the
data directory, or use `docker exec`, to run the subcommands.
