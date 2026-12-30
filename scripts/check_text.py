#!/usr/bin/env python3
"""Check text files: final newline, test bootstrap calls, and canonical placefree terminology.

NeoForge unit tests must initialize through NeoForgeTestBootstrap.bootstrap(); a direct
Bootstrap.bootStrap() statement anywhere else in the test tree is a mechanical error (it is
how a missing LoadingModList initialization sneaks in). The helper itself is exempt.
"""

import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
TEXT_SUFFIXES = {
    ".cfg",
    ".css",
    ".gradle",
    ".html",
    ".java",
    ".js",
    ".json",
    ".md",
    ".properties",
    ".py",
    ".sh",
    ".snbt",
    ".toml",
    ".ts",
    ".txt",
    ".xml",
    ".yaml",
    ".yml",
}
TEXT_NAMES = {".editorconfig", ".gitattributes", ".gitignore", "gradlew"}

BOOTSTRAP_HELPER = Path("src/test/java/com/youthxin/placefree/testsupport/NeoForgeTestBootstrap.java")
BOOTSTRAP_CALL = re.compile(r"\bBootstrap\s*\.\s*bootStrap\s*\(\s*\)")
TERM_ALIASES = {
    "自由放置": ("离网放置", "随意放置", "自由模式"),
    "放置物": ("展示物", "离网方块"),
    "方块放置物": ("自由方块",),
    "物品放置物": ("展示物品", "存储实体"),
    "轮廓": ("涂蜡轮廓", "waxed outline", "幽灵放置", "残影", "临时轮廓"),
    "原点格": ("宿主格",),
    "翻滚": ("旋转Z",),
    "人工视觉确认": ("AI 看图确认", "无报错即视觉通过"),
    "测试通过": ("启动成功即通过", "无报错即通过"),
    "实机测试": ("AI 看图测试", "用户存档测试"),
    "视觉检查项": ("截图断言", "画面自动验收"),
}
STANDING_MARKDOWN = (
    Path("AGENTS.md"),
    Path("CODING_STANDARDS.md"),
    Path("GLOSSARY.md"),
    Path("物品形态选中轮廓_PLAN.md"),
)


def missing_final_newline(path: Path) -> bool:
    with path.open("rb") as stream:
        stream.seek(0, os.SEEK_END)
        if stream.tell() == 0:
            return False
        stream.seek(-1, os.SEEK_END)
        return stream.read(1) != b"\n"


def strip_java_comments_and_literals(source: str) -> str:
    """Blank out comment and string/char literal bodies, preserving offsets and newlines."""
    out = []
    i = 0
    n = len(source)
    while i < n:
        ch = source[i]
        pair = source[i : i + 2]
        if pair == "//":
            end = source.find("\n", i)
            if end == -1:
                end = n
            out.append(" " * (end - i))
            i = end
        elif pair == "/*":
            end = source.find("*/", i + 2)
            end = n if end == -1 else end + 2
            out.append("".join(c if c == "\n" else " " for c in source[i:end]))
            i = end
        elif ch in "\"'":
            end = i + 1
            closed = False
            while end < n:
                c = source[end]
                if c == "\\":
                    end += 2
                    continue
                if c == ch:
                    end += 1
                    closed = True
                    break
                end += 1
            body_end = end - 1 if closed else min(end, n)
            out.append(ch)
            out.append("".join(c if c == "\n" else " " for c in source[i + 1 : body_end]))
            if closed:
                out.append(ch)
            i = end
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def bootstrap_call_lines(source: str) -> list:
    """1-based lines holding a direct Bootstrap.bootStrap() call, ignoring comments/literals."""
    stripped = strip_java_comments_and_literals(source)
    return [stripped.count("\n", 0, match.start()) + 1 for match in BOOTSTRAP_CALL.finditer(stripped)]


def bootstrap_failures(relative: Path, source: str) -> list:
    """Failure messages for direct bootstrap calls in test Java outside the shared helper."""
    if relative == BOOTSTRAP_HELPER:
        return []
    if relative.suffix != ".java" or relative.parts[:2] != ("src", "test"):
        return []
    return [
        f"{relative}:{line}: direct Bootstrap.bootStrap() call; use NeoForgeTestBootstrap.bootstrap()"
        for line in bootstrap_call_lines(source)
    ]


def terminology_failures(relative: Path, source: str) -> list:
    if relative.suffix != ".md":
        return []
    failures = []
    for line_number, line in enumerate(source.splitlines(), 1):
        for canonical, aliases in TERM_ALIASES.items():
            for alias in aliases:
                pattern = rf"(?<![A-Za-z]){re.escape(alias)}(?![A-Za-z])"
                if re.search(pattern, line, re.IGNORECASE):
                    failures.append(f"{relative}:{line_number}: use {canonical}, not {alias}")
    return failures


def candidate_files() -> set[Path]:
    tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT)
    files = {Path(os.fsdecode(raw_name)) for raw_name in tracked.split(b"\0") if raw_name}
    files.update(path for path in STANDING_MARKDOWN if (ROOT / path).is_file())
    docs = ROOT / "docs"
    if docs.is_dir():
        files.update(path.relative_to(ROOT) for path in docs.rglob("*.md") if path.is_file())
    return files


def main() -> int:
    failures = []
    for relative in sorted(candidate_files()):
        if relative.parts[0] == "reference":
            continue  # Preserve third-party reference snapshots byte-for-byte.
        path = ROOT / relative
        if path.suffix not in TEXT_SUFFIXES and path.name not in TEXT_NAMES:
            continue
        if not path.is_file():
            continue
        if missing_final_newline(path):
            failures.append(f"{relative}: missing final newline")
        if path.suffix == ".java":
            failures.extend(bootstrap_failures(relative, path.read_text(encoding="utf-8")))
        if path.suffix == ".md":
            failures.extend(terminology_failures(relative, path.read_text(encoding="utf-8")))

    for failure in failures:
        print(failure)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
