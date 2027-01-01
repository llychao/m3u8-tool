"""Offline tests for the manual release version and source safety gate."""
import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "manual_release.py"
spec = importlib.util.spec_from_file_location("manual_release", SCRIPT)
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


def xml(name, code, package=release.PACKAGE):
    return ('<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
            f'package="{package}" android:versionName="{name}" android:versionCode="{code}">\n'
            '<application android:label="test"/>\n</manifest>\n')


def badging(name, code, package=release.PACKAGE):
    return f"package: name='{package}' versionCode='{code}' versionName='{name}' platformBuildVersionName='13'\n"


class ManualReleaseTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = Path(self.tmp.name)
        self.git("init", "-b", "main")
        self.git("config", "user.name", "Test")
        self.git("config", "user.email", "test@example.invalid")
        self.old = self.commit("2.41", 52)
        self.git("tag", "-a", "v2.41", "-m", "previous")
        self.prior = self.commit("2.43", 54)
        self.git("tag", "v2.43")
        self.main = self.commit("2.43", 54)
        self.git("update-ref", "refs/remotes/origin/main", self.main)
        self.git("update-ref", "refs/remotes/origin/feature/ui", self.old)

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.repo), *args], text=True,
                                       stderr=subprocess.DEVNULL).strip()

    def commit(self, name, code, package=release.PACKAGE):
        (self.repo / "AndroidManifest.xml").write_text(xml(name, code, package))
        self.git("add", "AndroidManifest.xml")
        self.git("commit", "--allow-empty", "-m", name)
        return self.git("rev-parse", "HEAD")

    def plan(self, source="main", tag="", code="", previous="v2.43", old=None):
        return release.plan(self.repo, source, tag, code, previous, old or badging("2.43", 54))

    def test_default_main_and_old_sources_still_upgrade(self):
        for source, commit in (("main",self.main), ("refs/heads/feature/ui",self.old),
                               ("v2.41",self.old), ("refs/tags/v2.41",self.old)):
            with self.subTest(source=source):
                p = self.plan(source)
                self.assertEqual((p["source_sha"],p["tag"],p["code"]),(commit,"v2.44",55))

    def test_source_already_bumped_is_preserved(self):
        newer = self.commit("2.45", 100)
        self.git("update-ref", "refs/remotes/origin/main", newer)
        p = self.plan()
        self.assertEqual((p["tag"],p["code"]),("v2.45",100))

    def test_explicit_and_historical_high_code(self):
        self.commit("2.42", 200)
        self.git("tag", "v2.42")
        p = self.plan("main", "3.0")
        self.assertEqual((p["tag"],p["code"]),("v3.0",201))
        self.assertEqual(self.plan("main","v3.0","210")["code"],210)
        with self.assertRaises(ValueError):
            self.plan("main","v3.0","200")

    def test_reject_duplicate_lower_and_invalid_input(self):
        for tag in ("v2.43","v2.42","v2.44; bad","02.44"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                self.plan(tag=tag)
        for code in ("54","-1","2100000001","a"):
            with self.subTest(code=code), self.assertRaises(ValueError):
                self.plan(code=code)
        for source in ("missing","--help","refs/pull/1/head","main\nfoo"):
            with self.subTest(source=source), self.assertRaises(ValueError):
                self.plan(source=source)

    def test_ambiguous_short_ref(self):
        self.git("tag", "main", self.old)
        with self.assertRaises(ValueError):
            self.plan("main")
        self.assertEqual(self.plan("refs/heads/main")["source_sha"],self.main)
        self.assertEqual(self.plan("refs/tags/main")["source_sha"],self.old)

    def test_verify_old_and_new_apk_and_tag_race(self):
        p = self.plan()
        release.verify_apk(badging("2.44",55), p)
        for old in (badging("2.43",54,"other.app"),badging("2.43",53),badging("2.42",54)):
            with self.assertRaises(ValueError):
                self.plan(old=old)
        for wrong in (badging("2.44",54),badging("2.43",55),badging("2.44",55,"other.app")):
            with self.assertRaises(ValueError):
                release.verify_apk(wrong,p)
        release.verify_unchanged(self.repo,p,"v2.43")
        with self.assertRaises(ValueError):
            release.verify_unchanged(self.repo,p,"v2.41")
        self.git("tag", "v2.44")
        with self.assertRaises(ValueError):
            release.verify_unchanged(self.repo,p,"v2.43")

    def test_manifest_patch_changes_only_version(self):
        p = self.plan()
        path = self.repo / "AndroidManifest.xml"
        before = path.read_text()
        release.patch_manifest(path,p)
        self.assertEqual(path.read_text(),before.replace('versionName="2.43"','versionName="2.44"')
                         .replace('versionCode="54"','versionCode="55"'))
        self.assertEqual(self.git("rev-parse","HEAD"),self.main)
        self.assertEqual(self.git("rev-parse","refs/tags/v2.43"),self.prior)

    def test_patch_legacy_test_assertion_and_explicit_patch_version(self):
        plan=self.plan(tag="v2.44.0")
        self.assertEqual((plan["tag"],plan["version"]),("v2.44.0","2.44.0"))
        path=self.repo/"test.sh"
        path.write_text("grep -q \"versionCode='54'\" app\n")
        release.patch_smoke_version(path,54,plan)
        self.assertIn("versionCode='55'",path.read_text())
        with self.assertRaises(ValueError):
            release.patch_smoke_version(path,54,plan)
        release.verify_apk(badging("2.44.0",55),plan)
        with self.assertRaises(ValueError):
            release.verify_apk(badging("2.44",55),plan)

    def test_invalid_source_package(self):
        bad = self.commit("2.43",54,"different.app")
        self.git("update-ref","refs/remotes/origin/bad",bad)
        with self.assertRaises(ValueError):
            self.plan("bad")


if __name__ == "__main__":
    unittest.main()
