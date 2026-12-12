import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import release


class ReleaseTests(unittest.TestCase):
    def test_tag_matches_both_versions(self):
        self.assertTrue(release.validate("desktop-v" + release.VERSION))
        for tag in ("v" + release.VERSION, "desktop-v0.0.1", "desktop-v1.2.3-beta"):
            with self.assertRaises(ValueError):
                release.validate(tag)

    def test_manifest_lists_only_expected_assets_with_pinned_urls(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            (directory / "secret.key").write_text("never upload")
            for target, (_, ext) in release.TARGETS.items():
                suffixes = [ext, ext + ".sig"]
                if target.startswith("darwin-"):
                    suffixes += [".dmg", ".dmg.sig"]
                for suffix in suffixes:
                    (directory / (release.prefix(target) + suffix)).write_text("test")
            files = release.manifest(directory, release.TARGETS, "notes")
            index = json.loads((directory / "latest.json").read_text())
            self.assertEqual(set(index["platforms"]), set(release.TARGETS))
            self.assertNotIn(directory / "secret.key", files)
            self.assertNotIn("latest/download", str(index["platforms"]))
            for target, entry in index["platforms"].items():
                name = release.prefix(target) + release.TARGETS[target][1]
                self.assertEqual(entry["url"], f"{release.URL}/download/v{release.VERSION}/{name}")
            (directory / (release.prefix("windows-x86_64") + ".exe")).unlink()
            with self.assertRaises(ValueError):
                release.manifest(directory, release.TARGETS, "notes")

    def test_existing_or_newer_release_is_preserved(self):
        for tag in [f"v{release.VERSION}", "v999.0.0"]:
            with patch("release.subprocess.check_output", return_value=tag) as gh:
                with self.assertRaises(ValueError):
                    release.publish([])
                self.assertEqual(gh.call_count, 1)


if __name__ == "__main__":
    unittest.main()
