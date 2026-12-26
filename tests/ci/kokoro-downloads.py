#!/usr/bin/env python3
"""Checks how the Kokoro build inputs are downloaded, with a stand-in for curl."""
import hashlib
import importlib.util
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

TOOLS = Path(__file__).resolve().parents[2] / "tools"
sys.dont_write_bytecode = True
sys.path.insert(0, str(TOOLS))
spec = importlib.util.spec_from_file_location("prepare_kokoro", TOOLS / "prepare-kokoro.py")
prepare = importlib.util.module_from_spec(spec)
spec.loader.exec_module(prepare)

# Writes the last part of the address, or fails like the curl of macOS on a 503.
CURL = """#!/usr/bin/env bash
echo "$*" >>"$CURL_LOG"
while [ "$1" != -o ]; do shift; done
case "$3" in *busy*) exit 56;; esac
printf %s "${3##*/}" >"$2"
"""
DIGEST = hashlib.sha256(b"words").hexdigest()

with TemporaryDirectory() as directory:
    scratch = Path(directory)
    prepare.OUT = scratch
    log = scratch / "log"
    curl = scratch / "curl"
    curl.write_text(CURL)
    curl.chmod(0o755)
    os.environ.update(PATH=f"{scratch}:{os.environ['PATH']}", CURL_LOG=str(log))

    urls = ["https://busy.test/words", "https://wrong.test/other", "https://mirror.test/words"]
    assert prepare.fetch("mirrored", (DIGEST, urls), False).read_text() == "words"
    calls = log.read_text().splitlines()
    assert [call.split()[-1] for call in calls] == urls
    assert all("--retry-all-errors" in call for call in calls)

    for name, only in (("busy", urls[:1]), ("wrong", urls[1:2])):
        try:
            prepare.fetch(name, (DIGEST, only), False)
        except ValueError:
            assert not (scratch / "downloads" / name).exists()
        else:
            raise AssertionError(f"{name} was accepted")

pins = prepare.read_pins()
assert all(len(digest) == 64 and urls for digest, urls in pins.values())
assert all(url.startswith("https://") for _, urls in pins.values() for url in urls)
assert len(pins["librispeech-lexicon.dict"][1]) > 1, "Its own site often answers 503"
print("Kokoro downloads passed.")
