# Enzign Archive

**Your music, audiobooks and books in one place, on hardware you own.**

Enzign Archive is an open-source, self-hosted server for everything you listen
to and read, plus native apps for iPhone, Android and desktop. Run the server
on a NAS, home server or spare laptop. Scan a QR code with the app and you're
connected, at home or away, with no account and no router setup.

> **Status: early foundation.** Nothing is ready to install yet. See the
> [roadmap](docs/roadmap.md).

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

Apps, workers and install files arrive as they're built; the
[layout rules](AGENTS.md#where-things-go) say where each goes.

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
