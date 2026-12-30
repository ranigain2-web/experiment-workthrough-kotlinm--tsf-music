#!/usr/bin/env python3
"""Patch the Wazi Code 3.0.0 Linux opencode-cli for POSIX build paths.

The official Bun-compiled `opencode-cli` (v3.0.0) embeds five absolute
Windows build-machine module paths (C:\\Users\\diyon\\...\\focuscode-main...)
in TWO storage forms:

  1. JS literals   — double-backslash escaped, e.g. var __filename="C:\\\\Users\\\\..."
  2. Bun module table entries — raw single-backslash bytes, length-prefixed

On Linux, createRequire(filename) rejects the Windows path
(ERR_INVALID_ARG_VALUE) and `opencode-cli serve` / `run` die at startup.
This script replaces BOTH forms with a valid Linux absolute path under a
shim base directory, keeping the EXACT byte length of every replacement
(in-place patch; extra '/' characters are inserted right after the shim
base — POSIX collapses duplicate slashes so the path stays valid).

Usage:
    wazi_patch_cli.py <path-to-opencode-cli> <shim-base-dir>

The shim base dir must already exist (or be created by the caller); the
photon shim dir must contain photon_rs_bg.wasm for image features.

Exits 0 on success (with a "remaining focuscode-main: 0" assertion),
non-zero on any failure. Idempotent: a binary with no Windows paths left
is reported as already-patched and exits 0.
"""
import os
import re
import sys
from pathlib import Path

WIN_PREFIX = (
    b"C:\\Users\\diyon\\Downloads\\focuscode-main\\focuscode-main"
    b"\\src\\node_modules\\.bun\\"
)

# suffix (after .bun\) -> shim-relative Linux path (appended to shim base)
TARGETS = {
    b"@npmcli+run-script@10.0.4\\node_modules\\@npmcli\\run-script\\lib":
        b"/npmcli/run-script/lib",
    b"@effect+platform-node@4.1.0+cdfe17b7ee0d326d\\node_modules\\@effect"
    b"\\platform-node\\dist\\internal\\http.js":
        b"/effect/platform-node/http.js",
    b"@silvia-odwyer+photon-node@0.3.4\\node_modules\\@silvia-odwyer"
    b"\\photon-node":
        b"/photon-node",
    b"@npmcli+arborist@9.4.0+759ce506b1ed1a42\\node_modules\\@npmcli"
    b"\\arborist\\lib":
        b"/npmcli/arborist/lib",
    b"write-file-atomic@7.0.1\\node_modules\\write-file-atomic\\lib\\index.js":
        b"/wfa/index.js",
}


def pad_to_length(new: bytes, target_len: int, base: bytes) -> bytes:
    """Insert extra '/' right after the shim base so the padded path keeps
    the exact target byte length and stays a valid POSIX path."""
    if len(new) > target_len:
        raise ValueError(
            f"replacement {new!r} longer than target window {target_len}"
        )
    extra = target_len - len(new)
    anchor = base
    idx = new.find(anchor)
    if idx >= 0:
        idx += len(anchor)
    else:
        idx = new.rfind(b"/") + 1
    return new[:idx] + (b"/" * extra) + new[idx:]


def replace_all(data: bytearray, old: bytes, new: bytes) -> int:
    count = 0
    start = 0
    while True:
        idx = bytes(data).find(old, start)
        if idx < 0:
            return count
        data[idx:idx + len(old)] = new
        count += 1
        start = idx + len(old)


def main() -> int:
    try:
        return _run()
    except ValueError as error:
        print(f"patch error: {error}", file=sys.stderr)
        return 2


def _run() -> int:
    if len(sys.argv) != 3:
        print("usage: wazi_patch_cli.py <cli-path> <shim-base-dir>", file=sys.stderr)
        return 2
    cli = Path(sys.argv[1])
    if not cli.is_file():
        print(f"cli not found: {cli}", file=sys.stderr)
        return 2
    shim_base = sys.argv[2].rstrip("/").encode()
    if not shim_base.startswith(b"/"):
        print("shim base must be an absolute path", file=sys.stderr)
        return 2

    data = bytearray(cli.read_bytes())

    remaining_before = len(re.findall(b"focuscode-main", bytes(data)))
    if remaining_before == 0:
        print("already patched: 0 embedded Windows paths remain")
        return 0

    total = 0
    for suffix, rel in TARGETS.items():
        new_path = shim_base + rel
        old_raw = WIN_PREFIX + suffix
        old_js = (
            WIN_PREFIX.replace(b"\\", b"\\\\")
            + suffix.replace(b"\\", b"\\\\")
        )
        n_raw = replace_all(data, old_raw, pad_to_length(new_path, len(old_raw), shim_base))
        n_js = replace_all(data, old_js, pad_to_length(new_path, len(old_js), shim_base))
        label = suffix.split(b"\\")[-1].decode(errors="replace")[:50]
        print(f"{label}: raw={n_raw} js={n_js}")
        total += n_raw + n_js

    remaining = len(re.findall(b"focuscode-main", bytes(data)))
    print(f"remaining focuscode-main: {remaining} (total replacements: {total})")
    if remaining != 0:
        print("some Windows paths remain — refusing to write", file=sys.stderr)
        return 1

    cli.write_bytes(data)
    os.chmod(cli, 0o755)
    print(f"patched {cli}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
