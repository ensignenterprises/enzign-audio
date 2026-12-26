#!/usr/bin/env python3
"""Stage verified Kokoro resources and the platform's pinned JVM runtime."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import importlib.metadata
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import NamedTemporaryFile
import venv
import zipfile

import kokoro_sounds

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "out" / "kokoro"
PINS = ROOT / "tools" / "kokoro-pins.txt"
ENGLISH = ROOT / "tools" / "kokoro-english.tsv"
ONNX_VERSION = "1.23.2"
MODEL_HASH = "5eb205d4e97e682cefbaae8050b05644f4b2a3e666bf784b46482c8d871d4461"
def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def write_atomic(path, write):
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=path.parent, delete=False) as file:
        temporary = Path(file.name)
    try:
        write(temporary)
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def fetch(name, pin, offline):
    digest, urls = pin
    path = OUT / "downloads" / name
    if path.exists():
        if sha256(path) != digest:
            raise ValueError(f"Wrong SHA-256 for cached {name}")
        return path
    if offline:
        raise FileNotFoundError(path)

    def download(temporary):
        for url in urls:
            # The curl of macOS doesn't see a 503 over HTTP/2 as something to retry.
            result = subprocess.run([
                "curl", "-qfsSL", "--proto", "=https", "--proto-redir", "=https",
                "--retry", "3", "--retry-all-errors", "--connect-timeout", "20", "--max-time", "240",
                "-o", str(temporary), url,
            ])
            if result.returncode == 0 and sha256(temporary) == digest:
                return
            print(f"No {name} with the right SHA-256 from {url}", file=sys.stderr)
        raise ValueError(f"Could not download {name}")

    write_atomic(path, download)
    return path


def patch(source, target):
    import onnx

    if onnx.__version__ != ONNX_VERSION:
        raise ValueError(f"Use ONNX {ONNX_VERSION} to patch the graph")
    graph = onnx.load(source)
    if [item.name for item in graph.graph.input] != ["input_ids", "style", "speed"]:
        raise ValueError("Unexpected model inputs")
    if [item.name for item in graph.graph.output] != ["waveform"]:
        raise ValueError("Unexpected model output")
    tensor = "/encoder/Gather_output_0"
    if sum(node.op_type == "CumSum" and node.input[0] == tensor for node in graph.graph.node) != 1:
        raise ValueError("Unexpected model alignment graph")
    graph.graph.node.append(onnx.helper.make_node("Identity", [tensor], ["duration"]))
    graph.graph.output.append(onnx.helper.make_tensor_value_info(
        "duration", onnx.TensorProto.INT64, ["sequence_length"],
    ))
    onnx.checker.check_model(graph)
    payload = graph.SerializeToString(deterministic=True)
    if hashlib.sha256(payload).hexdigest() != MODEL_HASH:
        raise ValueError("Patched graph SHA-256 differs from the reproducible output")
    target.write_bytes(payload)



def build_graph(command, paths):
    if command == "--build-voice":
        sys.dont_write_bytecode = True
        from kokoro_voice import prepare_voice
        prepare_voice(*paths)
    else:
        patch(*paths)


def with_checker(command, paths, offline):
    try:
        ready = importlib.metadata.version("onnx") == ONNX_VERSION
    except importlib.metadata.PackageNotFoundError:
        ready = False
    if ready:
        build_graph(command, paths)
        return
    directory = OUT / "checker"
    python = directory / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    if not python.exists():
        if offline:
            raise FileNotFoundError("Install tools/kokoro-tools.txt in the local Python environment first")
        venv.EnvBuilder(with_pip=True).create(directory)
    if not offline:
        subprocess.run([
            str(python), "-m", "pip", "install", "--disable-pip-version-check", "--no-deps",
            "--only-binary=:all:", "--require-hashes", "-r", str(ROOT / "tools" / "kokoro-tools.txt"),
        ], check=True)
    subprocess.run([str(python), __file__, command, *map(str, paths)], check=True)


def write_dictionary(file, words):
    file.write_bytes("".join(f"{word}\t{words[word]}\n" for word in sorted(words)).encode("utf-8"))


def prepare_assets(pins, offline):
    resources = OUT / "resources" / "kokoro"
    model = resources / "model.onnx"
    needs_patch = not model.exists() or sha256(model) != MODEL_HASH
    excluded = {"onnxruntime-1.32.0.jar", "onnxruntime-android-1.32.0.aar"}
    if not needs_patch:
        excluded.add("model_quantized.onnx")
    with ThreadPoolExecutor(max_workers=6) as pool:
        sources = dict(pool.map(
            lambda name: (name, fetch(name, pins[name], offline)),
            set(pins) - excluded,
        ))

    if needs_patch:
        write_atomic(model, lambda temp: with_checker("--patch-model", [sources["model_quantized.onnx"], temp], offline))
    encoder = [sources["voice-model.onnx"], sources["voice-model.safetensors"]]
    write_atomic(resources / "voice.onnx", lambda temp: with_checker("--build-voice", [*encoder, temp], offline))
    write_atomic(resources / "model.sha256", lambda file: file.write_bytes((sha256(model) + "\n").encode()))
    vocab = json.loads(sources["tokenizer.json"].read_bytes())["model"]["vocab"]
    phones, british = kokoro_sounds.dictionaries(
        sources["cmudict.dict"], sources["librispeech-lexicon.dict"], sources["english_uk_mfa_v3.1.0.dict"],
        ENGLISH, set(vocab),
    )
    symbols = "".join(f"{symbol}\t{value}\n" for symbol, value in vocab.items())
    write_atomic(resources / "lexicon.tsv", lambda file: write_dictionary(file, phones))
    write_atomic(resources / "lexicon-uk.tsv", lambda file: write_dictionary(file, british))
    write_atomic(resources / "english.tsv", lambda file: shutil.copyfile(ENGLISH, file))
    write_atomic(resources / "vocab.tsv", lambda file: file.write_bytes(symbols.encode("utf-8")))

    voices = sorted(name.removesuffix(".bin") for name in sources if name.endswith(".bin"))
    write_atomic(resources / "voices.txt", lambda file: file.write_bytes(("\n".join(voices) + "\n").encode()))

    for name, source in sources.items():
        if name.endswith(".bin"):
            target = resources / "voices" / name
            if source.stat().st_size != 510 * 256 * 4:
                raise ValueError(f"Unexpected voice pack dimensions in {name}")
        elif name.endswith(".txt"):
            target = resources / "licenses" / name
        else:
            continue
        write_atomic(target, lambda file: shutil.copyfile(source, file))

    write_atomic(resources / "licenses" / "Kokoro-Apache-2.0.txt", lambda file: shutil.copyfile(ROOT / "LICENSE", file))
    write_atomic(resources / "licenses" / "Kokoro-credits.txt", lambda file: shutil.copyfile(ROOT / "tools" / "kokoro-credits.txt", file))



def android_classes(pins, offline):
    name = "onnxruntime-android-1.32.0.aar"
    artifact = fetch(name, pins[name], offline)
    with zipfile.ZipFile(artifact) as aar:
        java = aar.read("classes.jar")
    write_atomic(OUT / "runtime" / "onnxruntime-android.jar", lambda file: file.write_bytes(java))


def desktop_classes(pins, offline):
    name = "onnxruntime-1.32.0.jar"
    artifact = fetch(name, pins[name], offline)

    def java_only(target):
        with zipfile.ZipFile(artifact) as original, zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as result:
            for entry in original.infolist():
                if not entry.filename.startswith("ai/onnxruntime/native/"):
                    result.writestr(entry, original.read(entry))

    write_atomic(OUT / "runtime" / name, java_only)


def read_pins():
    pins = {}
    for line in PINS.read_text().splitlines():
        digest, name, *urls = line.split()
        pins[name] = (digest, urls)
    return pins


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["assets", "android", "desktop"], nargs="?", default="assets")
    parser.add_argument("--patch-model", nargs=2, type=Path, help=argparse.SUPPRESS)
    parser.add_argument("--build-voice", nargs=3, type=Path, help=argparse.SUPPRESS)
    parser.add_argument("--offline", action="store_true", help="Use only local, verified inputs")
    args = parser.parse_args()
    if args.build_voice:
        build_graph("--build-voice", args.build_voice)
        return
    if args.patch_model:
        patch(*args.patch_model)
        return
    pins = read_pins()
    if args.target == "android":
        android_classes(pins, args.offline)
    elif args.target == "desktop":
        desktop_classes(pins, args.offline)
    else:
        prepare_assets(pins, args.offline)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, FileNotFoundError, subprocess.CalledProcessError, ImportError) as error:
        sys.exit(str(error))
