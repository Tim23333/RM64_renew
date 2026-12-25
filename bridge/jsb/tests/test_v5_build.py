"""Host-only V5 build gates; all APKs, signatures and tool outputs are synthetic."""
import copy
import hashlib
import json
from pathlib import Path
import shutil
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import build_android as builder
from build_provenance import (EMBEDDED_RECEIPT, INPUT_LIST, MIN_SDK, NATIVE_MEMBERS,
                              build_plan, canonical, digest_file, native_key, tree_digest)
from validate_apk import PRODUCT_CERTIFICATE, validate


def arm64_library(payload):
    header = bytearray(64)
    header[:7] = b"\x7fELF\x02\x01\x01"
    header[16:20] = b"\x03\x00\xb7\x00"
    return bytes(header) + payload


class BuildCacheTests(unittest.TestCase):
    def setUp(self):
        work = Path(__file__).resolve().parents[3] / "work/v5-build-tests"
        work.mkdir(parents=True, exist_ok=True)
        temp = TemporaryDirectory(dir=work)
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.inputs = ['core/classic/src/a.cpp', 'bridge/jsb/android/src/com/cocos/game/A.java',
                       'app/assets/scripts/A.ts', 'app/build-config/android.json']
        for name in self.inputs:
            p = self.root / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(name, encoding='utf-8')
        manifest = self.root / INPUT_LIST
        manifest.parent.mkdir(parents=True, exist_ok=True)
        manifest.write_bytes(canonical({'schema': 1, 'files': self.inputs}))
        self.tools = dict.fromkeys(['creatorNativeTreeSha256', 'ndkToolchainTreeSha256', 'ninjaSha256',
                                   'clangSha256', 'apksignerJarSha256'], 'a' * 64)
        self.tools['target'] = 'android'
        self.plan = build_plan(self.root, 'product', 2, '0.2', self.tools)
        self.native = {name: arm64_library(name.encode()) for name in NATIVE_MEMBERS}
        self.native_hashes = {name: hashlib.sha256(data).hexdigest() for name, data in self.native.items()}
        self.plan['nativeCache'] = {'key': native_key(self.plan), 'files': self.native_hashes, 'dexRebuilt': True}
        self.apk = self.root / 'previous.apk'
        self.write_apk()
        self.signer = PRODUCT_CERTIFICATE
        self.min_sdk = 26
        self.sdk_field = "sdkVersion"
        with patch('validate_apk.capture', side_effect=self.capture):
            self.plan['artifact'] = validate(self.apk, self.plan, Path('aapt'), Path('signer'))
        self.receipt = self.root / 'build-receipt.json'
        self.save_receipt()

    def capture(self, executable, *args, **kwargs):
        if args[0] == 'verify':
            return f'Signer #1 certificate SHA-256 digest: {self.signer}\n'
        identity = self.plan['identity']
        return (f"package: name='{identity['applicationId']}' versionCode='{identity['versionCode']}' "
                f"versionName='{identity['versionName']}'\n{self.sdk_field}:'{self.min_sdk}'\n")

    def write_apk(self, *, native=None, dex=b'dex\n035\0old', extra=None):
        with ZipFile(self.apk, 'w') as bundle:
            bundle.writestr(EMBEDDED_RECEIPT, canonical(self.plan['identity']))
            bundle.writestr('assets/rm64/library-v5.sql', b'schema')
            for name, data in (self.native if native is None else native).items():
                bundle.writestr(name, data)
            if dex is not None:
                bundle.writestr('classes.dex', dex)
            if extra:
                bundle.writestr(*extra)

    def save_receipt(self):
        self.receipt.write_bytes(canonical(self.plan))

    def reuse(self, plan=None):
        with patch('validate_apk.capture', side_effect=self.capture):
            return builder.prepare_native_cache(self.receipt, plan or self.plan, self.root / 'cached',
                                                Path('aapt'), Path('signer'), {})

    def test_verified_cache_extracts_only_three_native_files(self):
        result = self.reuse()
        self.assertEqual(result['files'], self.native_hashes)
        self.assertEqual(sorted(p.name for p in (self.root / 'cached').iterdir()),
                         sorted(Path(name).name for name in NATIVE_MEMBERS))
        self.assertFalse((self.root / 'cached/classes.dex').exists())

    def test_java_and_ts_change_source_and_dex_but_not_native_key(self):
        for name in self.inputs[1:3]:
            (self.root / name).write_text('updated Java/TS')
        changed = build_plan(self.root, 'product', 3, '0.3', self.tools)
        self.assertNotEqual(changed['identity']['sourceSha256'], self.plan['identity']['sourceSha256'])
        self.assertEqual(native_key(changed), native_key(self.plan))
        self.reuse(changed)

    def test_native_source_or_tool_change_rejects_cache(self):
        changed = copy.deepcopy(self.plan)
        next(item for item in changed['inputs'] if item['path'].endswith('.cpp'))['sha256'] = 'b' * 64
        with self.assertRaisesRegex(ValueError, 'closure differs'):
            self.reuse(changed)
        changed = copy.deepcopy(self.plan)
        changed['identity']['tools']['clangSha256'] = 'c' * 64
        with self.assertRaisesRegex(ValueError, 'toolchain'):
            self.reuse(changed)

    def test_old_receipt_minimum_api_needs_rebuild(self):
        self.plan['identity'].pop('minSdk')
        self.save_receipt()
        with self.assertRaisesRegex(ValueError, 'API 26 native cache proof'):
            self.reuse()

    def test_wrong_profile_or_incomplete_toolchain_cannot_reuse(self):
        changed = copy.deepcopy(self.plan)
        changed['identity']['profile'] = 'dev'
        with self.assertRaisesRegex(ValueError, 'product profiles'):
            self.reuse(changed)
        self.plan['identity']['tools'].pop('ninjaSha256')
        self.save_receipt()
        with self.assertRaisesRegex(ValueError, 'complete toolchain'):
            self.reuse()

    def test_previous_apk_tamper_and_certificate_are_rejected(self):
        self.apk.write_bytes(b'tampered')
        with self.assertRaisesRegex(ValueError, 'APK bytes'):
            self.reuse()
        self.write_apk()
        self.signer = 'f' * 64
        with self.assertRaisesRegex(ValueError, 'certificate does not match'):
            self.reuse()

    def test_previous_receipt_cannot_point_outside_its_directory(self):
        self.plan['artifact']['name'] = '../previous.apk'
        self.save_receipt()
        with self.assertRaisesRegex(ValueError, 'beside its receipt'):
            self.reuse()

    def test_native_hash_metadata_tamper_rejected(self):
        self.plan['nativeCache']['files'][NATIVE_MEMBERS[0]] = '0' * 64
        self.save_receipt()
        with self.assertRaisesRegex(ValueError, 'native bytes'):
            self.reuse()

    def test_apk_gate_enforces_minimum_sdk_dex_and_native_set(self):
        self.min_sdk = 21
        with patch('validate_apk.capture', side_effect=self.capture):
            with self.assertRaisesRegex(ValueError, 'minimum SDK'):
                validate(self.apk, self.plan, Path('aapt'), Path('signer'))
        self.min_sdk = 26
        self.write_apk(dex=None)
        with self.assertRaisesRegex(ValueError, 'DEX'):
            validate(self.apk, self.plan, Path('aapt'), Path('signer'))
        self.write_apk(extra=('lib/arm64-v8a/unexpected.so', b'extra'))
        with self.assertRaisesRegex(ValueError, 'library set'):
            validate(self.apk, self.plan, Path('aapt'), Path('signer'))

    def test_current_aapt2_minsdk_field_still_requires_26(self):
        self.sdk_field = "minSdkVersion"
        with patch("validate_apk.capture", side_effect=self.capture):
            self.assertEqual(validate(self.apk, self.plan, Path("aapt"), Path("signer"))["minSdk"], 26)
            self.min_sdk = 25
            with self.assertRaisesRegex(ValueError, "minimum SDK"):
                validate(self.apk, self.plan, Path("aapt"), Path("signer"))

    def test_arm64_folder_does_not_admit_wrong_elf_machine(self):
        bad = dict(self.native)
        data = bytearray(bad[NATIVE_MEMBERS[0]])
        data[18:20] = b"\x3e\x00"  # x86-64 under an arm64-v8a ZIP path
        bad[NATIVE_MEMBERS[0]] = bytes(data)
        self.write_apk(native=bad)
        with self.assertRaisesRegex(ValueError, 'ELF ABI'):
            validate(self.apk, self.plan, Path('aapt'), Path('signer'))

    def test_tool_tree_hash_tracks_real_content(self):
        directory = self.root / 'compiler/sysroot'
        directory.mkdir(parents=True)
        header = directory / 'header.h'
        header.write_text('original')
        old = tree_digest(directory)
        header.write_text('modified')
        self.assertNotEqual(old, tree_digest(directory))

    def test_generated_gradle_removes_native_dsl_not_strings_or_comments(self):
        source = '''// externalNativeBuild { ignored }
android { defaultConfig { externalNativeBuild { cmake { arguments "brace{here}" } } }
 externalNativeBuild { cmake { path "CMakeLists.txt" /* } */ } }
println("externalNativeBuild { text }")
'''
        changed = builder.remove_gradle_blocks(source, 'externalNativeBuild')
        self.assertIn('// externalNativeBuild { ignored }', changed)
        self.assertIn('println("externalNativeBuild { text }")', changed)
        self.assertNotIn('arguments', changed)
        with self.assertRaisesRegex(ValueError, 'unbalanced'):
            builder.remove_gradle_blocks('externalNativeBuild { cmake {', 'externalNativeBuild')

    def test_reuse_packaging_runs_current_dex_and_final_signature_gate(self):
        from argparse import Namespace
        from unittest.mock import Mock
        out = self.root / 'output'
        out.mkdir()
        project = out / 'creator/android/proj'
        project.mkdir(parents=True)
        (project / 'gradle.properties').write_text('PROP_MIN_SDK_VERSION=21\n')
        creator = out / 'creator-project'
        app = creator / 'native/engine/android/app'
        app.mkdir(parents=True)
        stage = out / 'source'
        java = stage / 'bridge/jsb/android/src/com/cocos/game/A.java'
        java.parent.mkdir(parents=True)
        java.write_text('current source Java')
        args = Namespace(sdk=self.root / 'sdk', cmake_version='3.22.1', build_tools='36.0.0',
                         reuse_native_from=self.receipt, gradle=Path('gradle'), keystore=Path('not-opened'),
                         key_alias='not-opened')
        (self.root / self.inputs[1]).write_text('current source Java')
        current = build_plan(self.root, 'product', 2, '0.2', self.tools)
        self.assertNotEqual(current['identity']['sourceSha256'], self.plan['identity']['sourceSha256'])
        commands = []

        def run(log, env, *command, **kwargs):
            commands.append([str(v) for v in command])
            if log.name == 'gradle.log':
                self.assertIn('--rerun-tasks', command)
                self.assertIn('--no-build-cache', command)
                metadata = project / 'build/RM64P0/outputs/apk/release/output-metadata.json'
                metadata.parent.mkdir(parents=True)
                metadata.write_text('{"elements":[{"outputFile":"current.apk"}]}')
                with ZipFile(metadata.parent / 'current.apk', 'w') as apk:
                    apk.writestr(EMBEDDED_RECEIPT, canonical(current['identity']))
                    apk.writestr('assets/rm64/library-v5.sql', b'schema')
                    apk.writestr('classes.dex', b'dex\n035\0' + java.read_bytes())
                    for member in NATIVE_MEMBERS:
                        apk.writestr(member, (app / 'p0-native/arm64-v8a' / Path(member).name).read_bytes())
            elif log.name == 'sign.log':
                shutil.copyfile(command[-1], command[-2])
            else:
                raise AssertionError('native build must not run on cache hit')

        def capture(executable, *arguments, **kwargs):
            return self.capture(executable, *arguments, **kwargs)

        with patch.object(builder, 'configure_packaging') as configure, patch.object(builder, 'run', side_effect=run), \
                patch('validate_apk.capture', side_effect=capture):
            result = builder.package_android(args, out, stage, creator, out / 'creator/android', current, {})
            self.assertTrue(configure.call_args.kwargs['reuse_native'])
        self.assertEqual(len(commands), 2)
        self.assertEqual(result['nativeFiles'], self.native_hashes)
        self.assertNotEqual(result['dexFiles'], self.plan['artifact']['dexFiles'])
        self.assertEqual(result['signerSha256'], PRODUCT_CERTIFICATE)
        self.assertEqual((project / 'gradle.properties').read_text(), 'PROP_MIN_SDK_VERSION=26\n')


if __name__ == '__main__':
    unittest.main()
