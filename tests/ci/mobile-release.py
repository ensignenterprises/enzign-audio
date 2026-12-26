"""Exercise release policy with synthetic settings, without building or signing."""
import re
import runpy
import unittest
from io import StringIO
from datetime import date, timedelta
from pathlib import Path

policy = runpy.run_path("tools/mobile-release.py")
settings = policy["settings"]
renewal = policy["check_renewal"]
BASE = {
    "GITHUB_RUN_NUMBER": "52",
    "GITHUB_REF_TYPE": "branch",
    "GITHUB_REF_NAME": "main",
    "TEST_CLIENT_ID": "a" * 32,
    "TEST_REDIRECT_URI": "com.example.test://spotify/callback",
}


class ReleaseTests(unittest.TestCase):
    def test_production_ignores_tester_settings(self):
        for platform in ("android", "ios"):
            for ref in (dict(GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="v1.2.3"),
                        dict(CANDIDATE_VERSION="1.2.3")):
                for apple in ("true", "false"):
                    env = dict(BASE, SIGNING_ENVIRONMENT=f"{platform}-production",
                               ENABLE_APPLE=apple, ENABLE_SPOTIFY_TESTS="true", **ref)
                    values = settings(platform, env)
                    self.assertEqual(values["APPLE_MUSIC_ENABLED"], "YES" if apple == "true" else "NO")
                    self.assertEqual(values["SPOTIFY_CLIENT_ID"], "")
                    self.assertFalse(values.get("SPOTIFY_REDIRECT_URI"))
                    self.assertEqual(values.get("ANDROID_VERSION_NAME", values.get("IOS_MARKETING_VERSION")), "1.2.3")
                    self.assertEqual(values.get("ANDROID_VERSION_CODE", values.get("IOS_BUILD_NUMBER")), "52")

    def test_beta_defaults_off_and_testers_are_isolated(self):
        env = dict(BASE, SIGNING_ENVIRONMENT="android-beta")
        self.assertEqual(settings("android", env)["SPOTIFY_CLIENT_ID"], "")
        self.assertEqual(settings("android", env)["APPLE_MUSIC_ENABLED"], "NO")
        env.update(ENABLE_SPOTIFY_TESTS="true")
        self.assertEqual(settings("android", env)["SPOTIFY_CLIENT_ID"], BASE["TEST_CLIENT_ID"])
        for change in (dict(ENABLE_APPLE="true"), dict(TEST_CLIENT_ID=""),
                       dict(TEST_REDIRECT_URI="bad\nSETTING=value")):
            with self.assertRaises(ValueError):
                settings("android", env | change)

    def test_invalid_candidates_fail_closed(self):
        env = dict(BASE, SIGNING_ENVIRONMENT="ios-production", CANDIDATE_VERSION="1.0.0", ENABLE_APPLE="true")
        for change in (dict(ENABLE_APPLE=""), dict(ENABLE_APPLE="yes"), dict(GITHUB_REF_NAME="other"),
                       dict(CANDIDATE_VERSION="1.0-beta"), dict(SIGNING_ENVIRONMENT="ios-beta"),
                       dict(GITHUB_REF_TYPE="tag", GITHUB_REF_NAME="v1.0.0")):
            with self.assertRaises(ValueError):
                settings("ios", env | change)

    def test_renewal_before_expiry(self):
        today = date(2026, 12, 26)
        renewal(str(today + timedelta(days=91)), today)
        for days in (181, 90, 1, 0, -10):
            with self.assertRaises(ValueError):
                renewal(str(today + timedelta(days=days)), today)
        with self.assertRaises(ValueError):
            renewal("", today)

    def test_merged_manifest(self):
        xml = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"
                    android:versionCode="52" android:versionName="1.0.0" package="com.ensignenterprises.audio">
                    <application android:allowBackup="false">
                        <activity android:name=".spotify.SpotifyRedirectActivity" android:enabled="false" />
                    </application></manifest>"""
        env = settings("android", dict(BASE, CANDIDATE_VERSION="1.0.0", ENABLE_APPLE="true",
                                       SIGNING_ENVIRONMENT="android-production"))
        policy["verify_manifest"](StringIO(xml), env)
        for field in ("allowBackup", "enabled", "versionCode", "versionName", "package"):
            wrong = re.sub(f'{field}="[^"]+"', f'{field}="true"', xml)
            with self.assertRaises(ValueError):
                policy["verify_manifest"](StringIO(wrong), env)

    def test_both_workflows_use_the_policy_and_permanent_id(self):
        for platform in ("android", "ios"):
            workflow = Path(f".github/workflows/{platform}-release.yml").read_text()
            self.assertIn(f"python3 tools/mobile-release.py {platform}", workflow)
            self.assertIn(f"'{platform}-production'", workflow)
            self.assertNotIn("SPOTIFY_CLIENT_ID: ${{", workflow)
        app_id = policy["APP_ID"]
        self.assertIn(f'applicationId = "{app_id}"', Path("apps/android/app/build.gradle.kts").read_text())
        ios = Path("apps/ios/project.yml").read_text()
        self.assertIn(f"PRODUCT_BUNDLE_IDENTIFIER: {app_id}\n", ios)
        self.assertNotIn("SpotifyiOS", ios)

    def test_sdk_and_token_are_ready_for_the_first_gradle_configuration(self):
        workflow = Path(".github/workflows/android-release.yml").read_text()
        for name in ("APPLE_MUSICKIT_SDK_DIR=", "APPLE_MUSIC_DEVELOPER_TOKEN="):
            self.assertLess(workflow.index(name), workflow.index("./gradlew"))
        self.assertLess(workflow.index(":app:prepareKokoro"), workflow.index("Decode upload keystore"))


if __name__ == "__main__":
    unittest.main()
