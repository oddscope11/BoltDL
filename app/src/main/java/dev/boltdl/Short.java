package dev.boltdl;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Pattern;

// Short links (TikTok's share links) resolved here, while Python is still starting, instead of
// by yt-dlp after it. Same request as yt-dlp's TikTokVMIE (HEAD, a link-preview User-Agent),
// but redirects read, not followed: following one costs a request to the video page itself.
// Any failure: the link goes to yt-dlp unchanged.
final class Short {
    private static final Pattern SHORT = Pattern.compile("https?://(?:(?:vm|vt)\\.tiktok\\.com|(?:www\\.)?tiktok\\.com/t)/\\w+.*");

    static String resolve(String url) {
        if (!SHORT.matcher(url).matches()) return url;
        long t = Mark.now();
        try {
            String to = url;
            for (int hop = 0; hop < 5 && SHORT.matcher(to).matches(); hop++) {
                HttpURLConnection c = (HttpURLConnection) new URL(to).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("HEAD");
                c.setRequestProperty("User-Agent", "facebookexternalhit/1.1");
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                int code = c.getResponseCode();
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (code / 100 != 3 || loc == null) break;
                to = new URL(new URL(to), loc).toString();
            }
            Mark.log("short link resolved", t);
            return SHORT.matcher(to).matches() ? url : to;  // didn't redirect: let yt-dlp try
        } catch (Exception e) {
            Mark.log("short link not resolved: " + e, t);
            return url;
        }
    }
}
