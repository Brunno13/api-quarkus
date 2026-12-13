"""Test the Gitea summary without a network connection."""
from contextlib import redirect_stdout
from importlib import import_module
from io import StringIO
import os
from pathlib import Path
import unittest
from unittest.mock import patch

summary = import_module("aqk5-quality-summary")
EVENTS = {"pull_request": "pr", "push": "push"}
NEW_GATES = ("integration-mongodb", "build-jvm")


class SummaryTest(unittest.TestCase):
    def test_workflow_dependencies(self):
        workflow = Path(".woodpecker/quality-summary.yml").read_text(encoding="utf-8")
        block = workflow.split("depends_on:\n", 1)[1].split("\nsteps:", 1)[0]
        dependencies = [line.strip().removeprefix("- ") for line in block.splitlines() if line.strip()]
        self.assertCountEqual(dependencies, summary.GATES)
        self.assertEqual(len(set(summary.GATES)), 9)
        self.assertNotIn("quality-summary", summary.GATES)
        for gate in NEW_GATES:
            self.assertIn(gate, summary.GATES)

    def test_each_gate_is_required_for_its_own_event(self):
        for event, prefix in EVENTS.items():
            green = {f"ci/woodpecker/{kind}/{gate}": {"status": "success"}
                     for kind in EVENTS.values() for gate in summary.GATES}
            ok, done, report = summary.summarize(green, event)
            self.assertTrue(ok and done)
            self.assertIn("CHECKS=9\nPASSED=9\nFAILED_OR_NOT_SUCCESSFUL=0", report)
            for gate in summary.GATES:
                name = f"ci/woodpecker/{prefix}/{gate}"
                for state in ("missing", "pending", "failure", "error", "skipped", None):
                    with self.subTest(event=event, gate=gate, state=state):
                        states = green.copy()
                        if state == "missing":
                            del states[name]
                        else:
                            states[name] = {"status": state}
                        ok, done, report = summary.summarize(states, event)
                        self.assertFalse(ok)
                        self.assertEqual(done, state not in ("missing", "pending"))
                        self.assertIn("PASSED=8\nFAILED_OR_NOT_SUCCESSFUL=1", report)

    def test_retries_and_latest_result(self):
        for event, prefix in EVENTS.items():
            green = [{"context": f"ci/woodpecker/{prefix}/{gate}", "status": "success"}
                     for gate in summary.GATES]
            for gate in NEW_GATES:
                name = f"ci/woodpecker/{prefix}/{gate}"
                pending = [{"context": name, "status": "pending"}] + green
                failed = [{"context": name, "status": "failure"}] + green
                missing = [row for row in green if row["context"] != name]
                for responses, code in (([missing, missing], 1), ([pending, pending], 1),
                                        ([failed], 1), ([pending, green + failed], 0)):
                    with self.subTest(event=event, gate=gate, code=code), \
                            patch.dict(os.environ, CI_PIPELINE_EVENT=event, CI_COMMIT_SHA="a" * 40), \
                            patch.object(summary, "MAX_ATTEMPTS", 2), patch("time.sleep"), \
                            patch.object(summary, "fetch_statuses", side_effect=responses) as fetch, \
                            redirect_stdout(StringIO()) as output:
                        self.assertEqual(summary.main(), code)
                        self.assertEqual(fetch.call_count, len(responses))
                        self.assertIn("AQK_5_CONSOLIDATED_GATE=" + ("FAIL" if code else "PASS"),
                                      output.getvalue())


if __name__ == "__main__":
    unittest.main()
