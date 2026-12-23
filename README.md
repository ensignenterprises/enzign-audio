# Enzign Archive

**Your music, audiobooks and books in one place, on hardware you own.**

Enzign Archive is an open-source, self-hosted server for everything you listen
to and read, plus native apps for iPhone, Android and desktop. Run the server
on a NAS, home server or spare laptop. Scan a QR code with the app and you're
connected, at home or away, with no account and no router setup. No
server yet? The apps also play music and audiobooks you add to the device.

> **Early preview.** [Install the server on a NAS](docs/architecture.md#install-on-a-nas)
> or try the [desktop builds](#desktop-preview) on your home network. See the
> [roadmap](docs/roadmap.md) for platform coverage.

## Why

- **Private:** your library and listening history stay on your hardware. No
  ads, no tracking.
- **Everything together:** music, audiobooks, ebooks with narration, lyrics
  and karaoke, plus imports from services like Spotify and Apple Music, where
  they allow it.
- **Easy to keep running:** one Update button for the app and the server, with
  automatic rollback if anything goes wrong.

Read the full [vision](docs/vision.md).

## Repository

| Path | What |
| --- | --- |
| [`api/`](api/) | The API contract every other part is generated from |
| [`server/`](server/) | The Go server |
| [`docs/`](docs/) | Vision, architecture, roadmap and decision records |
| [`apps/`](apps/) | Android, iPhone and iPad, and desktop clients |
| [`shared/kotlin/`](shared/kotlin/) | Home pairing and authenticated transport |

## Desktop preview

Open the **ci** run for a desktop PR or the **desktop** run for a tag.
Download the x86-64 MSI or AppImage artifact from the run summary and
unzip it. These are unsigned test builds. Only run a build from a commit
you trust. Both contain Java and libmpv.

- **Windows 10/11** — Run the MSI, then open **Enzign Audio** from Start.
  Windows may warn about the unknown publisher. Close the app before
  installing an upgrade. CI previews use `0.1.<run number>`. A local MSI
  defaults to `0.1.0`, so Windows will block it as a downgrade over a CI
  preview. To test a local build, uninstall the newer preview first.
- **Linux** — Use an X11 or XWayland session with ALSA, an unlocked Secret
  Service keyring and `secret-tool` on your PATH. On Arch/Omarchy install any
  missing packages with `sudo pacman -S --needed libsecret gnome-keyring alsa-lib fuse2`.
  On Ubuntu install `libsecret-tools gnome-keyring libasound2t64 libfuse2t64`.
  Start or unlock your keyring, then run the following in the unzipped directory.

  ```sh
  chmod +x Enzign-Audio-x86_64.AppImage
  ./Enzign-Audio-x86_64.AppImage
  ```

  Without FUSE, add `--appimage-extract-and-run`. To keep the app, move
  the executable to a folder such as `~/Applications`.

Use the server from this change or newer. Older servers issue a LAN
certificate with an empty issuer that Java rejects. Restart the updated
server with a library and a reachable LAN listen IP
([setup](docs/architecture.md#pairing-and-remote-access)). On that server run
`enzign-audio pair -profile Owner -home-only`, substituting your profile
and using the server's data directory. Paste the **entire pairing link**
printed below the QR code and click **Connect** within five minutes.
Keep the link private and clear it from clipboard history. Pick an album
or audiobook, then a track or part. The play bar has pause, seek,
previous and next. The queue advances automatically.

Linux exposes transport controls over MPRIS for compatible desktops and
media-key bindings. Windows tries to register global play/pause, previous,
next and stop keys during playback. Other apps can claim those keys first.
Pausing releases the Windows keys. Use the app to resume.
Full Windows SMTC, remote pairing, signing and updates are still pending.
Disconnect forgets the local credential. Revoke the device on the server
to remove its access. If a saved connection can’t be read, unlock your
keyring and restart. To discard a damaged record instead, choose
**Forget saved connection** and use a fresh link.

To build locally, use `mise run desktop:check`, `mise run desktop:run` or
`mise run desktop:package`. Package on the target OS with WiX 3.14 on
Windows or squashfs-tools on Linux. Both builds use curl. Set
`MISE_OFFLINE=1` to skip the desktop portion of `mise run check` offline. Outputs go to
`apps/desktop/build/packages/`. To replace the LGPL player, use
`--appimage-extract` and launch the extracted AppRun or open the Windows
installation folder. Replace the library in `lib/app` (Linux) or `app`
(Windows) with an ABI-compatible build of the same filename. Look there
under `licenses/libmpv/<target>/` for the build manifest in `README.txt`,
license texts and the corresponding archives and checksums in `sources/`.

## Developing

Install [mise](https://mise.jdx.dev), then:

```sh
mise install
mise run check        # format, lint, architecture rules, tests
mise run server:dev   # server on https://127.0.0.1:8090
```

The HTTPS API requires a paired device. The pairing CLI uses the private
admin socket. For pairing, self-hosted relays and the Linux NAT lab, see
[Pairing and remote access](docs/architecture.md#pairing-and-remote-access).

Contributors and AI agents: read [AGENTS.md](AGENTS.md) first.
Security issues: see [SECURITY.md](SECURITY.md).

## License

[Apache-2.0](LICENSE). Copyright ENZIGN ENTERPRISES LLC.
Published by [Enzign Enterprises](https://ensignenterprises.com).
