package io.github.gohoski.notpipe.api;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

import javax.net.ssl.SSLException;

import io.github.gohoski.notpipe.NotPipe;
import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.Utils;
import io.github.gohoski.notpipe.config.Config;
import io.github.gohoski.notpipe.config.ConfigManager;
import io.github.gohoski.notpipe.http.HttpClient;
import io.github.gohoski.notpipe.http.HttpException;
import io.github.gohoski.notpipe.http.VideoTooLongException;

/**
 * Manager class for handling multiple API instances with fallback capability.
 */
public class Manager {
    private static final long BLOCKED_COOLDOWN_MS = 15L * 60L * 1000L;
    private static final long SERVER_ERROR_COOLDOWN_MS = 2L * 60L * 1000L;
    private static final long FAILURE_COOLDOWN_MS = 60L * 1000L;

    private static Manager instance;
    private final Object lock = new Object();
    private final Random random;
    private ConfigManager configManager;

    private final List<Metadata> metadataInstances;
    private final List<VideoStream> videoInstances; //360p only
    private final List<VideoStream> hqInstances; //high-quality instances (480p+)
    private final List<VideoStream> allVideoInstances; // Every configured instance, including dead ones, for manual selection
    private final List<Conversion> conversionInstances; // Tracks instances capable of conversion
    private final List<ChannelApi> channelApiInstances; // Tracks instances capable of ChannelApi

    private final Hashtable<String, Long> failureCooldowns = new Hashtable<String, Long>();
    private final Hashtable<String, Boolean> notifiedDeadHosts = new Hashtable<String, Boolean>();

    /**
     * Exposed on stateful fallback proxies so the active backing instance can be
     * read without relying on Proxy.getInvocationHandler(), which returns null
     * on Android 1.0.
     */
    public interface StatefulProxy {
        Object getCurrentInstance();
    }

    private Manager() {
        random = new Random();
        metadataInstances = new ArrayList<Metadata>();
        videoInstances = new ArrayList<VideoStream>();
        hqInstances = new ArrayList<VideoStream>();
        allVideoInstances = new ArrayList<VideoStream>();
        conversionInstances = new ArrayList<Conversion>();
        channelApiInstances = new ArrayList<ChannelApi>();
    }

    public static void init() {
        synchronized (Manager.class) {
            if (instance == null) {
                instance = new Manager();
                instance.initializeInstances();
            }
        }
    }

    public static Manager getInstance() {
        if (instance == null) {
            throw new IllegalStateException("Manager.init() must be called first!");
        }
        return instance;
    }

    private void initializeInstances() {
        List<Metadata> newMetadata = new ArrayList<Metadata>();
        List<VideoStream> newVideo = new ArrayList<VideoStream>();
        List<VideoStream> newHq = new ArrayList<VideoStream>();
        List<Conversion> newConversion = new ArrayList<Conversion>();
        List<ChannelApi> newChannelApi = new ArrayList<ChannelApi>();

        HashSet<String> metadataHosts = new HashSet<String>();
        HashSet<String> videoHosts = new HashSet<String>();
        HashSet<String> hqHosts = new HashSet<String>();
        HashSet<String> conversionHosts = new HashSet<String>();
        HashSet<String> channelHosts = new HashSet<String>();

        if (configManager == null) {
            configManager = ConfigManager.getInstance();
        }

        Config config = configManager.getConfig();

        List<String> invInstances = config.getInvidiousInstances();
        if (invInstances != null) {
            for (int i = 0; i < invInstances.size(); i++) {
                String url = Utils.normalizeUrl(invInstances.get(i));
                if (!Utils.isValidHttpUrl(url)) continue;
                Invidious inv = new Invidious(url);
                addUnique(newMetadata, metadataHosts, inv);
                addUnique(newVideo, videoHosts, inv);
            }
        }

        List<String> yt2009List = config.getYt2009Instances();
        if (yt2009List != null) {
            for (int i = 0; i < yt2009List.size(); i++) {
                String url = Utils.normalizeUrl(yt2009List.get(i));
                if (!Utils.isValidHttpUrl(url)) continue;
                Yt2009 yt2009 = new Yt2009(url);
                addUnique(newVideo, videoHosts, yt2009);
                addUnique(newHq, hqHosts, yt2009);
                addUnique(newConversion, conversionHosts, yt2009);
                addUnique(newChannelApi, channelHosts, yt2009);
            }
        }

        List<String> pipedList = config.getPipedInstances();
        if (pipedList != null) {
            for (int i = 0; i < pipedList.size(); i++) {
                String raw = pipedList.get(i);
                if (raw == null) continue;
                String[] parts = raw.split(",", 2);
                String baseUrl = Utils.normalizeUrl(parts[0]);
                String proxyUrl = parts.length > 1 ? Utils.normalizeUrl(parts[1]) : baseUrl;
                if (!Utils.isValidHttpUrl(baseUrl) || !Utils.isValidHttpUrl(proxyUrl)) continue;
                Piped piped = new Piped(baseUrl, proxyUrl);
                addUnique(newMetadata, metadataHosts, piped);
                addUnique(newVideo, videoHosts, piped);
            }
        }

        List<String> typeTypeList = config.getTypeTypeInstances();
        if (typeTypeList != null) {
            for (int i = 0; i < typeTypeList.size(); i++) {
                String url = Utils.normalizeUrl(typeTypeList.get(i));
                if (!Utils.isValidHttpUrl(url)) continue;
                TypeType typeType = new TypeType(url);
                addUnique(newMetadata, metadataHosts, typeType);
                addUnique(newVideo, videoHosts, typeType);
                addUnique(newHq, hqHosts, typeType);
                addUnique(newChannelApi, channelHosts, typeType);
            }
        }

        List<String> ytApiInstances = config.getYtApiLegacyInstances();
        if (ytApiInstances != null) {
            for (int i = 0; i < ytApiInstances.size(); i++) {
                String url = Utils.normalizeUrl(ytApiInstances.get(i));
                if (!Utils.isValidHttpUrl(url)) continue;
                YtApiLegacy ytApi = new YtApiLegacy(url);
                addUnique(newMetadata, metadataHosts, ytApi);
                addUnique(newVideo, videoHosts, ytApi);
                addUnique(newHq, hqHosts, ytApi);
                addUnique(newConversion, conversionHosts, ytApi);
            }
        }

        synchronized (lock) {
            metadataInstances.clear();
            videoInstances.clear();
            hqInstances.clear();
            allVideoInstances.clear();
            conversionInstances.clear();
            channelApiInstances.clear();

            metadataInstances.addAll(newMetadata);
            videoInstances.addAll(newVideo);
            hqInstances.addAll(newHq);
            allVideoInstances.addAll(newVideo);
            conversionInstances.addAll(newConversion);
            channelApiInstances.addAll(newChannelApi);

            failureCooldowns.clear();
            notifiedDeadHosts.clear();
        }
    }

    private static <T> void addUnique(List<T> list, HashSet<String> hosts, T instance) {
        String host = getInstanceHost(instance);
        if (host == null || host.length() == 0) return;
        if (hosts.add(host)) {
            list.add(instance);
        }
    }

    public Metadata getMetadata() {
        synchronized (lock) {
            if (metadataInstances.isEmpty()) throw new IllegalStateException("No Metadata instances");
            return createStatefulFallbackProxy(Metadata.class, metadataInstances);
        }
    }

    /**
     * Retrieves a single raw Metadata instance without a dynamic fallback proxy wrapper.
     * Useful for optional fallback operations (like channel icons).
     */
    public Metadata getRandomMetadata() {
        return getRandomMetadata(null);
    }

    /**
     * Retrieves a random Metadata instance, preferring one other than {@code exclude}
     * and avoiding instances currently in a failure cooldown.
     * The given instance is used only when no healthier alternative is available.
     *
     * @param exclude the instance to avoid, may be null
     * @return a random Metadata instance, or null if none are configured
     */
    public Metadata getRandomMetadata(Metadata exclude) {
        List<Metadata> pool;
        synchronized (lock) {
            if (metadataInstances.isEmpty()) {
                return null;
            }
            pool = new ArrayList<Metadata>(metadataInstances);
        }
        if (exclude != null && pool.size() > 1) {
            pool.remove(exclude);
        }
        List<Metadata> healthy = new ArrayList<Metadata>();
        for (int i = 0; i < pool.size(); i++) {
            Metadata candidate = pool.get(i);
            if (!isCoolingDown(candidate)) {
                healthy.add(candidate);
            }
        }
        List<Metadata> choices = healthy.isEmpty() ? pool : healthy;
        if (choices.isEmpty()) return null;
        synchronized (lock) {
            return choices.get(random.nextInt(choices.size()));
        }
    }

    /**
     * Retrieves a Metadata proxy prioritizing YtApiLegacy instances.
     * Returns null if no YtApiLegacy instances are configured.
     */
    public Metadata getPopularMetadata() {
        List<Metadata> ytApiList = new ArrayList<Metadata>();
        synchronized (lock) {
            if (metadataInstances.isEmpty()) {
                return null;
            }
            for (int i = 0; i < metadataInstances.size(); i++) {
                Metadata m = metadataInstances.get(i);
                if (m instanceof YtApiLegacy) {
                    ytApiList.add(m);
                }
            }
        }

        if (ytApiList.isEmpty()) {
            return null;
        }

        return createStatefulFallbackProxy(Metadata.class, ytApiList);
    }

    public VideoStream getVideoStream() {
        synchronized (lock) {
            if (videoInstances.isEmpty()) throw new IllegalStateException("No VideoStream instances");
            return createStatefulFallbackProxy(VideoStream.class, videoInstances);
        }
    }

    public ChannelApi getChannelApi() {
        synchronized (lock) {
            if (channelApiInstances.isEmpty()) throw new IllegalStateException("No ChannelApi instances");
            return createStatefulFallbackProxy(ChannelApi.class, channelApiInstances);
        }
    }

    public List<Conversion> getConversion() {
        synchronized (lock) {
            return new ArrayList<Conversion>(conversionInstances);
        }
    }

    /**
     * Removes a conversion instance from the conversion pool. Kept for callers
     * that need to explicitly disable a conversion source.
     */
    public void removeConversionInstance(Object instance) {
        if (instance == null) return;
        synchronized (lock) {
            Iterator<Conversion> iterator = conversionInstances.iterator();
            while (iterator.hasNext()) {
                if (iterator.next() == instance) {
                    iterator.remove();
                    break;
                }
            }
        }
    }

    /**
     * Notified each time a failover loop starts a fetch attempt against another instance.
     */
    public interface InstanceAttemptListener {
        void onInstanceAttempt(VideoStream instance);
    }

    public String getVideoUrl(String videoId, String quality, int timeout, VideoStream[] successfulInstance) throws IOException {
        return getVideoUrl(videoId, quality, timeout, successfulInstance, null);
    }

    public String getVideoUrl(String videoId, String quality, int timeout, VideoStream[] successfulInstance, InstanceAttemptListener attemptListener) throws IOException {
        List<VideoStream> targetList;
        synchronized (lock) {
            targetList = "360".equals(quality)
                    ? new ArrayList<VideoStream>(videoInstances)
                    : new ArrayList<VideoStream>(hqInstances);
        }
        if (targetList.isEmpty()) {
            reloadInstances();
            synchronized (lock) {
                targetList = "360".equals(quality)
                        ? new ArrayList<VideoStream>(videoInstances)
                        : new ArrayList<VideoStream>(hqInstances);
            }
            if (targetList.isEmpty()) {
                throw new IOException("No video instances available");
            }
        }

        targetList = orderCandidates(targetList);

        Throwable lastError = null;

        for (int i = 0; i < targetList.size(); i++) {
            VideoStream currentInstance = targetList.get(i);
            if (attemptListener != null) attemptListener.onInstanceAttempt(currentInstance);
            try {
                String url = currentInstance.getVideoUrl(videoId, quality, timeout);
                if (url == null || url.trim().length() == 0) {
                    throw new IOException(currentInstance.getName() + " returned an empty video URL");
                }
                if (successfulInstance != null && successfulInstance.length > 0) {
                    successfulInstance[0] = currentInstance;
                }
                return url;
            } catch (ContentUnavailableException e) {
                throw e;
            } catch (FileNotFoundException e) {
                throw e;
            } catch (VideoTooLongException e) {
                throw e;
            } catch (Exception e) {
                reportInstanceFailureInternal(currentInstance, e);
                lastError = e;
            }
        }

        boolean poolsEmpty;
        synchronized (lock) {
            poolsEmpty = "360".equals(quality) ? videoInstances.isEmpty() : hqInstances.isEmpty();
        }
        if (poolsEmpty) {
            reloadInstances();
            showConnectionErrorToast();
        }

        if (lastError != null) {
            if (lastError instanceof IOException) throw (IOException) lastError;
            throw (RuntimeException) lastError;
        }
        throw new IOException("All video instances failed");
    }

    public String getConvUrl(String videoId, String quality, Codec codec, VideoStream[] successfulInstance) throws IOException {
        return getConvUrl(videoId, quality, codec, successfulInstance, null);
    }

    public String getConvUrl(String videoId, String quality, Codec codec, VideoStream[] successfulInstance, InstanceAttemptListener attemptListener) throws IOException {
        if (!configManager.getConfig().isConvertVideos()) {
            return getVideoUrl(videoId, quality, HttpClient.CONVERSION_TIMEOUT, successfulInstance, attemptListener);
        }

        List<Conversion> targetConvList;
        synchronized (lock) {
            targetConvList = new ArrayList<Conversion>(conversionInstances);
        }
        if (targetConvList.isEmpty()) {
            reloadInstances();
            synchronized (lock) {
                targetConvList = new ArrayList<Conversion>(conversionInstances);
            }
            if (targetConvList.isEmpty()) {
                throw new IOException("No conversion instances available");
            }
        }

        targetConvList = orderCandidates(targetConvList);

        Throwable lastError = null;
        for (int i = 0; i < targetConvList.size(); i++) {
            Conversion currentInstance = targetConvList.get(i);
            if (attemptListener != null && currentInstance instanceof VideoStream) {
                attemptListener.onInstanceAttempt((VideoStream) currentInstance);
            }
            try {
                String url = currentInstance.getConvUrl(videoId, codec);
                if (url == null || url.trim().length() == 0) {
                    throw new IOException("Conversion instance returned an empty video URL");
                }
                if (successfulInstance != null && successfulInstance.length > 0 && currentInstance instanceof VideoStream) {
                    successfulInstance[0] = (VideoStream) currentInstance;
                }
                return url;
            } catch (ContentUnavailableException e) {
                throw e;
            } catch (VideoTooLongException e) {
                throw e;
            } catch (Exception e) {
                reportInstanceFailureInternal(currentInstance, e);
                lastError = e;
            }
        }

        if (lastError != null) {
            if (lastError instanceof IOException) throw (IOException) lastError;
            if (lastError instanceof RuntimeException) throw (RuntimeException) lastError;
        }
        throw new IOException("All conversion instances failed");
    }

    /**
     * Creates a dynamic proxy that retains one instance for the lifespan of the Activity.
     */
    @SuppressWarnings("unchecked")
    private <T> T createStatefulFallbackProxy(final Class<T> interfaceClass, final List<T> pool) {
        return (T) Proxy.newProxyInstance(
                interfaceClass.getClassLoader(),
                new Class<?>[]{ interfaceClass, StatefulProxy.class },
                new StatefulFallbackHandler<T>(interfaceClass, pool)
        );
    }

    /**
     * Invocation handler backing the stateful fallback proxies, retaining one instance per proxy.
     */
    private class StatefulFallbackHandler<T> implements InvocationHandler {
        private final Class<T> interfaceClass;
        private final List<T> pool;
        private volatile T currentInstance = null;

        StatefulFallbackHandler(Class<T> interfaceClass, List<T> pool) {
            this.interfaceClass = interfaceClass;
            this.pool = pool;
        }

        private List<T> snapshotPool() {
            synchronized (lock) {
                List<T> snapshot = new ArrayList<T>(pool);
                if (interfaceClass == Metadata.class) {
                    snapshot.retainAll(metadataInstances);
                } else if (interfaceClass == VideoStream.class) {
                    snapshot.retainAll(videoInstances);
                } else if (interfaceClass == ChannelApi.class) {
                    snapshot.retainAll(channelApiInstances);
                }
                return snapshot;
            }
        }

        private T chooseInstance(List<T> localPool) {
            if (localPool == null || localPool.isEmpty()) return null;
            List<T> healthy = new ArrayList<T>();
            for (int i = 0; i < localPool.size(); i++) {
                T candidate = localPool.get(i);
                if (!isCoolingDown(candidate)) {
                    healthy.add(candidate);
                }
            }
            List<T> choices = healthy.isEmpty() ? localPool : healthy;
            synchronized (lock) {
                return choices.get(random.nextInt(choices.size()));
            }
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == StatefulProxy.class) {
                return currentInstance;
            }

            synchronized (this) {
                List<T> localPool = snapshotPool();
                Throwable lastError = null;

                while (!localPool.isEmpty()) {
                    if (currentInstance == null || !localPool.contains(currentInstance)) {
                        currentInstance = chooseInstance(localPool);
                    }
                    if (currentInstance == null) break;

                    try {
                        return method.invoke(currentInstance, args);
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof ContentUnavailableException
                                || cause instanceof FileNotFoundException
                                || cause instanceof VideoTooLongException
                                || cause instanceof Error) {
                            throw cause;
                        }
                        lastError = cause != null ? cause : e;
                        localPool.remove(currentInstance);
                        reportInstanceFailureInternal(currentInstance, lastError);
                        currentInstance = null;
                    }
                }

                boolean poolEmpty;
                synchronized (lock) {
                    poolEmpty = pool.isEmpty();
                }
                if (poolEmpty) {
                    reloadInstances();
                    showConnectionErrorToast();
                }

                if (lastError != null) {
                    if (lastError instanceof RuntimeException) throw (RuntimeException) lastError;
                    throw lastError;
                }
                throw new IOException("No available instances left for " + interfaceClass.getSimpleName());
            }
        }
    }

    /**
     * Returns the raw instance currently retained by a stateful fallback proxy,
     * or null when the given object is not such a proxy or hasn't served a request yet.
     */
    public Object getCurrentInstance(Object proxy) {
        if (proxy instanceof StatefulProxy) {
            return ((StatefulProxy) proxy).getCurrentInstance();
        }
        return null;
    }

    /**
     * Resolves the VideoStream capability of the instance currently backing the given
     * Metadata fallback proxy, or null when it cannot serve video streams.
     */
    public VideoStream resolveVideoStream(Metadata metadata) {
        Object current = getCurrentInstance(metadata);
        return current instanceof VideoStream ? (VideoStream) current : null;
    }

    /**
     * Reports a failure for an instance without forcing it into retries in the
     * caller. Dead network instances are removed; blocking/malformed/transient
     * failures receive a temporary cooldown so healthier instances are preferred.
     */
    public void reportInstanceFailure(Object instance, Throwable error) {
        reportInstanceFailureInternal(instance, error);
    }

    private void reportInstanceFailureInternal(Object instance, Throwable error) {
        if (instance == null || error == null) return;
        if (error instanceof ContentUnavailableException
                || error instanceof FileNotFoundException
                || error instanceof VideoTooLongException) {
            return;
        }
        if (isDeadInstanceError(error)) {
            removeDeadInstance(instance);
            return;
        }
        Context context = NotPipe.getAppContext();
        if (context != null && !Utils.hasConnection(context)) {
            return;
        }

        String host = getInstanceHost(instance);
        if (host == null || host.length() == 0) return;

        long cooldown;
        if (isBlockedError(error)) {
            cooldown = BLOCKED_COOLDOWN_MS;
        } else if (error instanceof HttpException) {
            int status = ((HttpException) error).getStatusCode();
            if (status >= 500) {
                cooldown = SERVER_ERROR_COOLDOWN_MS;
            } else {
                cooldown = FAILURE_COOLDOWN_MS;
            }
        } else {
            cooldown = FAILURE_COOLDOWN_MS;
        }

        synchronized (lock) {
            failureCooldowns.put(host, Long.valueOf(System.currentTimeMillis() + cooldown));
        }
    }

    /**
     * Removes a dead instance from the automatic fallback pools. It stays in
     * allVideoInstances so it can still be selected manually in the UI.
     */
    public void removeDeadInstance(Object instance) {
        if (instance == null) return;
        final String host = getInstanceHost(instance);
        if (host == null || host.length() == 0) return;
        boolean removed;
        synchronized (lock) {
            removed = removeByHost(metadataInstances, host);
            removed |= removeByHost(videoInstances, host);
            removed |= removeByHost(hqInstances, host);
            removed |= removeByHost(conversionInstances, host);
            removed |= removeByHost(channelApiInstances, host);
        }
        if (removed) {
            boolean notify;
            synchronized (lock) {
                notify = !notifiedDeadHosts.containsKey(host);
                if (notify) {
                    notifiedDeadHosts.put(host, Boolean.TRUE);
                }
            }
            if (notify) {
                notifyDeadInstance(host);
            }
        }
    }

    private static <T> boolean removeByHost(List<T> list, String host) {
        boolean removed = false;
        Iterator<T> iterator = list.iterator();
        while (iterator.hasNext()) {
            T item = iterator.next();
            String itemHost = getInstanceHost(item);
            if (host.equals(itemHost)) {
                iterator.remove();
                removed = true;
            }
        }
        return removed;
    }

    private static String getInstanceHost(Object instance) {
        if (instance == null) return null;
        if (instance instanceof StatefulProxy) {
            Object current = ((StatefulProxy) instance).getCurrentInstance();
            if (current == null) {
                return null;
            }
            instance = current;
        }
        try {
            Object result = instance.getClass().getMethod("getHost").invoke(instance);
            return result instanceof String ? (String) result : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean isCoolingDown(Object instance) {
        String host = getInstanceHost(instance);
        if (host == null || host.length() == 0) return false;
        synchronized (lock) {
            Long until = failureCooldowns.get(host);
            if (until == null) return false;
            if (until.longValue() <= System.currentTimeMillis()) {
                failureCooldowns.remove(host);
                return false;
            }
            return true;
        }
    }

    private <T> List<T> orderCandidates(List<T> input) {
        List<T> healthy = new ArrayList<T>();
        List<T> cooling = new ArrayList<T>();
        for (int i = 0; i < input.size(); i++) {
            T candidate = input.get(i);
            if (isCoolingDown(candidate)) {
                cooling.add(candidate);
            } else {
                healthy.add(candidate);
            }
        }
        synchronized (lock) {
            Collections.shuffle(healthy, random);
            Collections.shuffle(cooling, random);
        }
        healthy.addAll(cooling);
        return healthy;
    }

    private void notifyDeadInstance(final String name) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    Context context = NotPipe.getAppContext();
                    if (context != null) {
                        Toast.makeText(context,
                                context.getString(R.string.dead_instance, name),
                                Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });
    }

    private void showConnectionErrorToast() {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    Context context = NotPipe.getAppContext();
                    if (context != null) {
                        Toast.makeText(context,
                                "check your internet connection",
                                Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    private boolean isDeadInstanceError(Throwable t) {
        if (t == null) return false;
        if (t instanceof ContentUnavailableException) {
            return false;
        }

        Context context = NotPipe.getAppContext();
        if (context != null && !Utils.hasConnection(context)) {
            return false;
        }

        return t instanceof SocketTimeoutException
                || t instanceof ConnectException
                || t instanceof UnknownHostException
                || t instanceof NoRouteToHostException
                || t instanceof SSLException;
    }

    private boolean isBlockedError(Throwable t) {
        if (t == null) return false;
        if (t instanceof ContentUnavailableException
                || t instanceof FileNotFoundException
                || t instanceof VideoTooLongException) {
            return false;
        }
        if (t instanceof HttpException) {
            HttpException httpError = (HttpException) t;
            int status = httpError.getStatusCode();
            if (status == 403 || status == 429) return true;
            if (Utils.isYouTubeBlockingError(httpError.getResponseBody())) return true;
        }
        return Utils.isYouTubeBlockingError(t.getMessage());
    }

    public void reloadInstances() {
        initializeInstances();
    }

    public List<VideoStream> getVideoInstances() {
        synchronized (lock) {
            return new ArrayList<VideoStream>(videoInstances);
        }
    }

    public List<VideoStream> getHqInstances() {
        synchronized (lock) {
            return new ArrayList<VideoStream>(hqInstances);
        }
    }

    public static class InstanceInfo {
        public VideoStream instance;
        public String host;
        public String name;
        public boolean supportsAllQualities;
    }

    public List<InstanceInfo> videoInstancesInfo() {
        List<InstanceInfo> result = new ArrayList<InstanceInfo>();
        List<VideoStream> allKnown;
        List<String> processed = new ArrayList<String>();
        synchronized (lock) {
            allKnown = new ArrayList<VideoStream>(allVideoInstances);
        }

        for (int i = 0; i < allKnown.size(); i++) {
            VideoStream instance = allKnown.get(i);
            InstanceInfo info = new InstanceInfo();
            info.instance = instance;
            info.host = instance.getHost();
            info.name = instance.getName();
            info.supportsAllQualities = !(instance instanceof Invidious) && !(instance instanceof Piped);
            if (!processed.contains(info.host)) {
                result.add(info);
                processed.add(info.host);
            }
        }

        return result;
    }
}