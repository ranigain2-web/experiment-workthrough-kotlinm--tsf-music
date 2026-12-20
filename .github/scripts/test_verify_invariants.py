#!/usr/bin/env python3
"""Regression tests for invariant IDs extracted from JUnit display names."""

import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "verify_invariants",
    ROOT / ".github/scripts/verify_invariants.py",
)
VERIFY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VERIFY)


class JUnitInvariantNamesTest(unittest.TestCase):
    def test_release_link_uses_the_current_repository(self) -> None:
        with patch.dict(os.environ, {"GITHUB_REPOSITORY": "example/music-app"}):
            module = importlib.util.module_from_spec(SPEC)
            SPEC.loader.exec_module(module)

        self.assertEqual(
            "https://github.com/example/music-app/releases/tag/nightly-kotlin-debug",
            module.APK_RELEASE_URL,
        )

    def test_underscores_count_only_passing_canonical_ids(self) -> None:
        with tempfile.TemporaryDirectory(prefix="invariant-junit-") as temporary:
            native = Path(temporary)
            results = native / "core/model/build/test-results/testDebugUnitTest"
            results.mkdir(parents=True)
            (results / "TEST-locks.xml").write_text(
                """<testsuite>
                  <testcase classname="InvariantLocks" name="test_A1_aborted"/>
                  <testcase classname="InvariantLocks" name="D12_crossfade_exact"/>
                  <testcase classname="InvariantLocks" name="F3_palette_wash"/>
                  <testcase classname="InvariantLocks" name="C2_failed"><failure message="expected"/></testcase>
                  <testcase classname="InvariantLocks" name="SHA256_checksum"/>
                  <testcase classname="InvariantLocks" name="C1x_not_an_id"/>
                </testsuite>""",
                encoding="utf-8",
            )

            report = VERIFY.parse_junit_results(
                native,
                {"A1", "D12", "F3", "C1", "C2"},
            )

            self.assertEqual(["A1", "D12", "F3"], report["verified_ids"])
            self.assertEqual(1, report["failed"])
            self.assertEqual(5, report["passed"])
            self.assertEqual(6, report["total"])

    def test_existing_native_tree_without_junit_results_is_not_green(self) -> None:
        with tempfile.TemporaryDirectory(prefix="invariant-empty-") as temporary:
            root = Path(temporary)
            native = root / "native"
            native.mkdir()
            result = subprocess.run(
                [
                    sys.executable,
                    str(ROOT / ".github/scripts/verify_invariants.py"),
                    "--native-dir",
                    str(native),
                    "--report-json",
                    str(root / "report.json"),
                    "--summary-md",
                    str(root / "summary.md"),
                ],
                cwd=ROOT,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(1, result.returncode)
            self.assertIn("no JUnit test cases were found", result.stderr)


if __name__ == "__main__":
    unittest.main()
