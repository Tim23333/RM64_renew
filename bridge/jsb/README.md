# RM64 build and source receipt

Run from the `RM64_renew` repository root. `build-inputs.json` is the explicit
project source inventory. The builder hashes every entry, stages it under
`work/<run>/source/` and asks Creator to export a private `creator-project/`
copy. This preserves the exact staged input bytes across Creator's config migrations. The
Android projection contains the stock Creator platform template plus the
Java, JNI and reflection rules from this directory. CMake links the
Classic and PaPa bridges against their independent in-repo static libraries.
Both Android profiles include the PaPa player, the shared catalog schema and
the seven fixed PaPa sound assets. The packager checks the source hashes
of these assets inside the APK.

The Android projection includes the Classic round media transport.

## Stage and build

```powershell
python -B bridge/jsb/build_android.py --profile dev --version-code 1 `
  --version-name 0.1-p0 --out work/p0-stage-dev --stage-only

python -B bridge/jsb/build_android.py --profile dev --version-code 1 `
  --version-name 0.1-p0 --out work/p0-android-dev `
  --creator 'E:/CocosCreator/CocosCreator.exe' --sdk work/p0-tools/android-sdk `
  --gradle work/p0-tools/gradle-8.11.1/bin/gradle.bat `
  --java-home 'C:/Program Files/Microsoft/jdk-21.0.10.7-hotspot'
```

The `--out` directory is new and stays under `work/`. SDK 36, build-tools
36.0.0, CMake 3.22.1 and NDK 21.4.7075529 are the current local P0 toolchain.
The first Android packaging run can populate AGP dependencies including SDK
build-tools 35. A shared CMake compile/link pool of two jobs bounds Cocos
Ninja, which AGP invokes directly. Classic CMake and Gradle also use two
workers. Gradle runs with `--no-daemon`.
Android manifest and native compilation both require API 26 or newer.
An optional `--reuse-native-from <signed-build-receipt>` reuses Android native
outputs only when the release, toolchain and native input closure verify.

| Profile | Application ID | Android condition | Signing |
| --- | --- | --- | --- |
| `dev` | `com.rmengine64.dev` | Debug; includes `assets/rm64/dev-only.json` | Local Gradle debug key for the scaffold build |
| `product` | `com.rmengine64.rm64` | Release; excludes the dev marker | Provide `--keystore`, `--key-alias`, `RM64_KEYSTORE_PASSWORD` and `RM64_KEY_PASSWORD`; APK verification pins the owned certificate |

The first-frame log reports the actual platform bridge. PaPa automatic
play is exposed by the dev build and its Java entry checks debuggability.
The build entry creates a candidate and a receipt under `--out`. Device
installs and publication are separate steps.

## Validate an APK and its source

```powershell
python -B -m unittest discover -s bridge/jsb -p 'test_p0_*.py' -v

python -B bridge/jsb/validate_apk.py work/p0-android-dev/RM64-P0-dev.apk `
  work/p0-android-dev/build-receipt.json --source work/p0-android-dev/source `
  --aapt work/p0-tools/android-sdk/build-tools/36.0.0/aapt2.exe `
  --apksigner work/p0-tools/android-sdk/build-tools/36.0.0/apksigner.bat `
  --java-home 'C:/Program Files/Microsoft/jdk-21.0.10.7-hotspot'
```

`assets/rm64/build.json` carries the signed build identity and source SHA-256.
`build-receipt.json` contains the per-file inventory, toolchain anchors,
checkout commit, APK hash, byte count and verified signer. A product build
also proves every staged input is the byte-exact Git blob in the recorded
`sourceCommit` before Creator runs. Pending or untracked files outside the
input list do not affect this check. To reproduce the sources, check out that
commit in an independent worktree and compare the staged inventory. Dev
builds can still use working-tree changes and record their hashes with Git
HEAD as context. The toolchain fields identify the installed entrypoints and
manifests. Byte-identical recompilation across machines is a separate check.

## Muted Web first-frame smoke

```powershell
python -B bridge/jsb/build_android.py --profile dev --version-code 1 `
  --version-name 0.1-p0 --platform web-desktop --out work/p0-web-dev `
  --creator 'E:/CocosCreator/CocosCreator.exe'

node bridge/jsb/smoke_web.mjs work/p0-web-dev/creator/web-desktop `
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe' work/p0-web-dev/web-smoke.json
```

The smoke runs Edge headless with `--mute-audio`, loads the real export on
loopback, and captures first-frame marker, console errors and exceptions.
Smoke reports validate the Web runtime. The Android ABI probe is exercised
when the Android scene runs.
