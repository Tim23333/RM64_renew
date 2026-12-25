"""Validate the identity, origin and signature of a P0 Android artifact."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

from build_provenance import (ABI, MIN_SDK, NATIVE_MEMBERS, EMBEDDED_RECEIPT, PROFILES,
                              canonical, digest_file, input_inventory, native_key)


PRODUCT_CERTIFICATE = "9fbdb3793b854ae437946cb2455da9ff0ad813c3b450f8b5381b298e9acdc787"
DEV_MARKER = "assets/rm64/dev-only.json"


def capture(executable: Path, *arguments: str, env: dict[str, str] | None = None) -> str:
    result = subprocess.run(
        [str(executable), *arguments], text=True, encoding="utf-8", env=env,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
    )
    if result.returncode:
        raise RuntimeError(f"{executable.name} exited {result.returncode}: {result.stdout.strip()}")
    return result.stdout


def validate(
    apk: Path, plan: dict, aapt: Path, apksigner: Path, *, env: dict[str, str] | None = None,
) -> dict:
    identity = plan["identity"]
    if identity.get("minSdk") != MIN_SDK or identity.get("abi") != ABI:
        raise ValueError("build plan must use API 26 and arm64-v8a; old receipts require a new native build")
    if identity.get("nativeCacheKey") != native_key(plan):
        raise ValueError("native input closure does not match the build identity")
    if hashlib.sha256(canonical(plan["inputs"])).hexdigest() != identity["sourceSha256"]:
        raise ValueError("source inventory does not match its SHA-256")
    build_payload = {name: value for name, value in identity.items() if name != "buildId"}
    if hashlib.sha256(canonical(build_payload)).hexdigest() != identity["buildId"]:
        raise ValueError("build identity does not match its SHA-256")
    profile = PROFILES[identity["profile"]]
    if identity["applicationId"] != profile["applicationId"] or identity["debuggable"] != profile["debuggable"]:
        raise ValueError("release plan profile and app identity disagree")

    with ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("APK has duplicate ZIP members")
        if names.count(EMBEDDED_RECEIPT) != 1 or archive.read(EMBEDDED_RECEIPT) != canonical(identity):
            raise ValueError("APK does not carry this build identity")
        if (DEV_MARKER in names) != profile["debuggable"]:
            raise ValueError("APK dev-only marker does not match its profile")
        required = {"lib/arm64-v8a/libcocos.so", "lib/arm64-v8a/librm64classic_bridge.so",
                    "lib/arm64-v8a/librm64papa_bridge.so", "assets/rm64/library-v5.sql"}
        if "assets/rm64/library-v2.sql" in names:
            raise ValueError("APK contains a retired storage schema")
        if not required.issubset(names):
            raise ValueError("APK is missing a native library or the shared storage schema")
        for item in plan["inputs"]:
            prefix = "bridge/jsb/android/assets/"
            if item["path"].startswith(prefix):
                member = "assets/rm64/" + item["path"].removeprefix(prefix)
                if hashlib.sha256(archive.read(member)).hexdigest() != item["sha256"]:
                    raise ValueError(f"APK fixed input does not match staged source: {member}")
        abis = {name.split("/")[1] for name in names if re.match(r"^lib/[^/]+/.+\.so$", name)}
        if abis != {"arm64-v8a"}:
            raise ValueError(f"APK has unexpected ABI entries: {sorted(abis)}")
        native_names = {name for name in names if re.match(r"^lib/[^/]+/.+\.so$", name)}
        if native_names != set(NATIVE_MEMBERS):
            raise ValueError("APK native library set differs from the three-library contract")
        native_files = {}
        for name in NATIVE_MEMBERS:
            data = archive.read(name)
            if (len(data) < 64 or data[:7] != b"\x7fELF\x02\x01\x01"
                    or int.from_bytes(data[16:18], "little") != 3
                    or int.from_bytes(data[18:20], "little") != 183):
                raise ValueError(f"native ELF ABI must be 64-bit little-endian AArch64 shared: {name}")
            native_files[name] = hashlib.sha256(data).hexdigest()
        expected_native = plan.get("nativeCache", {}).get("files")
        if expected_native is not None and expected_native != native_files:
            raise ValueError("APK native bytes do not match the verified native cache")
        dex_names = sorted(name for name in names if re.fullmatch(r"classes(?:[1-9][0-9]*)?\.dex", name))
        if "classes.dex" not in dex_names or any(not archive.read(name).startswith(b"dex\n") for name in dex_names):
            raise ValueError("APK is missing current DEX output")
        dex_files = {name: hashlib.sha256(archive.read(name)).hexdigest() for name in dex_names}

    badging = capture(aapt, "dump", "badging", str(apk), env=env)
    pattern = r"^package: name='([^']*)' versionCode='([^']*)' versionName='([^']*)'"
    match = re.search(pattern, badging, re.MULTILINE)
    expected = (identity["applicationId"], str(identity["versionCode"]), identity["versionName"])
    if not match or match.groups() != expected:
        raise ValueError(f"APK package or version does not match the plan: {expected}")
    if ("application-debuggable" in badging.splitlines()) != profile["debuggable"]:
        raise ValueError("APK manifest debuggable flag does not match the plan")
    if re.findall(r"^(?:sdkVersion|minSdkVersion):'(\d+)'$", badging, re.MULTILINE) != [str(MIN_SDK)]:
        raise ValueError("APK minimum SDK must be exactly API 26")

    signing = capture(apksigner, "verify", "--verbose", "--print-certs", str(apk), env=env)
    hashes = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$", signing, re.MULTILINE)
    if len(hashes) != 1:
        raise ValueError("APK must have exactly one verified signing certificate")
    signer = hashes[0].lower()
    if identity["profile"] == "product" and signer != PRODUCT_CERTIFICATE:
        raise ValueError("APK product signing certificate does not match published identity")

    return {
        "name": apk.name,
        "bytes": apk.stat().st_size,
        "sha256": digest_file(apk),
        "signerSha256": signer,
        "minSdk": MIN_SDK,
        "nativeFiles": native_files,
        "dexFiles": dex_files,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("receipt", type=Path)
    parser.add_argument("--aapt", type=Path, required=True)
    parser.add_argument("--apksigner", type=Path, required=True)
    parser.add_argument("--source", type=Path, help="verify staged or checkout source bytes against the receipt")
    parser.add_argument("--java-home", type=Path, help="JDK home for apksigner")
    parser.add_argument("--receipt-out", type=Path, help="write a new complete receipt after successful validation")
    options = parser.parse_args()
    receipt = json.loads(options.receipt.read_text(encoding="utf-8"))
    if options.source and input_inventory(options.source.resolve()) != receipt["inputs"]:
        raise ValueError("source files do not match the external receipt")
    env = None if options.java_home is None else dict(os.environ, JAVA_HOME=str(options.java_home.resolve()))
    result = validate(options.apk.resolve(), receipt, options.aapt.resolve(), options.apksigner.resolve(), env=env)
    if "artifact" in receipt and receipt["artifact"] != result:
        raise ValueError("APK artifact hashes do not match the external receipt")
    if options.receipt_out:
        with options.receipt_out.open("xb") as output:
            output.write(canonical({**receipt, "artifact": result}))
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
