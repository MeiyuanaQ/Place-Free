#!/usr/bin/env python3
"""Mechanically check the frozen S2 CI-integrity contract (stdlib only, no YAML dependency).

Rules, per .scratch/mc-reopen-ci-integrity/spec.md S2 and the shared S2 contract:
  * .gitignore keeps the internal AI-workflow section exactly: the internal ignore
    entries followed by the exact public scripts whitelist; internal paths must not
    be re-exposed anywhere in the file.
  * .github/workflows/build.yml carries separate simple run steps for check_text,
    check_workflow_contract, ./gradlew build and the unified GameTest entry
    (python3 scripts/ai_test.py gametest). No run may launch GameTest through Gradle
    (gameTestServer, case-insensitive); no other run may contain gametest or invoke
    ai_test.py, and the unified entry must not be duplicated.
  * build.gradle task testAiTestController declares exactly the public unittest
    commandLine and never references run_controller_tests.py; check retains both
    frozen dependsOn lines and never launches headless GameTest.

Run with: python3 scripts/check_workflow_contract.py
"""

from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]

GITIGNORE = ".gitignore"
WORKFLOW = ".github/workflows/build.yml"
GRADLE = "build.gradle"

INTERNAL_HEADER = "### Internal AI workflow state (local only, not published) ###"
INTERNAL_ENTRIES = [
    ".scratch/",
    ".omp/",
    "WATCHDOG.yml",
    "AGENTS.md",
    "GLOSSARY.md",
    "CODING_STANDARDS.md",
    "物品形态选中轮廓_PLAN.md",
    "docs/",
    "scripts/",
    "tools/",
]
PUBLIC_WHITELIST = [
    "!scripts/",
    "scripts/*",
    "!scripts/ai_test.py",
    "!scripts/check_text.py",
    "!scripts/test_ai_test.py",
    "!scripts/test_check_text.py",
    "!scripts/check_workflow_contract.py",
    "!scripts/test_workflow_contract.py",
]

UNIFIED_GAMETEST_ENTRY = "python3 scripts/ai_test.py gametest"
REQUIRED_RUNS = [
    "python3 scripts/check_text.py",
    "python3 scripts/check_workflow_contract.py",
    "./gradlew build",
    UNIFIED_GAMETEST_ENTRY,
]

CONTROLLER_COMMANDLINE = (
    "commandLine 'python3', '-m', 'unittest', 'scripts.test_ai_test', "
    "'scripts.test_check_text', 'scripts.test_workflow_contract', '-v'"
)
CHECK_DEPENDS_ON = [
    "dependsOn tasks.named('verifyMainJarIsolation'), tasks.named('testAiTestController')",
    "dependsOn tasks.named('compileGametestJava'), tasks.named('compileClienttestJava')",
]

_BLOCK_SCALAR = re.compile(r"[|>](?:[0-9][+-]?|[+-][0-9]?)?")


def _significant(lines: list) -> list:
    """Stripped non-blank, non-comment lines."""
    return [line.strip() for line in lines if line.strip() and not line.strip().startswith("#")]


def check_gitignore(path: Path) -> list:
    if not path.is_file():
        return [f"{GITIGNORE}: file is missing"]
    text = path.read_text(encoding="utf-8")
    failures = []

    sections = []
    current = None
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith("###") and stripped.endswith("###"):
            current = [] if stripped == INTERNAL_HEADER else None
            if current is not None:
                sections.append(current)
        elif current is not None:
            current.append(line)

    if not sections:
        failures.append(f"{GITIGNORE}: missing section header '{INTERNAL_HEADER}'")
        section = []
    else:
        if len(sections) > 1:
            failures.append(f"{GITIGNORE}: section header '{INTERNAL_HEADER}' is duplicated")
        section = sections[0]
    actual = _significant(section)
    expected = INTERNAL_ENTRIES + PUBLIC_WHITELIST
    missing = [line for line in expected if line not in actual]
    unexpected = [line for line in actual if line not in expected]
    for line in missing:
        failures.append(f"{GITIGNORE}: internal section is missing required line '{line}'")
    for line in unexpected:
        failures.append(f"{GITIGNORE}: internal section has unexpected line '{line}'")
    if not missing and not unexpected and actual != expected:
        failures.append(f"{GITIGNORE}: internal section lines are out of order")

    whitelist_negations = {line for line in PUBLIC_WHITELIST if line.startswith("!")}
    significant = _significant(text.splitlines())
    for line in significant:
        if line.startswith("!scripts/") or line == "!scripts":
            if line not in whitelist_negations:
                failures.append(f"{GITIGNORE}: '{line}' exposes a non-public scripts entry")
        elif line.startswith("!") and line[1:] in INTERNAL_ENTRIES:
            failures.append(f"{GITIGNORE}: '{line}' re-exposes internal path '{line[1:]}'")
    for negation in sorted(whitelist_negations):
        if significant.count(negation) > 1:
            failures.append(
                f"{GITIGNORE}: whitelist line '{negation}' is duplicated outside the internal section"
            )
    return failures


def workflow_run_commands(text: str) -> list:
    """Every step's run command in a workflow, without a YAML dependency.

    Handles plain and quoted single-line values plus |/> block scalars; a block's
    lines are joined with newlines, so multi-command blocks never compare equal to
    a required simple step.
    """
    lines = text.splitlines()
    commands = []
    i = 0
    while i < len(lines):
        line = lines[i]
        stripped = line.strip()
        i += 1
        if not stripped or stripped.startswith("#"):
            continue
        key = stripped[2:].strip() if stripped.startswith("- ") else stripped
        if not key.startswith("run:"):
            continue
        value = key[len("run:"):].strip()
        if _BLOCK_SCALAR.fullmatch(value):
            indent = len(line) - len(line.lstrip())
            block = []
            while i < len(lines):
                follow = lines[i]
                if not follow.strip():
                    block.append("")
                    i += 1
                    continue
                if len(follow) - len(follow.lstrip()) <= indent:
                    break
                block.append(follow.strip())
                i += 1
            commands.append("\n".join(block).strip())
            continue
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "'\"":
            value = value[1:-1]
        else:
            value = value.split(" #", 1)[0].strip()
        commands.append(value)
    return commands


def check_workflow(path: Path) -> list:
    if not path.is_file():
        return [f"{WORKFLOW}: file is missing"]
    commands = workflow_run_commands(path.read_text(encoding="utf-8"))
    failures = []
    for required in REQUIRED_RUNS:
        if required not in commands:
            failures.append(f"{WORKFLOW}: missing separate simple run step '{required}'")
    duplicates = commands.count(UNIFIED_GAMETEST_ENTRY)
    if duplicates > 1:
        failures.append(f"{WORKFLOW}: unified GameTest entry run step is duplicated ({duplicates} times)")
    for command in commands:
        if command == UNIFIED_GAMETEST_ENTRY:
            continue
        if "gametestserver" in command.lower():
            failures.append(f"{WORKFLOW}: run step launches GameTest through Gradle: '{command}'")
        elif "gametest" in command.lower() or "ai_test.py" in command:
            failures.append(f"{WORKFLOW}: run step bypasses the unified GameTest entry: '{command}'")
    return failures


def _strip_groovy_comments(text: str) -> str:
    """Blank out // and /* */ comments, keeping string literals and newlines intact."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        char = text[i]
        if char in "'\"":
            quote = char
            out.append(char)
            i += 1
            while i < n:
                if text[i] == "\\" and i + 1 < n:
                    out.append(text[i:i + 2])
                    i += 2
                    continue
                out.append(text[i])
                if text[i] == quote:
                    i += 1
                    break
                i += 1
            continue
        if char == "/" and i + 1 < n and text[i + 1] == "/":
            newline = text.find("\n", i)
            if newline == -1:
                break
            i = newline
            continue
        if char == "/" and i + 1 < n and text[i + 1] == "*":
            end = text.find("*/", i + 2)
            i = n if end == -1 else end + 2
            continue
        out.append(char)
        i += 1
    return "".join(out)


def _task_block(text: str, name: str):
    """Body of tasks.register('name'...) { } / tasks.named('name') { }, or None.

    A bare tasks.named('name') reference inside dependsOn does not match: the
    header must be followed by an opening brace. Braces inside string literals
    are ignored.
    """
    header = re.compile(
        r"tasks\.(?:register|named)\(\s*['\"]" + re.escape(name) + r"['\"][^)]*\)\s*\{"
    )
    match = header.search(text)
    if match is None:
        return None
    start = match.end() - 1
    depth = 0
    i = start
    n = len(text)
    while i < n:
        char = text[i]
        if char in "'\"":
            quote = char
            i += 1
            while i < n:
                if text[i] == "\\":
                    i += 2
                    continue
                if text[i] == quote:
                    break
                i += 1
            i += 1
            continue
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return text[start + 1:i]
        i += 1
    return None


def check_gradle(path: Path) -> list:
    if not path.is_file():
        return [f"{GRADLE}: file is missing"]
    text = _strip_groovy_comments(path.read_text(encoding="utf-8"))
    failures = []
    if "run_controller_tests" in text:
        failures.append(f"{GRADLE}: must not reference run_controller_tests.py")
    controller = _task_block(text, "testAiTestController")
    if controller is None:
        failures.append(f"{GRADLE}: task 'testAiTestController' is missing")
    else:
        command_lines = [
            line.strip() for line in controller.splitlines() if line.strip().startswith("commandLine")
        ]
        if command_lines != [CONTROLLER_COMMANDLINE]:
            failures.append(f"{GRADLE}: testAiTestController must declare exactly: {CONTROLLER_COMMANDLINE}")
    check = _task_block(text, "check")
    if check is None:
        failures.append(f"{GRADLE}: task 'check' configuration block is missing")
    else:
        check_lines = {line.strip() for line in check.splitlines()}
        for dependency in CHECK_DEPENDS_ON:
            if dependency not in check_lines:
                failures.append(f"{GRADLE}: check must retain: {dependency}")
        if "gametestserver" in check.lower() or ("ai_test.py" in check and "gametest" in check.lower()):
            failures.append(f"{GRADLE}: check must never launch headless GameTest")
    return failures


def check_repository(root: Path) -> list:
    """All frozen-contract drift messages for the repository at root; empty when valid."""
    return (
        check_gitignore(root / GITIGNORE)
        + check_workflow(root / WORKFLOW)
        + check_gradle(root / GRADLE)
    )


def main() -> int:
    failures = check_repository(ROOT)
    for failure in failures:
        print(failure, file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
