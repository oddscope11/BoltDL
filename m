#!/usr/bin/env python3
"""Drive BoltDL on the phone.

  ./m build                  pack Python + yt-dlp (tools/pack.py), build the release APK
  ./m install                install it (our app only)
  ./m run URL [N]            N cold runs (default 1): stop the app, share URL to it, wait for the
                             file; prints each run's timeline (ms since the process started)
  ./m settings [force]       open Settings (force: its update installs the latest even if not newer)
  ./m screen                 the texts on screen, with their tap positions
  ./m tap TEXT               tap the element showing TEXT (only when our app is in front)
  ./m log                    the app's timeline lines so far (logcat tag bolt)
  ./m clean                  delete EVERYTHING the app ever downloaded, yours too (by MediaStore owner)
  ./m fresh                  forget everything (pm clear): the next start unpacks Python again
"""
import os, re, subprocess, sys, time
from pathlib import Path

PKG = "dev.boltdl"
ROOT = Path(__file__).resolve().parent
APK = ROOT / "app/build/outputs/apk/release/boltdl-release.apk"


def build_env():
    env = dict(os.environ)
    if not env.get("JAVA_HOME") and Path("/usr/lib/jvm/java-17-openjdk").is_dir():
        env["JAVA_HOME"] = "/usr/lib/jvm/java-17-openjdk"
    if not env.get("ANDROID_HOME") and not env.get("ANDROID_SDK_ROOT"):
        default_sdk = Path.home() / "android-sdk"
        if default_sdk.is_dir():
            env["ANDROID_HOME"] = str(default_sdk)
    return env


def sh(*cmd, check=True, **kw):
    return subprocess.run(cmd, check=check, capture_output=True, text=True, **kw).stdout


def adb(*a, check=True):
    return sh("adb", *a, check=check)


def build():
    sh(sys.executable, str(ROOT / "tools/pack.py"))
    subprocess.run(["./gradlew", "-q", "assembleRelease"], cwd=ROOT / "app", check=True, env=build_env())
    print(APK.relative_to(ROOT), APK.stat().st_size >> 10, "KB")


def clean():
    # Download/ holds the user's own files: only ours, by owner, never by folder.
    adb("shell", "content", "delete", "--uri", "content://media/external/downloads",
        "--where", f"\"owner_package_name='{PKG}'\"", check=False)


def run(url, n=1):
    awake()
    for i in range(n):
        adb("shell", "am", "force-stop", PKG)
        adb("logcat", "-c")
        a = time.time()
        adb("shell", "am", "start", "-n", f"{PKG}/.Main", "-a", "android.intent.action.SEND",
            "-t", "text/plain", "--es", "android.intent.extra.TEXT", f"'{url}'", "--ez", "bolt.again", "true")
        lines, end = [], time.time() + 60
        while time.time() < end:
            out = adb("logcat", "-d", "-s", "bolt:*", "python.stderr:*", "AndroidRuntime:E")
            lines = [l for l in out.splitlines() if " bolt" in l or "python" in l or "AndroidRuntime" in l]
            if any(re.search(r" (done|failed)", l) for l in lines) or any("AndroidRuntime" in l for l in lines):
                break
            time.sleep(0.2)
        print(f"run {i + 1}: {time.time() - a:.1f} s wall (incl. adb)")
        # Delete only the files this run saved: Download/ holds the user's downloads too.
        for l in lines:
            m = re.search(r" saved (content://\S+)", l)
            if m:
                adb("shell", "content", "delete", "--uri", m.group(1))
        for l in lines:
            print("   ", l.split(": ", 1)[-1])


def awake():
    if "mWakefulness=Awake" not in adb("shell", "dumpsys", "power"):
        sys.exit("the phone's screen is off: wake and unlock it")


def screen():
    adb("shell", "uiautomator", "dump", "/sdcard/window.xml")
    xml = adb("shell", "cat", "/sdcard/window.xml")
    adb("shell", "rm", "/sdcard/window.xml")
    nodes = []
    for m in re.finditer(r'<node [^>]*?text="([^"]*)"[^>]*?package="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        t, pkg, x1, y1, x2, y2 = m.group(1) or m.group(3), m.group(2), *map(int, m.groups()[3:])
        if t:
            nodes.append((t, pkg, (x1 + x2) // 2, (y1 + y2) // 2))
    return nodes


def tap(text):
    awake()
    nodes = screen()
    if not any(pkg == PKG for _, pkg, _, _ in nodes):
        sys.exit("BoltDL isn't in front: not touching")
    hit = [n for n in nodes if n[0] == text and n[1] == PKG] or [n for n in nodes if text.lower() in n[0].lower() and n[1] == PKG]
    if not hit:
        sys.exit(f"no '{text}' on screen: " + ", ".join(n[0] for n in nodes))
    adb("shell", "input", "tap", str(hit[0][2]), str(hit[0][3]))
    print("tapped", hit[0][0])


def main():
    a = sys.argv[1:] or ["help"]
    if a[0] == "build": build()
    elif a[0] == "install": print(adb("install", "-r", str(APK)).strip())
    elif a[0] == "run": run(a[1], int(a[2]) if len(a) > 2 else 1)
    elif a[0] == "settings":
        awake()
        extra = ["--ez", "bolt.force", "true"] if a[1:] == ["force"] else []
        adb("shell", "am", "start", "-n", f"{PKG}/.Settings", *extra)
    elif a[0] == "screen":
        for t, pkg, x, y in screen(): print(f"{x:5d},{y:<5d} {pkg:24s} {t}")
    elif a[0] == "tap": tap(" ".join(a[1:]))
    elif a[0] == "log":
        for l in adb("logcat", "-d", "-s", "bolt:*", "python.stderr:*").splitlines()[1:]: print(l.split(": ", 1)[-1])
    elif a[0] == "clean": clean()
    elif a[0] == "fresh": print(adb("shell", "pm", "clear", PKG).strip())
    else: print(__doc__)


main()
