#!/usr/bin/env python3
"""A throwaway server for store screenshots.

  library.py start --state DIR [--media DIR] [--advertise IP]   make media, start and fill the server
  library.py link --state DIR                                   print a new pairing link (it works once)
  library.py stop --state DIR

Without --media it makes synthetic media. Otherwise DIR holds music/, spoken/
and books/. A pairing link is a credential: never print it in a public log.
"""

import argparse
import base64
import datetime
import hashlib
import json
import os
import pathlib
import re
import signal
import ssl
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

import sample_media

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROFILE = "Listener"


class Api:
    """The parts of /api/v1 that fill the profile, called as a paired app."""

    def __init__(self, link):
        query = {key: value[0] for key, value in urllib.parse.parse_qs(urllib.parse.urlsplit(link).query).items()}
        address = urllib.parse.urlsplit(query["addr"])
        # The certificate is self-signed; what identifies the server is the key named in the link.
        self.tls = ssl._create_unverified_context()
        pem = ssl.get_server_certificate(("127.0.0.1", address.port))
        key = subprocess.run(["openssl", "x509", "-pubkey", "-noout"], input=pem, capture_output=True, text=True, check=True).stdout
        der = base64.b64decode("".join(key.splitlines()[1:-1]))
        if base64.urlsafe_b64encode(hashlib.sha256(der).digest()).rstrip(b"=").decode() != query["pin"]:
            sys.exit("The server's key doesn't match the pairing link.")
        self.base, self.token = f"https://127.0.0.1:{address.port}/api/v1", None
        paired = self("POST", "/devices/pairings/redeem",
                      {"code": query["code"], "deviceName": "Screenshot setup", "pairingId": query["id"]})
        self.token = paired["lan"]["credential"]

    def __call__(self, method, path, body=None):
        request = urllib.request.Request(self.base + path, method=method, data=None if body is None else json.dumps(body).encode())
        request.add_header("Content-Type", "application/json")
        if self.token:
            request.add_header("Authorization", "Bearer " + self.token)
        with urllib.request.urlopen(request, context=self.tls, timeout=30) as response:
            data = response.read()
        return json.loads(data) if data else None


def admin(state, *args):
    command = [str(state / "enzign-audio"), args[0], "-data-dir", str(state / "data"), *args[1:]]
    return subprocess.run(command, check=True, capture_output=True, text=True).stdout


def new_link(state):
    return re.search(r"enzign-audio://pair\S+", admin(state, "pair", PROFILE, "-home-only")).group()


def start(state, media, advertise, port):
    state.mkdir(parents=True, exist_ok=True)
    if media is None:
        media = state / "media"
        if not media.exists():
            sample_media.make(media)
    subprocess.run(["go", "build", "-o", str(state / "enzign-audio"), "./cmd/enzign-audio"], cwd=ROOT / "server", check=True)
    log = open(state / "server.log", "w", encoding="utf-8")
    server = subprocess.Popen(
        [str(state / "enzign-audio"), "-data-dir", str(state / "data"), "-listen", f"0.0.0.0:{port}", "-lan-advertise", advertise,
         "-remote=false", "-ebook-dir", str(media / "books"), "-library", f"music={media / 'music'}",
         "-library", f"spoken={media / 'spoken'}"],
        stdout=log, stderr=log, start_new_session=True)
    (state / "server.pid").write_text(str(server.pid))
    for _ in range(60):
        time.sleep(1)
        try:
            admin(state, "add-profile", PROFILE)
            break
        except subprocess.CalledProcessError as error:
            if server.poll() is not None or _ == 59:
                sys.exit(f"The server didn't start: {error.stderr}")
    fill(Api(new_link(state)), media)


def fill(api, media):
    """Gives the profile a history, so no shelf in the pictures is empty."""
    audio = {".mp3", ".m4a", ".m4b", ".flac", ".ogg", ".opus", ".wav"}
    files = sum(1 for path in media.rglob("*") if path.suffix.lower() in audio)
    for _ in range(300):
        albums = api("GET", "/library/albums?limit=100")["items"]
        books = api("GET", "/library/books?limit=100")["items"]
        if sum(item["trackCount"] for item in albums) + sum(item["partCount"] for item in books) >= files:
            break
        time.sleep(1)
    else:
        sys.exit("The server didn't index the whole library.")
    now = datetime.datetime.now(datetime.timezone.utc)

    def ago(minutes):
        return (now - datetime.timedelta(minutes=minutes)).isoformat().replace("+00:00", "Z")

    for index, book in enumerate(books[1:3]):
        part = api("GET", f"/library/books/{book['id']}")["parts"][0]
        api("PUT", f"/me/progress/book/{book['id']}", {
            "trackId": part["id"], "positionMs": part["durationMs"] * (index + 1) // 4, "durationMs": part["durationMs"],
            "updatedAt": ago(90 + index)})
    for index, album in enumerate(albums[:6]):
        api("PUT", f"/me/recents/album/{album['id']}", {"playedAt": ago(30 + 40 * index)})
    songs = [api("GET", f"/library/albums/{album['id']}")["tracks"] for album in albums[:12]]
    for album in songs[:3]:
        api("PUT", f"/me/favorites/track/{album[0]['id']}")
    mixed = [album[index]["id"] for index in range(4) for album in songs if index < len(album)]
    for index, name in enumerate(["Sunday Morning", "Long Drive", "Focus", "Rainy Day", "Dinner with Friends"]):
        size = [12, 18, 9, 14, 10][index]
        tracks = (mixed[index * 2:] + mixed[:index * 2])[:size]
        api("POST", "/me/playlists", {"name": name, "trackIds": tracks})
    for index, book in enumerate(api("GET", "/ebooks?limit=100")["items"][:3]):
        api("PUT", f"/me/ebooks/{book['id']}", {
            "revision": 0, "chapter": index + 1, "item": 0, "offset": 0, "percent": [17, 34, 51][index], "marks": []})


def stop(state):
    pid = state / "server.pid"
    if pid.exists():
        try:
            os.kill(int(pid.read_text()), signal.SIGTERM)
        except ProcessLookupError:
            pass
        pid.unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("action", choices=["start", "link", "stop"])
    parser.add_argument("--state", type=pathlib.Path, required=True)
    parser.add_argument("--media", type=pathlib.Path)
    parser.add_argument("--advertise", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=18090)
    args = parser.parse_args()
    state = args.state.resolve()
    if args.action == "start":
        start(state, args.media and args.media.resolve(), args.advertise, args.port)
    elif args.action == "link":
        print(new_link(state))
    else:
        stop(state)


if __name__ == "__main__":
    try:
        main()
    except urllib.error.HTTPError as error:
        sys.exit(f"{error.url.split('/api/v1')[-1]}: {error.code} {error.read().decode()[:300]}")
