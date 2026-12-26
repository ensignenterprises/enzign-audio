"""Resolve non-secret mobile build settings before any signing steps."""
import os
import re
import sys
import xml.etree.ElementTree as ET
from datetime import date

APP_ID = "com.ensignenterprises.audio"


def settings(platform, env):
    tag = env["GITHUB_REF_TYPE"] == "tag"
    ref = env["GITHUB_REF_NAME"]
    version = env.get("CANDIDATE_VERSION", "")
    if tag:
        if version or not ref.startswith("v"):
            raise ValueError("Use a vX.Y.Z tag without a version override")
        version = ref[1:]
    elif env["GITHUB_REF_TYPE"] != "branch" or ref != "main":
        raise ValueError("Only main or a release tag may sign a mobile build")
    if tag or version:
        if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version):
            raise ValueError("Expected release version X.Y.Z")
    production = bool(version)
    channel = "production" if production else "beta"
    if env["SIGNING_ENVIRONMENT"] != f"{platform}-{channel}":
        raise ValueError("Signing environment does not match the release channel")
    apple = env.get("ENABLE_APPLE", "")
    if apple not in ("true", "false") and (production or apple):
        raise ValueError("Set APPLE_MUSIC_ENABLED to true or false in this environment")
    spotify = not production and env.get("ENABLE_SPOTIFY_TESTS") == "true"
    if spotify and apple == "true":
        raise ValueError("Spotify testing requires an isolated build without Apple Music")
    client = env.get("TEST_CLIENT_ID", "") if spotify else ""
    if spotify and not re.fullmatch("[0-9a-f]{32}", client):
        raise ValueError("Spotify tests require a valid SPOTIFY_CLIENT_ID")
    number = env["GITHUB_RUN_NUMBER"]
    values = {
        "APPLE_MUSIC_ENABLED": "YES" if apple == "true" else "NO",
        "SPOTIFY_CLIENT_ID": client,
        "MOBILE_APP_ID": APP_ID,
        "MOBILE_CHANNEL": channel,
    }
    if platform == "android":
        values["ANDROID_VERSION_CODE"] = number
        values["ANDROID_VERSION_NAME"] = version or f"0.2.0-dev.{number}"
        values["SPOTIFY_REDIRECT_URI"] = env.get("TEST_REDIRECT_URI", "") if spotify else ""
    elif platform == "ios":
        values["IOS_BUILD_NUMBER"] = number
        if version:
            values["IOS_MARKETING_VERSION"] = version
    else:
        raise ValueError("Unknown platform")
    if any("\n" in value or "\r" in value for value in values.values()):
        raise ValueError("A mobile setting contains a line break")
    return values


def verify_manifest(path, env):
    android = "{http://schemas.android.com/apk/res/android}"
    manifest = ET.parse(path).getroot()
    app = manifest.find("application")
    if (manifest.get("package") != APP_ID or
            manifest.get(android + "versionCode") != env["ANDROID_VERSION_CODE"] or
            manifest.get(android + "versionName") != env["ANDROID_VERSION_NAME"]):
        raise ValueError("Unexpected Android application ID or version")
    if app.get(android + "allowBackup") != "false" or app.get(android + "debuggable", "false") != "false":
        raise ValueError("Android release permits backup or debugging")
    if env["MOBILE_CHANNEL"] == "production":
        for activity in app.findall("activity"):
            if (activity.get(android + "name", "").endswith(".SpotifyRedirectActivity") and
                    activity.get(android + "enabled") != "false"):
                raise ValueError("Spotify callback enabled in a production build")


def check_renewal(expiry, today):
    if not expiry:
        raise ValueError("Set ANDROID_MUSICKIT_EXPIRES after the first public Apple Music rollout")
    remaining = (date.fromisoformat(expiry) - today).days
    if remaining > 180:
        raise ValueError("Expiry exceeds the signed token lifetime")
    if remaining <= 90:
        raise ValueError(f"Public Android MusicKit token has {remaining} days left. Ship and verify a Play update.")
    print(f"Public Android MusicKit token has {remaining} days left.")


if __name__ == "__main__":
    mode = sys.argv[1]
    if mode == "manifest":
        verify_manifest(sys.argv[2], os.environ)
    elif mode == "renewal":
        check_renewal(os.environ.get("ANDROID_MUSICKIT_EXPIRES"), date.today())
    else:
        config = settings(mode, os.environ)
        with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as output:
            for key, value in config.items():
                print(f"{key}={value}", file=output)
