# Enzign Archive

**Your music, audiobooks and books in one place, on hardware you own.**

Enzign Archive is an open-source app for iPhone, Android and desktop that plays
your music and audiobooks and reads your ebooks aloud. Add files to the app and
start listening, or run the free server on a NAS, home server or spare laptop
and reach your whole library from every device. Pairing takes one QR code, with
no account and no router setup.

**[Download for Windows](https://github.com/ensignenterprises/enzign-audio/releases/latest/download/Enzign-Archive-Windows.msi)** ·
**[Download for Linux](https://github.com/ensignenterprises/enzign-audio/releases/latest/download/Enzign-Archive-Linux.AppImage)** ·
[Run your own server](deploy/README.md)

> **Early preview.** The desktop app works by itself or with your server on your
> home network. The server needs Docker for now. The phone apps are in testing
> and not in the stores yet. See the [roadmap](docs/roadmap.md).

## Why

- **Private:** your library and listening history stay on your hardware. No
  ads, no tracking.
- **Everything together:** music with playlists and shuffle, audiobooks with
  chapters, bookmarks and saved places, and an ebook reader that reads aloud
  in natural voices, highlighting each word.
- **Offline:** download albums, stories and playlists from your server for
  flights and dead zones.
- **At home and away:** phones reach your server from anywhere through an
  encrypted tunnel. Desktop connects on your home network.
- **Your household:** a profile for each person, with their own favorites,
  playlists and progress.
- **Safe to upgrade:** update the server with one tap in the app. It checks the
  release's signature, backs up its database first and rolls back if the new
  version doesn't work.

Lyrics, karaoke and playlist imports are planned. See the
[roadmap](docs/roadmap.md) and the full [vision](docs/vision.md).

## Repository

| Path | What |
| --- | --- |
| [`api/`](api/) | The API contract every other part is generated from |
| [`server/`](server/) | The Go server |
| [`docs/`](docs/) | Vision, architecture, roadmap and decision records |
| [`apps/`](apps/) | Android, iPhone and iPad, and desktop clients |
| [`shared/kotlin/`](shared/kotlin/) | Home pairing and authenticated transport |

## Desktop app

The [newest release](https://github.com/ensignenterprises/enzign-audio/releases/latest)
has the Windows and Linux apps, for 64-bit Intel and AMD computers. Nothing else
needs to be installed on Windows.

- **Windows 10/11:** open the MSI, then **Enzign Archive** from Start. The
  installer isn't signed yet, so Windows may warn about an unknown publisher. If
  a blue window appears, choose **More info**, then **Run anyway**. Close the app
  before installing a newer version. Your library and settings stay when you
  upgrade or uninstall. A test build called **Enzign Audio** stays installed
  beside it, and both use the same data. Before you uninstall that one, copy
  `%LOCALAPPDATA%\Enzign Audio` somewhere else and put it back afterwards,
  because its uninstaller deletes the folder.
- **Linux:** allow the AppImage to run as a program (`chmod +x`) and open it. It
  needs an X11 or XWayland session with ALSA, an unlocked Secret Service keyring
  and `secret-tool`. On Arch/Omarchy install any missing packages with
  `sudo pacman -S --needed libsecret gnome-keyring alsa-lib fuse2`. On Ubuntu
  install `libsecret-tools gnome-keyring libasound2t64 libfuse2t64`. Without
  FUSE, add `--appimage-extract-and-run`.

To check a download, compare it with `SHA256SUMS.txt`, which is signed with
[Cosign](https://docs.sigstore.dev):

```sh
cosign verify-blob SHA256SUMS.txt --bundle SHA256SUMS.txt.sigstore.json \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  --certificate-identity-regexp '^https://github.com/ensignenterprises/enzign-audio/\.github/workflows/desktop-release\.yml@refs/tags/v[0-9.]+$'
sha256sum --check --ignore-missing SHA256SUMS.txt
```

Every desktop pull request also builds test packages, in its **ci** run. They
use version `0.1.<run number>`, which Windows won't install over a release.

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
