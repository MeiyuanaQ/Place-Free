"""Tests for scripts/ai_test.py collection, classification and run control.

Synthetic NeoForge-shaped artifacts cover collection/classification; the timeout
tests launch real, controlled Python process trees (and one unowned Java process)
without touching a user's game. Run with:
    python3 -m unittest scripts.test_ai_test -v
"""

import argparse
import contextlib
import io
import json
import os
import pathlib
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import unittest.mock
import xml.etree.ElementTree as ET

from scripts import ai_test

RUN_ID = "20260101T000000.000000Z-boundary"
TEST_IDS = [test["id"] for test in ai_test.EXPECTED_TESTS]
TEST_ID = TEST_IDS[0]
STRUCTURE = ai_test.EXPECTED_TESTS[0]["structure"]
FAILURE_MESSAGE = "Expected the stone placement to be recorded"
NO_DETAIL_MESSAGE = "GameTest reported a failure without diagnostic detail"


def testcase(test_id, body="", classname=STRUCTURE):
    return f'<testcase name="{test_id}" classname="{classname}" time="0.05">{body}</testcase>'


def other_pass_cases():
    return "".join(testcase(test_id) for test_id in TEST_IDS[1:])


PASS_CASE = "".join(testcase(test_id) for test_id in TEST_IDS)
FAILURE_CASE = (
    testcase(TEST_ID, f'<failure message="{FAILURE_MESSAGE}"/>') + other_pass_cases()
)
SKIPPED_CASE = (
    testcase(TEST_ID, '<skipped message="optional test was not required"/>')
    + other_pass_cases()
)


def suite_xml(inner):
    # JUnitLikeTestReporter nests the real testsuite inside an outer wrapper element.
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<testsuite><testsuite timestamp="2026-01-01T00:00:00Z" time="0.1">'
        + inner
        + "</testsuite></testsuite>\n"
    )


def marker(status="passed", run_id=RUN_ID):
    tests = {test_id: "passed" for test_id in TEST_IDS}
    tests[TEST_ID] = status
    return {"run_id": run_id, "complete": True, "tests": tests}


class ArtifactCase(unittest.TestCase):
    """Shared temporary run directory with synthetic artifact writers."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.run_dir = pathlib.Path(self._tmp.name) / "run"
        self.run_dir.mkdir()

    def write_xml(self, inner):
        (self.run_dir / "gametest.xml").write_text(suite_xml(inner), encoding="utf-8")

    def write_marker(self, status="passed", run_id=RUN_ID):
        (self.run_dir / "completion.json").write_text(json.dumps(marker(status, run_id)), encoding="utf-8")

    def write_marker_text(self, text):
        (self.run_dir / "completion.json").write_text(text, encoding="utf-8")

    def collect(self, run_id=RUN_ID):
        return ai_test.collect_tests(self.run_dir, run_id)

    def passed_run(self):
        self.write_xml(PASS_CASE)
        self.write_marker()


class CollectTests(ArtifactCase):
    def test_complete_pass(self):
        self.passed_run()
        tests, error = self.collect()
        self.assertIsNone(error)
        test = tests[0]
        self.assertEqual(test["status"], "passed")
        self.assertIsNone(test["failure_reason"])
        self.assertEqual(test["steps"][0]["id"], "execute_creative_block_item_is_recorded")
        assertion = test["assertions"][0]
        self.assertEqual(assertion["id"], "placement_recorded")
        self.assertEqual(assertion["status"], "passed")
        self.assertIsNone(assertion["failure_reason"])
        self.assertEqual(test["visual_checks"][0]["status"], "not_applicable")

    def test_failure_maps_to_behavior(self):
        self.write_xml(FAILURE_CASE)
        self.write_marker("behavior_failed")
        tests, error = self.collect()
        self.assertIsNone(error)
        test = tests[0]
        self.assertEqual(test["status"], "behavior_failed")
        self.assertEqual(test["failure_reason"], FAILURE_MESSAGE)
        self.assertEqual(test["assertions"][0]["status"], "behavior_failed")
        self.assertEqual(test["assertions"][0]["failure_reason"], FAILURE_MESSAGE)

    def test_failure_text_fallback(self):
        self.write_xml(
            testcase(TEST_ID, "<failure>detail text</failure>") + other_pass_cases()
        )
        self.write_marker("behavior_failed")
        tests, error = self.collect()
        self.assertIsNone(error)
        self.assertEqual(tests[0]["failure_reason"], "detail text")

    def test_failure_without_detail(self):
        self.write_xml(testcase(TEST_ID, "<failure/>") + other_pass_cases())
        self.write_marker("behavior_failed")
        tests, error = self.collect()
        self.assertIsNone(error)
        self.assertEqual(tests[0]["failure_reason"], NO_DETAIL_MESSAGE)

    def test_skipped_maps_to_not_executed(self):
        self.write_xml(SKIPPED_CASE)
        self.write_marker("not_executed")
        tests, error = self.collect()
        self.assertIsNone(error)
        self.assertEqual(tests[0]["status"], "not_executed")
        self.assertEqual(tests[0]["failure_reason"], "optional test was not required")
        self.assertEqual(tests[0]["assertions"][0]["status"], "not_executed")

    def test_missing_xml(self):
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml missing:"), error)
        self.assertEqual(tests[0]["status"], "not_executed")

    def test_unparseable_xml(self):
        (self.run_dir / "gametest.xml").write_text("<testsuite><oops", encoding="utf-8")
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml unparseable:"), error)
        self.assertEqual(tests[0]["status"], "not_executed")

    def test_missing_testcase(self):
        self.write_xml("")
        self.write_marker()
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml incomplete:"), error)
        self.assertEqual(tests[0]["status"], "not_executed")

    def test_duplicate_testcase(self):
        self.write_xml(PASS_CASE + PASS_CASE)
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml incomplete:"), error)

    def test_unexpected_testcase(self):
        self.write_xml(PASS_CASE + f'<testcase name="rogue_test" classname="{STRUCTURE}"/>')
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml incomplete:"), error)

    def test_classname_mismatch(self):
        self.write_xml(
            testcase(TEST_ID, classname="placefree:wrong_structure") + other_pass_cases()
        )
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml incomplete:"), error)

    def test_missing_marker(self):
        self.write_xml(PASS_CASE)
        tests, error = self.collect()
        self.assertTrue(error.startswith("completion.json missing:"), error)
        self.assertEqual(tests[0]["status"], "passed")

    def test_truncated_marker(self):
        self.write_xml(PASS_CASE)
        self.write_marker_text('{"run_id": "x", "comp')
        tests, error = self.collect()
        self.assertTrue(error.startswith("completion.json invalid:"), error)

    def test_marker_run_id_mismatch(self):
        self.write_xml(PASS_CASE)
        self.write_marker(run_id="some-other-run")
        tests, error = self.collect()
        self.assertTrue(error.startswith("completion.json invalid:"), error)

    def test_marker_not_complete(self):
        self.write_xml(PASS_CASE)
        self.write_marker_text(json.dumps({"run_id": RUN_ID, "complete": False, "tests": {TEST_ID: "passed"}}))
        tests, error = self.collect()
        self.assertTrue(error.startswith("completion.json invalid:"), error)

    def test_marker_id_set_mismatch(self):
        self.write_xml(PASS_CASE)
        self.write_marker_text(json.dumps({"run_id": RUN_ID, "complete": True, "tests": {}}))
        tests, error = self.collect()
        self.assertTrue(error.startswith("completion.json invalid:"), error)

    def test_marker_status_mismatch(self):
        self.write_xml(FAILURE_CASE)
        self.write_marker("passed")
        tests, error = self.collect()
        self.assertTrue(error.startswith("completion.json invalid:"), error)


class ClassifyResult(unittest.TestCase):
    def fresh_tests(self, status="passed"):
        tests = ai_test.new_tests()
        for test in tests:
            test["status"] = status
            for assertion in test["assertions"]:
                assertion["status"] = status
        return tests

    def test_all_green_passes(self):
        self.assertEqual(ai_test.classify_result(0, self.fresh_tests(), None), ("passed", None))

    def test_error_outranks_behavior_failure(self):
        tests = self.fresh_tests("behavior_failed")
        error = "gametest.xml missing: the game produced no test report"
        status, reason = ai_test.classify_result(0, tests, error)
        self.assertEqual(status, "infrastructure_failed")
        self.assertEqual(reason, error)

    def test_infrastructure_test_status(self):
        tests = self.fresh_tests("infrastructure_failed")
        tests[0]["failure_reason"] = "collector crashed"
        status, reason = ai_test.classify_result(0, tests, None)
        self.assertEqual(status, "infrastructure_failed")
        self.assertIn(TEST_ID, reason)

    def test_behavior_failure_with_exit_zero(self):
        status, reason = ai_test.classify_result(0, self.fresh_tests("behavior_failed"), None)
        self.assertEqual(status, "behavior_failed")
        self.assertIn(TEST_ID, reason)

    def test_behavior_failure_with_exit_one(self):
        status, reason = ai_test.classify_result(1, self.fresh_tests("behavior_failed"), None)
        self.assertEqual(status, "behavior_failed")
        self.assertIn(TEST_ID, reason)

    def test_exit_conflict_keeps_passed_tests(self):
        tests = self.fresh_tests()
        status, reason = ai_test.classify_result(23, tests, None)
        self.assertEqual(status, "infrastructure_failed")
        self.assertIn("process exited 23", reason)
        self.assertEqual(tests[0]["status"], "passed")

    def test_not_executed_test(self):
        status, _ = ai_test.classify_result(0, self.fresh_tests("not_executed"), None)
        self.assertEqual(status, "not_executed")

    def test_visual_state_gating(self):
        expected = {
            "passed": "passed",
            "not_applicable": "passed",
            "failed": "behavior_failed",
            "pending": "not_executed",
            "uncertain": "not_executed",
            "not_observed": "not_executed",
            "not_executed": "not_executed",
        }
        for visual_status, overall in expected.items():
            with self.subTest(visual_status=visual_status):
                tests = self.fresh_tests()
                tests[0]["visual_checks"][0]["status"] = visual_status
                status, _ = ai_test.classify_result(0, tests, None)
                self.assertEqual(status, overall)

    def test_deep_copy_isolation(self):
        first = ai_test.new_tests()
        second = ai_test.new_tests()
        first[0]["assertions"][0]["status"] = "passed"
        first[0]["visual_checks"][0]["status"] = "failed"
        self.assertEqual(second[0]["assertions"][0]["status"], "not_executed")
        self.assertEqual(second[0]["visual_checks"][0]["status"], "not_applicable")
        self.assertNotIn("status", ai_test.EXPECTED_TESTS[0])
        self.assertNotIn("status", ai_test.EXPECTED_TESTS[0]["assertions"][0])


class WriteResultTests(ArtifactCase):
    def test_full_schema_pass(self):
        self.passed_run()
        tests, error = self.collect()
        process_tree = {
            "root_pid": 4242,
            "pgid": 4242,
            "members_before_cleanup": [],
            "term_sent": False,
            "kill_sent": False,
        }
        result, result_path = ai_test.write_result(
            self.run_dir,
            RUN_ID,
            0,
            tests,
            error,
            timeout_seconds=300.0,
            process_tree=process_tree,
        )
        self.assertEqual(result["run_id"], RUN_ID)
        self.assertEqual(result["status"], "passed")
        self.assertIsNone(result["failure_reason"])
        self.assertEqual(result["exit_code"], 0)
        self.assertIsNone(result["fault_injection"])
        self.assertEqual(result["timeout_seconds"], 300.0)
        self.assertEqual(result["process_tree"], process_tree)
        self.assertEqual(result["raw_log"], "console.log")
        self.assertEqual(result["junit_xml"], "gametest.xml")
        self.assertEqual(result["completion_marker"], "completion.json")
        self.assertTrue(result["tests"][0]["steps"])
        self.assertEqual(result_path.name, "result.json")
        self.assertEqual(json.loads(result_path.read_text(encoding="utf-8")), result)

    def test_failure_xml_exit_zero_overall_behavior(self):
        self.write_xml(FAILURE_CASE)
        self.write_marker("behavior_failed")
        tests, error = self.collect()
        result, _ = ai_test.write_result(self.run_dir, RUN_ID, 0, tests, error)
        self.assertEqual(result["status"], "behavior_failed")
        self.assertEqual(result["tests"][0]["status"], "behavior_failed")
        self.assertEqual(result["tests"][0]["assertions"][0]["status"], "behavior_failed")
        self.assertEqual(result["tests"][0]["failure_reason"], FAILURE_MESSAGE)

    def test_failure_xml_exit_one_overall_behavior(self):
        self.write_xml(FAILURE_CASE)
        self.write_marker("behavior_failed")
        tests, error = self.collect()
        result, _ = ai_test.write_result(self.run_dir, RUN_ID, 1, tests, error)
        self.assertEqual(result["status"], "behavior_failed")
        self.assertEqual(result["tests"][0]["status"], "behavior_failed")

    def test_abnormal_exit_missing_artifacts(self):
        tests, error = self.collect()
        result, _ = ai_test.write_result(self.run_dir, RUN_ID, 1, tests, error)
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertEqual(result["failure_reason"], error)
        self.assertNotEqual(result["status"], "passed")

    def test_fault_injection_recorded(self):
        self.passed_run()
        tests, error = self.collect()
        result, _ = ai_test.write_result(self.run_dir, RUN_ID, 0, tests, error, fault_injection="missing-result")
        self.assertEqual(result["fault_injection"], "missing-result")
        self.assertNotIn("visual_handoff", result)

    def test_visual_handoff_is_written_only_when_given(self):
        self.passed_run()
        tests, error = self.collect()
        handoff = {
            "dwell_seconds": 3.0,
            "dwell_ticks": 60,
            "static_hold": "until_user_closes_window",
        }
        result, _ = ai_test.write_result(
            self.run_dir, RUN_ID, 0, tests, error, visual_handoff=handoff
        )
        self.assertEqual(result["visual_handoff"], handoff)


class ArtifactInjectionTests(ArtifactCase):
    def test_missing_result(self):
        self.passed_run()
        ai_test.apply_artifact_injection(self.run_dir, "missing-result")
        self.assertFalse((self.run_dir / "gametest.xml").exists())
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml missing:"), error)

    def test_incomplete_result(self):
        self.passed_run()
        ai_test.apply_artifact_injection(self.run_dir, "incomplete-result")
        ET.parse(self.run_dir / "gametest.xml")  # still parseable, just missing the required testcase
        tests, error = self.collect()
        self.assertTrue(error.startswith("gametest.xml incomplete:"), error)
        self.assertEqual(tests[0]["status"], "not_executed")

    def test_missing_completion(self):
        self.passed_run()
        ai_test.apply_artifact_injection(self.run_dir, "missing-completion")
        self.assertFalse((self.run_dir / "completion.json").exists())
        tests, error = self.collect()
        self.assertTrue(error.startswith("completion.json missing:"), error)

    def test_game_side_modes_leave_artifacts(self):
        for mode in (None, "assertion-failure", "abnormal-exit", "timeout", "exit-conflict"):
            with self.subTest(mode=mode):
                self.passed_run()
                ai_test.apply_artifact_injection(self.run_dir, mode)
                self.assertTrue((self.run_dir / "gametest.xml").is_file())
                self.assertTrue((self.run_dir / "completion.json").is_file())
                tests, error = self.collect()
                self.assertIsNone(error)

    def test_injection_failure_is_infrastructure(self):
        with self.assertRaises(FileNotFoundError):
            ai_test.apply_artifact_injection(self.run_dir, "missing-result")
        error = "fault injection missing-result failed: file gone"
        result, _ = ai_test.write_result(self.run_dir, RUN_ID, 0, ai_test.new_tests(), error)
        self.assertEqual(result["status"], "infrastructure_failed")


class QuietOutputTests(unittest.TestCase):
    def test_quiet_mode_keeps_diagnostics_in_log_and_prints_one_summary(self):
        expected_console = "AssertionError: expected failure\nTraceback: expected failure\n"
        process = unittest.mock.Mock()
        process.pid = 4242
        process.stdout = io.StringIO(expected_console)
        process.wait.return_value = 0
        passed_tests = ai_test.new_tests()
        for test in passed_tests:
            test["status"] = "passed"
            for assertion in test["assertions"]:
                assertion["status"] = "passed"

        with tempfile.TemporaryDirectory() as tmp:
            run_dir = pathlib.Path(tmp) / "run"
            run_dir.mkdir()
            output = io.StringIO()
            with (
                unittest.mock.patch.object(ai_test, "new_run_dir", return_value=(RUN_ID, run_dir)),
                unittest.mock.patch.object(ai_test.subprocess, "Popen", return_value=process),
                unittest.mock.patch.object(ai_test, "collect_tests", return_value=(passed_tests, None)),
                contextlib.redirect_stdout(output),
            ):
                exit_code = ai_test.run_gametest(quiet=True)

            self.assertEqual(exit_code, 0)
            lines = output.getvalue().splitlines()
            self.assertEqual(len(lines), 1)
            prefix = "AI_TEST_RESULT "
            self.assertTrue(lines[0].startswith(prefix), lines[0])
            summary = json.loads(lines[0][len(prefix):])
            self.assertEqual(summary["run_id"], RUN_ID)
            self.assertEqual(summary["status"], "passed")
            self.assertIsNone(summary["failure_reason"])
            self.assertEqual(summary["exit_code"], 0)
            self.assertEqual(summary["timeout_seconds"], ai_test.DEFAULT_TIMEOUT_SECONDS)
            self.assertEqual(summary["result"], str(run_dir / "result.json"))
            self.assertEqual(summary["log"], str(run_dir / "console.log"))
            self.assertEqual(
                summary["assertions"],
                {
                    "total": sum(len(t["assertions"]) for t in passed_tests),
                    "passed": sum(len(t["assertions"]) for t in passed_tests),
                    "pending": 0,
                    "failed_ids": [],
                },
            )
            self.assertEqual(
                summary["visual_checks"],
                {
                    "total": sum(len(t["visual_checks"]) for t in passed_tests),
                    "passed": 0,
                    "pending": 0,
                    "failed_ids": [],
                },
            )
            self.assertEqual((run_dir / "console.log").read_text(encoding="utf-8"), expected_console)


class QuietSummaryItemTests(unittest.TestCase):
    """The quiet summary reports item counts and failed IDs without result.json spelunking."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.run_dir = pathlib.Path(self._tmp.name) / "run"
        self.run_dir.mkdir()

    def quiet_summary(self, tests):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            ai_test.finish_run(
                self.run_dir,
                RUN_ID,
                0,
                tests,
                None,
                quiet=True,
                timeout_seconds=60,
                log_path=self.run_dir / "console.log",
            )
        lines = output.getvalue().splitlines()
        self.assertEqual(len(lines), 1)
        prefix = "AI_TEST_RESULT "
        self.assertTrue(lines[0].startswith(prefix), lines[0])
        return json.loads(lines[0][len(prefix):])

    def test_all_passed_assertions_are_counted(self):
        tests = ai_test.new_tests()
        for test in tests:
            test["status"] = "passed"
            for assertion in test["assertions"]:
                assertion["status"] = "passed"
        summary = self.quiet_summary(tests)
        total = sum(len(test["assertions"]) for test in tests)
        self.assertEqual(
            summary["assertions"],
            {"total": total, "passed": total, "pending": 0, "failed_ids": []},
        )
        self.assertEqual(
            summary["visual_checks"],
            {
                "total": sum(len(test["visual_checks"]) for test in tests),
                "passed": 0,
                "pending": 0,
                "failed_ids": [],
            },
        )

    def test_pending_visual_checks_are_counted(self):
        tests = ai_test.new_tests(ai_test.EXPECTED_VISUAL_TESTS)
        test = tests[0]
        test["status"] = "passed"
        ai_test.set_assertion_statuses(test, "passed")
        for check in test["visual_checks"]:
            check["status"] = "pending"
        summary = self.quiet_summary(tests)
        self.assertEqual(
            summary["visual_checks"],
            {
                "total": len(test["visual_checks"]),
                "passed": 0,
                "pending": len(test["visual_checks"]),
                "failed_ids": [],
            },
        )
        self.assertEqual(
            summary["assertions"],
            {"total": 1, "passed": 1, "pending": 0, "failed_ids": []},
        )

    def test_failed_visual_ids_keep_manifest_order_and_exclude_other_statuses(self):
        tests = ai_test.new_tests(ai_test.EXPECTED_VISUAL_TESTS)
        test = tests[0]
        for check, status in zip(
            test["visual_checks"], ["failed", "passed", "pending", "failed", "passed"]
        ):
            check["status"] = status
        summary = self.quiet_summary(tests)
        self.assertEqual(
            summary["visual_checks"],
            {
                "total": 5,
                "passed": 2,
                "pending": 1,
                "failed_ids": ["initial_world_view", "second_turn_visible"],
            },
        )

    def test_behavior_failed_assertion_ids_follow_manifest_order_across_tests(self):
        tests = ai_test.new_tests()
        for index, test in enumerate(tests):
            test["assertions"][0]["status"] = "behavior_failed" if index % 2 == 0 else "passed"
        summary = self.quiet_summary(tests)
        self.assertEqual(
            summary["assertions"],
            {
                "total": len(tests),
                "passed": len(tests) // 2,
                "pending": 0,
                "failed_ids": [
                    tests[i]["assertions"][0]["id"] for i in range(0, len(tests), 2)
                ],
            },
        )

    def test_empty_test_list_reports_zero_counts(self):
        summary = self.quiet_summary([])
        empty = {"total": 0, "passed": 0, "pending": 0, "failed_ids": []}
        self.assertEqual(summary["assertions"], empty)
        self.assertEqual(summary["visual_checks"], empty)


class GametestPreparationTests(unittest.TestCase):
    """Missing world inputs fail structurally instead of escaping as a traceback."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.tmp = pathlib.Path(self._tmp.name)
        self.runs_dir = self.tmp / "runs"
        self.runs_dir.mkdir()

    def test_missing_template_is_structured_infrastructure_failure(self):
        output = io.StringIO()
        popen = unittest.mock.Mock(
            side_effect=AssertionError("no game process may be launched")
        )
        with (
            unittest.mock.patch.object(ai_test, "RUNS_DIR", self.runs_dir),
            unittest.mock.patch.object(ai_test, "TEMPLATE", self.tmp / "missing.snbt"),
            unittest.mock.patch.object(ai_test.subprocess, "Popen", popen),
            unittest.mock.patch.object(sys, "argv", ["ai_test.py", "gametest", "--quiet"]),
            contextlib.redirect_stdout(output),
        ):
            with self.assertRaises(SystemExit) as raised:
                ai_test.main()

        self.assertEqual(raised.exception.code, 1)
        self.assertEqual(popen.call_count, 0)
        run_dirs = list(self.runs_dir.iterdir())
        self.assertEqual(len(run_dirs), 1)
        run_dir = run_dirs[0]
        result = json.loads((run_dir / "result.json").read_text(encoding="utf-8"))
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertIn("failed to prepare GameTest world:", result["failure_reason"])
        self.assertIn("missing.snbt", result["failure_reason"])
        self.assertIsNone(result["exit_code"])
        self.assertIsNone(result["process_tree"])
        self.assertIsNone(result["junit_xml"])
        self.assertEqual(result["tests"][0]["status"], "not_executed")
        log = (run_dir / "console.log").read_text(encoding="utf-8")
        self.assertIn("failed to prepare GameTest world:", log)


PARENT_SCRIPT = """\
import pathlib
import subprocess
import sys
import time

ready, child_ready, term_marker, mode, child_script = sys.argv[1:6]
child = subprocess.Popen([sys.executable, child_script, child_ready, term_marker, mode])
deadline = time.monotonic() + 20
while not pathlib.Path(child_ready).exists():
    if time.monotonic() > deadline:
        raise SystemExit("child never became ready")
    time.sleep(0.01)
pathlib.Path(ready).write_text(str(child.pid))
while True:
    time.sleep(0.5)
"""

ESCAPED_PARENT_SCRIPT = """\
import pathlib
import subprocess
import sys
import time

ready, child_ready, term_marker, mode, child_script = sys.argv[1:6]
child = subprocess.Popen(
    [sys.executable, child_script, child_ready, term_marker, mode],
    start_new_session=True,
)
deadline = time.monotonic() + 20
while not pathlib.Path(child_ready).exists():
    if time.monotonic() > deadline:
        raise SystemExit("child never became ready")
    time.sleep(0.01)
pathlib.Path(ready).write_text(str(child.pid))
"""

EXITING_PARENT_SCRIPT = """\
import pathlib
import subprocess
import sys
import time

ready, child_ready, term_marker, mode, child_script = sys.argv[1:6]
child = subprocess.Popen(
    [sys.executable, child_script, child_ready, term_marker, mode],
    stdout=subprocess.DEVNULL,
    stderr=subprocess.DEVNULL,
)
deadline = time.monotonic() + 20
while not pathlib.Path(child_ready).exists():
    if time.monotonic() > deadline:
        raise SystemExit("child never became ready")
    time.sleep(0.01)
pathlib.Path(ready).write_text(str(child.pid))
"""

FAKE_GAME_PROCESS_SCRIPT = """\
import json
import pathlib
import sys
import time

job = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
run_dir = pathlib.Path(job["run_dir"])
task = job["task"]
if task == "runGameTestServer":
    (run_dir / "gametest.xml").write_text(job["gametest_xml"], encoding="utf-8")
    (run_dir / "completion.json").write_text(job["completion_marker"], encoding="utf-8")
elif task == "runClientSmokeWorldInit":
    save = run_dir / "game" / "saves" / job["world_id"]
    save.mkdir(parents=True, exist_ok=True)
    if job["write_level_data"]:
        (save / "level.dat").write_bytes(b"level")
    (run_dir / "world-init.json").write_text(job["world_init_marker"], encoding="utf-8")
elif task == "runClientSmoke":
    (run_dir / "completion.json").write_text(job["completion_marker"], encoding="utf-8")
    print(job["client_evidence"], flush=True)
elif task == "runClientVisualSmoke":
    if job["visual_mode"] == "stall-before-marker":
        time.sleep(job["stall_seconds"])
    (run_dir / "completion.json").write_text(job["completion_marker"], encoding="utf-8")
    print(job["client_evidence"], flush=True)
    print(job["visual_evidence"], flush=True)
    if job["visual_mode"] == "hold":
        time.sleep(job["hold_seconds"])
else:
    raise SystemExit(f"unexpected task {task}")
if job["failure_log"]:
    print(job["failure_log"], flush=True)
print(job["log_line"], flush=True)
raise SystemExit(job["process_exit_code"])
"""

CHILD_SCRIPT = """\
import pathlib
import signal
import sys
import time

ready, term_marker, mode = sys.argv[1:4]


def on_term(signum, frame):
    pathlib.Path(term_marker).write_text("SIGTERM\\n")
    sys.exit(0)


if mode == "ignore-term":
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
else:
    signal.signal(signal.SIGTERM, on_term)
pathlib.Path(ready).write_text("ready\\n")
while True:
    time.sleep(0.5)
"""

JAVA_SCRIPT = """\
import java.nio.file.Files;
import java.nio.file.Path;

public class UnownedSleep {
    public static void main(String[] args) throws Exception {
        Files.writeString(Path.of(args[0]), "ready");
        Thread.sleep(60000);
    }
}
"""

RELEASED_ESCAPE_SCRIPT = """\
import pathlib
import subprocess
import sys
import time

marker, pid_file, child_script = sys.argv[1:4]
child = subprocess.Popen(
    [sys.executable, child_script, pid_file + ".ready", pid_file + ".term", "term"],
    start_new_session=True,
)
deadline = time.monotonic() + 20
while not pathlib.Path(pid_file + ".ready").exists():
    if time.monotonic() > deadline:
        raise SystemExit("child never became ready")
    time.sleep(0.01)
pathlib.Path(pid_file).write_text(str(child.pid))
pathlib.Path(marker).write_text("{}")
"""


def wait_for_file(path, proc=None, timeout=20.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if path.exists():
            return
        if proc is not None and proc.poll() is not None:
            raise AssertionError(f"process exited with {proc.returncode} before ready file {path}")
        time.sleep(0.01)
    raise AssertionError(f"ready file never appeared: {path}")


def pid_running(pid):
    return ai_test.process_state(pid) not in (None, "Z")


def wait_pid_stopped(pid, timeout=10.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if not pid_running(pid):
            return
        time.sleep(0.02)
    raise AssertionError(f"pid {pid} is still running")


class TimeoutProcessTests(unittest.TestCase):
    """Real controlled process trees under the real controller timeout path."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.tmp = pathlib.Path(self._tmp.name)
        self.runs_dir = self.tmp / "runs"
        self.runs_dir.mkdir()

    def write_helpers(self):
        parent_script = self.tmp / "parent.py"
        escaped_parent_script = self.tmp / "escaped-parent.py"
        exiting_parent_script = self.tmp / "exiting-parent.py"
        child_script = self.tmp / "child.py"
        parent_script.write_text(PARENT_SCRIPT, encoding="utf-8")
        escaped_parent_script.write_text(ESCAPED_PARENT_SCRIPT, encoding="utf-8")
        exiting_parent_script.write_text(EXITING_PARENT_SCRIPT, encoding="utf-8")
        child_script.write_text(CHILD_SCRIPT, encoding="utf-8")
        return parent_script, escaped_parent_script, exiting_parent_script, child_script

    def run_controlled(
        self, mode="term", timeout_seconds=0.2, shutdown_grace_seconds=1.0, inject="timeout"
    ):
        parent_script, escaped_parent_script, exiting_parent_script, child_script = (
            self.write_helpers()
        )
        if mode == "escape":
            parent_script = escaped_parent_script
        elif mode == "exiting":
            parent_script = exiting_parent_script
        ready = self.tmp / "ready"
        child_ready = self.tmp / "child-ready"
        term_marker = self.tmp / "term-marker"
        real_popen = subprocess.Popen
        launched = []

        def launch(cmd, **kwargs):
            self.assertEqual(cmd[:2], ["./gradlew", "--no-daemon"], cmd)
            proc = real_popen(
                [
                    sys.executable,
                    str(parent_script),
                    str(ready),
                    str(child_ready),
                    str(term_marker),
                    mode,
                    str(child_script),
                ],
                **kwargs,
            )
            launched.append(proc)
            try:
                wait_for_file(ready, proc)
            except BaseException:
                proc.kill()
                proc.wait()
                raise
            return proc

        def cleanup():
            for proc in launched:
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    pass
                # The controller skips close_stdout while a reader may be blocked;
                # once the tree is dead the fixture must close the pipe itself.
                proc.stdout.close()

        self.addCleanup(cleanup)
        output = io.StringIO()
        with (
            unittest.mock.patch.object(ai_test, "RUNS_DIR", self.runs_dir),
            unittest.mock.patch.object(ai_test.subprocess, "Popen", side_effect=launch),
            contextlib.redirect_stdout(output),
        ):
            exit_code = ai_test.run_gametest(
                inject=inject,
                quiet=True,
                timeout_seconds=timeout_seconds,
                shutdown_grace_seconds=shutdown_grace_seconds,
            )

        run_dirs = list(self.runs_dir.iterdir())
        self.assertEqual(len(run_dirs), 1, run_dirs)
        run_dir = run_dirs[0]
        result = json.loads((run_dir / "result.json").read_text(encoding="utf-8"))
        log = (run_dir / "console.log").read_text(encoding="utf-8")
        return exit_code, result, log, ready, term_marker

    def test_timeout_requests_graceful_exit_and_records_whole_tree(self):
        exit_code, result, log, ready, term_marker = self.run_controlled()
        self.assertEqual(exit_code, 1)
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertIn("timeout after 0.2 seconds", result["failure_reason"])
        self.assertEqual(result["fault_injection"], "timeout")
        tree = result["process_tree"]
        root_pid = tree["root_pid"]
        child_pid = int(ready.read_text(encoding="utf-8"))
        self.assertEqual(tree["pgid"], root_pid)
        self.assertTrue(tree["term_sent"])
        self.assertFalse(tree["kill_sent"])
        self.assertEqual(term_marker.read_text(encoding="utf-8").strip(), "SIGTERM")
        wait_pid_stopped(root_pid)
        wait_pid_stopped(child_pid)
        self.assertIn("AI_TEST_TIMEOUT", log)
        self.assertIn("SIGTERM", log)
        members = tree["members_before_cleanup"]
        self.assertLessEqual({root_pid, child_pid}, {member["pid"] for member in members})
        for member in members:
            self.assertEqual(set(member), {"pid", "ppid", "pgid"})
            self.assertTrue(all(isinstance(value, int) for value in member.values()), member)

    def test_sigkill_after_graceful_exit_is_ignored(self):
        exit_code, result, log, ready, _ = self.run_controlled(
            mode="ignore-term", shutdown_grace_seconds=0.1
        )
        self.assertEqual(exit_code, 1)
        self.assertEqual(result["status"], "infrastructure_failed")
        tree = result["process_tree"]
        root_pid = tree["root_pid"]
        child_pid = int(ready.read_text(encoding="utf-8"))
        wait_pid_stopped(root_pid)
        wait_pid_stopped(child_pid)
        self.assertTrue(tree["term_sent"])
        self.assertTrue(tree["kill_sent"])
        self.assertIn("SIGKILL", log)

    def test_unowned_java_process_survives_cleanup(self):
        java = find_java()
        if java is None:
            self.skipTest("no Java runtime available for the unowned-process check")
        source = self.tmp / "UnownedSleep.java"
        source.write_text(JAVA_SCRIPT, encoding="utf-8")
        ready = self.tmp / "java-ready"
        unowned = subprocess.Popen([java, str(source), str(ready)])

        def cleanup_java():
            if unowned.poll() is None:
                unowned.kill()
            unowned.wait(timeout=10)

        self.addCleanup(cleanup_java)
        wait_for_file(ready, unowned, timeout=60)
        self.run_controlled()
        self.assertIsNone(unowned.poll(), "controller killed an unrelated Java process")

    def test_escaped_descendant_holding_pipe_does_not_hang_cleanup(self):
        started = time.monotonic()
        exit_code, result, log, ready, _ = self.run_controlled(
            mode="escape", shutdown_grace_seconds=0.1
        )
        elapsed = time.monotonic() - started
        escaped_pid = int(ready.read_text(encoding="utf-8"))
        try:
            self.assertLess(elapsed, 5.0, "cleanup hung while a pipe reader was blocked")
            self.assertEqual(exit_code, 1)
            self.assertEqual(result["status"], "infrastructure_failed")
            self.assertIn("timeout after 0.2 seconds", result["failure_reason"])
            self.assertFalse(result["process_tree"]["kill_sent"])
            self.assertTrue(pid_running(escaped_pid), "escaped descendant was wrongly killed")
        finally:
            try:
                os.kill(escaped_pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            wait_pid_stopped(escaped_pid)

    def test_released_deadline_does_not_hang_when_escaped_descendant_holds_pipe(self):
        _, _, _, child_script = self.write_helpers()
        script = self.tmp / "released-escape.py"
        script.write_text(RELEASED_ESCAPE_SCRIPT, encoding="utf-8")
        marker = self.tmp / "released-hold"
        pid_file = self.tmp / "escaped-pid"
        log_path = self.tmp / "released.log"
        real_popen = subprocess.Popen
        launched = []

        def launch(cmd, **kwargs):
            proc = real_popen(cmd, **kwargs)
            launched.append(proc)
            return proc

        pump_done = threading.Event()
        real_pump = ai_test.pump_stdout

        def pump(proc, log, lock, quiet, eof):
            try:
                real_pump(proc, log, lock, quiet, eof)
            finally:
                pump_done.set()

        started = time.monotonic()
        with (
            unittest.mock.patch.object(ai_test.subprocess, "Popen", side_effect=launch),
            unittest.mock.patch.object(ai_test, "pump_stdout", side_effect=pump),
        ):
            exit_code, error, tree = ai_test.run_owned_process(
                [sys.executable, str(script), str(marker), str(pid_file), str(child_script)],
                log_path,
                True,
                5.0,
                0.2,
                True,
                release_deadline_when=marker.exists,
            )
        elapsed = time.monotonic() - started
        escaped_pid = int(pid_file.read_text(encoding="utf-8"))
        try:
            self.assertLess(elapsed, 5.0, "released cleanup hung on a held pipe")
            self.assertEqual(exit_code, 0)
            self.assertIsNotNone(error)
            self.assertIn("output", error)
            self.assertFalse(tree["kill_sent"])
        finally:
            try:
                os.kill(escaped_pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            wait_pid_stopped(escaped_pid)
            self.assertTrue(pump_done.wait(5), "pipe reader never saw EOF")
            for proc in launched:
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    pass
                proc.stdout.close()

    def test_zombie_only_group_is_not_force_killed(self):
        zombie = subprocess.Popen([sys.executable, "-c", "pass"], start_new_session=True)
        try:
            deadline = time.monotonic() + 10
            while ai_test.process_state(zombie.pid) != "Z":
                self.assertLess(time.monotonic(), deadline, "helper never turned into a zombie")
                time.sleep(0.01)
            self.assertEqual(
                [member["pid"] for member in ai_test.owned_group_members(zombie.pid)],
                [zombie.pid],
            )
            self.assertFalse(ai_test.group_has_live_members(zombie.pid))
        finally:
            zombie.wait()

    def test_normal_root_exit_cleans_live_owned_descendant(self):
        exit_code, result, log, ready, term_marker = self.run_controlled(
            mode="exiting", inject=None
        )
        self.assertEqual(exit_code, 1)
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertIn(
            "owned process tree still running after root process exited",
            result["failure_reason"],
        )
        tree = result["process_tree"]
        self.assertEqual(result["exit_code"], 0)
        self.assertEqual(tree["pgid"], tree["root_pid"])
        self.assertTrue(tree["term_sent"])
        self.assertFalse(tree["kill_sent"])
        child_pid = int(ready.read_text(encoding="utf-8"))
        self.assertIn(child_pid, {member["pid"] for member in tree["members_before_cleanup"]})
        self.assertIn("AI_TEST_PROCESS_LEAK", log)
        self.assertEqual(term_marker.read_text(encoding="utf-8").strip(), "SIGTERM")
        wait_pid_stopped(child_pid)


class ChildEnvTests(unittest.TestCase):
    """The headless stages must not inherit a display; the real client must."""

    def test_headless_env_drops_display_and_ci(self):
        with unittest.mock.patch.dict(
            os.environ,
            {"DISPLAY": ":0", "WAYLAND_DISPLAY": "wayland-0", "CI": "true"},
            clear=False,
        ):
            env = ai_test.child_env(headless=True)
        self.assertNotIn("DISPLAY", env)
        self.assertNotIn("WAYLAND_DISPLAY", env)
        self.assertNotIn("CI", env)

    def test_windowed_env_keeps_display_but_drops_ci(self):
        with unittest.mock.patch.dict(
            os.environ,
            {"DISPLAY": ":0", "WAYLAND_DISPLAY": "wayland-0", "CI": "true"},
            clear=False,
        ):
            env = ai_test.child_env(headless=False)
        self.assertEqual(env["DISPLAY"], ":0")
        self.assertEqual(env["WAYLAND_DISPLAY"], "wayland-0")
        self.assertNotIn("CI", env)

    def test_default_env_is_headless(self):
        with unittest.mock.patch.dict(os.environ, {"DISPLAY": ":0"}, clear=False):
            self.assertNotIn("DISPLAY", ai_test.child_env())


class ClientSmokeCliTests(unittest.TestCase):
    """Without explicit consent the real-client smoke must never launch a process."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.runs_dir = pathlib.Path(self._tmp.name) / "runs"
        self.runs_dir.mkdir()

    def run_client_smoke_cli(self, input_patch):
        output = io.StringIO()
        with (
            unittest.mock.patch.object(ai_test, "RUNS_DIR", self.runs_dir),
            unittest.mock.patch.object(
                ai_test.subprocess, "Popen", side_effect=AssertionError("no window may be opened")
            ),
            unittest.mock.patch.object(sys, "argv", ["ai_test.py", "client-smoke", "--quiet"]),
            unittest.mock.patch("builtins.input", **input_patch),
            contextlib.redirect_stdout(output),
        ):
            with self.assertRaises(SystemExit) as raised:
                ai_test.main()
        return raised.exception.code, output.getvalue()

    def load_run(self):
        run_dirs = list(self.runs_dir.iterdir())
        self.assertEqual(len(run_dirs), 1, run_dirs)
        run_dir = run_dirs[0]
        return run_dir, json.loads((run_dir / "result.json").read_text(encoding="utf-8"))

    def assert_not_executed(self, run_dir, result):
        self.assertEqual(result["status"], "not_executed")
        self.assertIsNone(result["exit_code"])
        self.assertIsNone(result["junit_xml"])
        self.assertEqual(result["raw_log"], "console.log")
        test = result["tests"][0]
        self.assertEqual(test["id"], CLIENT_TEST_ID)
        self.assertEqual(test["status"], "not_executed")
        self.assertEqual(test["assertions"][0]["status"], "not_executed")
        self.assertEqual(test["visual_checks"][0]["id"], "client_visuals")
        self.assertEqual(test["visual_checks"][0]["status"], "not_applicable")
        self.assertTrue((run_dir / "console.log").exists())
        self.assertFalse((run_dir / "game").exists(), "no game directory may be created")

    def test_declined_consent_reports_not_executed(self):
        code, output = self.run_client_smoke_cli({"return_value": "no"})
        self.assertEqual(code, 1)
        run_dir, result = self.load_run()
        self.assert_not_executed(run_dir, result)
        self.assertEqual(result["failure_reason"], "user declined windowed real-client test")
        self.assertIn(ai_test.CLIENT_WORLD_ID, output, "the prompt must name the test world")
        summary = json.loads(output.splitlines()[-1][len("AI_TEST_RESULT "):])
        self.assertEqual(summary["status"], "not_executed")
        self.assertEqual(summary["result"], str(run_dir / "result.json"))

    def test_eof_consent_reports_not_executed(self):
        code, _ = self.run_client_smoke_cli({"side_effect": EOFError})
        self.assertEqual(code, 1)
        run_dir, result = self.load_run()
        self.assert_not_executed(run_dir, result)
        self.assertEqual(
            result["failure_reason"],
            "windowed test consent unavailable (interactive confirmation required)",
        )

    def test_other_answers_count_as_refusal(self):
        for answer in ("", "n", "yeah", "y es"):
            with self.subTest(answer=answer):
                shutil.rmtree(self.runs_dir)
                self.runs_dir.mkdir()
                code, _ = self.run_client_smoke_cli({"return_value": answer})
                self.assertEqual(code, 1)
                _, result = self.load_run()
                self.assertEqual(result["status"], "not_executed")
                self.assertEqual(result["failure_reason"], "user declined windowed real-client test")


    def test_client_game_directory_collision_is_structured_infrastructure_failure(self):
        def collide(prompt):
            run_dir = next(self.runs_dir.iterdir())
            (run_dir / "game").write_text("collision", encoding="utf-8")
            return "y"

        code, _ = self.run_client_smoke_cli({"side_effect": collide})
        self.assertEqual(code, 1)
        run_dir, result = self.load_run()
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertIn("failed to prepare client world:", result["failure_reason"])
        self.assertIsNone(result["exit_code"])
        self.assertIsNone(result["junit_xml"])
        self.assertNotIn("world_initialization", result)
        self.assertEqual(result["tests"][0]["status"], "not_executed")
        log = (run_dir / "console.log").read_text(encoding="utf-8")
        self.assertIn("failed to prepare client world:", log)
        self.assertTrue((run_dir / "game").is_file())


CLIENT_TEST_ID = "singleplayer_block_placement_synchronized"


def client_marker(status="passed", **overrides):
    marker_value = {
        "run_id": RUN_ID,
        "complete": True,
        "world_id": ai_test.CLIENT_WORLD_ID,
        "seed": ai_test.CLIENT_WORLD_SEED,
        "tests": {CLIENT_TEST_ID: status},
        "failure_reason": None,
    }
    marker_value.update(overrides)
    return marker_value


def client_evidence(run_id=RUN_ID):
    return (
        f"AI_TEST_CLIENT_WORLD_LOADED run_id={run_id} world={ai_test.CLIENT_WORLD_ID} "
        f"seed={ai_test.CLIENT_WORLD_SEED} status=passed"
    )


def visual_marker(run_id=RUN_ID, dwell_ticks=60, status="passed", **overrides):
    value = {
        "run_id": run_id,
        "complete": True,
        "world_id": ai_test.CLIENT_WORLD_ID,
        "seed": ai_test.CLIENT_WORLD_SEED,
        "phase": ai_test.VISUAL_PHASE,
        "dwell_ticks": dwell_ticks,
        "actions": list(ai_test.VISUAL_ACTIONS),
        "tests": {ai_test.VISUAL_TEST_ID: status},
        "failure_reason": None,
    }
    value.update(overrides)
    return value


def visual_evidence(run_id=RUN_ID, dwell_ticks=60):
    return (
        f"AI_TEST_VISUAL_HOLD_READY run_id={run_id} dwell_ticks={dwell_ticks} "
        f"actions={','.join(ai_test.VISUAL_ACTIONS)}"
    )


class FakeGameCliCase(unittest.TestCase):
    """Real main() driven command lines over a fake game process, one run dir per round."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.tmp = pathlib.Path(self._tmp.name)
        self.runs_dir = self.tmp / "runs"
        self.runs_dir.mkdir()
        self.fake_script = self.tmp / "fake-game.py"
        self.fake_script.write_text(FAKE_GAME_PROCESS_SCRIPT, encoding="utf-8")
        self.real_popen = subprocess.Popen
        self.launched = []
        self.tasks = []
        self.world_init_mode = "complete"
        self.visual_mode = "complete"
        self.visual_hold_seconds = 0.0
        self.visual_stall_seconds = 1.5
        self.visual_marker_overrides = {}
        self.process_exit_code = 0
        self.failure_log = None

        def cleanup():
            for proc in self.launched:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=10)

        self.addCleanup(cleanup)

    def launch_fake_game(self, cmd, **kwargs):
        task = next(
            value
            for value in cmd
            if value
            in {
                "runGameTestServer",
                "runClientSmokeWorldInit",
                "runClientSmoke",
                "runClientVisualSmoke",
            }
        )
        run_id = next(
            value.split("=", 1)[1] for value in cmd if value.startswith("-PaiTestRunId=")
        )
        run_dir = pathlib.Path(
            next(
                value.split("=", 1)[1]
                for value in cmd
                if value.startswith("-PaiTestRunDir=")
            )
        )
        dwell_ticks = next(
            (
                int(value.split("=", 1)[1])
                for value in cmd
                if value.startswith("-PaiTestVisualDwellTicks=")
            ),
            None,
        )
        self.tasks.append(task)
        job = {
            "task": task,
            "run_id": run_id,
            "run_dir": str(run_dir),
            "write_level_data": self.world_init_mode == "complete",
            "world_id": ai_test.CLIENT_WORLD_ID,
            "log_line": f"AI_TEST_FAKE_GAME run_id={run_id} task={task}",
            "process_exit_code": self.process_exit_code,
            "failure_log": self.failure_log,
        }
        if task == "runGameTestServer":
            job["gametest_xml"] = suite_xml(PASS_CASE)
            job["completion_marker"] = json.dumps(marker(run_id=run_id))
        elif task == "runClientSmokeWorldInit":
            job["world_init_marker"] = json.dumps(
                {
                    "run_id": run_id,
                    "complete": True,
                    "world_id": ai_test.CLIENT_WORLD_ID,
                    "seed": ai_test.CLIENT_WORLD_SEED,
                }
            )
            if self.world_init_mode == "missing-level":
                # A stale passed marker from an earlier run must never be reused.
                (run_dir / "completion.json").write_text(
                    json.dumps(client_marker(run_id="stale-run")), encoding="utf-8"
                )
        elif task == "runClientVisualSmoke":
            job["dwell_ticks"] = dwell_ticks
            job["visual_mode"] = self.visual_mode
            job["hold_seconds"] = self.visual_hold_seconds
            job["stall_seconds"] = self.visual_stall_seconds
            job["completion_marker"] = json.dumps(
                visual_marker(
                    run_id=run_id,
                    dwell_ticks=dwell_ticks,
                    **self.visual_marker_overrides,
                )
            )
            job["client_evidence"] = client_evidence(run_id=run_id)
            job["visual_evidence"] = visual_evidence(run_id=run_id, dwell_ticks=dwell_ticks)
        else:
            job["completion_marker"] = json.dumps(client_marker(run_id=run_id))
            job["client_evidence"] = client_evidence(run_id=run_id)
        job_path = self.tmp / f"job-{len(self.tasks)}.json"
        job_path.write_text(json.dumps(job), encoding="utf-8")
        proc = self.real_popen(
            [sys.executable, str(self.fake_script), str(job_path)], **kwargs
        )
        self.launched.append(proc)
        return proc

    def run_cli(self, args, input_patch=None):
        output = io.StringIO()
        patches = [
            unittest.mock.patch.object(ai_test, "RUNS_DIR", self.runs_dir),
            unittest.mock.patch.object(
                ai_test.subprocess, "Popen", side_effect=self.launch_fake_game
            ),
            unittest.mock.patch.object(sys, "argv", ["ai_test.py", *args]),
        ]
        if input_patch is not None:
            patches.append(unittest.mock.patch("builtins.input", **input_patch))
        patches.append(contextlib.redirect_stdout(output))
        with contextlib.ExitStack() as stack:
            for patcher in patches:
                stack.enter_context(patcher)
            with self.assertRaises(SystemExit) as raised:
                ai_test.main()
        self.last_output = output.getvalue()
        summary = json.loads(
            self.last_output.splitlines()[-1][len("AI_TEST_RESULT "):]
        )
        return raised.exception.code, summary

    def load_result(self, summary):
        return json.loads(
            pathlib.Path(summary["result"]).read_text(encoding="utf-8")
        )


class RepeatableRunTests(FakeGameCliCase):
    """Two consecutive identical runs never share a world, result, or consent."""

    def test_two_gametests_rebuild_after_first_world_and_artifacts_are_removed(self):
        first_code, first_summary = self.run_cli(["gametest", "--quiet"])
        self.assertEqual(first_code, 0)
        first_dir = pathlib.Path(first_summary["result"]).parent
        first = self.load_result(first_summary)
        self.assertEqual(first["status"], "passed")
        self.assertEqual(first["exit_code"], 0)
        self.assertEqual(first["run_id"], first_dir.name)
        self.assertEqual(pathlib.Path(first_summary["log"]), first_dir / "console.log")
        template = ai_test.TEMPLATE.read_bytes()
        first_structure = first_dir / "game" / "gameteststructures" / "basic_block_placement.snbt"
        self.assertEqual(first_structure.read_bytes(), template)
        self.assertTrue((first_dir / "gametest.xml").is_file())
        self.assertTrue((first_dir / "completion.json").is_file())
        first_log = (first_dir / "console.log").read_text(encoding="utf-8")
        self.assertIn(first["run_id"], first_log)

        shutil.rmtree(first_dir / "game")
        (first_dir / "gametest.xml").unlink()
        (first_dir / "completion.json").unlink()

        second_code, second_summary = self.run_cli(["gametest", "--quiet"])
        self.assertEqual(second_code, 0)
        second_dir = pathlib.Path(second_summary["result"]).parent
        second = self.load_result(second_summary)
        self.assertEqual(second["status"], "passed")
        self.assertEqual(second["exit_code"], 0)
        self.assertEqual(second["run_id"], second_dir.name)
        self.assertNotEqual(second["run_id"], first["run_id"])
        self.assertNotEqual(second_dir, first_dir)
        self.assertEqual(pathlib.Path(second_summary["log"]), second_dir / "console.log")
        second_structure = second_dir / "game" / "gameteststructures" / "basic_block_placement.snbt"
        self.assertEqual(second_structure.read_bytes(), template)
        self.assertTrue((second_dir / "gametest.xml").is_file())
        self.assertTrue((second_dir / "completion.json").is_file())
        second_log = (second_dir / "console.log").read_text(encoding="utf-8")
        self.assertIn(second["run_id"], second_log)
        self.assertNotIn(second["run_id"], first_log)
        self.assertNotIn(first["run_id"], second_log)

    def test_two_client_smokes_each_require_consent_and_leave_no_owned_processes(self):
        consent = unittest.mock.Mock(side_effect=["y", "y"])
        first_code, first_summary = self.run_cli(
            ["client-smoke", "--quiet"], input_patch={"new": consent}
        )
        self.assertEqual(first_code, 0)
        self.assertEqual(consent.call_count, 1)
        first_dir = pathlib.Path(first_summary["result"]).parent
        first = self.load_result(first_summary)
        self.assertEqual(first["status"], "passed")
        self.assertEqual(first["run_id"], first_dir.name)
        self.assertEqual(first["world_initialization"]["world_id"], ai_test.CLIENT_WORLD_ID)
        self.assertEqual(first["world_initialization"]["seed"], ai_test.CLIENT_WORLD_SEED)
        first_level_data = first_dir / "game" / "saves" / ai_test.CLIENT_WORLD_ID / "level.dat"
        self.assertGreater(first_level_data.stat().st_size, 0)

        shutil.rmtree(first_dir / "game")
        (first_dir / "world-init.json").unlink()
        (first_dir / "completion.json").unlink()

        second_code, second_summary = self.run_cli(
            ["client-smoke", "--quiet"], input_patch={"new": consent}
        )
        self.assertEqual(second_code, 0)
        self.assertEqual(consent.call_count, 2)
        second_dir = pathlib.Path(second_summary["result"]).parent
        second = self.load_result(second_summary)
        self.assertEqual(second["status"], "passed")
        self.assertEqual(second["run_id"], second_dir.name)
        self.assertNotEqual(second["run_id"], first["run_id"])
        second_level_data = second_dir / "game" / "saves" / ai_test.CLIENT_WORLD_ID / "level.dat"
        self.assertGreater(second_level_data.stat().st_size, 0)
        second_marker = json.loads(
            (second_dir / "completion.json").read_text(encoding="utf-8")
        )
        self.assertEqual(second_marker["run_id"], second["run_id"])

        for result, run_dir, other_run_id in (
            (first, first_dir, second["run_id"]),
            (second, second_dir, first["run_id"]),
        ):
            self.assertEqual(result["exit_code"], 0)
            self.assertEqual(result["world_initialization"]["exit_code"], 0)
            for tree in (result["process_tree"], result["world_initialization"]["process_tree"]):
                self.assertFalse(tree["term_sent"], tree)
                self.assertFalse(tree["kill_sent"], tree)
                self.assertFalse(ai_test.group_has_live_members(tree["pgid"]), tree)
            for log_name in ("console.log", "world-init.log"):
                log = (run_dir / log_name).read_text(encoding="utf-8")
                self.assertIn(result["run_id"], log)
                self.assertNotIn(other_run_id, log)

    def test_consent_flag_skips_prompt_but_still_prints_notice(self):
        code, summary = self.run_cli(
            ["client-smoke", "--quiet", "--consent"],
            input_patch={"side_effect": AssertionError("interactive prompt must be skipped")},
        )
        self.assertEqual(code, 0)
        self.assertEqual(self.tasks, ["runClientSmokeWorldInit", "runClientSmoke"])
        self.assertIn(ai_test.CLIENT_WORLD_ID, self.last_output)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "passed")

    def test_missing_world_data_is_infrastructure_and_skips_client(self):
        self.world_init_mode = "missing-level"
        consent = unittest.mock.Mock(return_value="y")
        code, summary = self.run_cli(
            ["client-smoke", "--quiet"], input_patch={"new": consent}
        )
        self.assertEqual(code, 1)
        self.assertEqual(consent.call_count, 1)
        run_dir = pathlib.Path(summary["result"]).parent
        result = self.load_result(summary)
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertIn("level.dat missing", result["failure_reason"])
        self.assertIsNone(result["exit_code"])
        self.assertIsNone(result["process_tree"])
        self.assertIsNone(result["junit_xml"])
        self.assertEqual(result["tests"][0]["status"], "not_executed")
        self.assertEqual(result["world_initialization"]["exit_code"], 0)
        self.assertEqual(self.tasks, ["runClientSmokeWorldInit"])
        log = (run_dir / "console.log").read_text(encoding="utf-8")
        self.assertIn("level.dat missing", log)
        stale = json.loads((run_dir / "completion.json").read_text(encoding="utf-8"))
        self.assertEqual(stale["run_id"], "stale-run")


class GradleExitReconciliationTests(FakeGameCliCase):
    """The game exit Gradle hides behind its own failure is what the result records."""

    def test_exit_conflict_records_the_game_exit_code(self):
        self.process_exit_code = 1
        self.failure_log = (
            "> Process 'command '/opt/java/bin/java'' finished with non-zero exit value 23"
        )
        code, summary = self.run_cli(
            ["gametest", "--quiet", "--inject", "exit-conflict"]
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["exit_code"], 23)
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertEqual(
            result["failure_reason"],
            "result/exit conflict or abnormal exit: process exited 23 "
            "without a behavior-failure report",
        )
        self.assertEqual(result["fault_injection"], "exit-conflict")
        self.assertEqual(result["tests"][0]["status"], "passed")


class VisualManifestTests(unittest.TestCase):
    """The visual manifest is the only source of visual item identity and order."""

    def test_manifest_shape(self):
        tests = ai_test.EXPECTED_VISUAL_TESTS
        self.assertEqual(len(tests), 1)
        test = tests[0]
        self.assertEqual(test["id"], ai_test.VISUAL_TEST_ID)
        self.assertEqual(
            [step["id"] for step in test["steps"]],
            [
                "initialize_fixed_seed_world",
                "quickplay_enter_world",
                "break_placement_after_initial_dwell",
                "paced_right_turns",
                "hold_final_scene_until_window_close",
            ],
        )
        checks = test["visual_checks"]
        self.assertEqual(
            [check["id"] for check in checks],
            [
                "initial_world_view",
                "break_result_visible",
                "first_turn_visible",
                "second_turn_visible",
                "final_view_held",
            ],
        )
        self.assertLessEqual(len(checks), 5)
        self.assertEqual(len({check["id"] for check in checks}), len(checks))
        for check in checks:
            self.assertEqual(check["status"], "not_executed")
            self.assertIsNone(check["note"])
            self.assertIsNone(check["feedback_source"])
            self.assertTrue(check["description"])

    def test_new_tests_are_independent_per_round(self):
        first = ai_test.new_tests(ai_test.EXPECTED_VISUAL_TESTS)
        second = ai_test.new_tests(ai_test.EXPECTED_VISUAL_TESTS)
        first[0]["visual_checks"][0]["status"] = "passed"
        first[0]["visual_checks"][0]["note"] = "looks right"
        self.assertEqual(second[0]["visual_checks"][0]["status"], "not_executed")
        self.assertIsNone(second[0]["visual_checks"][0]["note"])
        self.assertEqual(
            ai_test.EXPECTED_VISUAL_TESTS[0]["visual_checks"][0]["status"],
            "not_executed",
        )
        self.assertIsNone(
            ai_test.EXPECTED_VISUAL_TESTS[0]["visual_checks"][0]["note"]
        )

    def test_dwell_ticks_round_to_twenty_ticks_per_second(self):
        self.assertEqual(ai_test.visual_dwell_ticks(3.0), 60)
        self.assertEqual(ai_test.visual_dwell_ticks(2.0), 40)
        self.assertEqual(ai_test.visual_dwell_ticks(1.0), 20)
        self.assertEqual(ai_test.visual_dwell_ticks(0.01), 1)
        self.assertEqual(ai_test.DEFAULT_VISUAL_DWELL_SECONDS, 3.0)


VISUAL_HANDOFF = {
    "dwell_seconds": 3.0,
    "dwell_ticks": 60,
    "static_hold": "until_user_closes_window",
}


class VisualCollectorTests(unittest.TestCase):
    """The collector validates the visual marker without granting visual confirmation."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.run_dir = pathlib.Path(self._tmp.name) / "run"
        self.run_dir.mkdir()
        self.write_marker()
        self.write_log()

    def write_marker(self, **overrides):
        (self.run_dir / "completion.json").write_text(
            json.dumps(visual_marker(**overrides)), encoding="utf-8"
        )

    def write_log(self, text=None):
        if text is None:
            text = client_evidence() + "\n" + visual_evidence() + "\n"
        (self.run_dir / "console.log").write_text(text, encoding="utf-8")

    def collect(self):
        return ai_test.collect_client_smoke(
            self.run_dir,
            RUN_ID,
            manifest=ai_test.EXPECTED_VISUAL_TESTS,
            visual_handoff=VISUAL_HANDOFF,
        )

    def assert_infrastructure(self, snippet):
        tests, error = self.collect()
        self.assertIsNotNone(error)
        self.assertIn(snippet, error)
        self.assertEqual(tests[0]["status"], "not_executed")
        self.assertTrue(
            all(check["status"] == "not_executed" for check in tests[0]["visual_checks"])
        )

    def test_valid_sequence_collects_as_pending_user_confirmation(self):
        tests, error = self.collect()
        self.assertIsNone(error)
        test = tests[0]
        self.assertEqual(test["id"], ai_test.VISUAL_TEST_ID)
        self.assertEqual(test["status"], "passed")
        self.assertEqual(test["assertions"][0]["status"], "passed")
        for check in test["visual_checks"]:
            self.assertEqual(check["status"], "pending")
            self.assertIsNone(check["note"])
            self.assertIsNone(check["feedback_source"])

    def test_missing_phase(self):
        self.write_marker(phase=None)
        self.assert_infrastructure("phase")

    def test_wrong_dwell_ticks(self):
        self.write_marker(dwell_ticks=40)
        self.assert_infrastructure("dwell_ticks")

    def test_wrong_actions(self):
        self.write_marker(actions=["turn_right_1"])
        self.assert_infrastructure("actions")

    def test_missing_hold_evidence(self):
        self.write_log(client_evidence() + "\n")
        self.assert_infrastructure("visual hold evidence line")

    def test_hold_evidence_from_another_run_does_not_pass(self):
        self.write_log(client_evidence() + "\n" + visual_evidence(run_id="other-run") + "\n")
        self.assert_infrastructure("visual hold evidence line")

    def test_behavior_failure_keeps_visual_items_unexecuted(self):
        self.write_marker(
            tests={ai_test.VISUAL_TEST_ID: "behavior_failed"},
            world_id="other_world",
            failure_reason="world does not match: expected placefree_ai_smoke, actual other_world",
        )
        self.write_log("no marker evidence here\n")
        tests, error = self.collect()
        self.assertIsNone(error)
        self.assertEqual(tests[0]["status"], "behavior_failed")
        self.assertTrue(
            all(check["status"] == "not_executed" for check in tests[0]["visual_checks"])
        )

    def test_behavior_failed_hold_releases_the_launch_deadline(self):
        self.write_marker(
            tests={ai_test.VISUAL_TEST_ID: "behavior_failed"},
            failure_reason="server_recorded: timed out waiting for the placement to synchronize",
        )
        self.assertTrue(
            ai_test.visual_hold_ready(self.run_dir, RUN_ID, VISUAL_HANDOFF["dwell_ticks"])
        )

    def test_visual_items_cannot_classify_as_passed_without_user_feedback(self):
        tests, error = self.collect()
        self.assertIsNone(error)
        result, _ = ai_test.write_result(
            self.run_dir,
            RUN_ID,
            0,
            tests,
            error,
            junit_xml=None,
            visual_handoff=VISUAL_HANDOFF,
        )
        self.assertEqual(result["status"], "not_executed")
        self.assertEqual(result["visual_handoff"], VISUAL_HANDOFF)


class VisualSmokeCliTests(unittest.TestCase):
    """The visual notice comes before any process or game directory; refusal records it."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.runs_dir = pathlib.Path(self._tmp.name) / "runs"
        self.runs_dir.mkdir()

    def run_visual_smoke_cli(self, input_patch, extra=()):
        output = io.StringIO()
        with (
            unittest.mock.patch.object(ai_test, "RUNS_DIR", self.runs_dir),
            unittest.mock.patch.object(
                ai_test.subprocess, "Popen", side_effect=AssertionError("no window may be opened")
            ),
            unittest.mock.patch.object(
                sys, "argv", ["ai_test.py", "visual-smoke", "--quiet", *extra]
            ),
            unittest.mock.patch("builtins.input", **input_patch),
            contextlib.redirect_stdout(output),
        ):
            with self.assertRaises(SystemExit) as raised:
                ai_test.main()
        return raised.exception.code, output.getvalue()

    def load_run(self):
        run_dirs = list(self.runs_dir.iterdir())
        self.assertEqual(len(run_dirs), 1, run_dirs)
        run_dir = run_dirs[0]
        return run_dir, json.loads((run_dir / "result.json").read_text(encoding="utf-8"))

    def assert_refused(self, run_dir, result):
        self.assertEqual(result["status"], "not_executed")
        self.assertIsNone(result["exit_code"])
        self.assertIsNone(result["junit_xml"])
        self.assertEqual(result["visual_handoff"], VISUAL_HANDOFF)
        test = result["tests"][0]
        self.assertEqual(test["id"], ai_test.VISUAL_TEST_ID)
        self.assertEqual(test["status"], "not_executed")
        self.assertEqual(test["assertions"][0]["status"], "not_executed")
        checks = test["visual_checks"]
        self.assertEqual(len(checks), 5)
        for check in checks:
            self.assertEqual(check["status"], "not_executed")
            self.assertIsNone(check["note"])
            self.assertIsNone(check["feedback_source"])
        self.assertTrue((run_dir / "console.log").exists())
        self.assertFalse((run_dir / "game").exists(), "no game directory may be created")

    def test_notice_and_declined_consent(self):
        code, output = self.run_visual_smoke_cli({"return_value": "no"})
        self.assertEqual(code, 1)
        run_dir, result = self.load_run()
        self.assert_refused(run_dir, result)
        self.assertEqual(result["failure_reason"], "user declined windowed real-client test")
        self.assertIn(ai_test.CLIENT_WORLD_ID, output)
        for step in ai_test.EXPECTED_VISUAL_TESTS[0]["steps"]:
            self.assertIn(step["id"], output)
        for check in ai_test.EXPECTED_VISUAL_TESTS[0]["visual_checks"]:
            self.assertIn(check["id"], output)
        self.assertIn("3 秒", output)
        self.assertIn("关闭窗口", output)
        self.assertIn("原样重跑", output)

    def test_eof_consent_reports_not_executed(self):
        code, _ = self.run_visual_smoke_cli({"side_effect": EOFError})
        self.assertEqual(code, 1)
        run_dir, result = self.load_run()
        self.assert_refused(run_dir, result)
        self.assertEqual(
            result["failure_reason"],
            "windowed test consent unavailable (interactive confirmation required)",
        )

    def test_other_answers_count_as_refusal(self):
        for answer in ("", "n", "yeah", "y es"):
            with self.subTest(answer=answer):
                shutil.rmtree(self.runs_dir)
                self.runs_dir.mkdir()
                code, _ = self.run_visual_smoke_cli({"return_value": answer})
                self.assertEqual(code, 1)
                _, result = self.load_run()
                self.assertEqual(result["status"], "not_executed")
                self.assertEqual(
                    result["failure_reason"], "user declined windowed real-client test"
                )

    def test_custom_dwell_is_announced(self):
        _, output = self.run_visual_smoke_cli(
            {"return_value": "n"}, extra=("--dwell-seconds", "1")
        )
        self.assertIn("1 秒", output)

    def test_visual_smoke_forwards_dwell_and_consent(self):
        with (
            unittest.mock.patch.object(ai_test, "run_visual_smoke", return_value=0) as run,
            unittest.mock.patch.object(
                sys,
                "argv",
                [
                    "ai_test.py",
                    "visual-smoke",
                    "--quiet",
                    "--dwell-seconds",
                    "1",
                    "--consent",
                ],
            ),
        ):
            with self.assertRaises(SystemExit) as raised:
                ai_test.main()
        self.assertEqual(raised.exception.code, 0)
        run.assert_called_once_with(
            quiet=True, timeout_seconds=300.0, consent=True, dwell_seconds=1.0
        )


class VisualHandoffCliTests(FakeGameCliCase):
    """User-requested rerun, slowdown and per-item feedback over the real CLI."""

    def visual_args(self, *extra):
        return ["visual-smoke", "--quiet", *extra]

    def feedback(self, answers):
        return {"new": unittest.mock.Mock(side_effect=list(answers))}

    def load_run(self, run_id):
        return json.loads(
            (self.runs_dir / run_id / "result.json").read_text(encoding="utf-8")
        )

    def checks(self, result):
        return result["tests"][0]["visual_checks"]

    def assert_pending(self, result):
        for check in self.checks(result):
            self.assertEqual(check["status"], "pending")
            self.assertIsNone(check["feedback_source"])

    def test_all_passed_with_notes_reports_passed(self):
        answers = ["f", "p", "", "p", "", "p", "画面正常", "p", "", "p", ""]
        code, summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback(answers)
        )
        self.assertEqual(code, 0)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "passed")
        self.assertIsNone(result["failure_reason"])
        checks = self.checks(result)
        self.assertEqual([check["status"] for check in checks], ["passed"] * 5)
        self.assertEqual([check["note"] for check in checks], [None, None, "画面正常", None, None])
        self.assertTrue(all(check["feedback_source"] == "user" for check in checks))
        self.assertEqual(result["visual_handoff"], VISUAL_HANDOFF)
        self.assertEqual(self.tasks, ["runClientSmokeWorldInit", "runClientVisualSmoke"])

    def test_mixed_feedback_reports_behavior_failed(self):
        answers = ["f", "p", "正常", "p", "", "f", "闪烁", "u", "看不清", "n", "未观察"]
        code, summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback(answers)
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "behavior_failed")
        checks = self.checks(result)
        self.assertEqual(
            [check["status"] for check in checks],
            ["passed", "passed", "failed", "uncertain", "not_observed"],
        )
        self.assertEqual(
            [check["note"] for check in checks], ["正常", None, "闪烁", "看不清", "未观察"]
        )
        self.assertTrue(all(check["feedback_source"] == "user" for check in checks))
        self.assertIn("first_turn_visible", result["failure_reason"])

    def test_uncertain_and_not_observed_never_pass(self):
        answers = ["f", "p", "", "u", "", "n", "", "u", "", "n", ""]
        code, summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback(answers)
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "not_executed")
        self.assertEqual(
            [check["status"] for check in self.checks(result)],
            ["passed", "uncertain", "not_observed", "uncertain", "not_observed"],
        )

    def test_invalid_feedback_answer_is_reasked(self):
        answers = ["f", "maybe", "p", "", "p", "", "p", "", "p", "", "p", ""]
        code, summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback(answers)
        )
        self.assertEqual(code, 0)
        self.assertEqual(self.load_result(summary)["status"], "passed")

    def test_same_pace_rerun_creates_new_run_and_keeps_dwell(self):
        answers = ["y", "r", "y", "f", "p", "", "p", "", "p", "", "p", "", "p", ""]
        consent = unittest.mock.Mock(side_effect=answers)
        code, summary = self.run_cli(self.visual_args(), input_patch={"new": consent})
        self.assertEqual(code, 0)
        second = self.load_result(summary)
        run_dirs = list(self.runs_dir.iterdir())
        self.assertEqual(len(run_dirs), 2, run_dirs)
        first_run_id = next(
            run_id for run_id in (path.name for path in run_dirs) if run_id != second["run_id"]
        )
        first = self.load_run(first_run_id)
        self.assertEqual(first["status"], "not_executed")
        self.assertEqual(
            first["failure_reason"], "superseded by user-requested same-pace rerun"
        )
        self.assert_pending(first)
        self.assertEqual(first["visual_handoff"], VISUAL_HANDOFF)
        self.assertEqual(second["status"], "passed")
        self.assertEqual(second["visual_handoff"], VISUAL_HANDOFF)
        self.assertEqual(
            self.tasks,
            [
                "runClientSmokeWorldInit",
                "runClientVisualSmoke",
                "runClientSmokeWorldInit",
                "runClientVisualSmoke",
            ],
        )
        prompts = [call.args[0] for call in consent.call_args_list]
        self.assertEqual(sum("允许打开该窗口吗" in prompt for prompt in prompts), 2)

    def test_consent_flag_covers_only_the_first_window(self):
        code, summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback(["r", EOFError])
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "not_executed")
        self.assertEqual(
            result["failure_reason"],
            "windowed test consent unavailable (interactive confirmation required)",
        )
        self.assertEqual(len(list(self.runs_dir.iterdir())), 2)
        self.assertEqual(
            self.tasks, ["runClientSmokeWorldInit", "runClientVisualSmoke"]
        )

    def test_slower_rerun_doubles_dwell(self):
        answers = ["y", "s", "y", "f", "p", "", "p", "", "p", "", "p", "", "p", ""]
        code, summary = self.run_cli(
            self.visual_args(), input_patch=self.feedback(answers)
        )
        self.assertEqual(code, 0)
        second = self.load_result(summary)
        run_dirs = list(self.runs_dir.iterdir())
        self.assertEqual(len(run_dirs), 2, run_dirs)
        first_run_id = next(
            run_id for run_id in (path.name for path in run_dirs) if run_id != second["run_id"]
        )
        first = self.load_run(first_run_id)
        self.assertEqual(
            first["failure_reason"], "superseded by user-requested slower rerun"
        )
        self.assertEqual(first["visual_handoff"]["dwell_ticks"], 60)
        self.assertEqual(
            second["visual_handoff"],
            {
                "dwell_seconds": 6.0,
                "dwell_ticks": 120,
                "static_hold": "until_user_closes_window",
            },
        )
        marker = json.loads(
            (self.runs_dir / second["run_id"] / "completion.json").read_text(encoding="utf-8")
        )
        self.assertEqual(marker["dwell_ticks"], 120)
        self.assertEqual(
            self.tasks,
            [
                "runClientSmokeWorldInit",
                "runClientVisualSmoke",
                "runClientSmokeWorldInit",
                "runClientVisualSmoke",
            ],
        )

    def test_select_prompt_eof_keeps_current_round_pending(self):
        code, summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback([EOFError])
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "not_executed")
        self.assertEqual(
            result["failure_reason"],
            "visual feedback unavailable (interactive user response required)",
        )
        self.assert_pending(result)

    def test_feedback_eof_keeps_unanswered_items_pending(self):
        code, summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback(["f", "p", "", EOFError])
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "not_executed")
        checks = self.checks(result)
        self.assertEqual(checks[0]["status"], "passed")
        self.assertEqual(checks[0]["feedback_source"], "user")
        self.assertIsNone(checks[0]["note"])
        for check in checks[1:]:
            self.assertEqual(check["status"], "pending")
            self.assertIsNone(check["feedback_source"])

    def test_new_run_never_inherits_previous_visual_approval(self):
        code, _ = self.run_cli(
            self.visual_args("--consent"),
            input_patch=self.feedback(["f", "p", "", "p", "", "p", "", "p", "", "p", ""]),
        )
        self.assertEqual(code, 0)
        second_code, second_summary = self.run_cli(
            self.visual_args("--consent"), input_patch=self.feedback([EOFError])
        )
        self.assertEqual(second_code, 1)
        second = self.load_result(second_summary)
        self.assertEqual(second["status"], "not_executed")
        self.assert_pending(second)
        self.assertEqual(len(list(self.runs_dir.iterdir())), 2)

    def test_visual_hold_survives_startup_deadline(self):
        self.visual_mode = "hold"
        self.visual_hold_seconds = 1.5
        code, summary = self.run_cli(
            self.visual_args("--consent", "--timeout-seconds", "1.0"),
            input_patch=self.feedback(["f", "p", "", "p", "", "p", "", "p", "", "p", ""]),
        )
        self.assertEqual(code, 0)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "passed")
        self.assertEqual(result["exit_code"], 0)
        self.assertIsNone(result["failure_reason"])

    def test_visual_behavior_failure_skips_feedback(self):
        self.visual_marker_overrides = {
            "world_id": "other_world",
            "tests": {ai_test.VISUAL_TEST_ID: "behavior_failed"},
            "failure_reason": (
                "world does not match: expected placefree_ai_smoke, actual other_world"
            ),
        }
        code, summary = self.run_cli(
            self.visual_args("--consent"),
            input_patch={"side_effect": AssertionError("no feedback may be requested")},
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "behavior_failed")
        for check in self.checks(result):
            self.assertEqual(check["status"], "not_executed")
            self.assertIsNone(check["feedback_source"])
        self.assertEqual(self.tasks, ["runClientSmokeWorldInit", "runClientVisualSmoke"])
        self.assertEqual(len(list(self.runs_dir.iterdir())), 1)

    def test_stall_before_hold_times_out_without_feedback(self):
        self.visual_mode = "stall-before-marker"
        self.visual_stall_seconds = 1.5
        code, summary = self.run_cli(
            self.visual_args("--consent", "--timeout-seconds", "0.5"),
            input_patch={"side_effect": AssertionError("no feedback may be requested")},
        )
        self.assertEqual(code, 1)
        result = self.load_result(summary)
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertIn("timeout after 0.5 seconds", result["failure_reason"])
        for check in self.checks(result):
            self.assertEqual(check["status"], "not_executed")
            self.assertIsNone(check["feedback_source"])
        self.assertEqual(self.tasks, ["runClientSmokeWorldInit", "runClientVisualSmoke"])


class WorldInitCollectorTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.run_dir = pathlib.Path(self._tmp.name) / "run"
        (self.run_dir / "game" / "saves" / ai_test.CLIENT_WORLD_ID).mkdir(parents=True)
        self.level_data = self.run_dir / "game" / "saves" / ai_test.CLIENT_WORLD_ID / "level.dat"
        self.level_data.write_bytes(b"level")
        self.write_marker()

    def write_marker(self, **overrides):
        value = {
            "run_id": RUN_ID,
            "complete": True,
            "world_id": ai_test.CLIENT_WORLD_ID,
            "seed": ai_test.CLIENT_WORLD_SEED,
        }
        value.update(overrides)
        (self.run_dir / "world-init.json").write_text(json.dumps(value), encoding="utf-8")

    def collect(self):
        return ai_test.collect_world_initialization(self.run_dir, RUN_ID)

    def assert_infrastructure(self, marker_error, snippet):
        metadata, error = self.collect()
        self.assertIsNotNone(error, metadata)
        self.assertIn(snippet, error)
        self.assertEqual(
            metadata,
            {
                "world_id": ai_test.CLIENT_WORLD_ID,
                "seed": ai_test.CLIENT_WORLD_SEED,
                "raw_log": "world-init.log",
                "completion_marker": "world-init.json",
            },
        )

    def test_valid_marker_and_level_data_succeed(self):
        metadata, error = self.collect()
        self.assertIsNone(error)
        self.assertEqual(metadata["world_id"], ai_test.CLIENT_WORLD_ID)
        self.assertEqual(metadata["seed"], ai_test.CLIENT_WORLD_SEED)
        self.assertEqual(metadata["raw_log"], "world-init.log")
        self.assertEqual(metadata["completion_marker"], "world-init.json")

    def test_missing_marker(self):
        (self.run_dir / "world-init.json").unlink()
        self.assert_infrastructure(None, "world-init.json missing")

    def test_unparseable_marker(self):
        (self.run_dir / "world-init.json").write_text("{not json", encoding="utf-8")
        self.assert_infrastructure(None, "unparseable")

    def test_run_id_mismatch(self):
        self.write_marker(run_id="other-run")
        self.assert_infrastructure(None, "run_id")

    def test_incomplete_marker(self):
        self.write_marker(complete=False)
        self.assert_infrastructure(None, "complete is not true")

    def test_world_mismatch(self):
        self.write_marker(world_id="other_world")
        self.assert_infrastructure(None, "world_id")

    def test_seed_mismatch(self):
        for seed in (1, "0", True):
            with self.subTest(seed=seed):
                self.write_marker(seed=seed)
                self.assert_infrastructure(None, "seed")

    def test_missing_level_data(self):
        self.level_data.unlink()
        self.assert_infrastructure(None, "level.dat missing")


class ClientSmokeCollectorTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.run_dir = pathlib.Path(self._tmp.name) / "run"
        self.run_dir.mkdir()
        self.write_marker()
        self.write_log()

    def write_marker(self, **overrides):
        (self.run_dir / "completion.json").write_text(
            json.dumps(client_marker(**overrides)), encoding="utf-8"
        )

    def write_log(self, text=None):
        (self.run_dir / "console.log").write_text(
            (text if text is not None else client_evidence()) + "\n", encoding="utf-8"
        )

    def collect(self):
        return ai_test.collect_client_smoke(self.run_dir, RUN_ID)

    def assert_infrastructure(self, snippet):
        tests, error = self.collect()
        self.assertIsNotNone(error)
        self.assertIn(snippet, error)
        self.assertEqual(tests[0]["status"], "not_executed")
        return tests, error

    def test_passed_marker_and_evidence_pass(self):
        tests, error = self.collect()
        self.assertIsNone(error)
        test = tests[0]
        self.assertEqual(test["status"], "passed")
        self.assertEqual(test["assertions"][0]["status"], "passed")
        self.assertEqual(len(test["assertions"]), 15)
        for assertion in test["assertions"]:
            self.assertEqual(assertion["status"], "passed")
        self.assertEqual(test["visual_checks"][0]["status"], "not_applicable")

    def test_missing_marker(self):
        (self.run_dir / "completion.json").unlink()
        self.assert_infrastructure("completion.json missing")

    def test_unparseable_marker(self):
        (self.run_dir / "completion.json").write_text("nope", encoding="utf-8")
        self.assert_infrastructure("unparseable")

    def test_run_id_mismatch(self):
        self.write_marker(run_id="other-run")
        self.assert_infrastructure("run_id")

    def test_incomplete_marker(self):
        self.write_marker(complete=False)
        self.assert_infrastructure("complete is not true")

    def test_test_id_set_mismatch(self):
        self.write_marker(tests={CLIENT_TEST_ID: "passed", "extra": "passed"})
        self.assert_infrastructure("test ID set")

    def test_unknown_status(self):
        self.write_marker(tests={CLIENT_TEST_ID: "skipped"})
        self.assert_infrastructure("not a recognized client outcome")

    def test_world_mismatch_on_passed_marker(self):
        self.write_marker(world_id="other_world")
        self.assert_infrastructure("world_id")

    def test_seed_mismatch_on_passed_marker(self):
        for seed in (1, "0", True):
            with self.subTest(seed=seed):
                self.write_marker(seed=seed)
                self.assert_infrastructure("seed")

    def test_missing_evidence_line(self):
        self.write_log("started but never reached the world")
        self.assert_infrastructure("missing the client load evidence line")

    def test_prefixed_evidence_line_passes(self):
        self.write_log(
            "[18:30:30] [Render thread/INFO] [co.yo.pl.cl.PlacefreeClientSmoke/]: "
            + client_evidence()
        )
        tests, error = self.collect()
        self.assertIsNone(error)
        self.assertEqual(tests[0]["status"], "passed")

    def test_evidence_from_another_run_does_not_pass(self):
        self.write_log(client_evidence(run_id="other-run"))
        self.assert_infrastructure("missing the client load evidence line")

    def test_behavior_failure_is_kept_without_log_evidence(self):
        self.write_marker(
            tests={CLIENT_TEST_ID: "behavior_failed"},
            world_id="other_world",
            failure_reason="world does not match: expected placefree_ai_smoke, actual other_world",
        )
        self.write_log("no marker evidence here")
        tests, error = self.collect()
        self.assertIsNone(error)
        self.assertEqual(tests[0]["status"], "behavior_failed")
        self.assertEqual(tests[0]["assertions"][0]["status"], "behavior_failed")
        self.assertEqual(
            tests[0]["failure_reason"],
            "world does not match: expected placefree_ai_smoke, actual other_world",
        )

    def test_behavior_failure_needs_reason(self):
        self.write_marker(tests={CLIENT_TEST_ID: "behavior_failed"}, failure_reason="")
        self.assert_infrastructure("no failure_reason")

    def test_prefixed_failure_attributes_only_the_named_assertion(self):
        reason = "server_recorded: timed out waiting for the placement to synchronize"
        self.write_marker(
            tests={CLIENT_TEST_ID: "behavior_failed"}, failure_reason=reason
        )
        tests, error = self.collect()
        self.assertIsNone(error)
        test = tests[0]
        self.assertEqual(test["status"], "behavior_failed")
        for assertion in test["assertions"]:
            if assertion["id"] == "server_recorded":
                self.assertEqual(assertion["status"], "behavior_failed")
                self.assertEqual(assertion["failure_reason"], reason)
            else:
                self.assertEqual(assertion["status"], "not_executed")
                self.assertIsNone(assertion["failure_reason"])

    def test_unknown_prefix_failure_stamps_every_assertion(self):
        reason = "unexpected_failure: something broke"
        self.write_marker(
            tests={CLIENT_TEST_ID: "behavior_failed"}, failure_reason=reason
        )
        tests, error = self.collect()
        self.assertIsNone(error)
        for assertion in tests[0]["assertions"]:
            self.assertEqual(assertion["status"], "behavior_failed")
            self.assertEqual(assertion["failure_reason"], reason)

    def test_behavior_failure_wins_over_exit_zero(self):
        self.write_marker(
            tests={CLIENT_TEST_ID: "behavior_failed"},
            failure_reason="seed does not match: expected 0, actual 7",
        )
        tests, error = self.collect()
        result, _ = ai_test.write_result(
            self.run_dir, RUN_ID, 0, tests, error, junit_xml=None, world_initialization={}
        )
        self.assertEqual(result["status"], "behavior_failed")
        self.assertIsNone(result["junit_xml"])

    def test_passed_artifacts_with_nonzero_exit_is_infrastructure(self):
        tests, error = self.collect()
        self.assertIsNone(error)
        result, _ = ai_test.write_result(self.run_dir, RUN_ID, 1, tests, error, junit_xml=None)
        self.assertEqual(result["status"], "infrastructure_failed")
        self.assertIn("abnormal exit", result["failure_reason"])


class ClientGameDirTests(unittest.TestCase):
    """The fresh game directory must enter the world without any human click."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.run_dir = pathlib.Path(self._tmp.name) / "run"

    def test_prepare_writes_unattended_game_files(self):
        ai_test.prepare_client_game_dir(self.run_dir)
        game_dir = self.run_dir / "game"
        self.assertTrue((game_dir / "saves").is_dir())
        self.assertEqual((game_dir / "eula.txt").read_text(encoding="utf-8"), "eula=true\n")
        options = (game_dir / "options.txt").read_text(encoding="utf-8").splitlines()
        self.assertIn("onboardAccessibility:false", options)
        properties = dict(
            line.split("=", 1)
            for line in (game_dir / "server.properties").read_text(encoding="utf-8").splitlines()
            if "=" in line
        )
        self.assertEqual(properties["level-name"], ai_test.CLIENT_WORLD_ID)
        self.assertEqual(properties["level-seed"], str(ai_test.CLIENT_WORLD_SEED))
        self.assertEqual(properties["gamemode"], "creative")
        self.assertEqual(properties["difficulty"], "peaceful")
        self.assertEqual(properties["online-mode"], "false")

    def test_client_smoke_forwards_timeout_seconds(self):
        with (
            unittest.mock.patch.object(ai_test, "run_client_smoke", return_value=0) as run,
            unittest.mock.patch.object(
                sys,
                "argv",
                ["ai_test.py", "client-smoke", "--quiet", "--timeout-seconds", "300"],
            ),
        ):
            with self.assertRaises(SystemExit) as raised:
                ai_test.main()
        self.assertEqual(raised.exception.code, 0)
        run.assert_called_once_with(quiet=True, timeout_seconds=300.0, consent=False)


class TimeoutArgumentTests(unittest.TestCase):
    def test_timeout_seconds_must_be_finite_and_positive(self):
        for value in ("nan", "inf", "-inf", "0", "-1", "abc"):
            with self.assertRaises(argparse.ArgumentTypeError, msg=value):
                ai_test.positive_seconds(value)
        self.assertEqual(ai_test.positive_seconds("30"), 30.0)


def find_java():
    found = shutil.which("java")
    if found:
        return found
    home = ai_test.gradle_java_home()
    if home:
        candidate = pathlib.Path(home) / "bin" / "java"
        if candidate.is_file():
            return str(candidate)
    return None


if __name__ == "__main__":
    unittest.main()
