# Enzign Audio

**Your music, audiobooks and books in one place, on hardware you own.**

Enzign Audio is an open-source, self-hosted server for everything you listen
to and read, plus native apps for iPhone, Android and desktop. Run the server
on a NAS, home server or spare laptop. Scan a QR code with the app and you're
connected, at home or away, with no account and no router setup.

> **Early preview.** Try the [desktop builds](#desktop-preview) on your home
> network. See the [roadmap](docs/roadmap.md) for platform coverage.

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
| [`apps/`](apps/) | Android and desktop clients |
| [`shared/kotlin/`](shared/kotlin/) | Home pairing and authenticated transport |

## Desktop preview

Open the **ci** run for a desktop PR or the **desktop** run for a tag.
Download the x86-64 MSI or AppImage artifact from the run summary and
unzip it. These are unsigned test builds. Only run a build from a commit
you trust. Both contain Java and libmpv.

- **Windows 10/11** — Run the MSI, then open **Enzign Audio** from Start.
  Windows may warn about the unknown publisher. Uninstall the previous
  preview before installing another build of the same version.
- **Linux** — Use an X11 or XWayland session with ALSA, an unlocked Secret
  Service keyring and `/usr/bin/secret-tool`. On Arch/Omarchy install any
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
Full Windows SMTC, remote pairing, signing and updates are still pending.
Disconnect forgets the local credential. Revoke the device on the server
to remove its access.

To build locally, use `mise run desktop:check`, `mise run desktop:run` or
`mise run desktop:package`. Package on the target OS with WiX 3.14 on
Windows or squashfs-tools and curl on Linux. Outputs go to
`apps/desktop/build/packages/`. To replace the LGPL player, use
`--appimage-extract` and launch the extracted AppRun or open the Windows
installation folder. The library and `licenses/libmpv/<target>/README.txt`
with the corresponding sources are in `lib/app` (Linux) or `app` (Windows).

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
