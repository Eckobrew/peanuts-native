#!/usr/bin/env python3
"""PC builder and OBB packager for the standalone Pokémon Legends: Z-A Android app.

Runs all compilation/packing on dev-builder (Linux x86-64). Never embeds copyrighted game
files, keys, or firmware in git or the APK.
"""
import argparse
import hashlib
import json
import os
import platform
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
TITLE_ID = '0100F43008C44000'
GAME_NAME = 'Pokémon Legends: Z-A'
APP_ID = 'com.plza.recomp'
OBB_FORMAT = 1
OBB_MANIFEST = 'plza-obb.json'
OBB_DEST_DIR = f'/sdcard/Android/obb/{APP_ID}'
DEFAULT_SDK = Path('/opt/android-sdk')
PACKER_ENV = REPO / '.build' / 'packer-env'
MICROMAMBA = REPO / '.build' / 'bin' / 'micromamba'
IMPORT_BUILD = REPO / '.build' / 'nximport'
OOZ_SRC = REPO / 'third_party' / 'ooz'
OOZ_BUILD = REPO / '.build' / 'ooz'
ARTIFACTS_DIR = REPO / 'artifacts'
ARTIFACT_APK = ARTIFACTS_DIR / 'pokemon-legends-za-android.apk'
WORK_DIR = REPO.parent / 'plza-work'
REQUIRED_LIBS = [
    'lib/arm64-v8a/libnxhost.so',
    'lib/arm64-v8a/libplza_jni.so',
    'lib/arm64-v8a/libnxadreno.so',
    'lib/arm64-v8a/libhook_impl.so',
    'lib/arm64-v8a/libmain_hook.so',
]
FORBIDDEN_ENTRIES = [
    'lib/arm64-v8a/libnxlaunch.so',
    'lib/arm64-v8a/libpntouch.so',
    'lib/arm64-v8a/libpython3.14.so',
    'lib/arm64-v8a/libpeanuts_pack.so',
    'lib/arm64-v8a/libnximport.so',
    'lib/arm64-v8a/libpn_mod_ctgp.so',
    'lib/arm64-v8a/libpn_mod_dbfz.so',
    'assets/pack/tools.zip',
    'assets/pack/python.zip',
    'assets/pnk-trust/root_keys.toml',
    f'assets/profiles/{TITLE_ID}.profile.bin',
]
REQUIRED_ASSETS = [
    f'assets/shaders/{TITLE_ID}.pairs',
    'assets/fonts/standard.ttf',
    'assets/fonts/nintendo_ext.ttf',
]


def die(msg):
    sys.exit(f'[RED] {msg}')


def say(msg):
    print(msg, flush=True)


def android_home():
    return Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or DEFAULT_SDK)


def cargo_bin():
    return Path.home() / '.cargo' / 'bin'


def dotnet_root():
    for sub in (('lib', 'dotnet'), ('dotnet',)):
        d = PACKER_ENV.joinpath(*sub)
        if (d / 'dotnet').is_file():
            return d
    return None


def tool_env():
    env = dict(os.environ)
    env['ANDROID_HOME'] = str(android_home())
    env['ANDROID_SDK_ROOT'] = str(android_home())
    parts = []
    if (PACKER_ENV / 'bin').is_dir():
        parts.append(str(PACKER_ENV / 'bin'))
    if cargo_bin().is_dir():
        parts.append(str(cargo_bin()))
    dn = dotnet_root()
    if dn is not None:
        env['DOTNET_ROOT'] = str(dn)
        env['DOTNET_MULTILEVEL_LOOKUP'] = '0'
        parts.append(str(dn))
    if env.get('PATH'):
        parts.append(env['PATH'])
    env['PATH'] = os.pathsep.join(parts)
    return env


def version_name():
    vf = REPO / 'VERSION'
    return vf.read_text(encoding='utf-8').strip() if vf.is_file() else '0.1-bringup'


def compute_version_code(ver):
    m = re.fullmatch(r'(\d+)\.(\d+)\.(\d+)(?:\.(\d+))?(?:-.*)?', ver.strip())
    if not m:
        return 1
    x, y, z, w = (int(g or '0') for g in m.groups())
    if x > 200 or y > 99 or z > 999 or w > 99:
        die(f'VERSION {ver!r} does not fit versionCode formula')
    return x * 10_000_000 + y * 100_000 + z * 100 + w


def sdk_tool(name):
    bt = android_home() / 'build-tools' / '36.0.0' / name
    if bt.is_file():
        return bt
    found = shutil.which(name)
    return Path(found) if found else None


def apk_version_code(apk_path=ARTIFACT_APK):
    aapt2 = sdk_tool('aapt2')
    if apk_path.is_file() and aapt2:
        r = subprocess.run([str(aapt2), 'dump', 'badging', str(apk_path)], capture_output=True, text=True)
        if r.returncode == 0:
            m = re.search(r"versionCode='(\d+)'", r.stdout)
            if m:
                return int(m.group(1))
    return compute_version_code(version_name())


def obb_filename(vc):
    return f'main.{vc}.{APP_ID}.obb'


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def run_cmd(cmd, env=None, cwd=None, dry=False, check=True):
    say(('[dry run] ' if dry else '') + '+ ' + shlex.join([str(c) for c in cmd]))
    if dry:
        return 0
    r = subprocess.run([str(c) for c in cmd], env=env, cwd=cwd)
    if check and r.returncode != 0:
        die(f'command failed with exit code {r.returncode}: {shlex.join([str(c) for c in cmd])}')
    return r.returncode


def check_item(label, ok, detail=''):
    status = 'PASS' if ok else 'FAIL'
    print(f'[{status}] {label}' + (f': {detail}' if detail else ''))
    return ok


def cmd_doctor(_args):
    env = tool_env()
    all_ok = True
    sdk = android_home()

    def run_check(cmd):
        try:
            r = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=30)
            out = (r.stdout or r.stderr).strip().splitlines()
            return r.returncode == 0, out[0] if out else ''
        except (OSError, subprocess.SubprocessError) as e:
            return False, str(e)

    ok, detail = run_check(['java', '-version'])
    all_ok &= check_item('Java', ok, detail)
    all_ok &= check_item('Android SDK 36', (sdk / 'platforms' / 'android-36').is_dir(), str(sdk / 'platforms' / 'android-36'))
    all_ok &= check_item('Android Build-Tools 36.0.0', (sdk / 'build-tools' / '36.0.0').is_dir(), str(sdk / 'build-tools' / '36.0.0'))
    all_ok &= check_item('Android NDK 28.2.13676358', (sdk / 'ndk' / '28.2.13676358').is_dir(), str(sdk / 'ndk' / '28.2.13676358'))
    all_ok &= check_item('Android CMake 3.22.1', (sdk / 'cmake' / '3.22.1').is_dir(), str(sdk / 'cmake' / '3.22.1'))
    all_ok &= check_item('apksigner', sdk_tool('apksigner') is not None, str(sdk_tool('apksigner') or 'missing'))
    all_ok &= check_item('aapt2', sdk_tool('aapt2') is not None, str(sdk_tool('aapt2') or 'missing'))

    ok, detail = run_check(['rustc', '--version'])
    all_ok &= check_item('Rust compiler', ok, detail)
    ok_t, detail_t = run_check(['rustup', 'target', 'list', '--installed'])
    has_arm64 = ok_t and 'aarch64-linux-android' in subprocess.run(['rustup', 'target', 'list', '--installed'], env=env, capture_output=True, text=True).stdout
    all_ok &= check_item('Rust aarch64-linux-android', has_arm64, detail_t if not has_arm64 else 'installed')

    py = PACKER_ENV / 'bin' / 'python'
    if py.is_file():
        ok, detail = run_check([str(py), '--version'])
        all_ok &= check_item('Packer Python 3.14', ok and '3.14' in detail, detail)
        ok, detail = run_check([str(py), '-c', 'import capstone, lz4, zbic, fontTools; print("capstone, lz4, zbic, fontTools OK")'])
        all_ok &= check_item('Packer Python packages', ok, detail)
        ok, detail = run_check([str(PACKER_ENV / 'bin' / 'spirv-val'), '--version'])
        all_ok &= check_item('spirv-val', ok, detail)
        dn = dotnet_root()
        if dn:
            r = subprocess.run([str(dn / 'dotnet'), '--list-runtimes'], env=env, capture_output=True, text=True)
            has_net10 = r.returncode == 0 and 'Microsoft.NETCore.App 10.' in r.stdout
            line = next((l for l in r.stdout.splitlines() if 'Microsoft.NETCore.App 10.' in l), r.stdout.strip()[:80])
            all_ok &= check_item('.NET 10 runtime', has_net10, line)
        else:
            all_ok &= check_item('.NET 10 runtime', False, 'not found under .build/packer-env')
        ok, detail = run_check([str(py), str(REPO / 'scripts' / 'prepare_pc_translator.py')])
        all_ok &= check_item('Locked dmsh_xlate translator', ok, detail)
    else:
        all_ok &= check_item('Packer environment (.build/packer-env)', False, 'run: scripts/build-plza.sh setup')

    imp = IMPORT_BUILD / 'nximport_cli'
    all_ok &= check_item('nximport_cli', imp.is_file(), str(imp))
    ooz = OOZ_BUILD / 'unoodle'
    all_ok &= check_item('unoodle (Oodle Mermaid for Z-A)', ooz.is_file(), str(ooz))

    r = subprocess.run(['python3', str(REPO / 'scripts' / 'tables.py'), 'paths', TITLE_ID], cwd=REPO, env=env, capture_output=True, text=True)
    tables = [l.split('\t')[1] for l in r.stdout.splitlines() if '\t' in l]
    all_ok &= check_item(f'Z-A external tables ({TITLE_ID})', r.returncode == 0 and len(tables) >= 3, ', '.join(tables) or r.stderr.strip())

    adb = shutil.which('adb', path=env.get('PATH'))
    check_item('adb (optional for push)', adb is not None, adb or 'not on PATH')

    if not all_ok:
        sys.exit(1)
    say('All required build checks passed.')


def cmd_setup(_args):
    env = tool_env()
    # 1. External tables for Z-A
    say('=== Ensuring Z-A external large tables ===')
    run_cmd(['python3', REPO / 'scripts' / 'tables.py', 'get', '--only', TITLE_ID], env=env, cwd=REPO)
    run_cmd(['python3', REPO / 'scripts' / 'tables.py', 'paths', TITLE_ID], env=env, cwd=REPO)

    # 2. Micromamba & packer-env
    if not (PACKER_ENV / 'bin' / 'python').is_file():
        say('=== Installing micromamba & creating .build/packer-env ===')
        MICROMAMBA.parent.mkdir(parents=True, exist_ok=True)
        if not MICROMAMBA.is_file():
            arch = 'linux-aarch64' if platform.machine().lower() in ('arm64', 'aarch64') else 'linux-64'
            run_cmd(['bash', '-c', f'curl -Ls https://micro.mamba.pm/api/micromamba/{arch}/latest | tar -xj -C {shlex.quote(str(MICROMAMBA.parent))} --strip-components=1 bin/micromamba'], env=env, cwd=REPO)
        run_cmd([MICROMAMBA, 'create', '-y', '-p', PACKER_ENV, '-f', REPO / 'packer' / 'environment.yml'], env=env, cwd=REPO)
    else:
        say(f'=== Reusing existing {PACKER_ENV} ===')

    env = tool_env()
    py = PACKER_ENV / 'bin' / 'python'

    # 3. Verify locked desktop shader translator
    say('=== Verifying locked dmsh_xlate ===')
    run_cmd([py, REPO / 'scripts' / 'prepare_pc_translator.py'], env=env, cwd=REPO)

    # 4. Build nximport_cli
    if not (IMPORT_BUILD / 'nximport_cli').is_file():
        say('=== Building nximport_cli ===')
        run_cmd(['cmake', '-S', REPO / 'engine' / 'peanuts' / 'import', '-B', IMPORT_BUILD, '-DCMAKE_BUILD_TYPE=Release'], env=env, cwd=REPO)
        run_cmd(['cmake', '--build', IMPORT_BUILD, '--target', 'nximport_cli', '--parallel', '4'], env=env, cwd=REPO)
    else:
        say(f'=== Reusing existing {IMPORT_BUILD / "nximport_cli"} ===')

    # 5. Build unoodle (required for Z-A's Oodle Mermaid Trinity packs)
    if not (OOZ_BUILD / 'unoodle').is_file():
        say('=== Building unoodle (third_party/ooz) ===')
        cxx = os.environ.get('CXX') or next((c for c in ('g++', 'clang++', 'c++') if shutil.which(c)), None)
        if not cxx:
            die('unoodle needs g++ or clang++ on PATH')
        if not shutil.which('patch'):
            die('unoodle needs patch on PATH')
        OOZ_BUILD.mkdir(parents=True, exist_ok=True)
        run_cmd(['sh', OOZ_SRC / 'build.sh', OOZ_BUILD / 'unoodle', cxx], env=env, cwd=REPO)
    else:
        say(f'=== Reusing existing {OOZ_BUILD / "unoodle"} ===')

    say('Setup complete.')


def verify_apk(apk_path, expect_lsfg=True):
    say(f'=== Verifying {apk_path} ===')
    apksigner = sdk_tool('apksigner')
    aapt2 = sdk_tool('aapt2')
    if not apksigner or not aapt2:
        die('apksigner and aapt2 are required for APK verification')
    run_cmd([apksigner, 'verify', '--verbose', apk_path], env=tool_env())
    badging = subprocess.run([str(aapt2), 'dump', 'badging', str(apk_path)], capture_output=True, text=True, check=True).stdout
    if f"name='{APP_ID}'" not in badging:
        die(f'APK package ID mismatch; expected {APP_ID}')
    if f"application-label:'{GAME_NAME}'" not in badging:
        die(f'APK label mismatch; expected {GAME_NAME}')
    run_cmd(['python3', REPO / 'scripts' / 'check-apk-holes.py', apk_path], env=tool_env())

    with zipfile.ZipFile(apk_path, 'r') as zf:
        names = set(zf.namelist())
        for req in REQUIRED_LIBS + REQUIRED_ASSETS:
            if req not in names:
                die(f'APK missing required entry: {req}')
        for bad in FORBIDDEN_ENTRIES:
            if bad in names:
                die(f'APK unexpectedly contains forbidden entry: {bad}')
        for name in sorted(names):
            if name.startswith('classes') and name.endswith('.dex'):
                if b'Ldev/peanuts/' in zf.read(name):
                    die(f'APK DEX unexpectedly references dev.peanuts: {name}')
    size_mb = apk_path.stat().st_size / (1024 * 1024)
    vc = apk_version_code(apk_path)
    say(f'[PASS] Verified {apk_path.name}: {size_mb:.2f} MiB, package={APP_ID}, versionCode={vc}, label={GAME_NAME}')


def cmd_apk(args):
    env = tool_env()
    ver = args.version or version_name()
    plza_dir = REPO / 'plza-app'
    gradlew = REPO / 'app' / 'gradlew'
    gradle_cmd = [
        str(gradlew),
        '-p',
        str(plza_dir),
    ]
    if args.clean:
        gradle_cmd.append('clean')
    gradle_cmd += [
        'apk',
        f'-PplzaVersion={ver}',
    ]
    if args.no_lsfg:
        gradle_cmd.append('-PplzaLsfg=false')
    run_cmd(gradle_cmd, env=env, cwd=plza_dir, dry=args.dry_run)
    if args.dry_run:
        return
    built = plza_dir / 'out' / 'pokemon-legends-za-android.apk'
    if not built.is_file():
        die(f'Expected Gradle output missing: {built}')
    ARTIFACTS_DIR.mkdir(parents=True, exist_ok=True)
    tmp = ARTIFACT_APK.with_suffix('.apk.tmp')
    shutil.copy2(built, tmp)
    os.replace(tmp, ARTIFACT_APK)
    verify_apk(ARTIFACT_APK, expect_lsfg=not args.no_lsfg)


def build_manifest(files, vc, pack_version):
    entries = []
    seed = hashlib.sha256()
    for rel, src in sorted(files, key=lambda x: x[0]):
        size = src.stat().st_size
        digest = sha256_file(src)
        entries.append({'path': rel, 'size': size, 'sha256': digest})
        seed.update(f'{rel}:{size}:{digest};'.encode('utf-8'))
    return {
        'format': OBB_FORMAT,
        'title_id': TITLE_ID,
        'name': GAME_NAME,
        'version_code': int(vc),
        'pack_version': str(pack_version or ''),
        'obb_id': seed.hexdigest(),
        'files': entries,
    }


def expected_vk_chain():
    hdr = REPO / 'engine' / 'gfx' / 'nvn' / 'dmsh_chain_vk.h'
    if not hdr.is_file():
        return ''
    m = re.search(r'#define\s+DMSH_VK_CHAIN\s+"([0-9a-f]+)"', hdr.read_text(encoding='utf-8', errors='replace'))
    return m.group(1) if m else ''


def read_pack_meta(pack_dir, allow_any_shader_chain=False):
    tsv = pack_dir / 'pack.tsv'
    if not tsv.is_file():
        die(f'pack directory missing pack.tsv: {pack_dir}')
    tid = ''
    ver = ''
    for line in tsv.read_text(encoding='utf-8', errors='replace').splitlines():
        k, _, v = line.partition('\t')
        if k == 'title_id':
            tid = v.strip().upper()
        elif k == 'version':
            ver = v.strip()
    if tid and tid != TITLE_ID:
        die(f'pack title_id is {tid}, expected {TITLE_ID}')
    chain = expected_vk_chain()
    if chain and not allow_any_shader_chain:
        lib = pack_dir / 'shaders' / f'v-{chain}' / 'dmsh_vk.lib'
        if not lib.is_file():
            shaders_dir = pack_dir / 'shaders'
            found = sorted(p.name for p in shaders_dir.iterdir() if p.is_dir() and p.name.startswith('v-')) if shaders_dir.is_dir() else []
            found_txt = ', '.join(found) if found else 'none'
            die(
                f'pack shader library v-{chain}/dmsh_vk.lib not found in {pack_dir} (found: {found_txt}). '
                f'This pack was built for a different Peanuts shader chain. '
                f'Rebuild it from your .nup with: bash scripts/build-plza.sh obb <your.nup> '
                f'(or pass --allow-any-shader-chain to override).'
            )
    return tid, ver


def pack_game_inputs(args):
    py = PACKER_ENV / 'bin' / 'python'
    if not py.is_file():
        die('Packer env missing (.build/packer-env). Run: scripts/build-plza.sh setup')
    env = tool_env()
    ooz = OOZ_BUILD / 'unoodle'
    if ooz.is_file() and 'DM_OODLE_OOZ' not in env:
        env['DM_OODLE_OOZ'] = str(ooz)
    work = Path(args.work_dir).expanduser().resolve()
    try:
        work.relative_to(REPO)
        die(f'--work-dir {work} is inside the repository ({REPO}); scripts/pack_android.py requires an external work dir (default: {WORK_DIR})')
    except ValueError:
        pass
    in_paths = [Path(x).expanduser().resolve() for x in args.inputs]
    for p in in_paths:
        if not p.exists():
            die(f'input does not exist: {p}')
    if len(in_paths) == 1 and in_paths[0].is_dir() and ((in_paths[0] / 'base' / 'exefs').is_dir() or (in_paths[0] / 'exefs').is_dir()):
        die(
            f'{in_paths[0]} is an unpacked dump folder. OBB packages require a single game.nup: '
            'pass .nsp/.xci/.nsz/.xcz files (with --keys prod.keys) or an existing Peanuts .nup file '
            '(or use the app\'s optional external folder mode for unpacked dump folders).'
        )
    work.mkdir(parents=True, exist_ok=True)
    pack_work = work / f'{TITLE_ID}-work'
    pack_dir = pack_work / 'android-pack'
    extra_pack_args = [
        '--out', str(pack_dir),
        '--shader-cache', str(pack_work / 'android-shaders' / 'lib'),
        '--shader-pkg', str(pack_work / 'android-shaders' / 'pkg'),
    ]
    if args.jobs:
        extra_pack_args += ['-j', str(args.jobs)]
    sjobs = args.shader_jobs if args.shader_jobs else max(1, min(4, os.cpu_count() or 2))
    extra_pack_args += ['-J', str(sjobs)]
    if len(in_paths) == 1 and in_paths[0].is_file() and in_paths[0].suffix.lower() == '.nup':
        nup_out = in_paths[0]
        cmd = [py, REPO / 'scripts' / 'peanuts_build.py', nup_out]
        if args.any_version:
            cmd.append('--any-version')
        if args.dry_run:
            cmd.append('--dry-run')
        cmd += ['--', *extra_pack_args]
    else:
        nup_out = work / f'{TITLE_ID}.nup'
        cmd = [py, REPO / 'scripts' / 'peanuts_build.py', *args.inputs, '--nup', nup_out]
        if args.keys:
            cmd += ['--keys', args.keys]
        if args.update:
            cmd += ['--update', str(args.update)]
        if args.any_version:
            cmd.append('--any-version')
        if args.force_nup:
            cmd.append('--force-nup')
        if args.dry_run:
            cmd.append('--dry-run')
        cmd += ['--', *extra_pack_args]
    run_cmd(cmd, env=env, cwd=REPO)
    icon = nup_out.with_suffix('.png')
    return nup_out, pack_dir, (icon if icon.is_file() else None)


def create_obb(nup_path, pack_dir, out_obb, vc, icon_path=None, fw_fonts=None, fw_mii=None, dry=False, allow_any_shader_chain=False):
    if not nup_path.is_file():
        die(f'.nup file not found: {nup_path}')
    _, pack_ver = read_pack_meta(pack_dir, allow_any_shader_chain=allow_any_shader_chain)
    files = [('game.nup', nup_path)]
    for p in sorted(pack_dir.rglob('*')):
        if p.is_file():
            rel = 'pack/' + p.relative_to(pack_dir).as_posix()
            files.append((rel, p))
    if icon_path and icon_path.is_file():
        files.append(('icon.png', icon_path))
    if fw_fonts and fw_fonts.is_dir():
        for p in sorted(fw_fonts.rglob('*')):
            if p.is_file():
                files.append(('firmware/fonts/' + p.relative_to(fw_fonts).as_posix(), p))
    if fw_mii and fw_mii.is_dir():
        for p in sorted(fw_mii.rglob('*')):
            if p.is_file():
                files.append(('firmware/miimodel/' + p.relative_to(fw_mii).as_posix(), p))

    say(f'=== Building ZIP64 OBB: {out_obb} ({len(files)} payload files) ===')
    if dry:
        say(f'[dry run] would hash and pack {len(files)} files into {out_obb}')
        return
    manifest = build_manifest(files, vc, pack_ver)
    manifest_bytes = (json.dumps(manifest, indent=2) + '\n').encode('utf-8')
    out_obb.parent.mkdir(parents=True, exist_ok=True)
    tmp = out_obb.with_suffix('.obb.tmp')
    try:
        with zipfile.ZipFile(tmp, 'w', compression=zipfile.ZIP_STORED, allowZip64=True) as zf:
            # Write plza-obb.json FIRST so ZipInputStream (SAF picker) verifies every entry while streaming.
            zf.writestr(OBB_MANIFEST, manifest_bytes)
            for rel, src in sorted(files, key=lambda x: x[0]):
                zf.write(src, arcname=rel)
        os.replace(tmp, out_obb)
    except Exception:
        if tmp.exists():
            tmp.unlink()
        raise
    verify_obb(out_obb)


def verify_obb(obb_path):
    obb_path = Path(obb_path)
    if not obb_path.is_file():
        die(f'OBB not found: {obb_path}')
    say(f'=== Verifying OBB: {obb_path} ===')
    with zipfile.ZipFile(obb_path, 'r', allowZip64=True) as zf:
        names = zf.namelist()
        if not names or names[0] != OBB_MANIFEST:
            die(f'OBB must place {OBB_MANIFEST} as its first entry (got {names[0] if names else "empty"})')
        manifest = json.loads(zf.read(OBB_MANIFEST).decode('utf-8'))
        if manifest.get('format') != OBB_FORMAT:
            die(f'Unsupported OBB format: {manifest.get("format")}')
        if manifest.get('title_id') != TITLE_ID:
            die(f'OBB title_id mismatch: {manifest.get("title_id")}')
        expected = {}
        for entry in manifest.get('files', []):
            rel = entry['path']
            if rel.startswith('/') or '..' in rel.split('/') or '\\' in rel:
                die(f'Unsafe path in OBB manifest: {rel}')
            expected[rel] = entry
        if 'game.nup' not in expected or 'pack/pack.tsv' not in expected:
            die('OBB manifest missing game.nup or pack/pack.tsv')
        actual_files = {n for n in names if n != OBB_MANIFEST and not n.endswith('/')}
        if actual_files != set(expected.keys()):
            missing = sorted(set(expected.keys()) - actual_files)
            extra = sorted(actual_files - set(expected.keys()))
            die(f'OBB entry mismatch (missing={missing[:5]}, extra={extra[:5]})')
        for rel, entry in sorted(expected.items()):
            h = hashlib.sha256()
            size = 0
            with zf.open(rel, 'r') as src:
                while True:
                    chunk = src.read(1 << 20)
                    if not chunk:
                        break
                    h.update(chunk)
                    size += len(chunk)
            if size != entry['size']:
                die(f'OBB size mismatch for {rel}: {size} != {entry["size"]}')
            if h.hexdigest() != entry['sha256']:
                die(f'OBB SHA-256 mismatch for {rel}')
    size_mb = obb_path.stat().st_size / (1024 * 1024)
    say(f'[PASS] Verified {obb_path.name}: {size_mb:.2f} MiB, {len(expected)} files, obb_id={manifest["obb_id"][:12]}')


def cmd_obb(args):
    vc = args.version_code or apk_version_code()
    out_obb = Path(args.out).expanduser().resolve() if args.out else (ARTIFACTS_DIR / obb_filename(vc))
    if args.from_built_nup or args.from_built_pack:
        if not (args.from_built_nup and args.from_built_pack):
            die('Provide both --from-built-nup and --from-built-pack together')
        nup = Path(args.from_built_nup).expanduser().resolve()
        pack = Path(args.from_built_pack).expanduser().resolve()
        icon = Path(args.icon).expanduser().resolve() if args.icon else None
    else:
        if not args.inputs:
            die('Give a Z-A .nup file or NSP/XCI/NSZ/XCZ files (or a folder of them), or use --from-built-nup + --from-built-pack')
        nup, pack, icon = pack_game_inputs(args)
        if args.dry_run:
            create_obb(nup, pack, out_obb, vc, icon_path=icon, dry=True, allow_any_shader_chain=args.allow_any_shader_chain) if nup.is_file() and (pack / 'pack.tsv').is_file() else say(f'[dry run] would package {nup} + {pack} -> {out_obb}')
            return
        if args.icon:
            icon = Path(args.icon).expanduser().resolve()
    fw_fonts = Path(args.firmware_fonts).expanduser().resolve() if args.firmware_fonts else None
    fw_mii = Path(args.firmware_mii).expanduser().resolve() if args.firmware_mii else None
    create_obb(nup, pack, out_obb, vc, icon_path=icon, fw_fonts=fw_fonts, fw_mii=fw_mii, dry=args.dry_run, allow_any_shader_chain=args.allow_any_shader_chain)
    if args.push:
        push_artifacts(apk=None, obb=out_obb, driver=None, serial=args.serial, dry=args.dry_run)


def find_adb_serial(serial):
    if serial:
        return serial
    r = subprocess.run(['adb', 'devices'], env=tool_env(), capture_output=True, text=True)
    if r.returncode != 0:
        die('adb devices failed; is adb installed and on PATH?')
    devs = [l.split('\t')[0] for l in r.stdout.splitlines()[1:] if l.strip().endswith('\tdevice')]
    if len(devs) == 1:
        return devs[0]
    if not devs:
        die('No authorized Android device connected over adb')
    die(f'Multiple devices connected ({", ".join(devs)}); pass --serial')


def push_artifacts(apk, obb, driver, serial, dry):
    env = tool_env()
    ser = serial if dry else find_adb_serial(serial)
    adb = ['adb'] + (['-s', ser] if ser else [])
    if apk:
        if not apk.is_file():
            die(f'APK not found: {apk}')
        run_cmd([*adb, 'install', '-r', apk], env=env, dry=dry)
    if obb:
        if not obb.is_file():
            die(f'OBB not found: {obb}')
        remote = f'{OBB_DEST_DIR}/{obb.name}'
        tmp = f'{remote}.tmp'
        run_cmd([*adb, 'shell', f'mkdir -p {shlex.quote(OBB_DEST_DIR)}'], env=env, dry=dry)
        run_cmd([*adb, 'shell', f'rm -f {shlex.quote(tmp)}'], env=env, dry=dry)
        run_cmd([*adb, 'push', obb, tmp], env=env, dry=dry)
        run_cmd([*adb, 'shell', f'mv {shlex.quote(tmp)} {shlex.quote(remote)}'], env=env, dry=dry)
    if driver:
        if not driver.is_file():
            die(f'Driver zip not found: {driver}')
        run_cmd([*adb, 'push', driver, f'/sdcard/Download/{driver.name}'], env=env, dry=dry)
    say('Push complete.')


def cmd_push(args):
    vc = apk_version_code()
    apk = None if args.no_apk else Path(args.apk).expanduser().resolve() if args.apk else ARTIFACT_APK
    obb = Path(args.obb).expanduser().resolve() if args.obb else (ARTIFACTS_DIR / obb_filename(vc))
    if not args.obb and not obb.is_file() and not args.dry_run:
        say(f'Note: no default OBB found at {obb}; pushing APK only.')
        obb = None
    driver = Path(args.driver).expanduser().resolve() if args.driver else None
    if args.dry_run:
        if apk and not apk.is_file():
            say(f'[dry run] note: {apk} not built yet')
        if obb and not obb.is_file():
            say(f'[dry run] note: {obb} not built yet')
        say(f'[dry run] adb install -r {apk}' if apk else '')
        say(f'[dry run] adb push {obb} {OBB_DEST_DIR}/{obb.name}' if obb else '')
        if driver:
            say(f'[dry run] adb push {driver} /sdcard/Download/{driver.name}')
        return
    push_artifacts(apk, obb, driver, args.serial, dry=False)


def cmd_all(args):
    cmd_setup(args)
    cmd_apk(args)
    if args.inputs or (args.from_built_nup and args.from_built_pack):
        cmd_obb(args)
    elif args.push:
        cmd_push(args)


def main(argv=None):
    ap = argparse.ArgumentParser(description='Pokémon Legends: Z-A standalone APK + OBB builder')
    sub = ap.add_subparsers(dest='cmd', required=True)

    sub.add_parser('doctor', help='Verify all build and packer toolchains')
    sub.add_parser('setup', help='Bootstrap Z-A tables, packer-env, nximport_cli, and unoodle')

    p_apk = sub.add_parser('apk', help='Build and verify the standalone Z-A APK')
    p_apk.add_argument('--clean', action='store_true')
    p_apk.add_argument('--no-lsfg', action='store_true')
    p_apk.add_argument('--version', help='Override versionName (default: VERSION file)')
    p_apk.add_argument('--dry-run', action='store_true')

    p_obb = sub.add_parser('obb', aliases=['pack'], help='Pack Z-A dump into a verified ZIP64 OBB')
    p_obb.add_argument('inputs', nargs='*', help='Z-A .nup file, or NSP/XCI/NSZ/XCZ files (or folder of them)')
    p_obb.add_argument('--keys', help='Path to your own prod.keys (or NX_KEYS)')
    p_obb.add_argument('--update', help='Specific update version number (e.g. 393216 for 2.0.2)')
    p_obb.add_argument('--work-dir', default=str(WORK_DIR))
    p_obb.add_argument('--jobs', type=int)
    p_obb.add_argument('--shader-jobs', type=int, help='Shaders translated in parallel (default: auto-capped to CPU count, max 4)')
    p_obb.add_argument('--any-version', action='store_true')
    p_obb.add_argument('--force-nup', action='store_true')
    p_obb.add_argument('--from-built-nup', help='Package an existing .nup directly')
    p_obb.add_argument('--from-built-pack', help='Package an existing android-pack/ directory directly')
    p_obb.add_argument('--allow-any-shader-chain', action='store_true', help='Skip checking that android-pack matches this APK\'s DMSH_VK_CHAIN')
    p_obb.add_argument('--icon', help='Optional icon.png to bundle')
    p_obb.add_argument('--firmware-fonts', help='Optional extracted firmware fonts dir to bundle')
    p_obb.add_argument('--firmware-mii', help='Optional extracted firmware miimodel dir to bundle')
    p_obb.add_argument('--version-code', type=int)
    p_obb.add_argument('--out', help='Output .obb path (default: artifacts/main.<vc>.dev.nxnative.android.plza.obb)')
    p_obb.add_argument('--push', action='store_true')
    p_obb.add_argument('--serial')
    p_obb.add_argument('--dry-run', action='store_true')

    p_vobb = sub.add_parser('verify-obb', help='Verify an OBB archive manifest and all SHA-256 hashes')
    p_vobb.add_argument('obb', help='Path to .obb archive')

    p_push = sub.add_parser('push', help='Install APK and push OBB (+ optional GPU driver zip) over adb')
    p_push.add_argument('--apk')
    p_push.add_argument('--no-apk', action='store_true')
    p_push.add_argument('--obb')
    p_push.add_argument('--driver', help='Optional custom Turnip/Vulkan .zip to push to /sdcard/Download/')
    p_push.add_argument('--serial')
    p_push.add_argument('--dry-run', action='store_true')

    p_all = sub.add_parser('all', help='Run setup, build APK, and optionally pack OBB and push')
    p_all.add_argument('inputs', nargs='*')
    p_all.add_argument('--keys')
    p_all.add_argument('--update')
    p_all.add_argument('--work-dir', default=str(WORK_DIR))
    p_all.add_argument('--jobs', type=int)
    p_all.add_argument('--shader-jobs', type=int)
    p_all.add_argument('--any-version', action='store_true')
    p_all.add_argument('--force-nup', action='store_true')
    p_all.add_argument('--from-built-nup')
    p_all.add_argument('--from-built-pack')
    p_all.add_argument('--allow-any-shader-chain', action='store_true')
    p_all.add_argument('--icon')
    p_all.add_argument('--firmware-fonts')
    p_all.add_argument('--firmware-mii')
    p_all.add_argument('--version-code', type=int)
    p_all.add_argument('--out')
    p_all.add_argument('--clean', action='store_true')
    p_all.add_argument('--no-lsfg', action='store_true')
    p_all.add_argument('--version')
    p_all.add_argument('--push', action='store_true')
    p_all.add_argument('--serial')
    p_all.add_argument('--dry-run', action='store_true')

    args = ap.parse_args(argv)
    if args.cmd == 'doctor':
        cmd_doctor(args)
    elif args.cmd == 'setup':
        cmd_setup(args)
    elif args.cmd == 'apk':
        cmd_apk(args)
    elif args.cmd in ('obb', 'pack'):
        cmd_obb(args)
    elif args.cmd == 'verify-obb':
        verify_obb(args.obb)
    elif args.cmd == 'push':
        cmd_push(args)
    elif args.cmd == 'all':
        cmd_all(args)


if __name__ == '__main__':
    main()
