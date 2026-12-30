#!/usr/bin/env python3
"""Tests for scripts/check_text.py: newline, NeoForge bootstrap, and terminology rules.

Synthetic fixtures and temporary git repos only; no game, Gradle, CI or network is
touched. Run with:
    python3 -m unittest scripts.test_check_text -v
"""

import contextlib
import io
from pathlib import Path
import subprocess
import tempfile
import unittest
import unittest.mock

from scripts import check_text

DIRECT_CALL_TEST = """package com.example;

import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;

class FooTest {
    @BeforeAll
    static void bootstrap() {
        Bootstrap.bootStrap();
    }
}
"""


class BootstrapRuleCase(unittest.TestCase):
    def test_direct_call_in_a_test_is_rejected(self):
        relative = Path("src/test/java/com/example/FooTest.java")
        failures = check_text.bootstrap_failures(relative, DIRECT_CALL_TEST)
        self.assertEqual(len(failures), 1)
        self.assertIn(str(relative), failures[0])
        self.assertIn(":9:", failures[0])
        self.assertIn("NeoForgeTestBootstrap.bootstrap()", failures[0])

    def test_helper_itself_is_exempt(self):
        source = DIRECT_CALL_TEST.replace("package com.example;", "package com.youthxin.placefree.testsupport;")
        self.assertEqual(check_text.bootstrap_failures(check_text.BOOTSTRAP_HELPER, source), [])

    def test_comments_do_not_trigger(self):
        source = (
            "// Bootstrap.bootStrap();\n"
            "/* Bootstrap.bootStrap(); */\n"
            "/** Javadoc mentioning Bootstrap.bootStrap() is fine. */\n"
            "class FooTest {\n"
            "    void run() { /* multi\n"
            "       line Bootstrap.bootStrap(); */ }\n"
            "}\n"
        )
        self.assertEqual(check_text.bootstrap_call_lines(source), [])

    def test_string_and_char_literals_do_not_trigger(self):
        source = (
            'String s = "Bootstrap.bootStrap()";\n'
            "String escaped = \"\\\"Bootstrap.bootStrap()\\\"\";\n"
            "char c = '\"';\n"
            'String block = """\n'
            "        Bootstrap.bootStrap();\n"
            '        """;\n'
        )
        self.assertEqual(check_text.bootstrap_call_lines(source), [])

    def test_slashes_in_a_string_do_not_hide_a_real_call(self):
        source = 'String url = "http://example.com"; Bootstrap.bootStrap();\n'
        self.assertEqual(check_text.bootstrap_call_lines(source), [1])

    def test_quotes_in_a_block_comment_do_not_extend_it(self):
        source = '/* " */ Bootstrap.bootStrap();\n'
        self.assertEqual(check_text.bootstrap_call_lines(source), [1])

    def test_line_numbers_survive_block_comments_and_blank_bodies(self):
        source = "/* header\n\n   Bootstrap.bootStrap();\n*/\nclass FooTest {\n    void x() {\n        Bootstrap.bootStrap();\n    }\n}\n"
        self.assertEqual(check_text.bootstrap_call_lines(source), [7])
        stripped = check_text.strip_java_comments_and_literals(source)
        self.assertEqual(len(stripped), len(source))
        self.assertEqual(
            [i for i, c in enumerate(source) if c == "\n"],
            [i for i, c in enumerate(stripped) if c == "\n"],
        )

    def test_whitespace_and_qualified_calls_are_caught(self):
        source = "net.minecraft.server.Bootstrap . bootStrap ( );\nBootstrap.bootStrap();\n"
        self.assertEqual(check_text.bootstrap_call_lines(source), [1, 2])

    def test_production_java_and_non_java_are_out_of_scope(self):
        for relative in (
            Path("src/main/java/com/example/BootstrapUser.java"),
            Path("scripts/check_text.py"),
        ):
            self.assertEqual(check_text.bootstrap_failures(relative, DIRECT_CALL_TEST), [])

    def test_any_java_in_the_test_tree_is_covered(self):
        relative = Path("src/test/resources/snippet.java")
        self.assertEqual(len(check_text.bootstrap_failures(relative, DIRECT_CALL_TEST)), 1)


class TerminologyRuleCase(unittest.TestCase):
    def test_every_registered_alias_is_rejected(self):
        self.assertEqual(len(check_text.TERM_ALIASES), 11)
        for canonical, aliases in check_text.TERM_ALIASES.items():
            for alias in aliases:
                with self.subTest(canonical=canonical, alias=alias):
                    failures = check_text.terminology_failures(Path("GLOSSARY.md"), alias + "\n")
                    self.assertTrue(any(f"use {canonical}, not {alias}" in failure for failure in failures))

    def test_canonical_terms_and_english_substrings_pass(self):
        source = "自由放置、放置物、人工视觉确认\nyawning pitcher rolling\n"
        self.assertEqual(check_text.terminology_failures(Path("GLOSSARY.md"), source), [])

    def test_non_markdown_is_out_of_scope(self):
        self.assertEqual(check_text.terminology_failures(Path("Example.java"), "yaw\n"), [])

    def test_line_numbers_and_case_insensitive_aliases(self):
        failures = check_text.terminology_failures(Path("docs/agents/domain.md"), "ok\nWAXED OUTLINE\n")
        self.assertEqual(len(failures), 1)
        self.assertIn("docs/agents/domain.md:2: use 轮廓", failures[0])


class NewlineRuleCase(unittest.TestCase):
    def test_final_newline_behavior(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            cases = {
                "with.java": (b"class A {}\n", False),
                "without.java": (b"class A {}", True),
                "empty.java": (b"", False),
                "crlf.java": (b"class A {}\r\n", False),
            }
            for name, (content, expected) in cases.items():
                path = root / name
                path.write_bytes(content)
                self.assertEqual(check_text.missing_final_newline(path), expected, name)


class MainIntegrationCase(unittest.TestCase):
    """One synthetic git repo per test: both rules run over the tracked files only."""

    def run_main(self, files):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True, capture_output=True)
            for name, content in files.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content)
            subprocess.run(["git", "add", "-A"], cwd=root, check=True, capture_output=True)
            stdout = io.StringIO()
            with unittest.mock.patch.object(check_text, "ROOT", root), contextlib.redirect_stdout(stdout):
                code = check_text.main()
            return code, stdout.getvalue()

    def test_violations_are_reported_and_clean_repo_passes(self):
        helper = str(check_text.BOOTSTRAP_HELPER)
        files = {
            "src/test/java/com/example/FooTest.java": DIRECT_CALL_TEST.encode(),
            helper: DIRECT_CALL_TEST.encode(),
            "src/test/java/com/example/CommentTest.java": b"// Bootstrap.bootStrap();\n",
            "notes.txt": b"no newline at end",
            "empty.java": b"",
            "reference/Snapshot.java": b"Bootstrap.bootStrap();",
        }
        code, output = self.run_main(files)
        self.assertEqual(code, 1)
        lines = output.splitlines()
        self.assertEqual(len(lines), 2)
        self.assertIn("src/test/java/com/example/FooTest.java:9: direct Bootstrap.bootStrap() call", output)
        self.assertIn("notes.txt: missing final newline", output)

        clean = {name: content for name, content in files.items() if name != "notes.txt"}
        clean["src/test/java/com/example/FooTest.java"] = b"// Bootstrap.bootStrap();\n"
        clean["notes.txt"] = b"no newline at end\n"
        code, output = self.run_main(clean)
        self.assertEqual(code, 0, output)
        self.assertEqual(output, "")


if __name__ == "__main__":
    unittest.main()
