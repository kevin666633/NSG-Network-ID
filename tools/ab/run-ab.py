"""Run deterministic Compare / Probe130 / Probe130Lifecycle app_process verification on an Android 14 emulator.

Usage:
  python tools/ab/run-ab.py --serial emulator-5586 [--probe130] [--probe130-lifecycle] <apk...>
No APK is installed on the device; only probe DEX + target APK are passed via CLASSPATH.
"""

import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
import uuid

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest().upper()


def compile_probe_dex(sdk: Path, out: Path, compile_cp: Path,
                      include_probe130: bool, include_lifecycle: bool = False) -> Path:
    android = sdk / "platforms/android-34/android.jar"
    d8 = max((sdk / "build-tools").glob("*/lib/d8.jar"),
             key=lambda p: tuple(map(int, re.findall(r"\d+", p.parents[1].name))))
    tmp = "-Djava.io.tmpdir=" + str(out)
    sources = [HERE / "Compare.java", HERE / "HostBindingsTest.java"]
    if include_probe130:
        sources.append(HERE / "Probe130.java")
    if include_lifecycle:
        sources.append(HERE / "Probe130Lifecycle.java")
    cp = os.pathsep.join([str(android), str(compile_cp)])
    subprocess.run(["javac", "-J" + tmp, "--release", "17", "-encoding", "UTF-8",
                    "-classpath", cp, "-d", str(out), *map(str, sources)], check=True)
    classes = sorted(str(p) for p in out.rglob("*.class"))
    rel_classes = sorted(p.relative_to(out).as_posix() for p in out.rglob("*.class"))
    forbidden = [c for c in rel_classes if not (
        c.startswith("com/nsgmod/networkid/Compare")
        or c.startswith("com/nsgmod/networkid/HostBindingsTest")
        or c.startswith("com/nsgmod/networkid/Probe130")
        or c.startswith("com/nsgmod/networkid/Probe130Lifecycle")
    )]
    assert not forbidden, f"Unexpected product classes in probe DEX: {forbidden}"
    print(f"PROBE_DEX_CLASSES={rel_classes}", flush=True)
    subprocess.run(["java", tmp, "-cp", str(d8), "com.android.tools.r8.D8",
                    "--lib", str(android), "--classpath", str(compile_cp),
                    "--min-api", "34", "--output", str(out), *classes], check=True)
    return out / "classes.dex"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--probe130", action="store_true")
    parser.add_argument("--probe130-lifecycle", action="store_true")
    parser.add_argument("apks", type=Path, nargs="+")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-[0-9]+", args.serial):
        parser.error("use an explicit Android emulator serial")
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
    adb = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    classes_dir = ROOT / "app/build/intermediates/javac/release/compileReleaseJavaWithJavac/classes"

    def run_adb(*cmd, capture=False):
        return subprocess.run([adb, "-s", args.serial, *cmd], check=True,
                              capture_output=capture, encoding="utf-8", errors="replace")

    build_dir = ROOT / "build"
    build_dir.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build_dir, prefix="ab-") as work:
        dex = compile_probe_dex(sdk, Path(work), classes_dir,
                                args.probe130, args.probe130_lifecycle)
        remote = "/data/local/tmp/nsg-ab-" + uuid.uuid4().hex
        remote_dex = remote + "/probe.dex"
        remote_apk = remote + "/target.apk"
        run_adb("shell", "mkdir", remote)
        try:
            run_adb("push", str(dex), remote_dex)
            run_adb("shell", "chmod", "444", remote_dex)
            for apk in args.apks:
                resolved = apk.resolve(strict=True)
                print(f"=== APK {resolved.name} SHA256={sha256_file(resolved)} ===", flush=True)
                run_adb("push", str(resolved), remote_apk)
                run_adb("shell", "chmod", "444", remote_apk)
                runs = []
                for run_idx in (1, 2):
                    res = run_adb("shell", "env", f"CLASSPATH={remote_apk}:{remote_dex}",
                                  "app_process", "/system/bin", "com.nsgmod.networkid.Compare",
                                  capture=True)
                    runs.append(res.stdout)
                    print(f"--- Compare run {run_idx} ---\n{res.stdout}", flush=True)
                    if res.stderr:
                        print(f"stderr: {res.stderr}", flush=True)
                det = (runs[0] == runs[1])
                print(f"COMPARE_DETERMINISTIC={det}", flush=True)
                assert det, "Compare run 1 and run 2 diverged!"
                if args.probe130:
                    p_runs = []
                    for run_idx in (1, 2):
                        res = run_adb("shell", "env", f"CLASSPATH={remote_apk}:{remote_dex}",
                                      "app_process", "/system/bin", "com.nsgmod.networkid.Probe130",
                                      capture=True)
                        p_runs.append(res.stdout)
                        print(f"--- Probe130 run {run_idx} ---\n{res.stdout}", flush=True)
                        if res.stderr:
                            print(f"stderr: {res.stderr}", flush=True)
                    p_det = (p_runs[0] == p_runs[1])
                    print(f"PROBE130_DETERMINISTIC={p_det}", flush=True)
                    assert p_det, "Probe130 run 1 and run 2 diverged!"
                if args.probe130_lifecycle:
                    p130l_runs = []
                    for run_idx in (1, 2):
                        res = run_adb("shell", "env", f"CLASSPATH={remote_apk}:{remote_dex}",
                                      "app_process", "/system/bin", "com.nsgmod.networkid.Probe130Lifecycle",
                                      capture=True)
                        p130l_runs.append(res.stdout)
                        print(f"--- Probe130Lifecycle run {run_idx} ---\n{res.stdout}", flush=True)
                        if res.stderr:
                            print(f"stderr: {res.stderr}", flush=True)
                    p130l_det = (p130l_runs[0] == p130l_runs[1])
                    print(f"PROBE130_LIFECYCLE_DETERMINISTIC={p130l_det}", flush=True)
                    assert p130l_det, "Probe130Lifecycle run 1 and run 2 diverged!"
                run_adb("shell", "rm", "-f", remote_apk)
        finally:
            run_adb("shell", "rm", "-f", remote_apk, remote_dex)
            run_adb("shell", "rmdir", remote)


if __name__ == "__main__":
    main()
