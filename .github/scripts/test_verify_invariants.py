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
                  <testcase classname="locks.InvariantLocks" name="test_A1_aborted"/>
                  <testcase classname="locks.InvariantLocks" name="D12_crossfade_exact"/>
                  <testcase classname="locks.InvariantLocks" name="F3_palette_wash"/>
                  <testcase classname="locks.InvariantLocks" name="C2_failed"><failure message="expected"/></testcase>
                  <testcase classname="locks.InvariantLocks" name="SHA256_checksum"/>
                  <testcase classname="locks.InvariantLocks" name="C1x_not_an_id"/>
                </testsuite>""",
                encoding="utf-8",
            )
            # The anti-cheat gate (issue #11) credits an ID only when the
            # passing XML case matches a real Kotlin test source that carries
            # at least one real assertion, so the fixture needs the source too.
            source_dir = native / "core/model/src/test/kotlin/locks"
            source_dir.mkdir(parents=True)
            (source_dir / "InvariantLocks.kt").write_text(
                """package locks

class InvariantLocks {
    @Test
    fun test_A1_aborted() {
        val result1 = 1
        assertEquals(1, result1)
    }

    @Test
    fun D12_crossfade_exact() {
        val result2 = 2
        assertEquals(2, result2)
    }

    @Test
    fun F3_palette_wash() {
        val result3 = 3
        assertEquals(3, result3)
    }

    @Test
    fun C2_failed() {
        val result4 = 4
        assertEquals(4, result4)
    }

    @Test
    fun SHA256_checksum() {
        val result5 = 5
        assertEquals(5, result5)
    }

    @Test
    fun C1x_not_an_id() {
        val result6 = 6
        assertEquals(6, result6)
    }
}
""",
                encoding="utf-8",
            )

            source_methods = VERIFY.extract_test_sources(native)
            # Mirrors main(): the anti-cheat scan marks which test sources
            # carry real assertions before JUnit credit is granted.
            VERIFY.scan_test_sources(native, source_methods)
            report = VERIFY.parse_junit_results(
                native,
                {"A1", "D12", "F3", "C1", "C2"},
                source_methods,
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
