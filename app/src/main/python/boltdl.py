"""The app's Python side: yt-dlp, loaded once per process, asked for one link at a time.
yt-dlp itself is never changed; only its public options and classes are used."""
import importlib, json, time
from urllib.parse import urlparse

t0 = time.perf_counter()
import yt_dlp
from yt_dlp.extractor.common import InfoExtractor
from yt_dlp.utils import sanitize_filename

# Sites we know: their extractors only, skipping yt-dlp's search through all 1,754
# (~1.2 s on the phone) and registering all of them (~0.3 s).
SITES = {"tiktok.com": "tiktok", "twitter.com": "twitter", "x.com": "twitter"}
PARAMS = {
    "quiet": True, "no_warnings": True, "noprogress": True,
    # One file we can fetch over plain HTTP(S): no merging, no HLS. X lists its MP4s
    # with unknown codecs, so codecs can't be required, only "not audio-only".
    "format": "best[protocol^=http][vcodec!=none]/best[protocol^=http]",
}
_ies = {}


def init(files_dir):
    PARAMS["cachedir"] = files_dir + "/cache"
    for mod in set(SITES.values()):
        _site_ies(mod)
    return json.dumps({"import_ms": round((time.perf_counter() - t0) * 1000), "yt_dlp": yt_dlp.version.__version__})


def _site_ies(mod):
    if mod not in _ies:
        m = importlib.import_module("yt_dlp.extractor." + mod)
        _ies[mod] = [c for c in vars(m).values()
                     if isinstance(c, type) and issubclass(c, InfoExtractor) and c.__module__ == m.__name__
                     and c.__dict__.get("_VALID_URL") and c.__name__.endswith("IE")]
    return _ies[mod]


def _site(url):
    host = (urlparse(url).hostname or "").lower()
    for domain, mod in SITES.items():
        if host == domain or host.endswith("." + domain):
            return mod
    return None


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
        mod, info = _site(url), None
        if mod:
            y = _timed(yt_dlp.YoutubeDL(PARAMS, auto_init=False), reqs)
            for ie in _site_ies(mod):
                y.add_info_extractor(ie())
            try:
                info = y.extract_info(url, download=False)
            except yt_dlp.utils.DownloadError as e:
                # The site's extractor handed the link to another site's (a card, an embed).
                if "suitable" not in str(e):
                    raise
                mod = None
        if info is None:
            y = _timed(yt_dlp.YoutubeDL(PARAMS), reqs)
            info = y.extract_info(url, download=False)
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
