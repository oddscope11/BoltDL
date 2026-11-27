#!/usr/bin/env python3
"""Builds what the app embeds, from third_party/src (third_party/fetch.sh) into app/gen:
  jniLibs/arm64-v8a/  libpython and the libraries its modules need
  assets/py.zip       stdlib + yt-dlp as bytecode only (no sources, no mtime checks), the
                      stdlib's native modules, and boltdl.py; the app unpacks it once per install
  assets/py.stamp     changes when py.zip does: the app compares it with what it unpacked
Bytecode is compiled here (the phone would take ~1.7 s a run, measured), so the host Python
must match the embedded one's minor version."""
import hashlib, os, re, shutil, sys, tempfile, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "third_party/src"
GEN = ROOT / "app/gen"
LIB = SRC / "python/prefix/lib"
VER = next(LIB.glob("python3.*")).name[len("python"):]
# Not needed by yt-dlp or us: tests, GUIs, installers, docs.
SKIP = ("test/", "idlelib/", "tkinter/", "turtledemo/", "ensurepip/", "pydoc_data/", "venv/",
        "__phello__/", "site-packages/", "config-")

PYAPP = ROOT / "app/src/main/python"
sys.path.insert(0, str(PYAPP))
from update import compile_release, pyc  # the phone's updater compiles the same way

if f"{sys.version_info[0]}.{sys.version_info[1]}" != VER:
    sys.exit(f"host Python is {sys.version.split()[0]}, the embedded one is {VER}: bytecode wouldn't load")


def main():
    shutil.rmtree(GEN, ignore_errors=True)
    jni = GEN / "jniLibs/arm64-v8a"
    jni.mkdir(parents=True)
    for so in [f"libpython{VER}.so", "libssl_python.so", "libcrypto_python.so", "libsqlite3_python.so"]:
        shutil.copy(LIB / so, jni / so)
    (GEN / "assets").mkdir()
    out = GEN / "assets/py.zip"
    n = 0
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        std = LIB / f"python{VER}"
        for p in sorted(std.rglob("*")):
            rel = p.relative_to(std).as_posix()
            if p.is_dir() or rel.startswith(SKIP) or "__pycache__" in rel:
                continue
            if rel.endswith(".py"):
                z.writestr("lib/" + rel[:-3] + ".pyc", pyc(p.read_bytes(), rel)); n += 1
            elif rel.startswith("lib-dynload/") and rel.endswith(".so"):
                z.write(p, "lib/" + rel)
        # BOLT_YTDLP=zip: another release built in (an older one tests the updater).
        yt = Path(os.environ["BOLT_YTDLP"]) if os.environ.get("BOLT_YTDLP") else sorted(SRC.glob("yt-dlp-*.zip"))[-1]
        with zipfile.ZipFile(yt) as y:
            version = re.search(r"__version__ = '([^']+)'", y.read("yt_dlp/version.py").decode())[1]
        with tempfile.TemporaryDirectory() as tmp:
            n += compile_release(yt, tmp)
            for p in sorted(Path(tmp).rglob("*.pyc")):
                z.write(p, "yt/" + p.relative_to(tmp).as_posix())
        z.writestr("yt/VERSION", version)  # read by Yt.java, as an update's folder has it
        # Ours stay source: small, and tracebacks show their lines.
        for f in ("boltdl.py", "update.py"):
            z.write(PYAPP / f, "app/" + f)
    (GEN / "assets/py.stamp").write_text(hashlib.sha256(out.read_bytes()).hexdigest()[:16])
    print(f"{out.relative_to(ROOT)}: {n} modules, {out.stat().st_size >> 10} KB (yt-dlp {version})")


main()
