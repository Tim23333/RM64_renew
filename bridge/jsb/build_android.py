"""Build the new RM64 project from its explicit P0 source inventory."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile

from build_provenance import (ABI, MIN_SDK, NATIVE_MEMBERS, PROFILES, build_plan, canonical,
                              digest_file, native_key, tree_digest, verify_committed_inputs)
from validate_apk import validate


ROOT = Path(__file__).resolve().parents[2]
JOBS = 2
APP_NAME = "RM64P0"


def remove_gradle_blocks(text: str, name: str) -> str:
    """Remove generated native-build DSL blocks, ignoring braces in quoted strings/comments."""
    pattern = re.compile(r"\b" + re.escape(name) + r"\s*\{")
    ignored = re.compile(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*.*?\*/', re.DOTALL)
    while True:
        masked = ignored.sub(lambda match: " " * len(match[0]), text)
        match = pattern.search(masked)
        if not match:
            return text
        depth = 1
        for end in range(match.end(), len(text)):
            if masked[end] == "{":
                depth += 1
            elif masked[end] == "}":
                depth -= 1
                if depth == 0:
                    text = text[:match.start()] + text[end + 1:]
                    break
        else:
            raise ValueError(f"unbalanced generated Gradle {name} block")


def prepare_native_cache(receipt: Path, plan: dict, destination: Path,
                         aapt: Path, apksigner: Path, env: dict[str, str]) -> dict:
    previous = json.loads(receipt.read_text(encoding="utf-8"))
    old_identity = previous["identity"]
    if old_identity.get("minSdk") != MIN_SDK or "nativeCacheKey" not in old_identity:
        raise ValueError("old receipt lacks API 26 native cache proof; rebuild without --reuse-native-from")
    if old_identity["profile"] != "product" or plan["identity"]["profile"] != "product":
        raise ValueError("native reuse requires previous and current product profiles")
    proof_tools = ("creatorNativeTreeSha256", "ndkToolchainTreeSha256", "ninjaSha256", "clangSha256",
                   "apksignerJarSha256")
    if any(name not in old_identity["tools"] or name not in plan["identity"]["tools"] for name in proof_tools):
        raise ValueError("native cache lacks complete toolchain proof")
    if old_identity["nativeCacheKey"] != native_key(plan):
        raise ValueError("native cache toolchain, ABI, minimum API or input closure differs")
    if previous.get("nativeCache", {}).get("key") != old_identity["nativeCacheKey"]:
        raise ValueError("previous native cache key does not match its signed identity")
    artifact = previous["artifact"]
    name = artifact["name"]
    if not isinstance(name, str) or not name or name != Path(name).name or any(c in name for c in "/\\:"):
        raise ValueError("cache APK must be named beside its receipt")
    apk = receipt.parent / name
    if digest_file(apk) != artifact["sha256"] or apk.stat().st_size != artifact["bytes"]:
        raise ValueError("native cache APK bytes do not match the previous receipt")
    checked = validate(apk, previous, aapt, apksigner, env=env)
    if checked != artifact:
        raise ValueError("native cache APK validation differs from its published receipt")
    if previous.get("nativeCache", {}).get("files") != checked["nativeFiles"]:
        raise ValueError("previous receipt lacks exact native library hashes")
    destination.mkdir(parents=True, exist_ok=False)
    with ZipFile(apk) as archive:
        for member in NATIVE_MEMBERS:
            target = destination / member.rsplit("/", 1)[1]
            target.write_bytes(archive.read(member))
            if digest_file(target) != checked["nativeFiles"][member]:
                raise ValueError(f"native cache extraction differs: {member}")
    return {"key": native_key(plan), "files": checked["nativeFiles"],
            "reusedFromApkSha256": checked["sha256"], "dexRebuilt": True}


def run(log: Path, env: dict[str, str], *command: str | Path, accepted: tuple[int, ...] = (0,)) -> None:
    print(f"RM64_P0 {log.stem}", flush=True)
    with log.open("w", encoding="utf-8") as output:
        result = subprocess.run(
            [str(arg) for arg in command],
            env=env,
            stdout=output,
            stderr=subprocess.STDOUT,
            stdin=subprocess.DEVNULL,
        )
    if result.returncode not in accepted:
        raise RuntimeError(f"{log.stem} exited {result.returncode}; see {log}")


def required_file(path: Path | None, label: str) -> Path:
    if path is None or not path.is_file():
        raise ValueError(f"{label} is required and must point to a file: {path}")
    return path.resolve()


def stage_sources(out: Path, plan: dict) -> Path:
    staging = out / "source"
    for item in plan["inputs"]:
        target = staging / item["path"]
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / item["path"], target)
        if digest_file(target) != item["sha256"]:
            raise RuntimeError(f"build input changed during staging: {item['path']}")
    return staging


def start_creator(
    args: argparse.Namespace,
    out: Path,
    stage: Path,
    project: Path,
    identity: dict,
    env: dict[str, str],
    creator: Path,
) -> Path:
    template = stage / "app/build-config" / f"{args.platform}.json"
    options = json.loads(template.read_text(encoding="utf-8"))
    options.update({
        "name": APP_NAME,
        "outputName": args.platform,
        "buildPath": (out / "creator").as_posix(),
        "logDest": (out / "creator-detail.log").as_posix(),
        "debug": identity["debuggable"],
    })
    if args.platform == "android":
        options["packages"]["android"].update({
            "packageName": identity["applicationId"],
            "apiLevel": args.api,
            "appABIs": [ABI],
            "useDebugKeystore": identity["debuggable"],
            "sdkPath": args.sdk.as_posix(),
            "ndkPath": args.ndk.as_posix(),
            "javaHome": args.java_home.as_posix(),
            "androidInstant": False,
            "inputSDK": False,
        })
    config = out / "creator-config.json"
    config.write_bytes(canonical(options))
    run(out / "creator.log", env, creator, "--project", project, "--build",
        f"configPath={config}", accepted=(0, 36))
    return out / "creator" / args.platform


def configure_packaging(app: Path, out: Path, stage: Path, identity: dict, *, reuse_native: bool = False) -> None:
    native_cmake = app.parent / "CMakeLists.txt"
    # AGP invokes Ninja directly, so CMAKE_BUILD_PARALLEL_LEVEL does not limit it.
    native_source = native_cmake.read_text(encoding="utf-8")
    native_cmake.write_text(
        f"set_property(GLOBAL PROPERTY JOB_POOLS rm64_packaging={JOBS})\n"
        "set(CMAKE_JOB_POOL_COMPILE rm64_packaging)\n"
        "set(CMAKE_JOB_POOL_LINK rm64_packaging)\n"
        f'if(ANDROID AND NOT ANDROID_PLATFORM STREQUAL "android-{MIN_SDK}")\n'
        f'  message(FATAL_ERROR "RM64 requires Android API {MIN_SDK}")\nendif()\n' + native_source,
        encoding="utf-8",
        newline="\n",
    )
    gradle_file = app / "build.gradle"
    config = gradle_file.read_text(encoding="utf-8")
    for key, pattern, value in (
        ("versionCode", r"(?m)^([ \t]*versionCode\s+)\d+\s*$", str(identity["versionCode"])),
        ("versionName", r'(?m)^([ \t]*versionName\s+)"[^"\n]*"\s*$', f'"{identity["versionName"]}"'),
    ):
        config, count = re.subn(pattern, lambda match: match[1] + value, config)
        if count != 1:
            raise ValueError(f"cannot set {key} in generated Creator app template")
    # These relative paths refer only to the generated app projection.
    config += "\nandroid.sourceSets.main.assets.srcDir('p0-assets')\n"
    config += "android.sourceSets.main.jniLibs.srcDir('p0-native')\n"
    config += "android.androidResources.noCompress.add('wav')\n"
    config = re.sub(r"\bminSdkVersion\s+(?:\d+|PROP_MIN_SDK_VERSION(?:\.toInteger\(\))?)",
                    f"minSdkVersion {MIN_SDK}", config)
    config += f"android.defaultConfig.minSdkVersion {MIN_SDK}\n"
    if reuse_native:
        config = remove_gradle_blocks(config, "externalNativeBuild")
    else:
        config += f"android.defaultConfig.externalNativeBuild.cmake.arguments '-DANDROID_PLATFORM=android-{MIN_SDK}'\n"
    gradle_file.write_text(config, encoding="utf-8", newline="\n")
    java = app / "src/com/cocos/game"
    # Staging already contains only declared inputs. A second Java file list
    # would let an input pass the source gate while missing from the Android app.
    shutil.copytree(stage / "bridge/jsb/android/src/com/cocos/game", java, dirs_exist_ok=True)
    activity = java / "AppActivity.java"
    source = activity.read_text(encoding="utf-8")
    declaration = "public class AppActivity extends CocosActivity {"
    if source.count(declaration) != 1:
        raise ValueError("cannot install the round input hooks in the Creator activity")
    source = source.replace(declaration, declaration + """
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        Rm64GameplayOwner.CURRENT.capture(getSurfaceView(), event);
        return super.dispatchTouchEvent(event);
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        Rm64MenuAudio.onWindowFocusChanged(focused);
        Rm64GameplayOwner.CURRENT.windowFocusChanged(focused);
        if (!focused) Rm64PlatformBack.dispatchFocusLost();
    }

""")
    create = "super.onCreate(savedInstanceState);"
    if source.count(create) != 1:
        raise ValueError("cannot install the Back callback in the Creator activity")
    dev = identity["profile"] == "dev"
    if dev:
        for name in ("Rm64DevApi.java", "Rm64DevTouch.java", "Rm64DevReplay.java"):
            shutil.copyfile(stage / "bridge/jsb/android/dev" / name, java / name)
    source = source.replace(create, create + "\n        Rm64MenuAudio.attach(this);"
                            "\n        Rm64MenuAudio.setEnabled(true, true);"
                            "\n        Rm64MenuAudio.setMenu(true);"
                            "\n        Rm64PlatformBack.register(this);"
                            f"\n        Rm64Online.attach(this, {str(dev).lower()});"
                            "\n        Rm64ConfigurationApply.onAppStarted(this);"
                            "\n        Rm64DisplayRate.attach(this, getSurfaceView());")
    destroy = "protected void onDestroy() {"
    if source.count(destroy) != 1:
        raise ValueError("cannot install the online teardown hook in the Creator activity")
    source = source.replace(destroy, destroy + "\n        Rm64MenuAudio.onDestroy();\n        Rm64Online.detach(this);")
    default_back = "super.onBackPressed();"
    if source.count(default_back) != 1:
        raise ValueError("cannot replace the default Back action in the Creator activity")
    source = source.replace(default_back, "Rm64PlatformBack.dispatch();")
    pause = "protected void onPause() {"
    if source.count(pause) != 1:
        raise ValueError("cannot install the round pause hooks in the Creator activity")
    source = source.replace(pause, pause + "\n        Rm64MenuAudio.onPause();"
                            "\n        Rm64GameplayOwner.CURRENT.requestPause();")
    resume = "protected void onResume() {"
    if source.count(resume) != 1:
        raise ValueError("cannot install the menu audio resume hook in the Creator activity")
    source = source.replace(resume, resume + "\n        Rm64MenuAudio.onResume();"
                            "\n        Rm64LocalRunOwner.recoverAsync(this);")
    callback = "SDKWrapper.shared().onActivityResult(requestCode, resultCode, data);"
    if source.count(callback) != 1:
        raise ValueError("cannot install the library picker callback in the Creator activity")
    source = source.replace(callback, callback +
        "\n        Rm64LibraryImport.onActivityResult(requestCode, resultCode, data);"
        "\n        Rm64ConfigurationTools.onActivityResult(requestCode, resultCode, data);")
    activity.write_text(source, encoding="utf-8", newline="\n")
    manifest_file = app / "AndroidManifest.xml"
    manifest = manifest_file.read_text(encoding="utf-8")
    cleartext = 'android:usesCleartextTraffic="true"'
    if manifest.count(cleartext) != 1:
        raise ValueError("cannot set the online transport policy in the Creator manifest")
    if dev:
        network_config = app / "res/xml/rm64_online_network.xml"
        network_config.parent.mkdir(parents=True, exist_ok=True)
        network_config.write_text(
            '<network-security-config><base-config cleartextTrafficPermitted="false"/>'
            '<domain-config cleartextTrafficPermitted="true"><domain>127.0.0.1</domain></domain-config>'
            '</network-security-config>\n', encoding="utf-8", newline="\n",
        )
        manifest = manifest.replace(cleartext, cleartext + ' android:networkSecurityConfig="@xml/rm64_online_network"')
    else:
        manifest = manifest.replace(cleartext, 'android:usesCleartextTraffic="false"')
    manifest = manifest.replace("</manifest>",
        '    <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />\n'
        '    <uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="29" />\n'
        '</manifest>')
    manifest = manifest.replace("</application>",
        '    <activity android:name="com.cocos.game.Rm64RestartActivity" android:process=":restart"'
        ' android:exported="false" android:excludeFromRecents="true"'
        ' android:theme="@android:style/Theme.Material.NoActionBar" />\n    </application>')
    manifest = manifest.replace("<application", '<application android:requestLegacyExternalStorage="true"', 1)
    manifest_file.write_text(manifest, encoding="utf-8", newline="\n")
    extra_rules = (stage / "bridge/jsb/android/proguard-rules.pro").read_text(encoding="utf-8")
    with (app / "proguard-rules.pro").open("a", encoding="utf-8", newline="\n") as rules:
        rules.write("\n" + extra_rules)
    shutil.copytree(out / "profile-assets", app / "p0-assets")
    shutil.copytree(stage / "bridge/jsb/android/assets", app / "p0-assets/rm64", dirs_exist_ok=True)


def configure_video_texture(app: Path, stage: Path) -> None:
    engine = app.parent.parent
    game = engine / "common/Classes/Game.cpp"
    source = game.read_text(encoding="utf-8")
    init = "  BaseGame::init();"
    if source.count(init) != 1:
        raise ValueError("cannot register the RM64 video texture bridge")
    source = source.replace('#include "Game.h"', '#include "Game.h"\n'
                            '#include "bindings/jswrapper/SeApi.h"\n'
                            'extern bool registerRm64VideoTexture(se::Object *global);', 1)
    source = source.replace(init, "  se::ScriptEngine::getInstance()->addRegisterCallback(registerRm64VideoTexture);\n" + init)
    game.write_text(source, encoding="utf-8", newline="\n")
    native = app.parent / "rm64_video_texture.cpp"
    shutil.copyfile(stage / "bridge/jsb/android/rm64_video_texture.cpp", native)
    with (app.parent / "CMakeLists.txt").open("a", encoding="utf-8", newline="\n") as cmake:
        cmake.write('\ntarget_sources(${CC_LIB_NAME} PRIVATE "${CMAKE_CURRENT_LIST_DIR}/rm64_video_texture.cpp")\n')


def package_android(
    args: argparse.Namespace,
    out: Path,
    stage: Path,
    creator_project: Path,
    creator_build: Path,
    plan: dict,
    env: dict[str, str],
) -> dict:
    identity = plan["identity"]
    project = creator_build / "proj"
    app = creator_project / "native/engine/android/app"
    build_tools = args.sdk / "build-tools" / args.build_tools
    apksigner = build_tools / "apksigner.bat"
    native_dest = app / "p0-native" / ABI
    reuse = getattr(args, "reuse_native_from", None)
    if reuse:
        plan["nativeCache"] = prepare_native_cache(
            reuse.resolve(), plan, native_dest, build_tools / "aapt2.exe", apksigner, env,
        )
    configure_packaging(app, out, stage, identity, reuse_native=bool(reuse))
    platform_home = args.sdk / "cmake" / args.cmake_version / "bin"
    if not reuse:
        configure_video_texture(app, stage)
        cmake = platform_home / "cmake.exe"
        ninja = platform_home / "ninja.exe"
        native = out / "bridge-native"
        run(
            out / "classic-configure.log", env, cmake, "-S", stage / "bridge/jsb", "-B", native,
            "-G", "Ninja", f"-DCMAKE_MAKE_PROGRAM={ninja.as_posix()}",
            f"-DCMAKE_TOOLCHAIN_FILE={(args.ndk / 'build/cmake/android.toolchain.cmake').as_posix()}",
            f"-DANDROID_ABI={ABI}", f"-DANDROID_PLATFORM=android-{MIN_SDK}",
            "-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release",
        )
        run(out / "classic-build.log", env, cmake, "--build", native, "--parallel", str(JOBS))
        native_dest.mkdir(parents=True)
        for name in ("librm64classic_bridge.so", "librm64papa_bridge.so"):
            shutil.copyfile(native / name, native_dest / name)

    # Keep Gradle's platform property consistent even though the app DSL is also pinned.
    properties = project / "gradle.properties"
    text = properties.read_text(encoding="utf-8")
    text, count = re.subn(r"(?m)^PROP_MIN_SDK_VERSION=.*$", f"PROP_MIN_SDK_VERSION={MIN_SDK}", text)
    if count > 1:
        raise ValueError("duplicate Gradle minimum SDK property")
    if not count:
        text += f"\nPROP_MIN_SDK_VERSION={MIN_SDK}\n"
    properties.write_text(text, encoding="utf-8", newline="\n")
    # Creator generates NATIVE_DIR/COCOS_ENGINE_PATH. The local toolchain remains explicit.
    (project / "local.properties").write_text(
        f"sdk.dir={args.sdk.as_posix()}\n"
        f"cmake.dir={platform_home.parent.as_posix()}\n",
        encoding="utf-8",
    )
    task = PROFILES[identity["profile"]]["task"]
    variant = task.removeprefix("assemble").lower()
    run(
        out / "gradle.log", env, args.gradle, "-p", project, "--no-daemon", "--console=plain",
        f"--max-workers={JOBS}", "--rerun-tasks", "--no-build-cache", f":{APP_NAME}:{task}",
    )
    metadata = project / f"build/{APP_NAME}/outputs/apk/{variant}/output-metadata.json"
    (element,) = json.loads(metadata.read_text(encoding="utf-8"))["elements"]
    generated = metadata.parent / element["outputFile"]
    build_tools = args.sdk / "build-tools" / args.build_tools
    artifact = out / f"RM64-P0-{identity['profile']}.apk"
    apksigner = build_tools / "apksigner.bat"
    if identity["profile"] == "product":
        run(
            out / "sign.log", env, apksigner, "sign", "--ks", args.keystore,
            "--ks-key-alias", args.key_alias,
            "--ks-pass", "env:RM64_KEYSTORE_PASSWORD",
            "--key-pass", "env:RM64_KEY_PASSWORD",
            "--out", artifact, generated,
        )
    else:
        shutil.copyfile(generated, artifact)
    if not reuse:
        import hashlib
        with ZipFile(artifact) as archive:
            files = {name: hashlib.sha256(archive.read(name)).hexdigest() for name in NATIVE_MEMBERS}
        plan["nativeCache"] = {"key": native_key(plan), "files": files, "dexRebuilt": True}
    return validate(artifact, plan, build_tools / "aapt2.exe", apksigner, env=env)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", choices=tuple(PROFILES), default="dev")
    parser.add_argument("--version-code", type=int, required=True)
    parser.add_argument("--version-name", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--stage-only", action="store_true")
    parser.add_argument("--reuse-native-from", type=Path,
                        help="previous product build-receipt.json; verifies signed APK, tools and native closure")
    parser.add_argument("--min-sdk", type=int, choices=(MIN_SDK,), default=MIN_SDK,
                        help="fixed minimum Android API contract (26)")
    parser.add_argument("--platform", choices=("android", "web-desktop"), default="android")
    parser.add_argument("--creator", type=Path)
    parser.add_argument("--sdk", type=Path)
    parser.add_argument("--ndk-version", default="21.4.7075529")
    parser.add_argument("--cmake-version", default="3.22.1")
    parser.add_argument("--build-tools", default="36.0.0")
    parser.add_argument("--api", type=int, default=36)
    parser.add_argument("--gradle", type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--keystore", type=Path)
    parser.add_argument("--key-alias")
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    if args.api < MIN_SDK:
        raise ValueError("compile/target API cannot be lower than minimum API 26")
    if args.reuse_native_from and args.platform != "android":
        raise ValueError("native reuse is only available for Android")
    out = args.out.resolve()
    work = (ROOT / "work").resolve()
    if out == work or not out.is_relative_to(work):
        raise ValueError("--out must be a new directory under RM_Engine/work/")
    tools = {"maxParallelNativeJobs": str(JOBS)}
    env = dict(os.environ, CMAKE_BUILD_PARALLEL_LEVEL=str(JOBS))
    env.pop("ELECTRON_RUN_AS_NODE", None)
    if not args.stage_only:
        creator = required_file(args.creator, "--creator")
        tools["creatorExecutableSha256"] = digest_file(creator)
        builder = required_file(creator.parent / "resources/app.asar", "Creator builder")
        engine = required_file(creator.parent / "resources/resources/3d/engine/package.json", "Creator engine manifest")
        tools["creatorBuilderSha256"] = digest_file(builder)
        tools["creatorEngineManifestSha256"] = digest_file(engine)
        tools["creatorEngineVersion"] = json.loads(engine.read_text(encoding="utf-8"))["version"]
        if args.platform == "android":
            tools["creatorNativeTreeSha256"] = tree_digest(engine.parent / "native")
        if args.platform == "android":
            if args.sdk is None or args.java_home is None:
                raise ValueError("--sdk and --java-home are required for Android")
            args.sdk = args.sdk.resolve()
            args.java_home = args.java_home.resolve()
            java = required_file(args.java_home / "bin/java.exe", "Java")
            args.gradle = required_file(args.gradle, "--gradle")
            args.ndk = (args.sdk / "ndk" / args.ndk_version).resolve()
            ndk_properties = required_file(args.ndk / "source.properties", "Android NDK")
            platform = required_file(args.sdk / f"platforms/android-{args.api}/android.jar", "Android SDK")
            cmake = required_file(args.sdk / "cmake" / args.cmake_version / "bin/cmake.exe", "CMake")
            aapt = required_file(args.sdk / "build-tools" / args.build_tools / "aapt2.exe", "aapt2")
            (gradle_launcher,) = sorted(args.gradle.parent.parent.glob("lib/gradle-launcher-*.jar"))
            tools.update({
                "androidApi": str(args.api),
                "androidPlatformSha256": digest_file(platform),
                "buildTools": args.build_tools,
                "aapt2Sha256": digest_file(aapt),
                "ndk": args.ndk_version,
                "ndkPropertiesSha256": digest_file(ndk_properties),
                "cmakeSha256": digest_file(cmake),
                "gradleVersion": gradle_launcher.stem.removeprefix("gradle-launcher-"),
                "gradleLauncherSha256": digest_file(gradle_launcher),
                "javaSha256": digest_file(java),
                "javacSha256": digest_file(required_file(args.java_home / "bin/javac.exe", "javac")),
                "javaModulesSha256": digest_file(required_file(args.java_home / "lib/modules", "JDK modules")),
                "ndkToolchainTreeSha256": tree_digest(args.ndk),
                "clangSha256": digest_file(required_file(
                    args.ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe", "NDK clang")),
                "ninjaSha256": digest_file(required_file(cmake.parent / "ninja.exe", "Ninja")),
                "apksignerJarSha256": digest_file(required_file(aapt.parent / "lib/apksigner.jar", "apksigner JAR")),
            })
            env.update(JAVA_HOME=str(args.java_home), ANDROID_HOME=str(args.sdk), ANDROID_SDK_ROOT=str(args.sdk))
            if args.profile == "product":
                args.keystore = required_file(args.keystore, "--keystore")
                if not args.key_alias or not all(env.get(name) for name in ("RM64_KEYSTORE_PASSWORD", "RM64_KEY_PASSWORD")):
                    raise ValueError("product signing needs --key-alias and both RM64_*_PASSWORD environment values")

    tools["target"] = args.platform
    plan = build_plan(ROOT, args.profile, args.version_code, args.version_name, tools)
    out.mkdir(parents=True, exist_ok=False)
    stage = stage_sources(out, plan)
    if args.reuse_native_from and args.stage_only:
        plan["nativeCacheRequest"] = {"receipt": str(args.reuse_native_from.resolve()), "validated": False}
    if args.profile == "product":
        plan["sourceCommit"] = verify_committed_inputs(ROOT, stage, plan)
    assets = out / "profile-assets/rm64"
    assets.mkdir(parents=True)
    (assets / "build.json").write_bytes(canonical(plan["identity"]))
    if args.profile == "dev":
        (assets / "dev-only.json").write_bytes(canonical({"profile": "dev"}))
    (out / "build-plan.json").write_bytes(canonical(plan))
    if args.stage_only:
        print(f"PASS_P0_SOURCE_STAGE {plan['identity']['buildId']}")
        return
    # Creator upgrades project settings on import. Preserve the receipt inputs separately.
    creator_project = out / "creator-project"
    shutil.copytree(stage / "app", creator_project)
    build = start_creator(args, out, stage, creator_project, plan["identity"], env, creator)
    if args.platform == "web-desktop":
        required_file(build / "index.html", "Cocos Web export")
        print(f"PASS_P0_WEB_EXPORT {plan['identity']['buildId']}")
        return
    plan["artifact"] = package_android(args, out, stage, creator_project, build, plan, env)
    (out / "build-receipt.json").write_bytes(canonical(plan))
    print(f"PASS_P0_APK_PROVENANCE {plan['identity']['buildId']}")


if __name__ == "__main__":
    main()
