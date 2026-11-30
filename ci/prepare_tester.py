"""Build and verify the private PRPlus tester bundle. This tool never publishes it."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "pl.prplus.archive.candidate"
ACTIVITY = "pl.prplus.archive.MainActivity"
BUILD_TOOLS = "35.0.0"
COMPILE_SDK = 36
TASK = ":app:assembleCandidate"
RECORD_TASK = ":app:recordCandidateBuildEnvironment"
MIN_SDK, TARGET_SDK = 26, 36
DOCUMENTS = {"RELEASE-NOTES.md": "docs/TESTER_RELEASE_NOTES.md", "DEVICE-ACCEPTANCE.md": "docs/TESTER_DEVICE_ACCEPTANCE.md"}
PROVENANCE = "provenance.json"
CHECKSUMS = "SHA256SUMS"
SIGNER = re.compile(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", re.MULTILINE)
PERMISSION = re.compile(r"^(uses-permission[^:]*): name='([^']+)'", re.MULTILINE)
ALLOWED_PERMISSIONS = {
    "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    "android.permission.WAKE_LOCK", f"{PACKAGE}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def capture(*args):
    result = subprocess.run(args, cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if result.returncode != 0:
        raise RuntimeError(f"{Path(args[0]).name} failed ({result.returncode}): {result.stdout[-1500:].strip()}")
    return result.stdout.strip()


def reviewed_tree(commit):
    require(capture("git", "rev-parse", "HEAD") == commit and not capture("git", "status", "--porcelain=v1", "--untracked-files=all"),
            "Worktree is dirty or does not match the supplied commit")
    return capture("git", "rev-parse", "HEAD^{tree}")


def properties(path):
    return dict(line.split("=", maxsplit=1) for line in path.read_text().splitlines() if "=" in line and not line.startswith("#"))


def version():
    props = properties(ROOT / "gradle/prplus-tester.properties")
    name, code = props["versionName"], int(props["versionCode"])
    require(re.fullmatch(r"\d+\.\d+\.\d+-tester\.[1-9]\d*", name) and 0 < code <= 2_100_000_000,
            "Invalid tester version")
    return name, code


def apk_name(commit):
    return f"PRPlus-{version()[0]}-{commit[:12]}.apk"


def manifest_contract(badging, tree):
    name, code = version()
    require(f"package: name='{PACKAGE}' versionCode='{code}' versionName='{name}' " in badging
            and f"sdkVersion:'{MIN_SDK}'" in badging.splitlines()
            and f"compileSdkVersion='{COMPILE_SDK}'" in badging.splitlines()[0]
            and f"targetSdkVersion:'{TARGET_SDK}'" in badging.splitlines(),
            "Unexpected package, version or Android API levels")
    require(f"launchable-activity: name='{ACTIVITY}' " in badging
            and "application-label:'PRPlus (wersja testowa)'" in badging.splitlines(),
            "The candidate launcher or label is incorrect")
    declared = PERMISSION.findall(badging)
    require(all(kind == "uses-permission" for kind, _ in declared)
            and {permission for _, permission in declared} == ALLOWED_PERMISSIONS,
            "Unexpected candidate permissions")
    require(not re.search(r"android:(debuggable|testOnly)\b", tree)
            and not re.search(r"android:networkSecurityConfig\b", tree)
            and "androidx.activity.ComponentActivity" not in tree,
            "Debug/test-only, cleartext override or test activity present")
    for flag in ("allowBackup", "fullBackupContent", "usesCleartextTraffic"):
        require(re.search(rf"android:{flag}\(0x[0-9a-f]+\)=\(type 0x12\)0x0(?:\s|$)", tree),
                f"Required disabled manifest setting missing: {flag}")
    require(re.search(r"android:dataExtractionRules\(0x[0-9a-f]+\)=@0x[0-9a-f]+", tree) and
            re.findall(r'android:authorities\(0x[0-9a-f]+\)="([^"]+)"', tree) == [f"{PACKAGE}.androidx-startup"],
            "Backup rules or candidate-specific provider authority missing")


def backup_contract(tree):
    blocks = re.split(r"^  E: (cloud-backup|device-transfer) \(line=\d+\)$", tree, flags=re.MULTILINE)
    message = "Application databases must be excluded from both backup and device transfer"
    require(blocks[1::2] == ["cloud-backup", "device-transfer"], message)
    for block in blocks[2::2]:
        children = re.split(r"^    E: ([\w-]+) \(line=\d+\)$", block, flags=re.MULTILINE)
        require(children[1::2] == ["exclude"], message)
        attrs = re.findall(r'^      A: (domain|path)="([^"]*)"', children[2], re.MULTILINE)
        require(sorted(attrs) == [("domain", "database"), ("path", ".")], message)


def inspect_apk(apk, sdk, fingerprint, commit):
    tools = sdk / "build-tools" / BUILD_TOOLS
    signature = capture(tools / "apksigner", "verify", "--print-certs", "--min-sdk-version", str(MIN_SDK), apk)
    require(SIGNER.findall(signature) == [fingerprint] and
            "Signer #1 certificate DN: C=US, O=Android, CN=Android Debug" in signature.splitlines(),
            "APK signer does not match the expected Android debug certificate")
    aapt = tools / "aapt"
    manifest = capture(aapt, "dump", "xmltree", apk, "AndroidManifest.xml")
    manifest_contract(capture(aapt, "dump", "badging", apk), manifest)
    backup_id = re.search(r"android:dataExtractionRules\(0x[0-9a-f]+\)=@(0x[0-9a-f]+)", manifest).group(1)
    resources = capture(tools / "aapt2", "dump", "resources", apk)
    backup = re.search(rf"^    resource {backup_id} xml/device_only_data\n      \(\) \(file\) (res/[^ \n]+) type=XML$",
                       resources, re.MULTILINE)
    require(backup, "No compiled database-only backup resource at the manifest reference")
    backup_contract(capture(aapt, "dump", "xmltree", apk, backup.group(1)))
    with zipfile.ZipFile(apk) as package:
        names = package.namelist()
        vcs = package.read("META-INF/version-control-info.textproto").decode("utf-8")
        require(re.findall(r'^  revision: "([0-9a-f]{40})"$', vcs, re.MULTILINE) == [commit]
                and re.findall(r'^  local_root_path: "([^"]+)"$', vcs, re.MULTILINE) == ["$PROJECT_DIR"],
                "Signed APK embeds a different source revision or unexpected checkout path")
        dex = [name for name in names if re.fullmatch(r"classes\d*\.dex", name)]
        require(dex and all(b"LocalPlaybackFixture;" not in package.read(part) for part in dex)
                and not any(name.lower().endswith((".mp3", ".aac", ".ogg", ".wav", ".flac", ".jks", ".keystore")) for name in names),
                "Debug fixture, bundled audio or signing material present")
    return {"application_id": PACKAGE, "version_name": version()[0], "version_code": version()[1],
            "min_sdk": MIN_SDK, "target_sdk": TARGET_SDK, "sha256": digest(apk), "bytes": apk.stat().st_size,
            "signer_certificate_sha256": fingerprint}


def gradle_settings():
    distribution = properties(ROOT / "gradle/wrapper/gradle-wrapper.properties")
    archive = re.search(r"/gradle-([\d.]+)-bin\.zip$", distribution["distributionUrl"])
    require(archive, "Expected a pinned binary Gradle distribution")
    return archive.group(1), distribution["distributionSha256Sum"]


def verify_gradle_environment(actual, sdk, java_home):
    require(actual == {"androidSdk": str(sdk), "javaHome": str(java_home),
                       "buildTools": BUILD_TOOLS, "compileSdk": str(COMPILE_SDK),
                       "gradleVersion": gradle_settings()[0]},
            "Gradle/AGP used a different SDK, JDK or pinned build toolchain")


def build_metadata(sdk):
    java = capture(Path(os.environ["JAVA_HOME"]) / "bin/java", "-version")
    gradle_version, gradle_digest = gradle_settings()
    return {"task": TASK, "environment_task": RECORD_TASK, "gradle_version": gradle_version,
            "arch": platform.machine(), "os": platform.system(),
            "java": next(line for line in java.splitlines() if 'version "' in line),
            "build_tools": BUILD_TOOLS, "compile_sdk": COMPILE_SDK,
            "android_platform_sha256": digest(sdk / "platforms" / f"android-{COMPILE_SDK}" / "android.jar"),
            "wrapper_sha256": digest(ROOT / "gradle/wrapper/gradle-wrapper.jar"),
            "gradle_distribution_sha256": gradle_digest}


def expected_files(commit):
    return [apk_name(commit), *DOCUMENTS, PROVENANCE]


def checksum_lines(directory, commit):
    return "".join(f"{digest(directory / name)}  {name}\n" for name in expected_files(commit))


def verify(directory, sdk, commit, tree, fingerprint):
    require(set(path.name for path in directory.iterdir()) == {*expected_files(commit), CHECKSUMS},
            "Unexpected file list in tester bundle")
    require(all(not path.is_symlink() and path.is_file() for path in directory.iterdir()),
            "Tester bundle members must be regular files")
    require((directory / CHECKSUMS).read_text(encoding="ascii") == checksum_lines(directory, commit),
            "Bundle checksum mismatch")
    def unique_fields(pairs):
        fields = dict(pairs)
        require(len(fields) == len(pairs), "Duplicate provenance fields")
        return fields

    record = json.loads((directory / PROVENANCE).read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
    require(isinstance(record, dict), "Invalid provenance record")
    require(type(record.get("schema")) is int and record["schema"] == 1
            and record.get("commit") == commit and record.get("tree") == tree
            and record.get("distribution") == "authorized-tester-only", "Provenance does not match the reviewed revision")
    require(record.get("build") == build_metadata(sdk), "Build provenance differs from the trusted verifier toolchain")
    require(set(record) == {"schema", "commit", "tree", "distribution", "build", "apk"}, "Invalid provenance fields")
    require(record.get("apk") == inspect_apk(directory / apk_name(commit), sdk, fingerprint, commit),
            "Recorded APK identity differs from its verified identity")
    for name, source in DOCUMENTS.items():
        require(digest(directory / name) == digest(ROOT / source), f"{name} does not match the reviewed revision")
    require((directory / "RELEASE-NOTES.md").read_text(encoding="utf-8").startswith(f"# PRPlus {version()[0]}\n"),
            "Release notes do not identify this tester version")
    print(f"Verified {apk_name(commit)} ({record['apk']['sha256']})")


def prepare(directory, sdk, commit, tree, fingerprint, offline):
    require(not (os.environ.get("CI") or os.environ.get("GITHUB_ACTIONS")), "Tester packaging is local/private only")
    require(not directory.exists() and directory.parent.is_dir() and not directory.is_relative_to(ROOT),
            "Use a new bundle directory outside the checkout, under an existing private directory")
    android_user = Path(os.environ.get("ANDROID_USER_HOME", Path.home() / ".android"))
    require((android_user / "debug.keystore").is_file(),
            "Use an existing Android debug certificate; this tool does not set up signing")
    args = ["./gradlew", "--no-daemon", "--max-workers", "1", "--no-build-cache", "--rerun-tasks", RECORD_TASK, TASK]
    if offline:
        args.append("--offline")
    subprocess.run(args, cwd=ROOT, check=True)
    actual = properties(ROOT / "app/build/outputs/candidate-toolchain.properties")
    verify_gradle_environment(actual, sdk, Path(os.environ["JAVA_HOME"]).resolve())
    require(reviewed_tree(commit) == tree, "Checkout changed during packaging")
    source = ROOT / "app/build/outputs/apk/candidate/app-candidate.apk"
    apk = inspect_apk(source, sdk, fingerprint, commit)
    record = {"schema": 1, "commit": commit, "tree": tree, "distribution": "authorized-tester-only",
              "apk": apk, "build": build_metadata(sdk)}
    with tempfile.TemporaryDirectory(prefix=".prplus-tester-", dir=directory.parent) as staging:
        directory_stage = Path(staging) / "bundle"
        directory_stage.mkdir(mode=0o700)
        shutil.copyfile(source, directory_stage / apk_name(commit))
        for name, path in DOCUMENTS.items():
            shutil.copyfile(ROOT / path, directory_stage / name)
        (directory_stage / PROVENANCE).write_text(json.dumps(record, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        (directory_stage / CHECKSUMS).write_text(checksum_lines(directory_stage, commit), encoding="ascii")
        verify(directory_stage, sdk, commit, tree, fingerprint)
        require(not directory.exists(), "Destination appeared during packaging")
        directory_stage.rename(directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("prepare", "verify"))
    parser.add_argument("--commit", required=True, help="full reviewed Git commit")
    parser.add_argument("--certificate-sha256", required=True, help="known non-production tester certificate fingerprint")
    parser.add_argument("--bundle", required=True, type=Path, help="private bundle directory")
    parser.add_argument("--offline", action="store_true", help="do not resolve Gradle dependencies over the network")
    args = parser.parse_args()
    commit, fingerprint = args.commit, args.certificate_sha256.lower()
    try:
        require(sys.platform == "linux", "The tested packaging/verification environment is Linux")
        require(re.fullmatch(r"[0-9a-f]{40}", commit) and re.fullmatch(r"[0-9a-f]{64}", fingerprint),
                "Use a full lowercase Git SHA-1 and a full SHA-256 certificate fingerprint")
        tree = reviewed_tree(commit)
        sdk = Path(os.environ["ANDROID_HOME"]).resolve()
        if args.mode == "prepare":
            prepare(args.bundle.resolve(), sdk, commit, tree, fingerprint, args.offline)
        else:
            verify(args.bundle.resolve(), sdk, commit, tree, fingerprint)
    except (KeyError, OSError, RuntimeError, StopIteration, ValueError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        print(f"tester bundle: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
