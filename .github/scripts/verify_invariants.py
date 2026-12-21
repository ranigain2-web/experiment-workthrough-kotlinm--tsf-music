#!/usr/bin/env python3
"""
Deterministic Anti-Cheat & Invariant Telemetry Gate for TSF-MUSIC Native Kotlin Port.

Runs after `./gradlew testDebugUnitTest assembleDebug` and BEFORE git push:
  1. Scans native/**/src/main/**/*.kt and native/**/src/main/**/*.js for
     forbidden stubs (`TODO(`, `TODO:`, `FIXME`, `NotImplementedError`), a
     one-line `Boolean = false` production stub, forbidden `Random` usage in
     `:core:mindbeat`/`:core:audio`, and silent catch blocks (brace-aware, so
     nested braces, comments and strings are handled correctly).
  2. Scans native/**/src/test/**/*.kt for vacuous/tautological assertions
     (`assertTrue(true)`, `assertFalse(false)`, `assertEquals(x, x)`, ...).
  3. Parses real JUnit XML test results under `native/**/build/test-results/**/*.xml`,
     matches passing test names against the exact 220 invariant IDs in
     `docs/native-port/INVARIANTS.md`, and only credits an ID when the matching
     test source exists and has at least one real assertion (directly or through
     an assertion helper). The test evidence for every credited ID is written to
     `--map-json` (default `/tmp/invariant-map.json`), `--map-md` (default
     `/tmp/invariant-map.md`, or a committed doc such as
     `docs/native-port/INVARIANT_TEST_MAP.md`), and embedded in the report JSON
     under `invariant_map`.
  4. Writes `/tmp/invariant-report.json` and `/tmp/invariant-summary.md`, and
     optionally updates the live telemetry block in `WHATS_NOT_BUILT.md`.

Exit codes:
  0 = clean (or `native/` not yet scaffolded)
  1 = anti-cheat violation, vacuous test assertion, failed JUnit test, or no
      JUnit test cases found
"""

import argparse
import glob
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path


INVARIANTS_DOC = Path("docs/native-port/INVARIANTS.md")
TRACKER_DOC = Path("WHATS_NOT_BUILT.md")
NATIVE_DIR = Path("native")
APK_RELEASE_URL = (
    f"https://github.com/{os.environ.get('GITHUB_REPOSITORY', 'ranigain2-web/experiment-workthrough-kotlinm--tsf-music')}"
    "/releases/tag/nightly-kotlin-debug"
)

START_MARKER = "<!-- TELEMETRY:START -->"
END_MARKER = "<!-- TELEMETRY:END -->"

# Audit-reverted IDs (AUDIT_LOG.md @ 2f31996). A passing display name alone is
# NOT evidence: these IDs remain uncounted until the owning module ships real
# Kotlin code AND a lock test exercising the full clause. Remove an ID from
# this set only in the same commit that restores its [x] in WHATS_NOT_BUILT.md.
# Restored 2026-12-19 with the Android-library migration (P0 #3): E1/E3/E4/
# E5/E8/E9/E12 now have full Kotlin implementations + lock tests on the real
# Android SQLite backend, and A47 has real boot wiring.
# Restored 2026-12-20 (Wave 5 audio integration): A33 now has the real
# HiddenPoWebViewHost (real yt_po_page_engine.js asset + origin/WebView
# lockdown) and YtPoTokenBridge behavioral lock tests (single-flight, 11h
# TTL, timeout, token length, tokenless failure, poisoned reload).
# Restored 2026-12-21 (Wave 7): G8 now has real defensive-parse lock tests on
# the shipped paths — junk-prefix JSON recovery, corrupt ledger KV decoding
# as null, NaN gain ⇒ 1.0, missing loudness ⇒ 0 dB, backward wall clock
# clamped at the decay cap and missing features ⇒ neutral 0.5
# (app G8DefensiveParseTest). No IDs remain reverted.
REVERTED_IDS: set[str] = set()


def load_canonical_invariants(doc_path: Path) -> set[str]:
    if not doc_path.exists():
        return set()
    text = doc_path.read_text(encoding="utf-8", errors="ignore")
    # Match `- A1 · ...` or `- G8 · ...`
    ids = set(re.findall(r"^\s*-\s+([A-G]\d+)\s*[·\-:]", text, flags=re.M))
    if not ids:
        ids = set(re.findall(r"\b([A-G]\d+)\b", text))
    return ids


def strip_line_comment(line: str) -> str:
    idx = line.find("//")
    return line[:idx] if idx != -1 else line


def mask_code(text: str, js: bool = False) -> str:
    """Replace comment and string contents with spaces while preserving offsets/newlines."""
    out = list(text)
    n = len(text)

    def blank(start: int, end: int) -> None:
        for k in range(start, min(end, n)):
            if out[k] != "\n":
                out[k] = " "

    i = 0
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            j = i
            while j < n and text[j] != "\n":
                j += 1
            blank(i, j)
            i = j
        elif c == "/" and i + 1 < n and text[i + 1] == "*":
            j = i + 2
            while j + 1 < n and not (text[j] == "*" and text[j + 1] == "/"):
                j += 1
            j = min(n, j + 2)
            blank(i, j)
            i = j
        elif not js and text.startswith('"""', i):
            j = i + 3
            while j < n and not text.startswith('"""', j):
                j += 1
            j = min(n, j + 3)
            blank(i, j)
            i = j
        elif c in ('"', "'") or (js and c == "`"):
            quote = c
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == quote:
                    j += 1
                    break
                if text[j] == "\n" and quote != "`":
                    break
                j += 1
            blank(i, j)
            i = j
        else:
            i += 1
    return "".join(out)


def find_balanced_end(masked: str, open_idx: int, open_ch: str, close_ch: str) -> int:
    depth = 0
    for i in range(open_idx, len(masked)):
        if masked[i] == open_ch:
            depth += 1
        elif masked[i] == close_ch:
            depth -= 1
            if depth == 0:
                return i
    return len(masked) - 1


def find_silent_catches(text: str, js: bool = False) -> list[dict]:
    """Brace-aware silent-catch detector (handles nested braces/comments/strings)."""
    masked = mask_code(text, js)
    out: list[dict] = []
    for m in re.finditer(r"\bcatch\b", masked):
        i = m.end()
        while i < len(masked) and masked[i].isspace():
            i += 1
        if i < len(masked) and masked[i] == "(":
            close = find_balanced_end(masked, i, "(", ")")
            i = close + 1
            while i < len(masked) and masked[i].isspace():
                i += 1
        if i >= len(masked) or masked[i] != "{":
            continue
        close_brace = find_balanced_end(masked, i, "{", "}")
        body = masked[i + 1 : close_brace]
        if body.replace(";", "").strip() == "":
            lineno = text[: m.start()].count("\n") + 1
            snippet = " ".join(text[m.start() : min(len(text), close_brace + 1)].split())[:120]
            out.append({"line": lineno, "snippet": snippet})
    return out


def scan_main_source_anti_cheat(native_dir: Path) -> list[dict]:
    violations: list[dict] = []
    if not native_dir.exists():
        return violations

    kt_files = sorted(native_dir.glob("**/src/main/**/*.kt"))
    js_files = sorted(native_dir.glob("**/src/main/**/*.js"))
    for path in kt_files + js_files:
        rel = path.as_posix()
        is_js = path.suffix == ".js"
        text = path.read_text(encoding="utf-8", errors="ignore")
        lines = text.splitlines()

        in_block_comment = False
        for lineno, raw_line in enumerate(lines, start=1):
            line = raw_line
            if in_block_comment:
                if "*/" in line:
                    line = line.split("*/", 1)[1]
                    in_block_comment = False
                else:
                    continue
            while "/*" in line:
                before, rest = line.split("/*", 1)
                if "*/" in rest:
                    line = before + rest.split("*/", 1)[1]
                else:
                    line = before
                    in_block_comment = True
                    break

            code = strip_line_comment(line)

            if re.search(r"\bTODO\s*\(", code):
                violations.append({"file": rel, "line": lineno, "rule": "NO_TODO_STUB", "snippet": raw_line.strip()[:120]})
            if re.search(r"\bTODO\s*:|\bFIXME\b", raw_line):
                violations.append({"file": rel, "line": lineno, "rule": "NO_TODO_COMMENT", "snippet": raw_line.strip()[:120]})
            if re.search(r"\bNotImplementedError\b", code):
                violations.append({"file": rel, "line": lineno, "rule": "NO_NOT_IMPLEMENTED", "snippet": raw_line.strip()[:120]})
            # A one-line expression-bodied Boolean function returning the
            # literal `false` is a production no-op stub (e.g. nativePrefetch).
            if re.search(r"\bfun\s+\w+\s*\([^)]*\)\s*:\s*Boolean\s*=\s*false\b", code):
                violations.append({"file": rel, "line": lineno, "rule": "NO_FALSE_STUB", "snippet": raw_line.strip()[:120]})

            # Determinism law: no kotlin.random.Random or java.util.Random in mindbeat/audio main sources
            if ("/core/mindbeat/src/main/" in rel or "/core/audio/src/main/" in rel):
                if re.search(r"\b(kotlin\.random\.Random|java\.util\.Random|ThreadLocalRandom)\b", code):
                    violations.append({"file": rel, "line": lineno, "rule": "DETERMINISM_NO_RANDOM", "snippet": raw_line.strip()[:120]})

        # Catch bodies containing only whitespace/comments/semicolons are silent
        # failures; brace-aware scanning catches nested blocks too.
        for hit in find_silent_catches(text, js=is_js):
            violations.append({
                "file": rel,
                "line": hit["line"],
                "rule": "NO_SILENT_CATCH",
                "snippet": hit["snippet"],
            })

    return violations


def split_top_level_args(args: str) -> list[str]:
    out: list[str] = []
    cur: list[str] = []
    depth = 0
    for ch in args:
        if ch in "([{":
            depth += 1
        elif ch in ")]}":
            depth -= 1
        if ch == "," and depth == 0:
            out.append("".join(cur).strip())
            cur = []
        else:
            cur.append(ch)
    tail = "".join(cur).strip()
    if tail:
        out.append(tail)
    return out


def is_vacuous_assertion(fn: str, args_masked: str) -> bool:
    parts = split_top_level_args(args_masked)
    if fn in ("assertTrue", "assertFalse"):
        if not parts:
            return False
        val = parts[-1].strip()
        return (fn == "assertTrue" and val == "true") or (fn == "assertFalse" and val == "false")
    if fn == "assertEquals" and len(parts) >= 2:
        expected, actual = parts[-2].strip(), parts[-1].strip()
        if expected and expected == actual and re.fullmatch(
            r"[A-Za-z_][\w.]*|\d+L?|true|false|null",
            expected,
        ):
            return True
    if fn == "assertNull" and parts and parts[-1].strip() == "null":
        return True
    if fn == "assertNotNull" and parts and parts[-1].strip() in ("true", "1", "1L"):
        return True
    return False


def assertion_calls(masked_body: str) -> list[dict]:
    calls: list[dict] = []
    for m in re.finditer(r"\b(assert[A-Za-z0-9_]*|verify|fail)\s*\(", masked_body):
        # Ignore local helper declarations (`fun assertFoo(...)`) themselves.
        prefix = masked_body[max(0, m.start() - 16) : m.start()]
        if re.search(r"\bfun\s+$", prefix):
            continue
        open_idx = m.end() - 1
        close_idx = find_balanced_end(masked_body, open_idx, "(", ")")
        args = masked_body[open_idx + 1 : close_idx]
        calls.append({
            "fn": m.group(1),
            "start": m.start(),
            "args": args,
            "vacuous": is_vacuous_assertion(m.group(1), args),
        })
    return calls


def find_annotations_start(mtext: str, fun_start: int, lower: int) -> int:
    k = fun_start
    while True:
        while k > lower and mtext[k - 1].isspace():
            k -= 1
        if k <= lower:
            break
        if mtext[k - 1] == ")":
            depth = 0
            j = k - 1
            while j >= lower:
                if mtext[j] == ")":
                    depth += 1
                elif mtext[j] == "(":
                    depth -= 1
                    if depth == 0:
                        break
                j -= 1
            if j <= lower:
                break
            e = j
            while e > lower and (mtext[e - 1].isalnum() or mtext[e - 1] == "_"):
                e -= 1
            if e == j or e <= lower or mtext[e - 1] != "@":
                break
            k = e - 1
        else:
            e = k
            while e > lower and (mtext[e - 1].isalnum() or mtext[e - 1] == "_"):
                e -= 1
            if e == k or e <= lower or mtext[e - 1] != "@":
                break
            k = e - 1
    return k


def extract_test_sources(native_dir: Path) -> list[dict]:
    """Extract test methods/helpers (class, display name, body offsets) from Kotlin test files."""
    methods: list[dict] = []
    if not native_dir.exists():
        return methods

    for path in sorted(native_dir.glob("**/src/test/**/*.kt")):
        text = path.read_text(encoding="utf-8", errors="ignore")
        mtext = mask_code(text)
        rel = path.as_posix()
        pm = re.search(r"^\s*package\s+([\w.]+)", mtext, re.M)
        pkg = pm.group(1) if pm else ""

        seen_fun_positions: set[int] = set()
        for cm in re.finditer(r"\b(?:class|object)\s+(\w+)", mtext):
            cls = cm.group(1)
            body_open = mtext.find("{", cm.end())
            if body_open == -1:
                continue
            body_close = find_balanced_end(mtext, body_open, "{", "}")
            decls: list[dict] = []
            for fm in re.finditer(r"\bfun\s+(?:<[^>]+>\s*)?(\w+)\s*\(", mtext[body_open + 1 : body_close + 1]):
                fs = body_open + 1 + fm.start()
                if fs in seen_fun_positions:
                    continue
                seen_fun_positions.add(fs)
                rel_prefix = mtext[body_open + 1 : fs]
                depth = rel_prefix.count("{") - rel_prefix.count("}")
                if depth != 0:
                    continue
                ann_start = find_annotations_start(mtext, fs, body_open + 1)
                decls.append({
                    "class": cls,
                    "package": pkg,
                    "name": fm.group(1),
                    "fun_start": fs,
                    "ann_start": ann_start,
                    "file": rel,
                })
            decls.sort(key=lambda d: d["fun_start"])
            for idx, d in enumerate(decls):
                end = decls[idx + 1]["ann_start"] if idx + 1 < len(decls) else body_close
                ann_masked = mtext[d["ann_start"] : d["fun_start"]]
                ann_orig = text[d["ann_start"] : d["fun_start"]]
                dm = re.search(r'@DisplayName\s*\(\s*"((?:[^"\\]|\\.)*)"\s*\)', ann_orig)
                display = dm.group(1) if dm else None
                if display is not None:
                    display = display.replace('\\"', '"').replace("\\\\", "\\")
                methods.append({
                    "class": d["class"],
                    "package": d["package"],
                    "name": d["name"],
                    "display": display,
                    "is_test": bool(re.search(r"@Test\b", ann_masked)),
                    "body": text[d["fun_start"] : end],
                    "body_masked": mtext[d["fun_start"] : end],
                    "body_offset": d["fun_start"],
                    "file": rel,
                    "text": text,
                })
    return methods


def scan_test_sources(native_dir: Path, source_methods: list[dict]) -> tuple[list[dict], dict]:
    """Detect vacuous assertions and compute asserting helpers/tests."""
    violations: list[dict] = []
    for m in source_methods:
        calls = assertion_calls(m["body_masked"])
        for c in calls:
            if not c["vacuous"]:
                continue
            abs_offset = m["body_offset"] + c["start"]
            lineno = m["text"][:abs_offset].count("\n") + 1
            line = m["text"].splitlines()[lineno - 1].strip() if m["text"] else ""
            violations.append({
                "file": m["file"],
                "line": lineno,
                "rule": "NO_VACUOUS_ASSERTION",
                "snippet": f"{m['class']}.{m['name']}: {line[:100]}",
            })

    # A helper/fun asserts if it has a direct real assertion or calls another
    # asserting helper. This keeps helpers like assertCancelled/expectCancellation
    # honest without counting a name alone.
    asserting_names: set[str] = set()
    for m in source_methods:
        calls = assertion_calls(m["body_masked"])
        if any(not c["vacuous"] for c in calls):
            asserting_names.add(m["name"])
            m["has_real_assertion"] = True
        else:
            m["has_real_assertion"] = False

    for _ in range(4):
        changed = False
        for m in source_methods:
            if m.get("has_real_assertion"):
                continue
            body = m["body_masked"]
            for name in asserting_names:
                if re.search(r"\b" + re.escape(name) + r"\s*(?:\(|\{)", body):
                    m["has_real_assertion"] = True
                    asserting_names.add(m["name"])
                    changed = True
                    break
        if not changed:
            break
    return violations, {m["class"] + "." + m["name"]: bool(m.get("has_real_assertion")) for m in source_methods}


def parse_junit_results(
    native_dir: Path,
    canonical_ids: set[str],
    source_methods: list[dict],
) -> dict:
    total = 0
    failed = 0
    skipped = 0
    verified_ids: set[str] = set()
    invariant_map: dict[str, list[dict]] = {}
    rejected_credits: list[dict] = []
    xml_files = sorted(glob.glob(str(native_dir / "**" / "build" / "test-results" / "**" / "*.xml"), recursive=True))
    # Android library modules emit the SAME tests under both `test` and
    # `testDebugUnitTest`; count each (class, method) once (issue #11).
    seen_cases: set[tuple[str, str]] = set()

    lookup: dict[tuple[str, str, str], dict] = {}
    for m in source_methods:
        if not m["is_test"]:
            continue
        pkg = m["package"]
        cls = m["class"]
        lookup[(pkg, cls, m["name"])] = m
        lookup[(pkg, cls, m["name"] + "()")] = m
        if m["display"]:
            lookup[(pkg, cls, "display:" + m["display"])] = m

    def find_test_source(classname: str, test_name: str) -> dict | None:
        parts = classname.split(".")
        if len(parts) < 2:
            return None
        pkg = ".".join(parts[:-1])
        cls = parts[-1].split("$")[0]
        m = (
            lookup.get((pkg, cls, "display:" + test_name))
            or lookup.get((pkg, cls, test_name))
            or lookup.get((pkg, cls, test_name.rstrip("()")))
        )
        if m is None and "$" in parts[-1]:
            m = (
                lookup.get((pkg, cls, "display:" + test_name))
                or lookup.get((pkg, cls, test_name))
            )
        return m

    for xml_file in xml_files:
        try:
            tree = ET.parse(xml_file)
            root = tree.getroot()
        except Exception:
            continue

        for tc in root.iter("testcase"):
            classname = tc.attrib.get("classname", "")
            test_name = tc.attrib.get("name", "")
            key = (classname, test_name)
            if key in seen_cases:
                continue
            seen_cases.add(key)
            total += 1
            has_failure = tc.find("failure") is not None or tc.find("error") is not None
            has_skip = tc.find("skipped") is not None
            if has_failure:
                failed += 1
                continue
            if has_skip:
                skipped += 1
                continue
            # Passing test: extract canonical invariant IDs from name/classname.
            combined = f"{classname} {test_name}"
            ids = re.findall(r"(?<![A-Za-z0-9])([A-G]\d+)(?![A-Za-z0-9/])", combined)
            if not ids:
                continue
            source = find_test_source(classname, test_name)
            for match in ids:
                if match in REVERTED_IDS:
                    continue
                if canonical_ids and match not in canonical_ids:
                    continue
                if source is None:
                    rejected_credits.append({
                        "id": match,
                        "class": classname,
                        "test": test_name,
                        "reason": "no_matching_test_source",
                    })
                    continue
                if not source.get("has_real_assertion"):
                    rejected_credits.append({
                        "id": match,
                        "class": classname,
                        "test": test_name,
                        "source": source["file"],
                        "reason": "test_has_no_real_assertion",
                    })
                    continue
                verified_ids.add(match)
                evidence = invariant_map.setdefault(match, [])
                item = {
                    "class": classname,
                    "test": test_name,
                    "method": source["name"],
                    "source": source["file"],
                }
                if item not in evidence:
                    evidence.append(item)

    passed = max(0, total - failed - skipped)
    return {
        "xml_files": len(xml_files),
        "total": total,
        "passed": passed,
        "failed": failed,
        "skipped": skipped,
        "verified_ids": sorted(verified_ids),
        "invariant_map": {k: invariant_map[k] for k in sorted(invariant_map)},
        "rejected_credits": rejected_credits,
    }


def build_invariant_map_md(canonical_ids: set[str], invariant_map: dict[str, list[dict]]) -> str:
    lines = [
        "# Invariant → Verified Test Map",
        "",
        "Generated by `.github/scripts/verify_invariants.py` from passing JUnit XML and Kotlin test sources.",
        "An invariant is credited only when a passing test names its ID, the matching test source exists,",
        "and that test (or a called assertion helper) contains at least one real assertion.",
        "",
        f"- Credited IDs: `{len(invariant_map)} / {len(canonical_ids) or 220}`",
        "",
    ]
    if not invariant_map:
        lines.append("_No invariants credited._")
        return "\n".join(lines) + "\n"
    lines.extend(["| Invariant | Test source(s) | Passing test(s) |", "|---|---|---|"])
    for inv in sorted(invariant_map, key=lambda x: (x[0], int(x[1:]))):
        entries = invariant_map[inv]
        sources = sorted({e["source"] for e in entries})
        tests = sorted({f"`{e['class']}.{e['method']}` — {e['test']}" for e in entries})
        src_cell = "<br>".join(f"`{s}`" for s in sources)
        test_cell = "<br>".join(t.replace("|", "\\|") for t in tests)
        lines.append(f"| `{inv}` | {src_cell} | {test_cell} |")
    return "\n".join(lines) + "\n"


def make_bar(done: int, total: int, width: int = 12) -> str:
    if total <= 0:
        return "[" + "░" * width + "] 0%"
    ratio = min(1.0, max(0.0, done / total))
    filled = round(ratio * width)
    pct = round(ratio * 100)
    return f"[{'█' * filled}{'░' * (width - filled)}] {pct}%"


def build_summary_md(canonical_ids: set[str], junit: dict, violations: list[dict]) -> str:
    total_inv = len(canonical_ids) or 220
    verified_set = set(junit["verified_ids"])
    done_inv = len(verified_set)
    bar = make_bar(done_inv, total_inv)
    ts = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC")

    prefixes = ["A", "B", "C", "D", "E", "F", "G"]
    slice_parts = []
    for p in prefixes:
        p_total = sum(1 for x in canonical_ids if x.startswith(p))
        p_done = sum(1 for x in verified_set if x.startswith(p))
        slice_parts.append(f"`{p}:{p_done}/{p_total}`")

    cheat_status = "PASS (0 stubs, 0 forbidden RNG)" if not violations else f"FAIL ({len(violations)} violation(s))"
    lines = [
        f"### Live CI Telemetry (`{ts}`)",
        f"- **Verified Invariants (from real JUnit XML):** `{done_inv} / {total_inv}` {bar}",
        f"- **Slice Coverage:** {' · '.join(slice_parts)}",
        f"- **JUnit Suite:** `{junit['passed']} passed` / `{junit['total']} total` (`{junit['failed']} failed`, `{junit['skipped']} skipped` across {junit['xml_files']} XML reports)",
        f"- **Anti-Cheat Gate:** `{cheat_status}`",
        f"- **Latest Debug APK:** [nightly-kotlin-debug Release]({APK_RELEASE_URL})",
    ]
    if violations:
        lines.append("")
        lines.append("#### Anti-Cheat Violations (Blocking Push)")
        for v in violations[:20]:
            lines.append(f"- `{v['file']}:{v['line']}` **[{v['rule']}]** `{v['snippet']}`")
    return "\n".join(lines)


def update_dashboard(tracker_path: Path, summary_md: str) -> None:
    if not tracker_path.exists():
        return
    content = tracker_path.read_text(encoding="utf-8")
    block = f"{START_MARKER}\n{summary_md}\n{END_MARKER}"
    if START_MARKER in content and END_MARKER in content:
        new_content = re.sub(
            re.escape(START_MARKER) + r"[\s\S]*?" + re.escape(END_MARKER),
            lambda _: block,
            content,
            count=1,
        )
    else:
        # Insert right after the first H1 heading line
        parts = content.split("\n", 1)
        new_content = f"{parts[0]}\n\n{block}\n\n{parts[1]}" if len(parts) == 2 else f"{content}\n\n{block}\n"
    tracker_path.write_text(new_content, encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--native-dir", default=str(NATIVE_DIR))
    parser.add_argument("--invariants-doc", default=str(INVARIANTS_DOC))
    parser.add_argument("--tracker-doc", default=str(TRACKER_DOC))
    parser.add_argument("--update-dashboard", action="store_true")
    parser.add_argument("--report-json", default="/tmp/invariant-report.json")
    parser.add_argument("--map-json", default="/tmp/invariant-map.json")
    parser.add_argument("--map-md", default="/tmp/invariant-map.md")
    parser.add_argument("--summary-md", default="/tmp/invariant-summary.md")
    args = parser.parse_args()

    native_dir = Path(args.native_dir)
    canonical_ids = load_canonical_invariants(Path(args.invariants_doc))
    source_methods = extract_test_sources(native_dir)
    test_violations, _ = scan_test_sources(native_dir, source_methods)
    violations = scan_main_source_anti_cheat(native_dir) + test_violations
    junit = parse_junit_results(native_dir, canonical_ids, source_methods)
    summary_md = build_summary_md(canonical_ids, junit, violations)

    report = {
        "canonical_count": len(canonical_ids),
        "verified_count": len(junit["verified_ids"]),
        "junit": junit,
        "invariant_map": junit["invariant_map"],
        "rejected_credits": junit["rejected_credits"],
        "violations": violations,
    }
    Path(args.report_json).write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    Path(args.map_json).write_text(json.dumps(junit["invariant_map"], indent=2) + "\n", encoding="utf-8")
    Path(args.map_md).write_text(build_invariant_map_md(canonical_ids, junit["invariant_map"]), encoding="utf-8")
    Path(args.summary_md).write_text(summary_md + "\n", encoding="utf-8")

    print(summary_md)

    if args.update_dashboard:
        update_dashboard(Path(args.tracker_doc), summary_md)

    if native_dir.exists() and junit["total"] == 0:
        print("ANTI-CHEAT GATE FAILED: no JUnit test cases were found.", file=sys.stderr)
        return 1
    if junit["failed"] > 0:
        print(f"\nANTI-CHEAT GATE FAILED: {junit['failed']} JUnit test(s) failed.", file=sys.stderr)
        return 1
    if violations:
        print(f"\nANTI-CHEAT GATE FAILED: {len(violations)} violation(s) detected.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
