package io.github.gohoski.notpipe.api;

import android.util.Log;

import java.io.IOException;

import io.github.gohoski.notpipe.http.HttpClient;
import io.github.gohoski.notpipe.http.HttpException;
import io.github.gohoski.notpipe.http.HttpRequest;

/**
 * Created by Gleb on 28.12.2026.
 * Resolves Invidious 360p stream URLs that may need the invidious-companion
 * /companion/videoplayback endpoint instead of the regular /videoplayback path.
 */
public final class InvidiousCompanion {
    private static final String TAG = "InvidiousProbe";
    private static final String VIDEOPLAYBACK = "/videoplayback";
    private static final String COMPANION_VIDEOPLAYBACK = "/companion/videoplayback";
    private static final int PROBE_TIMEOUT_MS = 8000;

    private InvidiousCompanion() {}

    /**
     * Returns whether the URL points directly at an Invidious /videoplayback
     * path (and not already at /companion/videoplayback).
     *
     * @param url the video URL to inspect
     * @return true when the URL has a direct /videoplayback path
     */
    private static boolean isDirectVideoplayback(String url) {
        if (url == null) return false;
        int pathStart = findPathStart(url);
        if (pathStart < 0) return false;
        if (!url.regionMatches(pathStart, VIDEOPLAYBACK, 0, VIDEOPLAYBACK.length())) return false;
        int end = pathStart + VIDEOPLAYBACK.length();
        if (url.length() == end) return true;
        char next = url.charAt(end);
        return next == '?' || next == '#' || next == '/';
    }

    /**
     * Rewrites a direct /videoplayback URL to the invidious-companion path.
     * URLs that are not direct /videoplayback URLs are returned unchanged.
     *
     * @param url the original video URL
     * @return the companion URL, or the original URL when it does not apply
     */
    private static String toCompanionUrl(String url) {
        if (!isDirectVideoplayback(url)) return url;
        int pathStart = findPathStart(url);
        return url.substring(0, pathStart)
                + COMPANION_VIDEOPLAYBACK
                + url.substring(pathStart + VIDEOPLAYBACK.length());
    }

    /**
     * Probes an Invidious video URL with a tiny Range request and returns the
     * companion URL when the direct endpoint does not answer with 2xx.
     *
     * @param url the URL returned by the Invidious API
     * @param context short label describing where the URL came from, used in logs
     * @return the URL that should be handed to the player or downloader
     */
    public static String resolvePlayableUrl(String url, String context) {
        if (url == null || url.length() == 0) return url;

        if (url.contains(COMPANION_VIDEOPLAYBACK)) {
            Log.d(TAG, context + ": already uses " + COMPANION_VIDEOPLAYBACK + ", skipping probe");
            return url;
        }
        if (!isDirectVideoplayback(url)) {
            Log.d(TAG, context + ": URL has no direct " + VIDEOPLAYBACK + " path, skipping probe");
            return url;
        }

        HttpRequest request;
        try {
            request = new HttpRequest(url);
        } catch (Exception e) {
            Log.d(TAG, context + ": could not parse URL for probe (" + e + "), keeping original URL");
            return url;
        }
        request.addHeader("Range", "bytes=0-0");

        String companionUrl = toCompanionUrl(url);
        Log.d(TAG, context + " probing videoplayback");
        try {
            int status = HttpClient.probeStatus(request, PROBE_TIMEOUT_MS);
            Log.d(TAG, context + " status =" + status + " We will use " + VIDEOPLAYBACK);
            return url;
        } catch (HttpException e) {
            int status = e.getStatusCode();
            Log.d(TAG, context + " status =" + status + " We will use " + COMPANION_VIDEOPLAYBACK);
            return companionUrl;
        } catch (IOException e) {
            Log.d(TAG, context + " WTF " + e.getClass().getSimpleName()
                    + (e.getMessage() != null ? ": " + e.getMessage() : "") + "), keeping original URL");
            return url;
        }
    }

    private static int findPathStart(String url) {
        int scheme = url.indexOf("://");
        return url.indexOf('/', scheme >= 0 ? scheme + 3 : 0);
    }
}
