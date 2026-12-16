"""Read-only NSG APK preflight. Requires Python 3 and Android SDK Build Tools (aapt).

Example: python tools/check_host.py NSG-4.8.8.apk NSG-4.8.17.apk
Checks declarations and resource names only. Does not execute host code.
"""

import argparse
import os
from pathlib import Path
import re
import shutil
from struct import unpack_from
import subprocess
from zipfile import ZipFile

PACKAGE = "com.qtrun.QuickTest"
HEADER = "Lcom/qtrun/udv/header/HeaderCGIFragment;"
DS = "Lcom/qtrun/sys/DataSource;"
PROP = "Lcom/qtrun/sys/Property;"
ITER = "Lcom/qtrun/sys/Property$Iterator;"
WS = "Lcom/qtrun/sys/Workspace;"
VIEW = "Landroid/view/View;"
STATIC = 0x8

REQUIRED_METHODS = {
    DS: [("getProperty", f"(Ljava/lang/String;I){PROP}"), ("printDetail", "(JI)Ljava/lang/String;")],
    ITER: [("<init>", f"({PROP})V"), ("reverse", "(J)V"), ("prev", "()V"),
           ("end", "()Z"), ("key", "()J"), ("value", "()Ljava/lang/Object;")],
}


class Dex:
    """Read actual class_data_item entries, not references in other classes."""

    def __init__(self, data):
        if not data.startswith(b"dex\n"):
            raise ValueError("expected DEX")
        self.data = data
        (_, self.strings, _, self.types, _, self.protos, _, self.fields,
         _, self.methods, count, offset) = unpack_from("<12I", data, 56)
        self.classes = {}
        for pos in range(offset, offset + count * 32, 32):
            index, parent, members = unpack_from("<I4xI12xI", data, pos)
            self.classes[self.type(index)] = (parent, members)

    def uleb(self, pos):
        value = 0
        for shift in range(0, 35, 7):
            b = self.data[pos]
            pos += 1
            value |= (b & 127) << shift
            if b < 128:
                return value, pos
        raise ValueError("invalid DEX unsigned LEB128")

    def uint(self, pos):
        return unpack_from("<I", self.data, pos)[0]

    def string(self, index):
        _, pos = self.uleb(self.uint(self.strings + index * 4))
        return self.data[pos:self.data.index(0, pos)].decode("utf-8", "replace")

    def type(self, index):
        return self.string(self.uint(self.types + index * 4))

    def prototype(self, index):
        result, params = unpack_from("<II", self.data, self.protos + index * 12 + 4)
        args = unpack_from(f"<{self.uint(params)}H", self.data, params + 4) if params else ()
        return "(" + "".join(map(self.type, args)) + ")" + self.type(result)

    def members(self, owner, methods):
        _, pos = self.classes[owner]
        if not pos:
            return
        counts = []
        for _ in range(4):
            size, pos = self.uleb(pos)
            counts.append(size)
        # Static fields, instance fields, direct methods and virtual methods
        # each start a new delta-encoded sequence of member indexes.
        for section, size in enumerate(counts):
            index = 0
            for _ in range(size):
                delta, pos = self.uleb(pos)
                index += delta
                flags, pos = self.uleb(pos)
                if section >= 2:
                    _, pos = self.uleb(pos)  # code_off
                if (section >= 2) != methods:
                    continue
                base = self.methods if methods else self.fields
                signature, name = unpack_from("<HI", self.data, base + index * 8 + 2)
                yield self.string(name), (self.prototype if methods else self.type)(signature), flags


def check_dex(path, errors):
    classes = {}
    with ZipFile(path) as apk:
        for name in apk.namelist():
            if re.fullmatch(r"classes\d*\.dex", name):
                dex = Dex(apk.read(name))
                classes.update(dict.fromkeys(dex.classes, dex))

    def members(owner, methods=True):
        return classes[owner].members(owner, methods) if owner in classes else ()

    def instances(owner):
        return {(name, sig) for name, sig, flags in members(owner) if not flags & STATIC}

    callbacks = [(name, sig) for name, sig in instances(HEADER)
                 if sig in (f"({DS}JSLjava/lang/Object;)V", f"({DS}JILjava/lang/Object;)V")]
    if len(callbacks) != 1:
        errors.append(f"expected one HeaderCGIFragment callback, found {len(callbacks)}")
    callback = ", ".join(name + ("(short)" if "JS" in sig else "(int)") for name, sig in callbacks)

    roots = []
    owner = HEADER
    seen = set()
    while owner in classes and owner not in seen:
        seen.add(owner)
        if ("getView", f"(){VIEW}") in instances(owner):
            roots = ["getView()"]
            break
        roots.extend(owner[1:-1] + "." + name for name, sig, flags in members(owner, False)
                     if sig == VIEW and not flags & STATIC)
        dex = classes[owner]
        parent, _ = dex.classes[owner]
        owner = dex.type(parent) if parent != 0xFFFFFFFF else None
    if len(roots) != 1:
        errors.append(f"expected getView() or one View field in header hierarchy, found {len(roots)}")

    if PROP not in classes:
        errors.append("missing Property class")
    for owner, expected in REQUIRED_METHODS.items():
        actual = instances(owner)
        for name, sig in expected:
            if (name, sig) not in actual:
                errors.append(f"missing {owner.split('/')[-1][:-1]}.{name}{sig}")

    # Workspace and its RAT object are optional. The callback provides the data source.
    singleton, source, rat = [], [], []
    for field, type_name, flags in members(WS, False):
        if flags & STATIC:
            if type_name == WS:
                singleton.append(field)
            continue
        if type_name == DS:
            source.append(field)
            continue
        methods = instances(type_name)
        if (("toString", "()Ljava/lang/String;") in methods and
                any(sig == f"(J{DS}S)V" for _, sig in methods)):
            rat.append(field)
    def unique(fields):
        return fields[0] if len(fields) == 1 else "-"

    return (f"callback={callback or '-'} root={unique(roots)} "
            f"Workspace={unique(singleton)} source={unique(source)} RAT={unique(rat)}")


def find_aapt():
    executable = "aapt.exe" if os.name == "nt" else "aapt"
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.getenv(key):
            paths = (Path(os.environ[key]) / "build-tools").glob("*/" + executable)
            newest = max(paths, key=lambda p: tuple(map(int, re.findall(r"\d+", p.parent.name))),
                         default=None)
            if newest:
                return newest.resolve()
    return shutil.which(executable)


def check_apk(path, aapt):
    def dump(section):
        # Passing just the filename also works with non-ASCII parent folders on Windows.
        result = subprocess.run([aapt, "dump", section, "./" + path.name], cwd=path.parent,
                                capture_output=True, encoding="utf-8", errors="replace")
        if result.returncode:
            raise ValueError(result.stderr.strip() or f"aapt dump {section} failed")
        return result.stdout

    errors = []
    package = re.search(r"^package: name='([^']+)' .*?versionName='([^']*)'", dump("badging"), re.M)
    if not package or package[1] != PACKAGE:
        raise ValueError(f"expected {PACKAGE}")
    ids = set(re.findall(re.escape(PACKAGE) + r":id/(\w+):", dump("resources")))
    for name in ("cgi_fragment", "viewpager"):
        if name not in ids:
            errors.append(f"missing id/{name}")
    optional = ("advanced_activity_content", "detail", "msg_title")
    missing = [name for name in optional if name not in ids]
    report = check_dex(path, errors)
    status = "FAIL" if errors else "PASS"
    print(f"{status} {path.name} NSG {package[2]} {report}")
    if missing:
        print("  Optional IDs absent:", ", ".join(missing))
    for issue in errors:
        print(" ", issue)
    return not errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--aapt", type=Path, help="path to Android Build Tools aapt")
    parser.add_argument("apks", type=Path, nargs="+")
    args = parser.parse_args()
    aapt = args.aapt.resolve() if args.aapt else find_aapt()
    if not aapt:
        parser.error("set ANDROID_HOME or use --aapt")
    success = True
    for path in args.apks:
        try:
            success &= check_apk(path.resolve(), aapt)
        except Exception as exc:
            print(f"FAIL {path.name}: {exc}")
            success = False
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())
