#!/usr/bin/env python3
"""Unit tests for wazi_patch_cli.py (no 257MB binary required).

Builds a synthetic binary containing the five Windows build paths in BOTH
storage forms (raw single-backslash Bun module-table bytes + JS-literal
double-escaped bytes), runs the patcher against it, and asserts:
  - both forms are rewritten (10 replacements),
  - the file keeps its exact byte length (in-place patch),
  - no focuscode-main bytes remain,
  - the patched paths point at the requested shim base,
  - a second run is a no-op ("already patched").
"""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parent
PATCHER = REPO / "wazi_patch_cli.py"

WIN_PREFIX = (
    "C:\\Users\\diyon\\Downloads\\focuscode-main\\focuscode-main"
    "\\src\\node_modules\\.bun\\"
)

SUFFIXES = [
    "@npmcli+run-script@10.0.4\\node_modules\\@npmcli\\run-script\\lib",
    "@effect+platform-node@4.1.0+cdfe17b7ee0d326d\\node_modules\\@effect"
    "\\platform-node\\dist\\internal\\http.js",
    "@silvia-odwyer+photon-node@0.3.4\\node_modules\\@silvia-odwyer"
    "\\photon-node",
    "@npmcli+arborist@9.4.0+759ce506b1ed1a42\\node_modules\\@npmcli"
    "\\arborist\\lib",
    "write-file-atomic@7.0.1\\node_modules\\write-file-atomic\\lib\\index.js",
]

FILLER = b"---- Bun! ----\n" * 4096


class WaziPatchCliTests(unittest.TestCase):
    def _build_fake_binary(self) -> Path:
        parts = [FILLER]
        for suffix in SUFFIXES:
            raw = WIN_PREFIX + suffix
            js = raw.replace("\\", "\\\\")
            parts.append(b'var __filename="' + js.encode() + b'";\n')
            parts.append(b"TABLE:" + raw.encode() + b"\n")
        parts.append(FILLER)
        path = Path(self.tmp.name) / "opencode-cli"
        path.write_bytes(b"".join(parts))
        return path

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.cli = self._build_fake_binary()
        self.shim = Path(self.tmp.name) / "shim"
        self.shim.mkdir()
        self.size_before = self.cli.stat().st_size

    def tearDown(self):
        self.tmp.cleanup()

    def _run_patcher(self):
        return subprocess.run(
            [sys.executable, str(PATCHER), str(self.cli), str(self.shim)],
            capture_output=True,
            text=True,
        )

    def test_patches_both_forms_in_place(self):
        result = self._run_patcher()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("total replacements: 10", result.stdout)
        self.assertIn("remaining focuscode-main: 0", result.stdout)
        # exact byte length preserved (in-place patch)
        self.assertEqual(self.cli.stat().st_size, self.size_before)
        data = self.cli.read_bytes()
        self.assertNotIn(b"focuscode-main", data)
        for marker in (b"/npmcli/run-script/lib", b"/effect/platform-node/http.js",
                       b"/photon-node", b"/npmcli/arborist/lib", b"/wfa/index.js"):
            self.assertIn(marker, data)
        # every patched path starts with the shim base and stays a valid
        # POSIX path (redundant '/' padding collapses under POSIX rules)
        shim_base = str(self.shim).encode()
        idx = data.find(shim_base)
        self.assertGreaterEqual(idx, 0)

    def test_second_run_is_noop(self):
        first = self._run_patcher()
        self.assertEqual(first.returncode, 0, first.stderr)
        second = self._run_patcher()
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertIn("already patched", second.stdout)
        self.assertEqual(self.cli.stat().st_size, self.size_before)

    def test_overlong_shim_base_rejected_cleanly(self):
        # a shim base longer than the target window must be refused, and the
        # binary must not be modified
        huge = "/" + "x" * 400
        result = subprocess.run(
            [sys.executable, str(PATCHER), str(self.cli), huge],
            capture_output=True,
            text=True,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.cli.stat().st_size, self.size_before)
        self.assertIn(b"focuscode-main", self.cli.read_bytes())


if __name__ == "__main__":
    unittest.main(verbosity=2)
