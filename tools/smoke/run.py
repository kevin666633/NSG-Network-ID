"""Android 14 emulator regression tests for the real host bindings and synthetic layouts.

python tools/smoke/run.py --serial emulator-5586 NSG-4.8.8.apk NSG-4.8.17.apk
Requires JDK 17+, ANDROID_HOME, SDK Platform 34 and Android Build Tools.
No APK is installed. Each host runs in its own app_process with no NSG code invoked.
"""

import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile
import uuid

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SRC = ROOT / "core/src/main/java/com/nsgmod/networkid"


def compile_dex(sdk, out):
    android = sdk / "platforms/android-34/android.jar"
    d8 = max((sdk / "build-tools").glob("*/lib/d8.jar"),
             key=lambda p: tuple(map(int, re.findall(r"\d+", p.parents[1].name))))
    tmp = "-Djava.io.tmpdir=" + str(out)
    subprocess.run(["javac", "-J" + tmp, "--release", "17", "-encoding", "UTF-8",
                    "-classpath", android, "-d", out, HERE / "Smoke.java",
                    SRC / "HeaderBar.java", SRC / "HostBindings.java"], check=True)
    subprocess.run(["java", tmp, "-cp", d8, "com.android.tools.r8.D8",
                    "--lib", android, "--min-api", "34", "--output", out,
                    *out.rglob("*.class")], check=True)
    return out / "classes.dex"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("apks", type=Path, nargs="+")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-[0-9]+", args.serial):
        parser.error("use an explicit Android emulator serial")
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
    adb = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")

    def device(*command):
        subprocess.run([adb, "-s", args.serial, *command], check=True)

    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="smoke-") as work:
        dex = compile_dex(sdk, Path(work))
        remote = "/data/local/tmp/nsg-smoke-" + uuid.uuid4().hex
        binary, host = remote + "/classes.dex", remote + "/host.apk"
        device("shell", "mkdir", remote)
        try:
            device("push", dex, binary)
            device("shell", "chmod", "444", binary)
            for path in args.apks:
                print("Checking", path.name, flush=True)
                device("push", path.resolve(strict=True), host)
                device("shell", "chmod", "444", host)
                device("shell", "env", "CLASSPATH=" + binary, "app_process", "/system/bin",
                       "com.nsgmod.networkid.Smoke", host)
                device("shell", "rm", "-f", host)
        finally:
            device("shell", "rm", "-f", host, binary)
            device("shell", "rmdir", remote)


if __name__ == "__main__":
    main()
