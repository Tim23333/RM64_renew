"""Canonical input inventory and build identity for the P0 project."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path, PurePosixPath
import stat
import subprocess
from typing import Any


INPUT_LIST = "bridge/jsb/build-inputs.json"
PROFILES = {
    "dev": {"applicationId": "com.rmengine64.dev", "debuggable": True, "task": "assembleDebug"},
    "product": {"applicationId": "com.rmengine64.rm64", "debuggable": False, "task": "assembleRelease"},
}
SOURCE_PREFIXES = ("app/", "bridge/jsb/", "core/classic/", "core/papa/")
EMBEDDED_RECEIPT = "assets/rm64/build.json"
MIN_SDK = 26
ABI = "arm64-v8a"
NATIVE_MEMBERS = tuple(f"lib/{ABI}/{name}" for name in (
    "libcocos.so", "librm64classic_bridge.so", "librm64papa_bridge.so",
))


def tree_digest(root: Path) -> str:
    """Fingerprint the actual compiler/sysroot or Creator native tree, not just its version label."""
    if not root.is_dir():
        raise ValueError(f"missing toolchain tree: {root}")
    files = []
    for path in sorted(root.rglob("*")):
        info = path.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 0x400:
            raise ValueError(f"toolchain tree crosses a link: {path}")
        if path.is_file():
            files.append({"path": path.relative_to(root).as_posix(), "sha256": digest_file(path)})
    if not files:
        raise ValueError(f"empty toolchain tree: {root}")
    return hashlib.sha256(canonical(files)).hexdigest()


def native_contract(plan: dict[str, Any]) -> dict[str, Any]:
    identity = plan["identity"]
    inputs = [item for item in plan["inputs"] if (
        item["path"].startswith(("core/classic/", "core/papa/", "app/native/", "app/settings/"))
        or item["path"] in ("app/package.json", "app/build-config/android.json",
                              "bridge/jsb/CMakeLists.txt", "bridge/jsb/build_android.py",
                              "bridge/jsb/build_provenance.py")
        or item["path"].startswith("bridge/jsb/android/") and item["path"].endswith((".cpp", ".h", ".hpp", ".cmake"))
    )]
    return {"schema": 1, "abi": identity["abi"], "minSdk": identity["minSdk"],
            "profile": identity["profile"], "tools": identity["tools"], "inputs": inputs,
            "bridgeBuildType": "Release", "stl": "c++_static"}


def native_key(plan: dict[str, Any]) -> str:
    return hashlib.sha256(canonical(native_contract(plan))).hexdigest()


def canonical(data: Any) -> bytes:
    return (json.dumps(data, ensure_ascii=False, sort_keys=True, separators=(",", ":")) + "\n").encode(
        "utf-8"
    )


def digest_file(path: Path) -> str:
    with path.open("rb") as source:
        digest = hashlib.sha256()
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def source_file(root: Path, name: str) -> Path:
    relative = PurePosixPath(name)
    if (
        not name
        or name != relative.as_posix()
        or relative.is_absolute()
        or "\\" in name
        or ":" in name
        or any(part in (".", "..") for part in relative.parts)
        or not name.startswith(SOURCE_PREFIXES)
    ):
        raise ValueError(f"build input is outside the new source graph: {name!r}")
    path = root
    for part in relative.parts:
        path /= part
        info = path.lstat()
        if stat.S_ISLNK(info.st_mode) or (getattr(info, "st_file_attributes", 0) & 0x400):
            raise ValueError(f"build input crosses a link: {name}")
    if not path.is_file():
        raise ValueError(f"build input is not a file: {name}")
    return path


def input_inventory(root: Path) -> list[dict[str, Any]]:
    with source_file(root, INPUT_LIST).open(encoding="utf-8") as source:
        config = json.load(source)
    if config.get("schema") != 1 or not isinstance(config.get("files"), list):
        raise ValueError(f"invalid build input list: {INPUT_LIST}")
    names = [INPUT_LIST, *config["files"]]
    if not names[1:] or any(not isinstance(name, str) for name in names):
        raise ValueError("build input list must contain file names")
    if len({name.casefold() for name in names}) != len(names):
        raise ValueError("duplicate build input file name")
    entries = []
    for name in sorted(names):
        path = source_file(root, name)
        entries.append({"path": name, "bytes": path.stat().st_size, "sha256": digest_file(path)})
    return entries


def git_commit(root: Path) -> str | None:
    if not (root / ".git").exists():
        return None
    result = subprocess.run(
        ["git", "-C", str(root), "rev-parse", "HEAD"],
        check=True,
        text=True,
        stdout=subprocess.PIPE,
    )
    return result.stdout.strip()


def build_plan(
    root: Path,
    profile: str,
    version_code: int,
    version_name: str,
    tools: dict[str, str],
) -> dict[str, Any]:
    if not 1 <= version_code <= 2100000000:
        raise ValueError("Android versionCode must be in 1..2100000000")
    if not version_name or not all(c.isascii() and (c.isalnum() or c in ".-+") for c in version_name):
        raise ValueError("Android versionName must contain only ASCII letters, digits, dots, dashes or plus signs")
    files = input_inventory(root)
    source_hash = hashlib.sha256(canonical(files)).hexdigest()
    identity = {
        "schema": 1,
        "profile": profile,
        "applicationId": PROFILES[profile]["applicationId"],
        "debuggable": PROFILES[profile]["debuggable"],
        "versionCode": version_code,
        "versionName": version_name,
        "abi": ABI,
        "minSdk": MIN_SDK,
        "sourceSha256": source_hash,
        "tools": tools,
    }
    identity["nativeCacheKey"] = native_key({"identity": identity, "inputs": files})
    return {
        "identity": {**identity, "buildId": hashlib.sha256(canonical(identity)).hexdigest()},
        "inputs": files,
        "commit": git_commit(root),
    }


def verify_committed_inputs(root: Path, staging: Path, plan: dict[str, Any]) -> str:
    """Prove that the exact staged product bytes can be recovered from Git."""
    commit = plan["commit"]
    if commit is None:
        raise ValueError("product inputs require a Git source commit")
    git = ["git", "--no-replace-objects", "-C", str(root)]
    tree = subprocess.run(
        [*git, "ls-tree", "-r", "-z", "--full-tree", commit],
        check=True, stdout=subprocess.PIPE,
    ).stdout
    blobs: dict[bytes, str] = {}
    for record in tree.split(b"\0")[:-1]:
        header, name = record.split(b"\t", 1)
        mode, kind, object_id = header.decode("ascii").split()
        if kind == "blob" and mode in ("100644", "100755"):
            blobs[name] = object_id

    names = [entry["path"] for entry in plan["inputs"]]
    paths = [source_file(staging.resolve(), name).as_posix() for name in names]
    actual = subprocess.run(
        [*git, "hash-object", "--no-filters", "--stdin-paths"],
        input="".join(path + "\n" for path in paths).encode("utf-8"),
        check=True, stdout=subprocess.PIPE,
    ).stdout.decode("ascii").splitlines()
    if len(actual) != len(names):
        raise RuntimeError("Git did not hash all staged product inputs")
    differences = [name for name, digest in zip(names, actual) if blobs.get(name.encode("utf-8")) != digest]
    if differences:
        raise ValueError(f"{len(differences)} product input(s) differ from Git {commit}: "
                         + ", ".join(differences[:8]))
    return commit
