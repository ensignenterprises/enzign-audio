#!/usr/bin/env python3
"""Build the CPU library with telemetry disabled, then pair it with pinned JNI."""
import argparse
import hashlib
import os
import runpy
from pathlib import Path
import shutil
import struct
import subprocess
import sys
from types import SimpleNamespace
import zipfile

# The companion script is also invoked directly by Gradle and mise.
tools = Path(__file__).resolve().parent
prepare = SimpleNamespace(**runpy.run_path(str(tools / "prepare-kokoro.py")))
PIN = "fab30a46491a40f5e4c968b80e8a59acbbb91b53"
SOURCE = prepare.OUT / "ort-source"
NATIVE = prepare.OUT / "ort-native"
VERSION = "1.32.0"
ANDROID_ABIS = ("arm64-v8a", "x86_64")


def checkout():
    SOURCE.mkdir(parents=True, exist_ok=True)
    if not (SOURCE / ".git").is_dir():
        subprocess.run(["git", "init", "-q", str(SOURCE)], check=True)
        subprocess.run(["git", "-C", str(SOURCE), "remote", "add", "origin",
                        "https://github.com/microsoft/onnxruntime.git"], check=True)
        if os.name == "nt":
            subprocess.run(["git", "-C", str(SOURCE), "config", "core.longpaths", "true"], check=True)
    git = ["git", "-C", str(SOURCE)]
    if subprocess.run(git + ["cat-file", "-e", PIN], check=False, stderr=subprocess.DEVNULL).returncode:
        subprocess.run(git + ["fetch", "--depth=1", "origin", PIN], check=True)
    subprocess.run(git + ["checkout", "--detach", PIN], check=True)
    subprocess.run(git + ["submodule", "update", "--init", "--recursive", "--depth=1"], check=True)


def verify_elf_alignment(binary, entry):
    if binary[:6] != b"\x7fELF\x02\x01":
        raise ValueError(f"Expected ELF64 LE in {entry}")
    offset = struct.unpack_from("<Q", binary, 32)[0]
    size, count = struct.unpack_from("<HH", binary, 54)
    for index in range(count):
        position = offset + index * size
        kind = struct.unpack_from("<I", binary, position)[0]
        alignment = struct.unpack_from("<Q", binary, position + 48)[0]
        if kind == 1 and alignment < 16384:
            raise ValueError(f"16 KB ELF alignment failed in {entry}")


def verified_library(path, expected):
    return path.is_file() and prepare.sha256(path) == expected


# Keyed by the major installation version (17 is 2022, 18 is 2026).
VISUAL_STUDIO = {"17": "Visual Studio 17 2022", "18": "Visual Studio 18 2026"}


def visual_studio_generator():
    """The CMake generator for the newest installed Visual Studio with C++ tools."""
    root = os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")
    vswhere = Path(root) / "Microsoft Visual Studio" / "Installer" / "vswhere.exe"
    if not vswhere.is_file():
        raise SystemExit(f"Visual Studio was not found ({vswhere} is missing)")
    line = subprocess.run(
        [str(vswhere), "-latest", "-products", "*",
         "-requires", "Microsoft.VisualStudio.Component.VC.Tools.x86.x64",
         "-property", "installationVersion"],
        check=True, capture_output=True, text=True,
    ).stdout.strip()
    major = line.split(".")[0]
    if major not in VISUAL_STUDIO:
        raise SystemExit(f"Unsupported Visual Studio version {line!r}; expected one of {sorted(VISUAL_STUDIO)}")
    return VISUAL_STUDIO[major]


def build(platform):
    windows = platform == "win-x64"
    android = platform in ANDROID_ABIS
    library = "onnxruntime.dll" if windows else "libonnxruntime.so"
    build_dir = prepare.OUT / "ort-build" / platform
    output = NATIVE / platform / library
    stamp = output.with_suffix(".sha256")
    inputs = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    if stamp.is_file():
        cached_inputs, checksum = stamp.read_text().split()
        if cached_inputs == inputs and verified_library(output, checksum):
            return output

    checkout()
    # Hosted Windows images move to new Visual Studio releases over time.
    generator = visual_studio_generator() if windows else "Ninja"
    jobs = min(8, os.cpu_count() or 4)
    command = [
        sys.executable, str(SOURCE / "tools/ci_build/build.py"),
        "--build_dir", str(build_dir), "--config", "Release", "--parallel", str(jobs),
        "--cmake_generator", generator, "--build_shared_lib", "--skip_tests",
        "--no_kleidiai", "--no_telemetry", "--skip_submodule_sync", "--skip_pip_install",
        "--compile_no_warning_as_error", "--target", "onnxruntime",
    ]
    definitions = [
        "FETCHCONTENT_TRY_FIND_PACKAGE_MODE=NEVER",
        "onnxruntime_BUILD_UNIT_TESTS=OFF",
        "onnxruntime_USE_TELEMETRY=OFF",
        "onnxruntime_USE_WINDOWS_TELEMETRY=OFF",
    ]
    if not windows:
        ninja = shutil.which("ninja")
        if not ninja:
            raise FileNotFoundError("Install Ninja before building the native ONNX Runtime")
        definitions.append(f"CMAKE_MAKE_PROGRAM={ninja}")
    if android:
        sdk = Path(os.environ.get("ANDROID_HOME", os.environ.get("ANDROID_SDK_ROOT", "")))
        ndk = os.environ.get("ANDROID_NDK_HOME")
        if not ndk:
            choices = sorted((sdk / "ndk").iterdir(), key=lambda path: tuple(int(i) for i in path.name.split(".")))
            if not choices:
                raise FileNotFoundError(f"No Android NDK installed under {sdk}")
            ndk = str(choices[-1])
        # The pinned Android JNI library imports the NNAPI entry point at load
        # time. Include that symbol even though narration uses the default CPU provider.
        command.extend(["--android", "--use_nnapi", "--android_abi", platform, "--android_api", "29",
                        "--android_sdk_path", str(sdk), "--android_ndk_path", ndk])
        definitions.append("ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")

    subprocess.run(command + ["--cmake_extra_defines", *definitions], cwd=SOURCE, check=True)
    configured = build_dir / "Release"
    cache = (configured / "CMakeCache.txt").read_text()
    for flag in ("onnxruntime_USE_TELEMETRY", "onnxruntime_USE_WINDOWS_TELEMETRY"):
        if f"{flag}:BOOL=OFF" not in cache:
            raise ValueError(f"{flag} was enabled or unverified in {platform}")
    compiled = configured / "Release" / library if windows else configured / library
    payload = compiled.read_bytes()
    if b"OneDsTelemetry" in payload:
        raise ValueError(f"Telemetry code found in the {platform} library")
    if android:
        verify_elf_alignment(payload, str(compiled))
    prepare.write_atomic(output, lambda file: file.write_bytes(payload))
    prepare.write_atomic(stamp, lambda file: file.write_text(f"{inputs} {prepare.sha256(output)}\n"))
    return output


def package_android(pins):
    name = f"onnxruntime-android-{VERSION}.aar"
    aar = prepare.fetch(name, pins[name], False)
    with zipfile.ZipFile(aar) as source:
        for abi in ANDROID_ABIS:
            compiled = build(abi)
            directory = NATIVE / "android-jni" / abi
            prepare.write_atomic(directory / compiled.name, lambda file: shutil.copyfile(compiled, file))
            entry = f"jni/{abi}/libonnxruntime4j_jni.so"
            jni = source.read(entry)
            verify_elf_alignment(jni, entry)
            prepare.write_atomic(directory / "libonnxruntime4j_jni.so", lambda file: file.write_bytes(jni))


def package_desktop(pins):
    platform = "win-x64" if os.name == "nt" else "linux-x64"
    name = f"onnxruntime-{VERSION}.jar"
    stock = prepare.fetch(name, pins[name], False)
    library = build(platform)
    prefix = "ai/onnxruntime/native/"
    jni = "onnxruntime4j_jni.dll" if os.name == "nt" else "libonnxruntime4j_jni.so"

    def package(file):
        with zipfile.ZipFile(stock) as source, zipfile.ZipFile(file, "w", zipfile.ZIP_DEFLATED) as output:
            for entry in source.infolist():
                if not entry.filename.startswith(prefix):
                    output.writestr(entry, source.read(entry))
            output.writestr(f"{prefix}{platform}/{jni}", source.read(f"{prefix}{platform}/{jni}"))
            output.write(library, f"{prefix}{platform}/{library.name}")

    prepare.write_atomic(NATIVE / name, package)


if __name__ == "__main__":
    argument = argparse.ArgumentParser(description=__doc__)
    argument.add_argument("target", choices=["desktop", "android"])
    args = argument.parse_args()
    pins = prepare.read_pins()
    if args.target == "desktop":
        package_desktop(pins)
    else:
        package_android(pins)
