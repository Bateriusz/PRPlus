#!/usr/bin/env python3
"""Stage only Android CI evidence and reject a successful gate with no real tests."""

from pathlib import Path
import hashlib
import shutil
import struct
import sys
import tempfile
import xml.etree.ElementTree as ET
import zlib

UI_IMAGES = ("home.png", "startup-directory-index.png", "startup-home-episode-index.png", "link-preview.png", "programme-complete.png", "selected-programme-source.png", "player.png", "mini-player.png")
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def copy_reports(source, destination, suffixes, pattern="*"):
    """Copy the known report formats without dereferencing repo symlinks."""
    if not source.is_dir() or source.is_symlink() or source.absolute() != source.resolve():
        return
    for item in source.rglob(pattern):
        relative = item.relative_to(source)
        if any(part.startswith(".") for part in relative.parts):
            continue
        if item.is_symlink() or not item.is_file() or not item.resolve().is_relative_to(source):
            continue
        if item.suffix not in suffixes:
            continue
        target = destination / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(item, target)


def test_results(directory):
    completed = 0
    failed = []
    for report in sorted(directory.rglob("TEST-*.xml")):
        # Connected tests can fail before the first application test starts.
        try:
            root = ET.parse(report).getroot()
        except (ET.ParseError, OSError):
            continue
        for case in root.iter("testcase"):
            name, klass = case.get("name", ""), case.get("classname", "")
            if not klass.startswith("pl.prplus.archive.") or not name or case.find("skipped") is not None:
                continue
            completed += 1
            if case.find("failure") is not None or case.find("error") is not None:
                failed.append(f"{klass}.{name}")
    return completed, failed


def prepare(mode, evidence):
    """Archive only known previous outputs, outside the current artifact root."""
    build = Path.cwd() / "app/build"
    reports = build / "reports"
    if mode == "build":
        paths = [
            build / "test-results/testDebugUnitTest",
            reports / "tests/testDebugUnitTest",
            build / "outputs/apk/debug",
            *(reports / f"lint-results-debug.{kind}" for kind in ("xml", "html", "txt")),
        ]
    else:
        paths = [
            build / "outputs/androidTest-results/connected/debug",
            reports / "androidTests/connected/debug",
        ]
    paths.extend(evidence / name for name in ("junit-xml", "junit-html", "apk", "lint", "ui-screenshots"))
    backup = None
    for index, path in enumerate(paths):
        if not path.exists() and not path.is_symlink():
            continue
        if path.absolute() != path.resolve():
            raise ValueError(f"Refusing to follow a non-canonical report path: {path}")
        if backup is None:
            backup = Path(tempfile.mkdtemp(prefix="prplus-previous-", dir=evidence.parent))
        shutil.move(path, backup / f"{index}-{path.name}")
    if backup is not None:
        print(f"Previous build/test outputs saved separately: {backup}")


def valid_ui_image(path):
    """Validate the bounded PNG container, including both dimensions and chunk CRCs."""
    try:
        if path.is_symlink() or not 45 <= path.stat().st_size <= 8 * 1024 * 1024:
            return False
        data = path.read_bytes()
    except OSError:
        return False
    if not data.startswith(PNG_SIGNATURE):
        return False
    offset = len(PNG_SIGNATURE)
    has_pixels = False
    while offset + 12 <= len(data):
        size = struct.unpack_from(">I", data, offset)[0]
        end = offset + size + 12
        if end > len(data):
            return False
        chunk = data[offset + 4:end - 4]
        checksum = struct.unpack_from(">I", data, end - 4)[0]
        if checksum != zlib.crc32(chunk):
            return False
        kind = chunk[:4]
        if offset == len(PNG_SIGNATURE):
            if kind != b"IHDR" or size != 13:
                return False
            width, height = struct.unpack_from(">II", chunk, 4)
            if not (1 <= width <= 4096 and 1 <= height <= 4096):
                return False
        if kind == b"IDAT" and size:
            has_pixels = True
        if kind == b"IEND":
            return has_pixels and size == 0 and end == len(data)
        offset = end
    return False


def main():
    if sys.argv[1] == "validate-ui-image":
        return 0 if valid_ui_image(Path(sys.argv[2])) else 1
    if sys.argv[1] == "prepare":
        mode, evidence = sys.argv[2:]
        prepare(mode, Path(evidence))
        return 0
    mode, evidence, phase, exit_code = sys.argv[1:]
    evidence = Path(evidence)
    exit_code = int(exit_code)
    build = Path.cwd() / "app/build"
    reports = build / "reports"
    xml = evidence / "junit-xml"
    html_suffixes = {".html", ".css", ".js", ".png", ".svg", ".txt"}

    if mode == "build" and phase in {"gradle-build", "finished"}:
        copy_reports(build / "test-results/testDebugUnitTest", xml, {".xml"})
        copy_reports(reports / "tests/testDebugUnitTest", evidence / "junit-html", html_suffixes)
        copy_reports(reports, evidence / "lint", {".xml", ".html", ".txt"}, "lint-results-debug.*")
        copy_reports(build / "outputs/apk/debug", evidence / "apk", {".apk"})
        apk = evidence / "apk" / "app-debug.apk"
        if apk.is_file():
            with apk.open("rb") as stream:
                digest = hashlib.sha256()
                for block in iter(lambda: stream.read(1024 * 1024), b""):
                    digest.update(block)
            apk.with_suffix(".apk.sha256").write_text(f"{digest.hexdigest()}  {apk.name}\n", encoding="ascii")
    elif mode == "instrumentation" and phase in {"gradle-instrumentation", "ui-evidence", "finished"}:
        copy_reports(build / "outputs/androidTest-results/connected/debug", xml, {".xml"})
        copy_reports(reports / "androidTests/connected/debug", evidence / "junit-html", html_suffixes)

    report_phase = phase in {"gradle-build", "gradle-instrumentation", "ui-evidence", "finished"}
    completed, failed = test_results(xml) if report_phase else (0, [])
    if exit_code:
        if failed:
            result = "TEST FAILURE (application test case reported)"
        elif phase in {"setup", "kvm", "device-boot"}:
            result = "INFRASTRUCTURE FAILURE (before test execution)"
        elif phase == "gradle-instrumentation":
            result = "RUNNER, DEVICE OR GRADLE FAILURE (no application test failure reported)"
        elif phase == "ui-evidence" and completed:
            result = "MISSING OR INVALID UI SCREENSHOT EVIDENCE (application tests reported no failures)"
        else:
            result = "GRADLE, BUILD OR LINT FAILURE (see Gradle log)"
    elif not completed:
        result = "NO APPLICATION TEST RESULTS (not a pass)"
    elif failed:
        result = "TEST FAILURE (unexpected successful Gradle exit)"
    elif mode == "instrumentation" and phase == "finished" and not all(
        valid_ui_image(evidence / "ui-screenshots" / name) for name in UI_IMAGES
    ):
        result = "MISSING OR INVALID UI SCREENSHOT EVIDENCE (application tests reported no failures)"
    elif mode == "build" and not all(
        (evidence / artifact).is_file()
        for artifact in ("apk/app-debug.apk", "lint/lint-results-debug.xml")
    ):
        result = "MISSING APK OR LINT REPORT (not a pass)"
    else:
        result = "PASSED"

    lines = [
        f"mode={mode}",
        f"phase={phase}",
        f"command_exit_code={exit_code}",
        f"application_test_cases={completed}",
        f"result={result}",
        *(f"failed_test={name}" for name in failed),
    ]
    summary = "\n".join(lines) + "\n"
    (evidence / "result.txt").write_text(summary, encoding="utf-8")
    print(summary, end="")
    return 0 if result == "PASSED" else 1


if __name__ == "__main__":
    sys.exit(main())
