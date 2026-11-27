"""Installs a yt-dlp release as bytecode: in the settings process, on the phone, and by
tools/pack.py on the host for the copy built into the app. Never imports the yt-dlp in use."""
import importlib.util, json, marshal, os, shutil, sys, zipfile


def pyc(source: bytes, name: str) -> bytes:
    # Flags 3 = unchecked hash: loaded without looking at any source file or timestamp.
    code = compile(source, name, "exec", dont_inherit=True)
    return importlib.util.MAGIC_NUMBER + (3).to_bytes(4, "little") + importlib.util.source_hash(source) + marshal.dumps(code)


def compile_release(zip_path, out_dir):
    """yt-dlp's release (a zip of sources) to out_dir/yt_dlp/**.pyc. Returns the module count."""
    n = 0
    with zipfile.ZipFile(zip_path) as z:
        for name in z.namelist():
            if name.startswith("yt_dlp/") and name.endswith(".py"):
                path = os.path.join(out_dir, name[:-3] + ".pyc")
                os.makedirs(os.path.dirname(path), exist_ok=True)
                with open(path, "wb") as f:
                    f.write(pyc(z.read(name), name))
                n += 1
    return n


def init(files_dir):
    return json.dumps({})


def install(arg):
    """arg: {"zip", "dest", "version"}. Compiles into dest + ".tmp", checks that the result
    imports and says it's that version, then renames it to dest."""
    a = json.loads(arg)
    tmp = a["dest"] + ".tmp"
    try:
        shutil.rmtree(tmp, ignore_errors=True)
        n = compile_release(a["zip"], tmp)
        sys.path.insert(0, tmp)
        try:
            import yt_dlp.version
            got = yt_dlp.version.__version__
        finally:
            sys.path.remove(tmp)
            for m in [m for m in sys.modules if m == "yt_dlp" or m.startswith("yt_dlp.")]:
                del sys.modules[m]
        if got != a["version"]:
            raise ValueError(f"the release says it's {got}, not {a['version']}")
        with open(os.path.join(tmp, "VERSION"), "w") as f:
            f.write(got)
        shutil.rmtree(a["dest"], ignore_errors=True)
        os.rename(tmp, a["dest"])
        return json.dumps({"version": got, "modules": n})
    except Exception as e:
        shutil.rmtree(tmp, ignore_errors=True)
        return json.dumps({"error": f"{type(e).__name__}: {e}"})
