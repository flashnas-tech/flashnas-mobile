"""Offline checks for preparing and building the shared FlashNAS client."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from build_client import local_environment
from prepare_client import ROOT, prepare


class ClientInputsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.source = self.root / "client/source"
        self.paths = ["androidApp/example.kt", "iosApp/example.swift"]
        self.manifest = self.root / "client/paths.json"
        for name in self.paths:
            src = self.source / name
            src.parent.mkdir(parents=True, exist_ok=True)
            src.write_text(name)
        self.manifest.write_text(json.dumps(self.paths))

    def test_manifest_covers_all_client_sources_and_ignored_destinations(self):
        paths = json.loads((ROOT / "client/paths.json").read_text())
        source = ROOT / "client/source"
        files = {p.relative_to(source).as_posix() for p in source.rglob("*")
                 if p.is_file() and p.name != ".DS_Store" and "__pycache__" not in p.parts}
        self.assertCountEqual(paths, files)
        ignored = set((ROOT / ".gitignore").read_text().splitlines())
        for name in paths:
            self.assertIn("/" + name, ignored)

    def test_prepare_only_fills_gaps(self):
        prepare(self.root)
        existing = self.root / self.paths[0]
        os.utime(existing, (1234, 1234))
        missing = self.root / self.paths[1]
        missing.unlink()
        prepare(self.root)
        self.assertEqual(existing.stat().st_mtime, 1234)
        self.assertEqual(missing.read_text(), self.paths[1])

    def test_conflict_prevents_even_earlier_missing_copies(self):
        changed = self.root / self.paths[-1]
        changed.parent.mkdir()
        changed.write_text("local edit")
        with self.assertRaisesRegex(SystemExit, self.paths[-1]):
            prepare(self.root)
        self.assertFalse((self.root / self.paths[0]).exists())
        self.assertEqual(changed.read_text(), "local edit")

    def test_unsafe_or_duplicate_paths_are_rejected_before_copying(self):
        for name in ("../other", "/other", "client/source", "iosApp/../other", self.paths[0]):
            with self.subTest(name=name):
                self.manifest.write_text(json.dumps(self.paths + [name]))
                with self.assertRaises(SystemExit):
                    prepare(self.root)
                self.assertFalse((self.root / self.paths[0]).exists())

    def test_linked_target_and_linked_source_are_rejected(self):
        link = self.root / "iosApp"
        link.symlink_to(self.source / "iosApp", target_is_directory=True)
        with self.assertRaises(SystemExit):
            prepare(self.root)
        link.unlink()
        source = self.source / self.paths[1]
        source.unlink()
        source.symlink_to(self.source / self.paths[0])
        with self.assertRaises(SystemExit):
            prepare(self.root)
        self.assertFalse((self.root / self.paths[0]).exists())

    def test_local_build_does_not_inherit_publisher_settings(self):
        names = ("FLASH_CLOUD_BUILD_MATERIAL_FILE", "FLASH_CLOUD_RPC_URL", "CI_MOBILE_DELIVERY_FILE",
                 "CI_ANDROID_KEYSTORE", "ORG_GRADLE_PROJECT_ciSignedRelease", "FLASH_IOS_LOCAL_NATIVE_LOCK")
        with patch.dict(os.environ, {name: "unused" for name in names}, clear=True):
            local_environment()
            self.assertFalse(set(names) & os.environ.keys())


if __name__ == "__main__":
    unittest.main()
