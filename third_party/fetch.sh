#!/bin/sh
# Downloads what the app embeds into third_party/src (not in git):
#   CPython's official Android build, and a yt-dlp release (the app updates its own copy later).
# The host's python3 compiles the bytecode (tools/pack.py), so it must be the same Python version.
set -e
PY=3.14.9
YTDLP=2026.10.26
cd "$(dirname "$0")" && mkdir -p src && cd src
[ -d python ] || {
    curl -fsSLo py.tar.gz "https://www.python.org/ftp/python/$PY/python-$PY-aarch64-linux-android.tar.gz"
    mkdir python && tar xzf py.tar.gz -C python && rm py.tar.gz
}
[ -f yt-dlp-$YTDLP.zip ] || curl -fsSLo yt-dlp-$YTDLP.zip "https://github.com/yt-dlp/yt-dlp/releases/download/$YTDLP/yt-dlp"
echo "python $PY, yt-dlp $YTDLP in $(pwd)"
