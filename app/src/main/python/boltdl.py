"""The app's Python side: yt-dlp, loaded once per process, asked for one link at a time.
yt-dlp itself is never changed; only its public options and classes are used."""
import importlib, json, os, time
from urllib.parse import urlparse

t0 = time.perf_counter()
import yt_dlp
from yt_dlp.extractor.common import InfoExtractor
from yt_dlp.utils import sanitize_filename

# Built-in fast-path sites: their extractors only, skipping yt-dlp's search through all ~1,750
# (~1.2 s on the phone) and registering all of them (~0.3 s). Other sites are learned on first use.
DEFAULT_SITES = {"tiktok.com": "tiktok", "twitter.com": "twitter", "x.com": "twitter"}
PRELOAD_MAX = 3
PARAMS = {
    "quiet": True, "no_warnings": True, "noprogress": True,
    # One file we can fetch over plain HTTP(S): no merging, no HLS. X lists its MP4s
    # with unknown codecs, so codecs can't be required, only "not audio-only".
    "format": "best[protocol^=http][vcodec!=none]/best[protocol^=http]",
}
_ies = {}
_sites = {}       # learned domain -> extractor module (persisted in sites.json)
_hits = {}        # extractor module -> usage count (to pick top modules to preload)
_state_path = ""


def _load_state():
    global _sites, _hits
    try:
        with open(_state_path) as f:
            d = json.load(f)
        if isinstance(d.get("sites"), dict):
            _sites = {str(k): str(v) for k, v in d["sites"].items()}
        if isinstance(d.get("hits"), dict):
            _hits = {str(k): int(v) for k, v in d["hits"].items()}
    except Exception:
        pass


def _save_state():
    if not _state_path:
        return
    try:
        tmp = _state_path + ".tmp"
        with open(tmp, "w") as f:
            json.dump({"sites": _sites, "hits": _hits}, f)
        os.replace(tmp, _state_path)
    except Exception:
        pass


def _domain(url):
    host = (urlparse(url).hostname or "").lower()
    for p in ("www.", "m."):
        if host.startswith(p) and host.count(".") >= 2:
            host = host[len(p):]
            break
    return host


def init(files_dir):
    global _state_path
    PARAMS["cachedir"] = files_dir + "/cache"
    _state_path = files_dir + "/sites.json"
    _load_state()
    # Preload only the top few most-used modules so startup stays fast as sites accumulate.
    top = sorted(_hits, key=_hits.get, reverse=True)[:PRELOAD_MAX] or list(dict.fromkeys(DEFAULT_SITES.values()))
    for mod in top:
        try:
            _site_ies(mod)
        except Exception:
            pass
    return json.dumps({"import_ms": round((time.perf_counter() - t0) * 1000), "yt_dlp": yt_dlp.version.__version__})


def _site_ies(mod):
    if mod not in _ies:
        m = importlib.import_module("yt_dlp.extractor." + mod)
        _ies[mod] = [c for c in vars(m).values()
                     if isinstance(c, type) and issubclass(c, InfoExtractor)
                     and (c.__module__ == m.__name__ or c.__module__.startswith(m.__name__ + "."))
                     and c.__dict__.get("_VALID_URL") and c.__name__.endswith("IE")]
    return _ies[mod]


def _site(url):
    host = (urlparse(url).hostname or "").lower()
    merged = {**DEFAULT_SITES, **_sites}
    best = None
    for domain, mod in merged.items():
        if host == domain or host.endswith("." + domain):
            if best is None or len(domain) > len(best[0]):
                best = (domain, mod)
    return best if best else (None, None)


def _learn(y, url, info):
    key = info.get("extractor_key")
    if not key or key == "Generic":
        return None
    ie = y.get_info_extractor(key)
    mod_name = type(ie).__module__ if ie else ""
    if not mod_name.startswith("yt_dlp.extractor.") or mod_name == "yt_dlp.extractor.generic":
        return None
    if not ie.suitable(url):
        return None
    mod = mod_name.removeprefix("yt_dlp.extractor.")
    dom = _domain(url)
    if dom and DEFAULT_SITES.get(dom) != mod:
        _sites[dom] = mod
    return mod


def _timed(y, reqs):  # each request yt-dlp makes, for the log: (start ms, took ms, host)
    orig = y.urlopen
    def urlopen(req):
        a = time.perf_counter()
        try:
            return orig(req)
        finally:
            u = req if isinstance(req, str) else getattr(req, "url", "")
            reqs.append([round((a - t0x[0]) * 1000), round((time.perf_counter() - a) * 1000), urlparse(u).hostname])
    y.urlopen = urlopen
    return y


t0x = [0.0]


def extract(url):
    t = t0x[0] = time.perf_counter()
    reqs, y = [], None
    try:
        dom, mod = _site(url)
        info, used_mod = None, None
        if mod:
            try:
                ies = _site_ies(mod)
                if not ies:
                    raise ImportError(mod)
                y = _timed(yt_dlp.YoutubeDL(PARAMS, auto_init=False), reqs)
                for ie in ies:
                    y.add_info_extractor(ie())
                info = y.extract_info(url, download=False)
                used_mod = mod
            except ImportError:
                if dom in _sites:
                    del _sites[dom]
                    _save_state()
                mod = None
            except yt_dlp.utils.DownloadError as e:
                # The site's extractor handed the link to another site's (a card, an embed).
                if "suitable" not in str(e):
                    raise
                mod = None
        if info is None:
            y = _timed(yt_dlp.YoutubeDL(PARAMS), reqs)
            info = y.extract_info(url, download=False)
            used_mod = _learn(y, url, info)
        if used_mod:
            _hits[used_mod] = _hits.get(used_mod, 0) + 1
            _save_state()
        items = []
        for e in (info.get("entries") or []) if info.get("_type") == "playlist" else [info]:
            if not e or not e.get("url"):
                continue
            headers = dict(e.get("http_headers") or {})
            cookie = y.cookiejar.get_cookie_header(e["url"])
            if cookie:
                headers["Cookie"] = cookie
            title = (e.get("title") or e.get("id") or "video")[:80]
            items.append({"url": e["url"], "headers": headers, "ext": e.get("ext") or "mp4",
                          "name": sanitize_filename(f"{title} [{e.get('id')}]"),
                          "size": e.get("filesize") or e.get("filesize_approx")})
        if not items:
            raise ValueError("no downloadable video in this link")
        out = {"items": items, "fast": bool(mod)}
    except Exception as e:
        out = {"error": str(e).removeprefix("ERROR: ")}
    out["ms"] = round((time.perf_counter() - t) * 1000)
    out["reqs"] = reqs
    # ASCII only: JNI's NewStringUTF can't take emoji (4-byte UTF-8) from titles.
    return json.dumps(out)
