# 0019. Several profiles on one device, and invites from the apps

Status: Accepted
Date: 2026-12-16

## Context

Each app keeps one pairing. To switch profiles, a person removes it and scans a
new code. A shared tablet or a parent's phone needs several profiles, and the
apps have no way to create profiles or invites: an admin must run
`enzign-audio pair` on the server. The server API already lets an admin device
list, create, rename and delete profiles, create pairing codes, and approve or
revoke devices (ADR 0015).

## Decision

**Saved pairings.** An app keeps up to eight pairings. Each one is a complete,
separate pairing, as today: its own device key, credential, home pin and
tailcat address, and its own device row on the server. Pairings never share
credentials, and the server doesn't know two pairings are on one device. Each
record is stored like today's single record (Android Keystore, iOS Keychain,
DPAPI or Secret Service). A small unencrypted index holds the record IDs, the
display names and roles from `/me`, and which one is active.

**One active pairing.** Exactly one pairing is active. Switching stops
playback, closes the old connection and its tunnel bridge, then opens the new
one. Device data already keyed by pairing (recents, favourites cache, book
positions, the setup prompt) follows the active pairing. Progress waiting to
upload stays with its pairing and is sent the next time that pairing is
active. Reader books and streaming sign-ins remain device-wide.

**Adding and removing.** Add profile opens the pairing screen. The active
pairing keeps working until the new one redeems, then the app switches. A 401,
or a pending pairing that expires, removes only that pairing. Remove deletes
the record on the device; it doesn't revoke on the server (an admin does that
in Household).

**Admin lock.** Switching into an admin profile asks for the device's own
screen lock: Android BiometricPrompt allowing the device credential, iOS
LocalAuthentication with device-owner authentication. Switching into a member
profile needs one tap. A device with no screen lock set can't switch into an
admin profile; the admin pairs that profile on another device instead. The
app stores no PIN of its own. Desktop has no such prompt: its pairings live in
the signed-in user's DPAPI or Secret Service store, which the OS account
already protects, so it switches with one click.

**Picker.** The profile row at the top of More opens a sheet with every saved
pairing, the active one checked and admins marked, and Add profile. A server
name shows only when pairings span servers. Removing a pairing is a
long-press (context menu on desktop) with a confirmation. It replaces Pair
again.

**Household (admins only).** More › Household lists profiles with device
counts and pending devices. An admin can create, rename and delete profiles,
approve, dismiss or revoke devices, and make an invite for a profile. The
invite calls `createPairing` and draws the link as a QR code on the device
(zxing on Android and desktop, Core Image on iOS). Home and away is the
default when remote access is on; validity is 5 minutes, 1 hour or 1 day.
The share button hands the link to the system share sheet only when tapped.
The screen polls `listDevices` while open, so a device that redeems appears
with its fingerprint for approval. The invite link is never logged or saved.

## Consequences

- No server, contract or database change.
- One phone with several pairings shows as several devices on the server, one
  per profile. Revoking one doesn't affect the others.
- An invite link sent through a messenger passes through that service. It is
  single-use and short-lived, and an away pairing still needs approval.
- Anyone holding an unlocked device can use its member profiles. The admin
  lock decides whether that extends to admin profiles.
- Desktop shares the Kotlin pairing store with Android, so it can gain the
  picker and Household with a small UI change.

## Alternatives

- **One credential that can act for several profiles.** Needs server and
  contract changes, and one leaked credential exposes every profile.
- **An in-app PIN per profile.** More to build and forget, and weaker than the
  device lock.
