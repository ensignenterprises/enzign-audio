#!/usr/bin/env python3
"""Stage verified Kokoro resources and the platform's pinned JVM runtime."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import importlib.metadata
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
from tempfile import NamedTemporaryFile
import venv
import zipfile

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "out" / "kokoro"
PINS = ROOT / "tools" / "kokoro-pins.txt"
ONNX_VERSION = "1.23.2"
MODEL_HASH = "5eb205d4e97e682cefbaae8050b05644f4b2a3e666bf784b46482c8d871d4461"
PHONES = dict(
    AA="ɑ", AE="æ", AH="ʌ", AO="ɔ", AW="W", AY="I", B="b", CH="ʧ", D="d",
    DH="ð", EH="ɛ", ER="ɜɹ", EY="A", F="f", G="ɡ", HH="h", IH="ɪ",
    IY="i", JH="ʤ", K="k", L="l", M="m", N="n", NG="ŋ", OW="O", OY="Y",
    P="p", R="ɹ", S="s", SH="ʃ", T="t", TH="θ", UH="ʊ", UW="u", V="v",
    W="w", Y="j", Z="z", ZH="ʒ",
)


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
    digest, url = pin
    path = OUT / "downloads" / name
    if path.exists():
        if sha256(path) != digest:
            raise ValueError(f"Wrong SHA-256 for cached {name}")
        return path
    if offline:
        raise FileNotFoundError(path)

    def download(temporary):
        subprocess.run([
            "curl", "-qfsSL", "--proto", "=https", "--proto-redir", "=https",
            "--retry", "3", "--connect-timeout", "20", "--max-time", "240",
            "-o", str(temporary), url,
        ], check=True)
        if sha256(temporary) != digest:
            raise ValueError(f"Wrong SHA-256 for downloaded {name}")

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



def patch_with_checker(source, target, offline):
    try:
        ready = importlib.metadata.version("onnx") == ONNX_VERSION
    except importlib.metadata.PackageNotFoundError:
        ready = False
    if ready:
        patch(source, target)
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
    subprocess.run([str(python), __file__, "--patch-model", str(source), str(target)], check=True)

def phonemes(arpabet):
    for phone in arpabet.split():
        stress = phone[-1] if phone[-1].isdigit() else ""
        if stress in ("1", "2"):
            yield "ˈ" if stress == "1" else "ˌ"
        yield {"AH0": "ə", "ER0": "əɹ"}.get(phone) or PHONES[phone.rstrip("012")]


def dictionary(source, vocab):
    words = {}
    for line in source.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith(";;;"):
            continue
        word, pronunciation = line.partition(" ")[::2]
        word = re.sub(r"\(\d+\)$", "", word)
        phones = "".join(phonemes(pronunciation.split("#", 1)[0]))
        if not phones or not set(phones) <= vocab:
            raise ValueError(f"Dictionary entry has unsupported phones: {word}")
        words.setdefault(word, phones)
    return "".join(f"{word}\t{words[word]}\n" for word in sorted(words))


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
        write_atomic(model, lambda temporary: patch_with_checker(sources["model_quantized.onnx"], temporary, offline))
    write_atomic(resources / "model.sha256", lambda file: file.write_bytes((sha256(model) + "\n").encode()))
    vocab = json.loads(sources["tokenizer.json"].read_bytes())["model"]["vocab"]
    phones = dictionary(sources["cmudict.dict"], set(vocab))
    symbols = "".join(f"{symbol}\t{value}\n" for symbol, value in vocab.items())
    write_atomic(resources / "lexicon.tsv", lambda file: file.write_bytes(phones.encode("utf-8")))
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



def android_runtime(pins, offline):
    name = "onnxruntime-android-1.32.0.aar"
    path = fetch(name, pins[name], offline)
    with zipfile.ZipFile(path) as aar:
        for abi in ("arm64-v8a", "x86_64"):
            for binary in ("libonnxruntime.so", "libonnxruntime4j_jni.so"):
                member = f"jni/{abi}/{binary}"
                with aar.open(member) as elf:
                    header = elf.read(64)
                    if header[:6] != b"\x7fELF\x02\x01":
                        raise ValueError(f"Expected ELF64 LE in {member}")
                    offset = struct.unpack_from("<Q", header, 32)[0]
                    size, count = struct.unpack_from("<HH", header, 54)
                    elf.seek(offset)
                    for _ in range(count):
                        segment = elf.read(size)
                        kind = struct.unpack_from("<I", segment)[0]
                        alignment = struct.unpack_from("<Q", segment, 48)[0]
                        if kind == 1 and alignment < 16384:  # PT_LOAD
                            raise ValueError(f"16 KB ELF alignment failed in {member}")

def desktop_runtime(pins, offline):
    name = "onnxruntime-1.32.0.jar"
    source = fetch(name, pins[name], offline)
    platform = "win-x64" if os.name == "nt" else "linux-x64"
    prefix = "ai/onnxruntime/native/"

    def select_slice(target):
        with zipfile.ZipFile(source) as original, zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as result:
            if not any(name.startswith(prefix + platform + "/") for name in original.namelist()):
                raise ValueError(f"No ONNX Runtime native binaries for {platform}")
            for entry in original.infolist():
                if not entry.filename.startswith(prefix) or entry.filename.startswith(prefix + platform + "/"):
                    result.writestr(entry, original.read(entry))

    write_atomic(OUT / "runtime" / name, select_slice)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["assets", "android", "desktop"], nargs="?", default="assets")
    parser.add_argument("--patch-model", nargs=2, type=Path, help=argparse.SUPPRESS)
    parser.add_argument("--offline", action="store_true", help="Use only local, verified inputs")
    args = parser.parse_args()
    if args.patch_model:
        patch(*args.patch_model)
        return
    pins = {}
    for line in PINS.read_text().splitlines():
        digest, name, url = line.split()
        pins[name] = (digest, url)
    if args.target == "android":
        android_runtime(pins, args.offline)
    elif args.target == "desktop":
        desktop_runtime(pins, args.offline)
    else:
        prepare_assets(pins, args.offline)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, FileNotFoundError, subprocess.CalledProcessError, ImportError) as error:
        sys.exit(str(error))
