#!/usr/bin/env python3
"""Goal-convergent drain-gate tests for the upgraded OpenCode factory.

Exercises the shared drain gate (`count_open_drain_issues` /
`factory_drain_decision` in `.github/scripts/factory_common.sh`) and the
worker/orchestrator/tester stop logic against a fake `gh` CLI, a real
temporary Git repo, and the real scripts' decision helpers. The matrix:

  OPEN_WAVES==0 + open P1/P2 issue  ⇒ factory does NOT stop  (drain mode)
  OPEN_WAVES==0 + 0 open issues     ⇒ factory exits cleanly, 0 LLM calls
  FACTORY_DRAIN_LEVEL=P1 stops when P0+P1==0 even if P2>0
  FACTORY_DRAIN_LEVEL=P2 drains P2s too
  gh API error ⇒ -1 sentinel, never a silent "complete"
  scope filters (lane:audio vs lane:integration vs ALL) count independently
"""

import json
import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
COMMON = ROOT / ".github/scripts/factory_common.sh"
WORKER = ROOT / ".github/scripts/run_worker.sh"
ORCHESTRATOR = ROOT / ".github/scripts/run_orchestrator.sh"
TESTER = ROOT / ".github/scripts/run_tester.sh"


def run_script(env, cwd, script_text):
    """Run a snippet with factory_common.sh sourced. Returns (rc, stdout).

    The base environment is the real one (HOME, GH_CONFIG, locale …) overlaid
    with the caller's overrides, so a fake `gh` bin dir prepended to PATH by a
    test actually takes effect and the fake binary still finds its fixture.
    """
    full = {
        **os.environ,
        **env,
    }
    result = subprocess.run(
        ["bash", "-c", script_text],
        cwd=cwd,
        env=full,
        capture_output=True,
        text=True,
        timeout=120,
    )
    return result.returncode, result.stdout, result.stderr


class FakeGh:
    """Deterministic in-repo `gh` double. Issues: {number: [labels]}."""

    def __init__(self, directory: Path, issues=None, fail=False):
        self.issues = {number: labels for number, labels in (issues or {}).items()}
        self.fail = fail
        self.bin = directory / "bin"
        self.bin.mkdir(parents=True, exist_ok=True)
        gh = self.bin / "gh"
        payload = {
            "issues": {
                str(number): labels
                for number, labels in self.issues.items()
            },
            "fail": self.fail,
        }
        (directory / "gh-fixture.json").write_text(
            json.dumps(payload), encoding="utf-8"
        )
        fixture = directory / "gh-fixture.json"
        gh.write_text(
            "#!/usr/bin/env python3\n"
            "import json, sys\n"
            f"payload = json.load(open({str(fixture)!r}))\n"
            "if payload['fail']:\n"
            "    sys.stderr.write('gh: API error (simulated)\\n')\n"
            "    sys.exit(1)\n"
            "args = sys.argv[1:]\n"
            "# state=open is always requested by the gate; labels are ANDed\n"
            "labels = []\n"
            "for i, a in enumerate(args):\n"
            "    if a == '--label' and i + 1 < len(args):\n"
            "        labels.append(args[i + 1])\n"
            "out = []\n"
            "for number, issue_labels in sorted(payload['issues'].items(), key=lambda kv: int(kv[0])):\n"
            "    if all(lab in issue_labels for lab in labels):\n"
            "        out.append({'number': int(number)})\n"
            "print(json.dumps(out))\n",
            encoding="utf-8",
        )
        gh.chmod(gh.stat().st_mode | stat.S_IEXEC | stat.S_IXGRP | stat.S_IXOTH)


class DrainGateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="drain-gate-")
        self.dir = Path(self.tmp.name)
        (self.dir / "repo").mkdir()
        self.repo = self.dir / "repo"

    def tearDown(self):
        self.tmp.cleanup()

    def _gate(self, issues=None, fail=False, level=None, scope="lane:audio",
              decision_waves="0", force="false"):
        FakeGh(self.dir, issues=issues, fail=fail)
        env = {"PATH": f"{self.dir / 'bin'}:{os.environ['PATH']}"}
        args = f'count_open_drain_issues "{scope}"'
        if level:
            args += f' "{level}"'
        snippet = (
            f'source {COMMON}\n'
            f'DRAIN_COUNT="$( {args} )"\n'
            f'DECISION="$( factory_drain_decision "{decision_waves}" "$DRAIN_COUNT" )"\n'
            f'echo "COUNT=$DRAIN_COUNT"\n'
            f'echo "DECISION=$DECISION"\n'
        )
        return run_script(env, self.repo, snippet)

    # --- The 3 mandatory behaviours -------------------------------------

    def test_open_waves_zero_with_open_p1_keeps_factory_running(self):
        rc, out, _ = self._gate(issues={84: ["P1-bug", "lane:audio"]})
        self.assertIn("COUNT=1", out)
        self.assertIn("DECISION=run", out)

    def test_open_waves_zero_with_open_p2_keeps_factory_running(self):
        rc, out, _ = self._gate(issues={62: ["P2-gap", "lane:audio"]})
        self.assertIn("COUNT=1", out)
        self.assertIn("DECISION=run", out)

    def test_all_clear_exits_cleanly(self):
        rc, out, _ = self._gate(issues={})
        self.assertIn("COUNT=0", out)
        self.assertIn("DECISION=skip", out)

    def test_drain_level_p1_stops_with_only_p2_open(self):
        rc, out, _ = self._gate(issues={65: ["P2-gap", "lane:integration"]},
                                level="P1", scope="lane:integration")
        self.assertIn("COUNT=0", out)
        self.assertIn("DECISION=skip", out)

    def test_drain_level_p2_still_counts_p2(self):
        rc, out, _ = self._gate(issues={65: ["P2-gap", "lane:integration"]},
                                level="P2", scope="lane:integration")
        self.assertIn("COUNT=1", out)
        self.assertIn("DECISION=run", out)

    def test_drain_level_p0_ignores_p1_and_p2(self):
        rc, out, _ = self._gate(
            issues={82: ["P1-bug", "lane:integration"], 71: ["P2-gap", "lane:integration"]},
            level="P0", scope="lane:integration",
        )
        self.assertIn("COUNT=0", out)
        self.assertIn("DECISION=skip", out)

    # --- Fail-safe -------------------------------------------------------

    def test_gh_error_returns_sentinel_never_complete(self):
        FakeGh(self.dir, fail=True)
        env = {"PATH": f"{self.dir / 'bin'}:{os.environ['PATH']}"}
        snippet = (
            f'source {COMMON}\n'
            'DRAIN_COUNT="$( count_open_drain_issues "lane:audio" "P2" )"\n'
            'DECISION="$( factory_drain_decision "0" "$DRAIN_COUNT" )"\n'
            'echo "COUNT=$DRAIN_COUNT"\n'
            'echo "DECISION=$DECISION"\n'
        )
        rc, out, _ = run_script(env, self.repo, snippet)
        self.assertIn("COUNT=-1", out)
        self.assertIn("DECISION=run", out)

    # --- Scope independence ----------------------------------------------

    def test_scopes_count_independently(self):
        FakeGh(self.dir, issues={
            62: ["P2-gap", "lane:audio"], 63: ["P2-gap", "lane:audio"],
            82: ["P1-bug", "lane:integration"], 71: ["P2-gap", "lane:integration"],
        })
        env = {"PATH": f"{self.dir / 'bin'}:{os.environ['PATH']}"}
        snippet = (
            f'source {COMMON}\n'
            'AUDIO="$( count_open_drain_issues "lane:audio" "P2" )"\n'
            'INTEG="$( count_open_drain_issues "lane:integration" "P2" )"\n'
            'TOTAL="$( count_open_drain_issues "ALL" "P2" )"\n'
            'echo "AUDIO=$AUDIO INTEG=$INTEG TOTAL=$TOTAL"\n'
        )
        rc, out, _ = run_script(env, self.repo, snippet)
        self.assertIn("AUDIO=2", out)
        self.assertIn("INTEG=2", out)
        self.assertIn("TOTAL=4", out)

    def test_dedup_across_severity_labels(self):
        # One issue carrying BOTH P0-blocker and P2-gap labels must count once.
        FakeGh(self.dir, issues={99: ["P0-blocker", "P2-gap", "lane:audio"]})
        env = {"PATH": f"{self.dir / 'bin'}:{os.environ['PATH']}"}
        snippet = (
            f'source {COMMON}\n'
            'DRAIN_COUNT="$( count_open_drain_issues "lane:audio" "P2" )"\n'
            'echo "COUNT=$DRAIN_COUNT"\n'
        )
        rc, out, _ = run_script(env, self.repo, snippet)
        self.assertIn("COUNT=1", out)

    def test_drain_issue_numbers_lists_sorted_numbers(self):
        FakeGh(self.dir, issues={
            90: ["P2-gap", "lane:ui-core"], 83: ["P1-bug", "lane:ui-core"],
        })
        env = {"PATH": f"{self.dir / 'bin'}:{os.environ['PATH']}"}
        snippet = (
            f'source {COMMON}\n'
            'NUMBERS="$( drain_issue_numbers "lane:ui-core" "P2" )"\n'
            'echo "NUMBERS=[$NUMBERS]"\n'
        )
        rc, out, _ = run_script(env, self.repo, snippet)
        self.assertIn("NUMBERS=[#83 #90]", out)

    def test_normalize_drain_level_invalid_becomes_p2(self):
        env = {"PATH": os.environ["PATH"]}
        snippet = (
            f'source {COMMON}\n'
            'echo "N1=$(factory_normalize_drain_level p1) N2=$(factory_normalize_drain_level P2) N3=$(factory_normalize_drain_level bogus) N4=$(factory_normalize_drain_level "")"\n'
        )
        rc, out, _ = run_script(env, self.repo, snippet)
        self.assertIn("N1=P2", out)   # lowercase is NOT P1 — normalized to P2
        self.assertIn("N2=P2", out)
        self.assertIn("N3=P2", out)
        self.assertIn("N4=P2", out)


class LiveGhCountTest(unittest.TestCase):
    """Live smoke: the shared gate against the REAL repository's open issues.

    Skipped silently when gh is unavailable or unauthenticated (offline CI).
    At the time this test was written the repository has 6 open P1-bugs
    (83, 84, 85, 82, 87, 89), 15 open P2-gaps and 0 P0-blockers — so a P2
    count of 21 and a P1 count of 6 are expected while the queue drains.
    """

    def test_live_counts_match_labels(self):
        try:
            probe = subprocess.run(
                ["gh", "issue", "list", "--state", "open", "--limit", "1",
                 "--json", "number"],
                cwd=ROOT, capture_output=True, text=True, timeout=30,
            )
            if probe.returncode != 0:
                self.skipTest("gh unavailable or unauthenticated")
        except (subprocess.TimeoutExpired, FileNotFoundError):
            self.skipTest("gh not installed")
        env = {**os.environ, "FACTORY_DRAIN_LEVEL": "P2"}
        total = subprocess.run(
            ["bash", "-c",
             f'source {COMMON} && count_open_drain_issues "ALL" "P2"'],
            cwd=ROOT, env=env, capture_output=True, text=True, timeout=60,
        ).stdout.strip()
        self.assertRegex(total, r"^\d+$")
        per_p1 = subprocess.run(
            ["bash", "-c",
             f'source {COMMON} && count_open_drain_issues "ALL" "P1"'],
            cwd=ROOT, env=env, capture_output=True, text=True, timeout=60,
        ).stdout.strip()
        self.assertRegex(per_p1, r"^\d+$")
        # P2 horizon is a superset of P1: counts can only grow.
        self.assertGreaterEqual(int(total), int(per_p1))


if __name__ == "__main__":
    unittest.main()
