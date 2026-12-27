#!/usr/bin/env python3
"""Takes the Google Play phone pictures on a running emulator with a 1080x1920 screen.

  android.py --apk APP.apk --out DIR (--state DIR | --link-file FILE) [--serial emulator-5554]

--state names a server started by library.py with --advertise 10.0.2.2, the
laptop as the emulator sees it. --link-file holds a pairing link for another
server. The link is typed into the emulator and never printed.
"""

import argparse
import os
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APP = "com.ensignenterprises.audio"
SIZE = (1080, 1920)
NOTICES = ("Couldn’t", "Buffering", "Playback controls are unavailable", "Your server can’t")


class Phone:
    def __init__(self, serial):
        sdk = os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk")
        self.adb = [f"{sdk}/platform-tools/adb", "-s", serial]

    def run(self, *args, check=True):
        return subprocess.run([*self.adb, *args], check=check, capture_output=True, timeout=180).stdout

    def shell(self, command, check=True):
        return self.run("shell", command, check=check).decode(errors="replace")

    def nodes(self):
        """What is on screen. A page that keeps moving can't be read, so try again."""
        for _ in range(6):
            self.shell("rm -f /sdcard/window.xml", check=False)
            self.shell("uiautomator dump /sdcard/window.xml", check=False)
            data = self.run("exec-out", "cat /sdcard/window.xml", check=False)
            if data.startswith(b"<?xml"):
                return list(ET.fromstring(data).iter("node"))
            time.sleep(1)
        sys.exit("Couldn't read the screen: it never came to rest.")

    def find(self, *labels, last=False, prefix=False, tries=12, scroll=False):
        for attempt in range(tries):
            hits = [node for node in self.nodes() if any(
                value == label or (prefix and value.startswith(label))
                for value in (node.get("text"), node.get("content-desc")) for label in labels)]
            if hits:
                return centre(hits[-1 if last else 0])
            if scroll and attempt % 3 == 2:
                self.shell("input swipe 540 1300 540 700 400")
            time.sleep(1)
        self.save(pathlib.Path(self.out) / "stopped-here.png")
        sys.exit(f"Nothing on this page is called {' or '.join(labels)}.")

    def tap(self, *labels, **options):
        x, y = self.find(*labels, **options)
        self.shell(f"input tap {x} {y}")
        time.sleep(1.5)

    def media(self, key):
        self.shell(f"cmd media_session dispatch {key}")
        time.sleep(1)

    def save(self, path):
        path.write_bytes(self.run("exec-out", "screencap -p"))

    def shoot(self, name, wait=3, still=True):
        time.sleep(wait)
        if still:
            for node in self.nodes():
                if (node.get("text") or "").startswith(NOTICES):
                    sys.exit(f"{name} shows a notice: {node.get('text')}")
        raw = pathlib.Path(self.out) / f"{name}.raw.png"
        self.save(raw)
        # Google Play refuses transparency.
        subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-i", str(raw), "-pix_fmt", "rgb24",
                        str(raw.with_name(f"{name}.png"))], check=True)
        raw.unlink()
        print(name, flush=True)


def centre(node):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    return (left + right) // 2, (top + bottom) // 2


def prepare(phone, apk):
    for _ in range(150):
        if phone.shell("getprop sys.boot_completed", check=False).strip() == "1":
            break
        time.sleep(2)
    else:
        sys.exit("The emulator didn't start.")
    print("started", flush=True)
    width, height = SIZE
    phone.shell(f"wm size {width}x{height}; wm density 300; svc power stayon true; input keyevent 82")
    for scale in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        phone.shell(f"settings put global {scale} 0")
    phone.shell("cmd overlay enable com.android.internal.systemui.navbar.gestural", check=False)
    phone.shell("cmd uimode night yes")
    phone.run("uninstall", APP, check=False)
    phone.run("install", "-g", str(apk))
    phone.shell("settings put global sysui_demo_allowed 1")
    for command in ("enter", "clock -e hhmm 0941", "battery -e level 100 -e plugged false",
                    "network -e wifi show -e level 4 -e fully true", "network -e mobile hide",
                    "notifications -e visible false"):
        phone.shell(f"am broadcast -a com.android.systemui.demo -e command {command}")


def pair(phone, make_link):
    """Copies the link inside the emulator, the way someone who was sent an invite would."""
    phone.shell("am start -W -a android.settings.APP_SEARCH_SETTINGS")
    time.sleep(4)
    link = make_link()
    for start in range(0, len(link), 8):
        phone.shell(f"input text '{link[start:start + 8]}'")
    phone.shell("input keycombination 113 29; input keycombination 113 31")
    time.sleep(1)
    phone.shell("input keycombination 113 29; input keyevent 67; input keyevent 3")
    time.sleep(6)  # the clipboard preview leaves by itself
    phone.shell(f"am start -W -n {APP}/.MainActivity")
    phone.tap("Connect to your server")
    phone.tap("Paste invite link")
    phone.find("Continue listening", "Albums", tries=60)
    phone.shell("cmd clipboard clear-primary-clip", check=False)


def warm(phone):
    """Turns on the app's gold Warm theme, the look the iPhone app always has."""
    phone.tap("More", last=True)
    phone.find("Warm theme")
    switch = next(node for node in phone.nodes() if node.get("checkable") == "true")
    if switch.get("checked") != "true":
        x, y = centre(switch)
        phone.shell(f"input tap {x} {y}")
        time.sleep(1)
    phone.tap("Library", last=True)


def walk(phone, show):
    phone.shoot("01-library", wait=8)

    # Before anything plays, so the bar doesn't cover the chapters.
    phone.tap("Stories", last=True)
    phone.tap(show.audiobook, scroll=True)
    phone.shoot("04-audiobook", wait=4)

    phone.tap("Albums", last=True)
    phone.tap(show.album, scroll=True)
    phone.find(show.song)
    phone.shoot("02-album", wait=4)

    phone.tap(show.song)
    time.sleep(6)
    phone.media("pause")
    # The page's own row for the song comes first, the bar at the bottom last.
    phone.tap(show.song, last=True)
    phone.find("Minimize player")
    time.sleep(8)
    _, y = phone.find("Seek")
    phone.shell(f"input tap {int(SIZE[0] * 0.4)} {y}")
    phone.media("play")
    phone.shoot("03-now-playing", wait=8, still=False)
    phone.media("pause")
    phone.tap("Minimize player")

    phone.tap("More", last=True)
    phone.tap("Playlists", scroll=True)
    phone.tap(show.playlist)
    phone.shoot("07-playlist")

    phone.tap("Library", last=True)
    phone.tap("Reader", scroll=True)
    phone.tap("Shared")
    phone.tap(show.ebook, last=True)
    phone.tap("Listen", "Continue listening", "Listen again", tries=30)
    phone.shoot("05-reader", wait=show.narration_wait, still=False)

    # The shelf comes last: a book that was started stands on it with its cover.
    phone.tap("Pause")
    phone.tap("Back to shelf")
    phone.find("Continue reading")
    phone.shoot("06-bookshelf", wait=4)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--apk", type=pathlib.Path, required=True)
    parser.add_argument("--out", type=pathlib.Path, required=True)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--state", type=pathlib.Path)
    source.add_argument("--link-file", type=pathlib.Path)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--album", default="Harbor Lights")
    parser.add_argument("--song", default="Slow Tide")
    parser.add_argument("--audiobook", default="The Clockmaker's Island")
    parser.add_argument("--ebook", default="The Lighthouse Garden")
    parser.add_argument("--playlist", default="Sunday Morning")
    parser.add_argument("--narration-wait", type=int, default=40, help="seconds until the first words are spoken")
    args = parser.parse_args()

    def make_link():
        if args.link_file:
            return args.link_file.read_text().strip()
        library = pathlib.Path(__file__).with_name("library.py")
        return subprocess.run([sys.executable, str(library), "link", "--state", str(args.state)],
                              check=True, capture_output=True, text=True).stdout.strip()

    args.out.mkdir(parents=True, exist_ok=True)
    phone = Phone(args.serial)
    phone.out = args.out
    prepare(phone, args.apk)
    print("installed", flush=True)
    pair(phone, make_link)
    print("paired", flush=True)
    warm(phone)
    walk(phone, args)


if __name__ == "__main__":
    main()
