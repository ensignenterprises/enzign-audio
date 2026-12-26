#!/usr/bin/env python3
"""Checks how the Kokoro build inputs are downloaded, with a stand-in for curl."""
import hashlib
import importlib.util
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

TOOLS = Path(__file__).resolve().parents[2] / "tools"
sys.dont_write_bytecode = True
sys.path.insert(0, str(TOOLS))
spec = importlib.util.spec_from_file_location("prepare_kokoro", TOOLS / "prepare-kokoro.py")
prepare = importlib.util.module_from_spec(spec)
spec.loader.exec_module(prepare)

DIGEST = hashlib.sha256(b"words").hexdigest()
URLS = ["https://busy.test/words", "https://wrong.test/other", "https://mirror.test/words"]
calls = []


def curl(command, check=False):
    """Writes the last part of the address, or stops halfway like the curl of macOS on a 503."""
    calls.append(command)
    url = command[-1]
    busy = "busy" in url
    Path(command[command.index("-o") + 1]).write_text("wor" if busy else url.rsplit("/", 1)[1])
    if busy and check:
        raise subprocess.CalledProcessError(56, command)
    return subprocess.CompletedProcess(command, 56 if busy else 0)


with TemporaryDirectory() as directory:
    prepare.OUT = Path(directory)
    downloads = prepare.OUT / "downloads"
    real, prepare.subprocess.run = prepare.subprocess.run, curl
    try:
        assert prepare.fetch("mirrored", (DIGEST, URLS), False).read_text() == "words"
        assert [call[-1] for call in calls] == URLS
        for call in calls:
            assert call[0] == "curl" and "--retry-all-errors" in call
            assert int(call[call.index("--retry") + 1]) > 0

        for name, only in (("busy", URLS[:1]), ("wrong", URLS[1:2])):
            try:
                prepare.fetch(name, (DIGEST, only), False)
            except ValueError:
                pass
            else:
                raise AssertionError(f"{name} was accepted")
        assert [file.name for file in downloads.iterdir()] == ["mirrored"], "A failed download was left behind"
    finally:
        prepare.subprocess.run = real

pins = prepare.read_pins()
assert all(len(digest) == 64 and urls for digest, urls in pins.values())
assert all(url.startswith("https://") for _, urls in pins.values() for url in urls)
assert len(pins["librispeech-lexicon.dict"][1]) > 1, "Its own site often answers 503"
print("Kokoro downloads passed.")
