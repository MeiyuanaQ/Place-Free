#!/usr/bin/env python3
"""Tests for scripts/check_workflow_contract.py: the frozen S2 CI-integrity contract.

Synthetic temporary repositories only in WorkflowContractCase; no game, Gradle, CI or
network is touched. RealRepositorySmokeCase checks the live repository and depends on
the S2 integration edits landing. Run with:
    python3 -m unittest scripts.test_workflow_contract.WorkflowContractCase -v
    python3 -m unittest scripts.test_workflow_contract -v   # includes the real-repo smoke
"""

import contextlib
import io
from pathlib import Path
import tempfile
import unittest
import unittest.mock

from scripts import check_workflow_contract

INTERNAL_HEADER = "### Internal AI workflow state (local only, not published) ###"
INTERNAL_ENTRIES = [
    ".scratch/", ".omp/", "WATCHDOG.yml", "AGENTS.md", "GLOSSARY.md",
    "CODING_STANDARDS.md", "物品形态选中轮廓_PLAN.md", "docs/", "scripts/", "tools/",
]
PUBLIC_WHITELIST = [
    "!scripts/", "scripts/*", "!scripts/ai_test.py", "!scripts/check_text.py",
    "!scripts/test_ai_test.py", "!scripts/test_check_text.py",
    "!scripts/check_workflow_contract.py", "!scripts/test_workflow_contract.py",
]
VALID_GITIGNORE = (
    "### Gradle ###\n.gradle\nbuild/\n\n"
    + INTERNAL_HEADER + "\n"
    + "\n".join(INTERNAL_ENTRIES + PUBLIC_WHITELIST)
    + "\n\n### Third-party reference material (local only; licenses forbid redistribution) ###\n"
    + "reference/\n"
)

WORKFLOW_STEPS = [
    ("Check text conventions", "python3 scripts/check_text.py"),
    ("Check workflow contract", "python3 scripts/check_workflow_contract.py"),
    ("Build with Gradle", "./gradlew build"),
    ("Run GameTest through the unified entry", "python3 scripts/ai_test.py gametest"),
]
UNIFIED_ENTRY = "python3 scripts/ai_test.py gametest"
CONTROLLER_COMMANDLINE = (
    "commandLine 'python3', '-m', 'unittest', 'scripts.test_ai_test', "
    "'scripts.test_check_text', 'scripts.test_workflow_contract', '-v'"
)
CHECK_DEPENDS_ON = [
    "dependsOn tasks.named('verifyMainJarIsolation'), tasks.named('testAiTestController')",
    "dependsOn tasks.named('compileGametestJava'), tasks.named('compileClienttestJava')",
]


def workflow_yaml(steps):
    lines = [
        "name: Build", "", "on: [push, pull_request]", "", "jobs:", "  build:",
        "    runs-on: ubuntu-latest", "    steps:",
        "      - name: Checkout repository", "        uses: actions/checkout@v4", "",
        "      - name: Make Gradle wrapper executable", "        run: chmod +x ./gradlew", "",
    ]
    for name, run in steps:
        lines += [f"      - name: {name}", f"        run: {run}", ""]
    return "\n".join(lines)


VALID_WORKFLOW = workflow_yaml(WORKFLOW_STEPS)
VALID_GRADLE = (
    "tasks.register('verifyMainJarIsolation') {\n"
    "    dependsOn tasks.named('jar')\n"
    "}\n\n"
    "tasks.register('testAiTestController', Exec) {\n"
    "    group = 'verification'\n"
    "    description = 'Runs the public Python controller boundary tests.'\n"
    "    workingDir = rootDir\n"
    f"    {CONTROLLER_COMMANDLINE}\n"
    "}\n\n"
    "tasks.named('test') {\n    useJUnitPlatform()\n}\n\n"
    "tasks.named('check') {\n"
    + "\n".join(f"    {line}" for line in CHECK_DEPENDS_ON)
    + "\n}\n"
)


class WorkflowContractCase(unittest.TestCase):
    """One synthetic repository per test; every assertion targets the drifted rule."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.write(".gitignore", VALID_GITIGNORE)
        self.write(".github/workflows/build.yml", VALID_WORKFLOW)
        self.write("build.gradle", VALID_GRADLE)

    def write(self, relative, content):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def check(self):
        return check_workflow_contract.check_repository(self.root)

    def test_valid_fixture_passes(self):
        self.assertEqual(self.check(), [])

    # --- CI workflow run commands ---

    def test_each_required_ci_command_deletion_fails(self):
        for index, (_, command) in enumerate(WORKFLOW_STEPS):
            with self.subTest(command=command):
                steps = WORKFLOW_STEPS[:index] + WORKFLOW_STEPS[index + 1:]
                self.write(".github/workflows/build.yml", workflow_yaml(steps))
                self.assertEqual(self.check(), [
                    f".github/workflows/build.yml: missing separate simple run step '{command}'"
                ])

    def test_combined_run_step_is_not_a_separate_simple_step(self):
        steps = [
            ("Combined checks", "python3 scripts/check_text.py && python3 scripts/check_workflow_contract.py"),
            WORKFLOW_STEPS[2], WORKFLOW_STEPS[3],
        ]
        self.write(".github/workflows/build.yml", workflow_yaml(steps))
        self.assertEqual(self.check(), [
            ".github/workflows/build.yml: missing separate simple run step 'python3 scripts/check_text.py'",
            ".github/workflows/build.yml: missing separate simple run step 'python3 scripts/check_workflow_contract.py'",
        ])

    def test_single_command_block_scalar_counts_as_simple_step(self):
        self.write(".github/workflows/build.yml", VALID_WORKFLOW.replace(
            f"        run: {UNIFIED_ENTRY}",
            "        run: |\n          python3 scripts/ai_test.py gametest",
        ))
        self.assertEqual(self.check(), [])

    def test_multiline_block_does_not_hide_a_missing_simple_step(self):
        self.write(".github/workflows/build.yml", VALID_WORKFLOW.replace(
            "        run: ./gradlew build",
            "        run: |\n          ./gradlew build\n          ./gradlew test",
        ))
        self.assertEqual(self.check(), [
            ".github/workflows/build.yml: missing separate simple run step './gradlew build'"
        ])

    def test_direct_gradle_gametest_run_fails(self):
        for command in ("./gradlew gameTestServer", "./gradlew runGameTestServer", "./gradlew GAMEtestServer --tests foo"):
            with self.subTest(command=command):
                steps = WORKFLOW_STEPS + [("Direct GameTest", command)]
                self.write(".github/workflows/build.yml", workflow_yaml(steps))
                self.assertEqual(self.check(), [
                    f".github/workflows/build.yml: run step launches GameTest through Gradle: '{command}'"
                ])

    def test_alternate_unified_entry_fails(self):
        for command in (
            "python3 scripts/ai_test.py clienttest",
            "python3 scripts/collect_gametest.py",
            "./gradlew gametest",
        ):
            with self.subTest(command=command):
                steps = WORKFLOW_STEPS + [("Alternate entry", command)]
                self.write(".github/workflows/build.yml", workflow_yaml(steps))
                self.assertEqual(self.check(), [
                    f".github/workflows/build.yml: run step bypasses the unified GameTest entry: '{command}'"
                ])

    def test_duplicate_unified_entry_fails(self):
        steps = WORKFLOW_STEPS + [("GameTest again", UNIFIED_ENTRY)]
        self.write(".github/workflows/build.yml", workflow_yaml(steps))
        self.assertEqual(self.check(), [
            ".github/workflows/build.yml: unified GameTest entry run step is duplicated (2 times)"
        ])

    def test_missing_workflow_file_fails(self):
        (self.root / ".github/workflows/build.yml").unlink()
        self.assertEqual(self.check(), [".github/workflows/build.yml: file is missing"])

    # --- .gitignore public whitelist / internal exposure ---

    def test_each_whitelist_line_removal_fails(self):
        for line in PUBLIC_WHITELIST:
            with self.subTest(line=line):
                self.write(".gitignore", VALID_GITIGNORE.replace(line + "\n", "", 1))
                self.assertEqual(self.check(), [
                    f".gitignore: internal section is missing required line '{line}'"
                ])

    def test_internal_entry_removal_fails(self):
        for line in ("docs/", "tools/", ".scratch/"):
            with self.subTest(line=line):
                self.write(".gitignore", VALID_GITIGNORE.replace(line + "\n", "", 1))
                self.assertEqual(self.check(), [
                    f".gitignore: internal section is missing required line '{line}'"
                ])

    def test_internal_script_exposure_fails(self):
        for line in ("!scripts/mcdev.py", "!scripts/run_controller_tests.py", "!scripts/sync_docs.py"):
            with self.subTest(line=line):
                self.write(".gitignore", VALID_GITIGNORE.replace(
                    "!scripts/test_workflow_contract.py\n",
                    "!scripts/test_workflow_contract.py\n" + line + "\n",
                ))
                self.assertEqual(self.check(), [
                    f".gitignore: internal section has unexpected line '{line}'",
                    f".gitignore: '{line}' exposes a non-public scripts entry",
                ])

    def test_internal_path_reexposed_in_other_section_fails(self):
        self.write(".gitignore", VALID_GITIGNORE.replace("reference/\n", "reference/\n!docs/\n"))
        self.assertEqual(self.check(), [".gitignore: '!docs/' re-exposes internal path 'docs/'"])

    def test_whitelist_negation_duplicated_elsewhere_fails(self):
        self.write(".gitignore", VALID_GITIGNORE.replace(
            "reference/\n", "reference/\n!scripts/ai_test.py\n",
        ))
        self.assertEqual(self.check(), [
            ".gitignore: whitelist line '!scripts/ai_test.py' is duplicated outside the internal section"
        ])

    def test_whitelist_order_matters(self):
        swapped = PUBLIC_WHITELIST.copy()
        swapped[2], swapped[3] = swapped[3], swapped[2]
        self.write(".gitignore", VALID_GITIGNORE.replace(
            "\n".join(PUBLIC_WHITELIST), "\n".join(swapped),
        ))
        self.assertEqual(self.check(), [".gitignore: internal section lines are out of order"])

    def test_comments_inside_internal_section_are_ignored(self):
        self.write(".gitignore", VALID_GITIGNORE.replace(
            "!scripts/\n", "# Only the public CI scripts below are published.\n!scripts/\n",
        ))
        self.assertEqual(self.check(), [])

    def test_missing_internal_section_fails(self):
        self.write(".gitignore", VALID_GITIGNORE.replace(INTERNAL_HEADER, "### Something else ###"))
        failures = self.check()
        self.assertIn(f".gitignore: missing section header '{INTERNAL_HEADER}'", failures)

    def test_missing_gitignore_file_fails(self):
        (self.root / ".gitignore").unlink()
        self.assertEqual(self.check(), [".gitignore: file is missing"])

    # --- Gradle public test declaration / check dependencies ---

    def test_controller_reverting_to_internal_runner_fails(self):
        self.write("build.gradle", VALID_GRADLE.replace(
            CONTROLLER_COMMANDLINE, "commandLine 'python3', 'scripts/run_controller_tests.py'",
        ))
        self.assertEqual(self.check(), [
            f"build.gradle: must not reference run_controller_tests.py",
            f"build.gradle: testAiTestController must declare exactly: {CONTROLLER_COMMANDLINE}",
        ])

    def test_controller_dropping_a_public_module_fails(self):
        self.write("build.gradle", VALID_GRADLE.replace(
            ", 'scripts.test_workflow_contract'", "",
        ))
        self.assertEqual(self.check(), [
            f"build.gradle: testAiTestController must declare exactly: {CONTROLLER_COMMANDLINE}"
        ])

    def test_controller_second_commandline_fails(self):
        self.write("build.gradle", VALID_GRADLE.replace(
            CONTROLLER_COMMANDLINE,
            CONTROLLER_COMMANDLINE + "\n    commandLine 'python3', 'scripts/run_controller_tests.py'",
        ))
        failures = self.check()
        self.assertIn(f"build.gradle: testAiTestController must declare exactly: {CONTROLLER_COMMANDLINE}", failures)
        self.assertIn("build.gradle: must not reference run_controller_tests.py", failures)

    def test_each_check_dependency_removal_fails(self):
        for line in CHECK_DEPENDS_ON:
            with self.subTest(line=line):
                self.write("build.gradle", VALID_GRADLE.replace(f"    {line}\n", ""))
                self.assertEqual(self.check(), [f"build.gradle: check must retain: {line}"])

    def test_check_headless_gametest_fails(self):
        self.write("build.gradle", VALID_GRADLE.replace(
            "tasks.named('check') {\n",
            "tasks.named('check') {\n    dependsOn tasks.named('runGameTestServer')\n",
        ))
        self.assertEqual(self.check(), ["build.gradle: check must never launch headless GameTest"])

    def test_missing_gradle_tasks_fail(self):
        without_controller = VALID_GRADLE.replace(
            "tasks.register('testAiTestController', Exec) {", "tasks.register('otherTask', Exec) {",
        )
        self.write("build.gradle", without_controller)
        self.assertEqual(self.check(), ["build.gradle: task 'testAiTestController' is missing"])
        without_check = VALID_GRADLE.replace("tasks.named('check') {", "tasks.named('otherCheck') {")
        self.write("build.gradle", without_check)
        self.assertEqual(self.check(), ["build.gradle: task 'check' configuration block is missing"])

    def test_missing_build_gradle_fails(self):
        (self.root / "build.gradle").unlink()
        self.assertEqual(self.check(), ["build.gradle: file is missing"])

    def test_groovy_comment_mentioning_internal_runner_is_not_an_invocation(self):
        self.write("build.gradle", VALID_GRADLE.replace(
            "tasks.register('testAiTestController', Exec) {",
            "// run_controller_tests.py was replaced by the public unittest modules.\n"
            "tasks.register('testAiTestController', Exec) {",
        ))
        self.assertEqual(self.check(), [])

    def test_braces_in_string_literals_do_not_break_task_blocks(self):
        self.write("build.gradle", VALID_GRADLE.replace(
            "'Runs the public Python controller boundary tests.'",
            "'Runs {public} Python boundary tests.'",
        ))
        self.assertEqual(self.check(), [])

    # --- main() reporting ---

    def test_main_returns_1_and_prints_each_drift_to_stderr(self):
        (self.root / ".github/workflows/build.yml").unlink()
        stderr = io.StringIO()
        with unittest.mock.patch.object(check_workflow_contract, "ROOT", self.root):
            with contextlib.redirect_stderr(stderr):
                status = check_workflow_contract.main()
        self.assertEqual(status, 1)
        self.assertEqual(stderr.getvalue(), ".github/workflows/build.yml: file is missing\n")

    def test_main_returns_0_and_stays_silent_on_valid_repository(self):
        stderr = io.StringIO()
        with unittest.mock.patch.object(check_workflow_contract, "ROOT", self.root):
            with contextlib.redirect_stderr(stderr):
                status = check_workflow_contract.main()
        self.assertEqual(status, 0)
        self.assertEqual(stderr.getvalue(), "")


class RealRepositorySmokeCase(unittest.TestCase):
    """Integration-dependent: passes once the S2 edits to the shared files have landed."""

    def test_real_repository_matches_the_frozen_contract(self):
        self.assertEqual(check_workflow_contract.check_repository(check_workflow_contract.ROOT), [])


if __name__ == "__main__":
    unittest.main()
