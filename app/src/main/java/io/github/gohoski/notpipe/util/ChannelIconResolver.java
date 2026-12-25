package io.github.gohoski.notpipe.util;

import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.gohoski.notpipe.Utils;
import io.github.gohoski.notpipe.api.Manager;
import io.github.gohoski.notpipe.api.Metadata;

/**
 * Created by Gleb on 05.06.2026.
 * Shared resolver for channel icons that need to be fetched by channel ID
 * when a video item is missing a channel thumbnail URL.
 * The state is kept statically so that results are reused across activities.
 */
public class ChannelIconResolver {
    public static final String FAILED = "FAILED";

    private static final int MAX_ATTEMPTS = 2;

    private static final Object cacheLock = new Object();
    private static final Hashtable<String, String> resolvedChannelIcons = new Hashtable<String, String>();
    private static final Hashtable<String, Boolean> fetchingChannelIcons = new Hashtable<String, Boolean>();
    private static final Hashtable<String, Boolean> failedIconUrls = new Hashtable<String, Boolean>();
    private static final Hashtable<String, List<OnIconResolvedListener>> pendingListeners =
            new Hashtable<String, List<OnIconResolvedListener>>();
    private static final ExecutorService channelIconExecutor = Executors.newFixedThreadPool(4);

    public interface OnIconResolvedListener {
        /**
         * Callback invoked on the main thread when a background icon fetch finishes.
         *
         * @param channelId the channel ID that was resolved
         * @param url the resolved icon URL, or null if resolution failed
         */
        void onIconResolved(String channelId, String url);
    }

    /**
     * Returns the previously resolved icon URL for a channel, or null if not yet resolved.
     * Returns the {@link #FAILED} constant if resolution previously failed.
     */
    public static String getResolved(String channelId) {
        if (channelId == null) return null;
        synchronized (cacheLock) {
            String resolved = resolvedChannelIcons.get(channelId);
            if (resolved == null || FAILED.equals(resolved)) {
                return resolved;
            }
            if (!Utils.isValidIconUrl(resolved)) {
                resolvedChannelIcons.remove(channelId);
                return null;
            }
            return resolved;
        }
    }

    /**
     * Pre-populates the cache with a known icon URL so that future
     * {@link #getResolved} calls can return it without a network fetch.
     * Invalid URLs are ignored.
     */
    public static void setResolved(String channelId, String url) {
        if (channelId == null || !Utils.isValidIconUrl(url)) return;
        synchronized (cacheLock) {
            resolvedChannelIcons.put(channelId, url);
        }
    }

    /**
     * Loads a channel icon into the given view, preferring an icon URL that was
     * previously resolved for the channel. When no usable URL is available or
     * loading fails, a background fallback fetch by channel ID is requested via
     * {@link #requestFallback} and {@code resolveListener} is notified on completion.
     *
     * @param view the target image view
     * @param channelId the channel ID used for fallback resolution, may be null
     * @param thumbnailUrl the directly known icon URL, may be null
     * @param resolveListener optional listener notified when a fallback fetch completes
     */
    public static void loadInto(final ImageView view, final String channelId, final String thumbnailUrl, final OnIconResolvedListener resolveListener) {
        final boolean hasDirectUrl = Utils.isValidIconUrl(thumbnailUrl);
        final String cachedResolved = (channelId != null && channelId.length() > 0) ? getResolved(channelId) : null;

        if (hasDirectUrl) {
            ImageLoader.loadAvatar(thumbnailUrl, view, new ImageLoader.ImageLoaderCallback() {
                @Override
                public void onFail() {
                    if (channelId == null || channelId.length() == 0) return;
                    boolean alreadyFailed;
                    synchronized (cacheLock) {
                        failedIconUrls.put(thumbnailUrl, Boolean.TRUE);
                        alreadyFailed = FAILED.equals(resolvedChannelIcons.get(channelId));
                        if (alreadyFailed) return;
                    }
                    String currentResolved = getResolved(channelId);
                    if (currentResolved != null && !FAILED.equals(currentResolved) && !currentResolved.equals(thumbnailUrl)) {
                        loadCachedResolved(view, channelId, currentResolved, resolveListener);
                    } else {
                        if (thumbnailUrl.equals(currentResolved)) {
                            synchronized (cacheLock) {
                                resolvedChannelIcons.remove(channelId);
                            }
                        }
                        requestFallback(channelId, resolveListener);
                    }
                }
            });
        } else if (cachedResolved != null) {
            if (FAILED.equals(cachedResolved)) return;
            if (Utils.isValidIconUrl(cachedResolved)) {
                loadCachedResolved(view, channelId, cachedResolved, resolveListener);
            } else {
                synchronized (cacheLock) {
                    resolvedChannelIcons.remove(channelId);
                }
                requestFallback(channelId, resolveListener);
            }
        } else {
            requestFallback(channelId, resolveListener);
        }
    }

    private static void loadCachedResolved(final ImageView view, final String channelId, final String resolvedUrl, final OnIconResolvedListener resolveListener) {
        if (!Utils.isValidIconUrl(resolvedUrl)) {
            if (channelId != null) {
                synchronized (cacheLock) {
                    if (resolvedUrl.equals(resolvedChannelIcons.get(channelId))) {
                        resolvedChannelIcons.remove(channelId);
                    }
                }
                requestFallback(channelId, resolveListener);
            }
            return;
        }
        ImageLoader.loadAvatar(resolvedUrl, view, new ImageLoader.ImageLoaderCallback() {
            @Override
            public void onFail() {
                if (channelId == null) return;
                synchronized (cacheLock) {
                    failedIconUrls.put(resolvedUrl, Boolean.TRUE);
                    if (resolvedUrl.equals(resolvedChannelIcons.get(channelId))) {
                        // The fetched URL is unusable. Stop instead of looping through
                        // another fallback cycle that may return the same broken URL.
                        resolvedChannelIcons.put(channelId, FAILED);
                    }
                }
            }
        });
    }

    /**
     * Requests a background fetch of the channel icon.
     * Up to {@value #MAX_ATTEMPTS} attempts are made, each on a different API instance
     * when one is available, so that a single slow or dead instance does not leave
     * the icon unresolved.
     * If the icon is already resolved, this is a no-op and the listener is not invoked.
     * If a fetch is already in progress, the listener is attached to it and notified
     * together with the other waiters when the fetch completes.
     * The listener is invoked on the main thread when the fetch completes.
     *
     * @param channelId the channel ID to resolve
     * @param listener  optional listener to be notified when the fetch completes
     */
    public static void requestFallback(final String channelId, final OnIconResolvedListener listener) {
        if (channelId == null || channelId.length() == 0) {
            return;
        }
        synchronized (cacheLock) {
            if (resolvedChannelIcons.containsKey(channelId)) {
                return;
            }
            List<OnIconResolvedListener> listeners = pendingListeners.get(channelId);
            if (fetchingChannelIcons.containsKey(channelId)) {
                if (listener != null) {
                    if (listeners == null) {
                        listeners = new ArrayList<OnIconResolvedListener>();
                        pendingListeners.put(channelId, listeners);
                    }
                    listeners.add(listener);
                }
                return;
            }
            fetchingChannelIcons.put(channelId, Boolean.TRUE);
            if (listener != null) {
                listeners = new ArrayList<OnIconResolvedListener>();
                listeners.add(listener);
                pendingListeners.put(channelId, listeners);
            }
        }
        channelIconExecutor.execute(new Runnable() {
            @Override
            public void run() {
                String fetchedUrl = null;
                Metadata lastApi = null;
                for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                    Metadata fallbackApi = null;
                    try {
                        fallbackApi = Manager.getInstance().getRandomMetadata(lastApi);
                        if (fallbackApi == null || fallbackApi == lastApi) {
                            break;
                        }
                        lastApi = fallbackApi;
                        String candidate = fallbackApi.getChannelIcon(channelId);
                        if (candidate != null && Utils.isValidIconUrl(candidate) && !isFailedIconUrl(candidate)) {
                            fetchedUrl = candidate;
                            break;
                        }
                        Manager.getInstance().reportInstanceFailure(fallbackApi,
                                new IOException("Invalid channel icon URL"));
                    } catch (Exception e) {
                        e.printStackTrace();
                        if (lastApi != null) {
                            Manager.getInstance().reportInstanceFailure(lastApi, e);
                        }
                    }
                }
                final String resultUrl = fetchedUrl;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        List<OnIconResolvedListener> listeners;
                        synchronized (cacheLock) {
                            fetchingChannelIcons.remove(channelId);
                            if (resultUrl != null && Utils.isValidIconUrl(resultUrl)) {
                                resolvedChannelIcons.put(channelId, resultUrl);
                            } else {
                                resolvedChannelIcons.put(channelId, FAILED);
                            }
                            listeners = pendingListeners.remove(channelId);
                        }
                        if (listeners != null) {
                            for (int i = 0; i < listeners.size(); i++) {
                                OnIconResolvedListener l = listeners.get(i);
                                if (l != null) {
                                    l.onIconResolved(channelId,
                                            resultUrl != null && Utils.isValidIconUrl(resultUrl) ? resultUrl : null);
                                }
                            }
                        }
                    }
                });
            }
        });
    }

    private static boolean isFailedIconUrl(String url) {
        synchronized (cacheLock) {
            return failedIconUrls.containsKey(url);
        }
    }
}
