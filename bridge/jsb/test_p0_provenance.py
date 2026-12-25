"""Tests for the explicit source graph and APK gates."""

from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from build_android import configure_packaging
from build_provenance import EMBEDDED_RECEIPT, INPUT_LIST, build_plan, canonical, verify_committed_inputs
from validate_apk import DEV_MARKER, PRODUCT_CERTIFICATE, validate


def arm64_library(payload):
    header = bytearray(64)
    header[:7] = b"\x7fELF\x02\x01\x01"
    header[16:20] = b"\x03\x00\xb7\x00"
    return bytes(header) + payload


class ProvenanceTests(unittest.TestCase):
    def setUp(self):
        work = Path(__file__).resolve().parents[2] / "work/v5-build-tests"
        work.mkdir(parents=True, exist_ok=True)
        temporary = TemporaryDirectory(dir=work)
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / "app/assets/smoke.txt"
        self.source.parent.mkdir(parents=True)
        self.source.write_text("first", encoding="utf-8")
        self.list = self.root / INPUT_LIST
        self.list.parent.mkdir(parents=True)
        self.input_list(["app/assets/smoke.txt"])

    def input_list(self, files):
        self.list.write_bytes(canonical({"schema": 1, "files": files}))

    def plan(self, profile="dev"):
        return build_plan(self.root, profile, 1, "0.1-p0", {"target": "android"})

    def test_source_changes_are_traced(self):
        old = self.plan()["identity"]
        self.source.write_text("second", encoding="utf-8")
        changed = self.plan()["identity"]
        self.assertNotEqual(old["sourceSha256"], changed["sourceSha256"])
        self.assertNotEqual(old["buildId"], changed["buildId"])

    def test_formal_source_commit_matches_staged_bytes_and_ignores_unlisted_work(self):
        def git(*args):
            return subprocess.run(["git", "-C", str(self.root), *args], check=True, capture_output=True)
        git("init", "-q")
        git("config", "core.autocrlf", "false")
        git("config", "user.name", "RM64 fixture")
        git("config", "user.email", "fixture@example.invalid")
        git("add", "app", "bridge")
        git("commit", "-qm", "source")
        plan = self.plan("product")
        (self.root / "unrelated.txt").write_text("other session")
        self.source.write_text("dirty checkout")
        stage = self.root / "stage"
        for name, content in ((INPUT_LIST, self.list.read_bytes()), ("app/assets/smoke.txt", b"first")):
            dst = stage / name
            dst.parent.mkdir(parents=True, exist_ok=True)
            dst.write_bytes(content)
        self.assertEqual(verify_committed_inputs(self.root, stage, plan), plan["commit"])
        (stage / "app/assets/smoke.txt").write_bytes(b"first\r\n")
        with self.assertRaisesRegex(ValueError, "app/assets/smoke.txt"):
            verify_committed_inputs(self.root, stage, plan)
        self.input_list(["app/assets/smoke.txt", "app/assets/untracked.bin"])
        shutil.copyfile(self.list, stage / INPUT_LIST)
        (stage / "app/assets/smoke.txt").write_bytes(b"first")
        self.source.with_name("untracked.bin").write_bytes(b"not in Git")
        (stage / "app/assets/untracked.bin").write_bytes(b"not in Git")
        with self.assertRaisesRegex(ValueError, "app/assets/untracked.bin"):
            verify_committed_inputs(self.root, stage, self.plan("product"))

    def test_formal_staged_input_check_requires_git(self):
        with self.assertRaisesRegex(ValueError, "require a Git source commit"):
            verify_committed_inputs(self.root, self.root, self.plan("product"))

    def test_android_projection_copies_all_staged_java_including_new_files(self):
        stage = self.root / "stage"
        android = stage / "bridge/jsb/android"
        bridge = android / "src/com/cocos/game"
        bridge.mkdir(parents=True)
        (android / "assets").mkdir()
        (android / "proguard-rules.pro").write_text("")
        (bridge / "Rm64NewFixture.java").write_bytes(b"package com.cocos.game; class Rm64NewFixture {}")
        (self.root / "profile-assets").mkdir()
        app = self.root / "generated/app"
        java = app / "src/com/cocos/game"
        java.mkdir(parents=True)
        (app.parent / "CMakeLists.txt").write_text("project(stock)")
        (app / "build.gradle").write_text('versionCode 1\nversionName "stock"\n')
        (app / "AndroidManifest.xml").write_text(
            '<manifest><application android:usesCleartextTraffic="true"/></manifest>')
        (java / "AppActivity.java").write_text("""public class AppActivity extends CocosActivity {
        void onCreate() { super.onCreate(savedInstanceState); }
        protected void onDestroy() { }
        protected void onPause() { }
        protected void onResume() { }
        void onBackPressed() { super.onBackPressed(); }
        void onActivityResult() { SDKWrapper.shared().onActivityResult(requestCode, resultCode, data); }
        }""")
        configure_packaging(app, self.root, stage,
                            {"profile": "product", "versionCode": 1, "versionName": "fixture"})
        self.assertEqual((java / "Rm64NewFixture.java").read_bytes(), (bridge / "Rm64NewFixture.java").read_bytes())
        self.assertIn("Rm64Online.attach(this, false);", (java / "AppActivity.java").read_text())
        activity = (java / "AppActivity.java").read_text()
        self.assertIn("Rm64LocalRunOwner.recoverAsync(this);", activity)
        self.assertIn("Rm64GameplayOwner.CURRENT.capture(getSurfaceView(), event);", activity)
        self.assertIn("Rm64GameplayOwner.CURRENT.requestPause();", activity)
        self.assertNotIn("Rm64PapaLibrary.recoverOnStartup", activity)
        self.assertIn("android.defaultConfig.minSdkVersion 26", (app / "build.gradle").read_text())
        self.assertIn("-DANDROID_PLATFORM=android-26", (app / "build.gradle").read_text())
        self.assertIn("RM64 requires Android API 26", (app.parent / "CMakeLists.txt").read_text())

    def test_old_source_names_rejected(self):
        for path in ("../RM_Engine_Evidence/file", "core/legacy/file", "framework/file"):
            with self.subTest(path=path):
                self.input_list([path])
                with self.assertRaisesRegex(ValueError, "outside"):
                    self.plan()

    def test_stage_identity_is_bound_to_apk(self):
        self.check_apk("", different_identity=True, expected="does not carry")

    def test_external_inventory_is_bound_to_identity(self):
        plan = self.plan()
        plan["inputs"][0]["sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "source inventory"):
            validate(Path("unused.apk"), plan, Path("aapt2"), Path("apksigner"))

    def test_product_has_no_dev_marker(self):
        self.check_apk("product", dev_marker=True, expected="dev-only")

    def test_product_certificate_is_checked(self):
        self.check_apk("product", signer="a" * 64, expected="certificate does not match")

    def test_dev_and_product_profiles(self):
        self.check_apk("dev", dev_marker=True)
        self.check_apk("product")

    def check_apk(self, profile, *, dev_marker=False, different_identity=False, signer=PRODUCT_CERTIFICATE,
                  expected=None):
        plan = self.plan(profile or "dev")
        identity = plan["identity"]
        apk = self.root / "app.apk"
        with ZipFile(apk, "w") as bundle:
            bundle.writestr(EMBEDDED_RECEIPT, b"{}" if different_identity else canonical(identity))
            bundle.writestr("lib/arm64-v8a/libcocos.so", arm64_library(b"cocos"))
            bundle.writestr("lib/arm64-v8a/librm64classic_bridge.so", arm64_library(b"bridge"))
            if dev_marker:
                bundle.writestr(DEV_MARKER, b"dev")
            bundle.writestr("lib/arm64-v8a/librm64papa_bridge.so", arm64_library(b"papa"))
            bundle.writestr("assets/rm64/library-v5.sql", b"schema")
            bundle.writestr("classes.dex", b"dex\n035\x00fixture")
        badging = (
            f"package: name='{identity['applicationId']}' versionCode='1' versionName='0.1-p0'\n"
            + "sdkVersion:'26'\n"
            + ("application-debuggable\n" if identity["debuggable"] else "")
        )
        certificate = f"Signer #1 certificate SHA-256 digest: {signer}\n"
        with patch("validate_apk.capture", side_effect=[badging, certificate]):
            if expected:
                with self.assertRaisesRegex(ValueError, expected):
                    validate(apk, plan, Path("aapt2"), Path("apksigner"))
            else:
                self.assertEqual(validate(apk, plan, Path("aapt2"), Path("apksigner"))["signerSha256"], signer)


if __name__ == "__main__":
    unittest.main()
