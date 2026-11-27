"""Build the LSPosed module without bundling private keys or third-party tools."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import zipfile


def main():
    root = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', default=shutil.which('java'))
    parser.add_argument('--tools-dir', type=Path, default=root / 'tools')
    parser.add_argument('--build-tools-dir', type=Path)
    parser.add_argument('--test', action='store_true')
    parser.add_argument('--keystore', type=Path)
    parser.add_argument('--alias', default='applelyrics')
    args = parser.parse_args()
    if not args.java:
        parser.error('Java is required; set --java or add java to PATH.')
    java = str(Path(args.java).resolve())
    tools = args.tools_dir.resolve()
    sdk = (args.build_tools_dir or tools / 'android-15').resolve()
    android = tools / 'android.jar'
    ecj, r8, xposed = (tools / n for n in ('ecj.jar', 'r8-old.jar', 'xposed-api.jar'))
    suffix = '.exe' if os.name == 'nt' else ''
    for file in (android, ecj, r8, xposed, sdk / ('aapt2' + suffix),
                 sdk / ('zipalign' + suffix), sdk / 'lib/apksigner.jar'):
        if not file.is_file():
            parser.error('Missing build dependency: ' + str(file))
    if args.keystore:
        if not args.keystore.is_file():
            parser.error('Keystore does not exist.')
        if not os.environ.get('SIGNING_STORE_PASSWORD'):
            parser.error('Set SIGNING_STORE_PASSWORD to sign an APK.')

    module, build, dist = root / 'module', root / 'build', root / 'dist'
    build.mkdir(exist_ok=True)
    dist.mkdir(exist_ok=True)
    # Delete only generated Java class files, preventing stale anonymous classes.
    for name in ('classes', 'bridge', 'test-classes'):
        path = build / name
        path.mkdir(exist_ok=True)
        for file in path.rglob('*.class'):
            file.unlink()
    classes, bridge = build / 'classes', build / 'bridge'
    dex_bridge, assets = build / 'bridge-dex', build / 'assets'
    dex_bridge.mkdir(exist_ok=True)
    assets.mkdir(exist_ok=True)

    def run(*items):
        subprocess.run([str(x) for x in items], cwd=root, check=True)

    def compile_java(destination, classpath, sources):
        run(java, '-jar', ecj, '-1.8', '-encoding', 'UTF-8', '-cp',
            os.pathsep.join(str(x) for x in classpath), '-d', destination,
            *sorted(sources))

    compile_java(bridge, [android], (module / 'bridge-src').rglob('*.java'))
    run(java, '-cp', r8, 'com.android.tools.r8.D8', '--min-api', '26',
        '--lib', android, '--output', dex_bridge,
        bridge / 'local/applelyrics/bridge/LyricsContinuation.class')
    shutil.copy2(dex_bridge / 'classes.dex', assets / 'continuation.dex')
    shutil.copy2(module / 'assets/xposed_init', assets / 'xposed_init')
    compile_java(classes, [android, xposed], (module / 'src').rglob('*.java'))
    if args.test:
        test_classes = build / 'test-classes'
        cp = [classes, android, xposed]
        compile_java(test_classes, cp, (root / 'tests').rglob('*.java'))
        run(java, '-cp', os.pathsep.join(str(x) for x in [test_classes] + cp),
            'ParserCheck')
    run(java, '-cp', r8, 'com.android.tools.r8.D8', '--min-api', '26',
        '--lib', android, '--output', build, *sorted(classes.rglob('*.class')))
    run(sdk / ('aapt2' + suffix), 'compile', '--dir', module / 'res',
        '-o', build / 'resources.zip')
    run(sdk / ('aapt2' + suffix), 'link', '-I', android, '--manifest',
        module / 'AndroidManifest.xml', '-o', build / 'unsigned.apk',
        build / 'resources.zip', '-A', assets)
    with zipfile.ZipFile(build / 'unsigned.apk', 'a', zipfile.ZIP_DEFLATED) as apk:
        apk.write(build / 'classes.dex', 'classes.dex')
    unsigned = dist / 'apple-honor-lyrics-unsigned.apk'
    run(sdk / ('zipalign' + suffix), '-f', '4', build / 'unsigned.apk', unsigned)
    if args.keystore:
        signed = dist / 'apple-honor-lyrics.apk'
        sign = [java, '-jar', sdk / 'lib/apksigner.jar', 'sign', '--ks',
                args.keystore.resolve(), '--ks-key-alias', args.alias,
                '--ks-pass', 'env:SIGNING_STORE_PASSWORD']
        if os.environ.get('SIGNING_KEY_PASSWORD'):
            sign += ['--key-pass', 'env:SIGNING_KEY_PASSWORD']
        run(*sign, '--out', signed, unsigned)
        run(java, '-jar', sdk / 'lib/apksigner.jar', 'verify', '--verbose', signed)
        print('Signed APK:', signed)
    else:
        print('Unsigned APK (sign before installing):', unsigned)


if __name__ == '__main__':
    main()
