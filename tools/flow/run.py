"""Test the built module with a simulated NSG data source and Xposed callbacks on Android."""
import argparse
import re
from pathlib import Path
import hashlib
import os
import subprocess
import tempfile
import uuid
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SDK = Path(os.environ['ANDROID_HOME'])
LIB = SDK / 'platforms/android-34/android.jar'
API = ROOT / 'libs/libxposed-api-102.jar'
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial', required=True)
parser.add_argument('--apk', type=Path, default=ROOT / 'app/build/outputs/apk/release/app-release-unsigned.apk')
options = parser.parse_args()
if not re.fullmatch(r'emulator-\d+', options.serial):
    parser.error('an explicit emulator serial is required')
APK = options.apk
CLASSES = ROOT / 'app/build/intermediates/javac/release/compileReleaseJavaWithJavac/classes'
SERIAL = options.serial


def run(*cmd):
    subprocess.run(cmd,check=True,timeout=45)


def adb(*args):
    run(SDK / 'platform-tools' / ('adb.exe' if os.name == 'nt' else 'adb'), '-s', SERIAL, *args)


def report(line):
    print(line,flush=True)


(ROOT / 'build').mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(dir=ROOT / 'build', prefix='flow-') as work:
    out = Path(work)
    captured = out / 'module.apk'
    captured.write_bytes(APK.read_bytes())
    report('Module SHA256 ' + hashlib.sha256(captured.read_bytes()).hexdigest())
    with zipfile.ZipFile(captured) as module:
        report('Module classes.dex SHA256 ' + hashlib.sha256(module.read('classes.dex')).hexdigest())
    tmp = '-Djava.io.tmpdir=' + work
    cp = os.pathsep.join(map(str,[LIB,API,CLASSES]))
    run('javac','-J'+tmp,'--release','17','-encoding','UTF-8','-d',out,
        '-classpath',cp,*HERE.glob('*.java'))
    # D8 input includes API and stubs only. The product classes must come from the APK.
    assert not (out / 'com/nsgmod').exists()
    run('java',tmp,'-cp',SDK/'build-tools/36.0.0/lib/d8.jar','com.android.tools.r8.D8',
        '--lib',LIB,'--classpath',CLASSES,'--min-api','34','--output',out,API,*out.rglob('*.class'))
    folder = '/data/local/tmp/nsg-flow-' + uuid.uuid4().hex
    extra = folder + '/flow.dex'
    apk = folder + '/module.apk'
    adb('shell','mkdir',folder)
    try:
        adb('push',out / 'classes.dex',extra)
        adb('push',captured,apk)
        adb('shell','chmod','444',extra,apk)
        adb('shell','sha256sum',apk)
        adb('shell','env','CLASSPATH='+apk+':'+extra,'app_process','/system/bin','probe.Flow')
    finally:
        adb('shell','rm','-f',extra,apk)
        adb('shell','rmdir',folder)
