#!/usr/bin/env python3
"""Collects the licences of every Go module compiled into the apps and the server.

The phone apps link the tailcat bridge and the library engine (transport/) and
the desktop app runs the engine (server/cmd/enzign-engine), so the apps must
show those licences. The Docker images carry those of the server and its updater.
Usage:
  tools/go-licenses.py            write shared/licenses/go-modules.txt and
                                  server/licenses/go-modules.txt
  tools/go-licenses.py --check    fail if either file is out of date
  tools/go-licenses.py --windows-server FILE   write those of the Windows server
"""
import json
import os
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
APPS = ROOT / "shared" / "licenses" / "go-modules.txt"
# In the server module, because the image is built from that folder alone.
IMAGES = ROOT / "server" / "licenses" / "go-modules.txt"
OURS = "github.com/ensignenterprises/"
# The heading of a GNU licence. Other licences mention them by name.
GNU = re.compile(r"^\W*GNU (AFFERO |LESSER |LIBRARY )?GENERAL PUBLIC LICENSE\W*$", re.IGNORECASE | re.MULTILINE)
TEXTS = re.compile(r"(LICEN[CS]E|COPYING|NOTICE|PATENTS)([.\-].*)?", re.IGNORECASE)
# Short enough for a phone, where the apps show this file.
RULE = "-" * 24


def go(directory, *args, **env):
    # Listing needs no C compiler, but cgo files bring in packages of their own.
    environment = {**os.environ, "CGO_ENABLED": "1", **env}
    return subprocess.run(
        ["go", *args], cwd=ROOT / directory, env=environment, check=True, stdout=subprocess.PIPE, text=True
    ).stdout


def modules(directory, packages, tags, system, arch, **env):
    listed = go(directory, "list", "-deps", "-tags", tags, "-f", "{{with .Module}}{{.Path}}\t{{.Dir}}{{end}}", *packages, GOOS=system, GOARCH=arch, **env)
    return dict(line.split("\t") for line in listed.splitlines() if line)


def texts(folder):
    files = sorted(file for file in pathlib.Path(folder).iterdir() if file.is_file() and TEXTS.fullmatch(file.name))
    return "\n\n".join(file.read_text(encoding="utf-8", errors="replace").replace("\r\n", "\n").strip() for file in files)


def windows_server():
    go("server", "mod", "download")
    found = modules("server", ["./cmd/enzign-audio", "./cmd/enzign-tray"], "", "windows", "amd64")
    return render(found, "Go libraries in Enzign Archive Server for Windows, each group with its license.")


def server_images():
    found = {}
    for arch in ("amd64", "arm64"):
        found.update(modules("server", ["./cmd/enzign-audio", "./cmd/enzign-updater"], "", "linux", arch, CGO_ENABLED="0"))
    return render(found, "Go libraries in the Enzign Archive server and its updater, each group with its license.")


def collect():
    go("transport", "mod", "download")
    go("server", "mod", "download")
    tailcat = json.loads(go("transport", "list", "-m", "-json", "github.com/tailscale/tailcat"))["Dir"]
    tags = "".join(pathlib.Path(tailcat, "build-tags.txt").read_text().split()) + ",ts_omit_ssh"
    found = {}
    for system in ("android", "ios"):
        # gomobile bind adds its own runtime to the package it is given.
        found.update(modules("transport", ["./mobile", "golang.org/x/mobile/bind/seq"], tags, system, "arm64"))
    for system in ("linux", "windows"):
        found.update(modules("server", ["./cmd/enzign-engine"], "", system, "amd64"))
    return render(found, "Go libraries in the Enzign Archive apps, each group with its license.")


def render(found, heading):
    by_text = {}
    for module, folder in found.items():
        if module.startswith(OURS):
            continue
        text = texts(folder)
        if not text:
            sys.exit(f"{module} has no licence file; check whether the apps may include it.")
        if GNU.search(text):
            sys.exit(f"{module} is under a GNU licence, which ADR 0010 doesn't allow in the apps.")
        by_text.setdefault(text, []).append(module)
    root = pathlib.Path(go("server", "env", "GOROOT").strip())
    by_text.setdefault(texts(root), []).append("The Go standard library and runtime (go.dev)")

    parts = [heading]
    for text, names in sorted(by_text.items(), key=lambda entry: min(entry[1])):
        parts.append("\n".join([RULE, "", *sorted(names), "", text]))
    return "\n\n".join(parts) + "\n"


if sys.argv[1:2] == ["--windows-server"]:
    pathlib.Path(sys.argv[2]).write_text(windows_server(), encoding="utf-8")
    sys.exit()
for out, wanted in ((APPS, collect()), (IMAGES, server_images())):
    if "--check" in sys.argv[1:]:
        if not out.exists() or out.read_text(encoding="utf-8") != wanted:
            sys.exit(f"{out.relative_to(ROOT)} is out of date: run 'mise run licenses' and commit the result.")
        print(f"{out.relative_to(ROOT)} is up to date.")
    else:
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(wanted, encoding="utf-8")
        print(f"Wrote {out.relative_to(ROOT)}")
