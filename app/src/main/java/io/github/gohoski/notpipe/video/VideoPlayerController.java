package io.github.gohoski.notpipe.video;

import android.app.Activity;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import io.github.gohoski.notpipe.NotPipe;
import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.Utils;
import io.github.gohoski.notpipe.api.Codec;
import io.github.gohoski.notpipe.api.Conversion;
import io.github.gohoski.notpipe.api.InvidiousCompanion;
import io.github.gohoski.notpipe.api.Manager;
import io.github.gohoski.notpipe.api.Metadata;
import io.github.gohoski.notpipe.api.VideoStream;
import io.github.gohoski.notpipe.config.Config;
import io.github.gohoski.notpipe.config.ConfigManager;
import io.github.gohoski.notpipe.data.Video;
import io.github.gohoski.notpipe.http.HttpClient;
import io.github.gohoski.notpipe.ui.AspectRatioVideoView;
import io.github.gohoski.notpipe.util.LegacyTask;

/**
 * Created by Gleb on 25.12.2026.
 */

public class VideoPlayerController {
    public interface Listener {
        void onPlaybackStarted();
        void onVideoPaused(int positionMs);
        void onVideoCompleted(int positionMs);
        void onPlaybackHostChanged(String host);
    }

    private static final int MAX_STREAM_RETRIES = 3;
    private static final int POSITION_TRACK_INTERVAL = 5000;
    private static final long EXTERNAL_PLAYER_RESTORE_DELAY = 3000;
    private static final int LONG_HQ_TIMEOUT = 900000;

    private final Activity activity;
    private final VideoView videoView;
    private final ImageView thumbnail;
    private final ImageView play;
    private final VideoSession session;
    private final boolean isOpencore;
    private final Listener listener;

    private VideoStream videoStream;

    private int streamRetryCount = 0;
    private int videoPosition = 0;
    private boolean videoPlaying = false;
    private boolean videoPrepared = false;
    private String videoUrl = null;
    private boolean isUsingMetadataUrl = false;
    private boolean isVideoViewNeedsReload = true; // Tracks if VideoView lost its surface bounds
    private String resolvedQuality = null;
    private boolean isActivityStopped = false;
    private int videoBufferTimeout = 60000;

    private ResolveStreamTask resolveStreamTask;
    private DownloadVideoTask downloadVideoTask;

    private InvidiousProbeTask invidiousProbeTask;
    private String invidiousProbeUrl = null;
    private String resolvedMetadataUrl = null;
    private boolean pendingMetadataPlay = false;

    // Retry Handler and Runnable to manage automated recovery on I/O errors (1, -1004)
    private final Handler retryHandler = new Handler();
    private Runnable retryRunnable = null;

    // Restores the video box after handing playback to an external player,
    // since there is no internal onPrepared callback to bring it back
    private final Handler externalPlayerHandler = new Handler();
    private final Runnable externalPlayerRestoreRunnable = new Runnable() {
        @Override
        public void run() {
            restoreVideoUI();
        }
    };

    private final Handler positionTrackHandler = new Handler();
    private final Runnable positionTrackRunnable = new Runnable() {
        @Override
        public void run() {
            if (videoView != null && videoPrepared) {
                try {
                    int pos = videoView.getCurrentPosition();
                    if (pos > 0) {
                        videoPosition = pos;
                    }
                } catch (Exception ignored) {}
            }
            positionTrackHandler.postDelayed(this, POSITION_TRACK_INTERVAL);
        }
    };

    private final Handler videoTimeoutHandler = new Handler();
    private Runnable videoTimeoutRunnable = null;

    public VideoPlayerController(Activity activity, VideoView videoView, ImageView thumbnail,
                                 ImageView play, VideoSession session, boolean isOpencore, Listener listener) {
        this.activity = activity;
        this.videoView = videoView;
        this.thumbnail = thumbnail;
        this.play = play;
        this.session = session;
        this.isOpencore = isOpencore;
        this.listener = listener;
    }

    public void init() {
        if (videoView != null) videoView.setVisibility(View.GONE);
        applyOpenCoreLayoutFix();
    }

    public boolean isVideoPlaying() {
        return videoPlaying;
    }

    public VideoStream getVideoStream() {
        return videoStream;
    }

    public void prepareForVideo() {
        Config config = session.getConfig();
        String videoId = session.getVideoId();
        Video video = session.getVideo();
        Metadata api = session.getApi();

        resolvedQuality = determineQuality();
        final String quality = resolvedQuality;
        if (!VideoCache.hasValidStream(videoId, quality)) {
            if (isMetadataUrlPlayback(quality, video)) {
                isUsingMetadataUrl = true;
                listener.onPlaybackHostChanged(api.getHost());
                startInvidiousProbeIfNeeded(video);
            } else {
                isUsingMetadataUrl = false;
                if (videoStream == null) {
                    videoStream = selectVideoStream(quality);
                }
                if (videoStream != null) {
                    listener.onPlaybackHostChanged(videoStream.getHost());
                }
            }
        } else {
            videoStream = VideoCache.getVideoStreamInstance();
            isUsingMetadataUrl = (videoStream == null);
            if (videoStream != null) {
                listener.onPlaybackHostChanged(videoStream.getHost());
            } else {
                listener.onPlaybackHostChanged(api.getHost());
            }
        }
    }

    public void onStart() {
        isActivityStopped = false;
    }

    public void onResume() {
        Config config = session.getConfig();
        if (videoUrl != null && !config.isUseExternalPlayer()) {
            if (config.isStreamPlayback() || VideoStorage.isCachedVideoPath(activity, videoUrl)) {
                if (isVideoViewNeedsReload) {
                    showVideoLoadingUI();

                    updateProgressMessage(resolvedQuality);
                    applyOpenCoreLayoutFix();
                    videoView.setVisibility(View.VISIBLE);
                    attachVideoListeners();
                    loadVideoUri(videoUrl);
                    isVideoViewNeedsReload = false;
                }
            }
        }
    }

    public void onPause() {
        stopPositionTracking();
        if (videoView != null) {
            try {
                if (videoPrepared) {
                    int pos = videoView.getCurrentPosition();
                    if (pos > 0) {
                        videoPosition = pos;
                    }
                    if (videoView.isPlaying()) {
                        videoPlaying = true;
                        videoView.pause();
                    }
                }
            } catch (Exception ignored) {}
        }
        if (videoPrepared && videoPosition > 0) {
            listener.onVideoPaused(videoPosition);
        }
    }

    public void onStop() {
        isActivityStopped = true;
        cancelVideoTimeout(); // Cancel active buffer timeouts so they don't fire in the background

        if (videoView != null && videoUrl != null) {
            videoView.stopPlayback();
            videoView.setVisibility(View.GONE);
            isVideoViewNeedsReload = true;
            videoPrepared = false;
        }
    }

    public void onDestroy() {
        externalPlayerHandler.removeCallbacks(externalPlayerRestoreRunnable);
        if (retryRunnable != null) {
            retryHandler.removeCallbacks(retryRunnable);
        }
        cancelVideoTimeout();
        stopPositionTracking();

        if (resolveStreamTask != null) resolveStreamTask.cancel(true);
        if (downloadVideoTask != null) downloadVideoTask.cancel(true);
        if (invidiousProbeTask != null) invidiousProbeTask.cancel(true);
        pendingMetadataPlay = false;
    }

    public void saveState(Bundle outState) {
        // Save the exact position and actual playing state before destroying layout bounds
        if (videoView != null && videoPrepared) {
            try {
                int pos = videoView.getCurrentPosition();
                if (pos > 0) {
                    videoPosition = pos;
                }
                if (videoView.isPlaying()) {
                    videoPlaying = true;
                }
            } catch (Exception ignored) {}
        }

        outState.putInt("videoPosition", videoPosition);
        outState.putBoolean("videoPlaying", videoPlaying);
        outState.putBoolean("videoPrepared", videoPrepared);
        outState.putBoolean("isUsingMetadataUrl", isUsingMetadataUrl);
        if (session.getVideo() != null) {
            outState.putString("videoUrl", videoUrl);
        }
    }

    public void restoreState(Bundle savedInstanceState) {
        videoPosition = savedInstanceState.getInt("videoPosition");
        videoPlaying = savedInstanceState.getBoolean("videoPlaying");
        videoPrepared = savedInstanceState.getBoolean("videoPrepared");
        isUsingMetadataUrl = savedInstanceState.getBoolean("isUsingMetadataUrl", false);
        videoUrl = savedInstanceState.getString("videoUrl");
    }

    private void startPositionTracking() {
        positionTrackHandler.removeCallbacks(positionTrackRunnable);
        positionTrackHandler.postDelayed(positionTrackRunnable, POSITION_TRACK_INTERVAL);
    }

    private void stopPositionTracking() {
        positionTrackHandler.removeCallbacks(positionTrackRunnable);
    }

    /**
     * Dynamically determines the timeout to use for requesting the given quality.
     * High-quality streams for videos longer than an hour get a significantly
     * extended timeout when the user has explicitly allowed them.
     */
    static int getTimeoutForQuality(Video video, String quality, Config config) {
        if (video == null || "360".equals(quality)) {
            return 60000;
        } else if (video.length > 3600 && config != null && config.isAllowLongHqVideos()) {
            return LONG_HQ_TIMEOUT;
        } else {
            if (video.length < 1800) { // Shorter than 30 minutes
                return 180000;
            } else { // Up to 60 minutes
                return 360000;
            }
        }
    }

    private String determineQuality() {
        Config config = session.getConfig();
        String quality = config.getPreferredQuality();
        if (quality == null) quality = "360";

        Video video = session.getVideo();
        if (video == null) {
            videoBufferTimeout = 60000;
            return quality;
        }

        if (!"360".equals(quality)) {
            if (video.length > 3600 && !config.isAllowLongHqVideos()) {
                quality = "360";
                Toast.makeText(activity, R.string.long_360, Toast.LENGTH_LONG).show();
            }
        }

        videoBufferTimeout = getTimeoutForQuality(video, quality, config);
        return quality;
    }

    /**
     * Updates and displays the progress/loading label right as playback is initiated.
     */
    private void updateProgressMessage(String quality) {
        TextView progressView = (TextView) activity.findViewById(R.id.video_progress);
        if (progressView != null) {
            if (quality == null) quality = "360";
            if (session.getConfig().isConvertVideos()) {
                progressView.setText(R.string.conv_long);
                progressView.setVisibility(View.VISIBLE);
            } else if (!"360".equals(quality)) {
                progressView.setText(activity.getString(R.string.hq_long, quality));
                progressView.setVisibility(View.VISIBLE);
            } else {
                progressView.setVisibility(View.GONE);
            }
        }
    }

    private void resetVideo() {
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        cancelVideoTimeout();
        stopPositionTracking();
        if (videoView != null) {
            videoView.stopPlayback();
            videoView.setVideoURI(null);
            videoView.setMediaController(null);
        }
        videoPlaying = false;
        videoPrepared = false;
        videoUrl = null;
    }

    private void restoreVideoUI() {
        LinearLayout loading = (LinearLayout) activity.findViewById(R.id.video_loading);
        if (loading != null) loading.setVisibility(View.GONE);
        if (play != null) play.setVisibility(View.VISIBLE);
        if (thumbnail != null) thumbnail.setVisibility(View.VISIBLE);
        TextView progressView = (TextView) activity.findViewById(R.id.video_progress);
        if (progressView != null) progressView.setVisibility(View.GONE);
    }

    private void showVideoLoadingUI() {
        externalPlayerHandler.removeCallbacks(externalPlayerRestoreRunnable);
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        View loading = activity.findViewById(R.id.video_loading);
        if (loading != null) loading.setVisibility(View.VISIBLE);
        if (play != null) play.setVisibility(View.GONE);
        if (thumbnail != null) thumbnail.setVisibility(View.INVISIBLE); // Keep it INVISIBLE to maintain bounding box size
    }

    private boolean isMetadataUrlPlayback(String quality, Video video) {
        return !session.getConfig().isConvertVideos()
                && "360".equals(quality)
                && video != null
                && video.videoUrl != null
                && video.videoUrl.length() > 0;
    }

    private boolean needsInvidiousProbe(Video video) {
        return video != null
                && video.videoUrl != null
                && video.videoUrl.length() > 0
                && "Invidious".equals(session.getApi().getName());
    }

    private void startInvidiousProbeIfNeeded(Video video) {
        if (!needsInvidiousProbe(video)) return;
        final String url = video.videoUrl;
        if (url.equals(invidiousProbeUrl) && (invidiousProbeTask != null || resolvedMetadataUrl != null)) {
            return;
        }
        if (invidiousProbeTask != null) {
            invidiousProbeTask.cancel(true);
        }
        invidiousProbeUrl = url;
        resolvedMetadataUrl = null;
        invidiousProbeTask = new InvidiousProbeTask(url);
        invidiousProbeTask.execute();
    }

    /**
     * Starts playback from the metadata-provided 360p URL, waiting for the
     * Invidious companion probe to finish when it is still running.
     *
     * @return true when playback was started, false when it was deferred
     */
    private boolean playMetadataUrl(Video video) {
        if (session.getConfig().isConvertVideos()) return false;
        if (video == null || video.videoUrl == null || video.videoUrl.length() == 0) return false;
        isUsingMetadataUrl = true;
        if (needsInvidiousProbe(video)) {
            if (invidiousProbeTask != null && video.videoUrl.equals(invidiousProbeUrl)) {
                pendingMetadataPlay = true;
                return false;
            }
            if (resolvedMetadataUrl == null || invidiousProbeUrl == null
                    || !video.videoUrl.equals(invidiousProbeUrl)) {
                startInvidiousProbeIfNeeded(video);
                pendingMetadataPlay = true;
                return false;
            }
            videoUrl = resolvedMetadataUrl;
        } else {
            videoUrl = video.videoUrl;
        }
        VideoCache.putStream(session.getVideoId(), videoUrl, "360", null);
        proceedPlay(videoUrl);
        return true;
    }

    private class InvidiousProbeTask extends LegacyTask<String, Void, String> {
        private final String originalUrl;

        InvidiousProbeTask(String originalUrl) {
            this.originalUrl = originalUrl;
        }

        @Override
        protected String doInBackground(String... params) {
            return InvidiousCompanion.resolvePlayableUrl(originalUrl, "metadata(" + session.getVideoId() + ")");
        }

        @Override
        protected void onPostExecute(String result) {
            if (isCancelled()) return;
            if (invidiousProbeTask != this) return;
            invidiousProbeTask = null;
            resolvedMetadataUrl = (result != null && result.length() > 0) ? result : originalUrl;
            if (pendingMetadataPlay) {
                pendingMetadataPlay = false;
                Video video = session.getVideo();
                if (video != null) {
                    playMetadataUrl(video);
                }
            }
        }

        @Override
        protected void onCancelled() {
            if (invidiousProbeTask == this) {
                invidiousProbeTask = null;
            }
        }

        @Override
        protected void onError(Throwable error) {
            super.onError(error);
            if (invidiousProbeTask != this) return;
            invidiousProbeTask = null;
            resolvedMetadataUrl = originalUrl;
            if (pendingMetadataPlay) {
                pendingMetadataPlay = false;
                Video video = session.getVideo();
                if (video != null) {
                    playMetadataUrl(video);
                }
            }
        }
    }

    private VideoStream selectVideoStream(String quality) {
        List<VideoStream> targetList = "360".equals(quality)
                ? Manager.getInstance().getVideoInstances()
                : Manager.getInstance().getHqInstances();

        if (session.getConfig().isConvertVideos()) {
            List<Conversion> conversions = Manager.getInstance().getConversion();
            List<VideoStream> convInstances = new ArrayList<VideoStream>();
            for (int i = 0; i < targetList.size(); i++) {
                VideoStream vs = targetList.get(i);
                if (vs instanceof Conversion && conversions.contains(vs)) {
                    convInstances.add(vs);
                }
            }
            targetList = convInstances;
        }

        // Reuse the Metadata instance as the stream source whenever possible,
        // since it already served this video and can avoid a redundant request
        VideoStream metadataStream = Manager.getInstance().resolveVideoStream(session.getApi());
        if (metadataStream != null && targetList.contains(metadataStream)) {
            return metadataStream;
        }

        if (!targetList.isEmpty()) {
            return targetList.get(new Random().nextInt(targetList.size()));
        }
        return null;
    }

    public void playVideo() {
        final Video video = session.getVideo();
        if (video == null) return;
        final String videoId = session.getVideoId();
        final Config config = session.getConfig();
        streamRetryCount = 0;
        showVideoLoadingUI();
        new Handler().post(new Runnable() {
            @Override
            public void run() {
                final String runQuality = resolvedQuality != null ? resolvedQuality : "360";
                updateProgressMessage(runQuality);
                pendingMetadataPlay = false;
                if (VideoCache.hasValidStream(videoId, runQuality)) {
                    videoUrl = VideoCache.getStreamUrl();
                    videoStream = VideoCache.getVideoStreamInstance();
                    proceedPlay(videoUrl);
                    return;
                }
                if (isMetadataUrlPlayback(runQuality, video)) {
                    playMetadataUrl(video);
                } else {
                    isUsingMetadataUrl = false;
                    if (videoStream == null) videoStream = selectVideoStream(runQuality);
                    resolveStreamTask = new ResolveStreamTask(videoStream, runQuality);
                    resolveStreamTask.execute(videoId, runQuality);
                }
            }
        });
    }

    public void switchStreamInstance(Manager.InstanceInfo info) {
        pendingMetadataPlay = false;
        videoStream = info.instance;
        listener.onPlaybackHostChanged(info.host);

        Config config = session.getConfig();
        if (!config.isUseExternalPlayer()) {
            if (thumbnail != null) thumbnail.setVisibility(View.INVISIBLE);
            if (play != null) play.setVisibility(View.GONE);
        }
        View loading = activity.findViewById(R.id.video_loading);
        if (loading != null) loading.setVisibility(View.VISIBLE);

        if (videoView != null && videoPlaying && !config.isUseExternalPlayer()) {
            resetVideo();
        }
        if (loading != null) loading.setVisibility(View.VISIBLE);
        resolveStreamTask = new ResolveStreamTask(info.instance);
        resolveStreamTask.execute(session.getVideoId());
    }

    /**
     * Formally saves the preferred quality selection, stops existing play states,
     * and performs stream re-resolution.
     */
    public void applyQuality(String newQuality) {
        Config config = session.getConfig();
        config.setPreferredQuality(newQuality);
        ConfigManager.getInstance().saveConfig(config);
        config = session.getConfig();

        Video video = session.getVideo();
        String videoId = session.getVideoId();
        resolvedQuality = newQuality;
        pendingMetadataPlay = false;
        videoBufferTimeout = getTimeoutForQuality(video, newQuality, config);

        if (videoView != null) {
            try {
                if (videoPrepared) {
                    int pos = videoView.getCurrentPosition();
                    if (pos > 0) {
                        videoPosition = pos;
                    }
                }
            } catch (Exception ignored) {}

            resetVideo();
            restoreVideoUI();
        }

        if (video != null) {
            showVideoLoadingUI();
            updateProgressMessage(newQuality);

            if (resolveStreamTask != null) {
                resolveStreamTask.cancel(true);
            }
            if (downloadVideoTask != null) {
                downloadVideoTask.cancel(true);
            }

            if (VideoCache.hasValidStream(videoId, newQuality)) {
                videoUrl = VideoCache.getStreamUrl();
                videoStream = VideoCache.getVideoStreamInstance();
                isUsingMetadataUrl = (videoStream == null);
                proceedPlay(videoUrl);
                return;
            }

            if (isMetadataUrlPlayback(newQuality, video)) {
                playMetadataUrl(video);
            } else {
                isUsingMetadataUrl = false;

                if (videoStream == null) {
                    videoStream = selectVideoStream(newQuality);
                }

                resolveStreamTask = new ResolveStreamTask(videoStream, newQuality);
                resolveStreamTask.execute(videoId, newQuality);
            }
        }
    }

    private void applyOpenCoreLayoutFix() {
        if (isOpencore && videoView != null) {
            videoView.setVisibility(View.VISIBLE);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.FILL_PARENT,
                    ViewGroup.LayoutParams.FILL_PARENT
            );
            params.gravity = android.view.Gravity.CENTER;
            videoView.setLayoutParams(params);
            videoView.requestLayout();
        }
    }

    private File getCachedVideoFile(String vId) {
        return VideoStorage.getVideoFile(activity, vId);
    }

    private void attachVideoListeners() {
        videoView.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(final MediaPlayer mp) {
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        cancelVideoTimeout();
                        streamRetryCount = 0;
                        restoreVideoUI();
                        thumbnail.setVisibility(View.INVISIBLE);
                        play.setVisibility(View.GONE);

                        videoPrepared = true;
                        if (videoPosition > 0) {
                            videoView.seekTo(videoPosition);
                        }

                        AspectRatioVideoView arvv = (AspectRatioVideoView) videoView;
                        arvv.setVideoDimensions(mp.getVideoWidth(), mp.getVideoHeight());

                        MediaController mc = new MediaController(activity);
                        //mc.setAnchorView(videoFrame);
                        videoView.setMediaController(mc);

                        if (isOpencore) {
                            videoView.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    ((AspectRatioVideoView) videoView).forceLayoutUpdate();
                                    videoView.postDelayed(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (videoPlaying) {
                                                mp.start();
                                                startPositionTracking();
                                                listener.onPlaybackStarted();
                                            }
                                        }
                                    }, 200);
                                }
                            }, 100);
                        } else {
                            if (videoPlaying) {
                                mp.start();
                                startPositionTracking();
                                listener.onPlaybackStarted();
                            }
                        }
                    }
                });
            }
        });

        videoView.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                cancelVideoTimeout();
                videoPlaying = false;
                try {
                    int finalPos = mp.getDuration();
                    if (finalPos > 0) {
                        videoPosition = finalPos;
                        listener.onVideoCompleted(finalPos);
                    } else if (videoPosition > 0) {
                        listener.onVideoCompleted(videoPosition);
                    }
                } catch (Exception ignored) {}
                videoPosition = 0;
            }
        });

        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, final int what, final int extra) {
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        cancelVideoTimeout();
                        if (what == 43 || what == -11) return; // Ignore certain framework bugs

                        // Error code indicates unsupported format
                        if (what == 1 && extra == -2147483648) {
                            resetVideo();
                            restoreVideoUI();
                            Toast.makeText(activity, R.string.unsupported_format, Toast.LENGTH_LONG).show();
                            return;
                        }

                        // Determine if we were attempting to play a local cached file
                        boolean isLocalFile = false;
                        if (videoUrl != null && VideoStorage.isCachedVideoPath(activity, videoUrl)) {
                            isLocalFile = true;
                        }

                        if (isLocalFile) {
                            // Local playback failed (often due to corrupted downloads or aborted conversions)
                            try {
                                File cachedFile = getCachedVideoFile(session.getVideoId());
                                if (cachedFile.exists()) {
                                    cachedFile.delete();
                                }
                            } catch (Exception e) {
                                e.printStackTrace();
                            }
                            VideoCache.clearAll(); // Invalidate stream cache so the corrupted path is forgotten
                            resetVideo();

                            // Force automated recovery by requesting a fresh stream and triggering download/conversion
                            showVideoLoadingUI();
                            resolveStreamTask = new ResolveStreamTask(null);
                            resolveStreamTask.execute(session.getVideoId());
                            return;
                        }

                        // Intercept network stream buffer drops (MEDIA_ERROR_UNKNOWN, MEDIA_ERROR_IO)
                        if (what == 1 && extra == -1004) {
                            final String savedUrl = videoUrl;
                            if (videoView != null) {
                                try {
                                    int pos = videoView.getCurrentPosition();
                                    if (pos > 0) {
                                        videoPosition = pos;
                                    }
                                } catch (Exception e) { e.printStackTrace(); }
                            }
                            Log.d("VideoActivity", "pos:" + videoPosition);
                            resetVideo();
                            videoUrl = savedUrl; // Retain the url to avoid losing it during resetVideo()

                            showVideoLoadingUI();

                            if (retryRunnable != null) {
                                retryHandler.removeCallbacks(retryRunnable);
                            }

                            retryRunnable = new Runnable() {
                                @Override
                                public void run() {
                                    if (isActivityStopped) {
                                        isVideoViewNeedsReload = true;
                                        return;
                                    }
                                    if (videoUrl != null) {
                                        applyOpenCoreLayoutFix();
                                        videoView.setVisibility(View.VISIBLE);
                                        attachVideoListeners();
                                        videoPlaying = true;
                                        loadVideoUri(videoUrl);
                                    } else {
                                        resolveStreamTask = new ResolveStreamTask(null);
                                        resolveStreamTask.execute(session.getVideoId());
                                    }
                                }
                            };
                            retryHandler.postDelayed(retryRunnable, 2999);
                            return;
                        }

                        resetVideo();
                        boolean isOffline = !Utils.hasConnection(activity);

                        // If it's a local file error, do not penalize the server instance
                        if (!isLocalFile) {
                            Object instanceToRemove = isUsingMetadataUrl ? session.getApi() : videoStream;
                            if (instanceToRemove != null && !isOffline) {
                                Manager.getInstance().reportInstanceFailure(
                                        instanceToRemove, new IOException("Playback failed"));
                            }
                        }
                        isUsingMetadataUrl = false;

                        if (isOffline || streamRetryCount < MAX_STREAM_RETRIES) {
                            if (!isOffline) streamRetryCount++;
                            showVideoLoadingUI();
                            resolveStreamTask = new ResolveStreamTask(null);
                            resolveStreamTask.execute(session.getVideoId());
                        } else {
                            restoreVideoUI();
                            Toast.makeText(activity, R.string.stream_failed_retries, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
                return true;
            }
        });
    }

    private void setupVideoTimeout() {
        cancelVideoTimeout();
        videoTimeoutRunnable = new Runnable() {
            @Override
            public void run() {
                final boolean isOffline = !Utils.hasConnection(activity);
                Object instanceToRemove = isUsingMetadataUrl ? session.getApi() : videoStream;
                if (instanceToRemove != null && !isOffline)
                    Manager.getInstance().reportInstanceFailure(
                            instanceToRemove, new IOException("Playback timed out"));
                isUsingMetadataUrl = false;
                resetVideo();

                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isOffline || streamRetryCount < MAX_STREAM_RETRIES) {
                            if (!isOffline) streamRetryCount++;
                            showVideoLoadingUI();
                            resolveStreamTask = new ResolveStreamTask(null);
                            resolveStreamTask.execute(session.getVideoId());
                        } else {
                            restoreVideoUI();
                            Toast.makeText(activity, R.string.stream_timeout_retries, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        };
        videoTimeoutHandler.postDelayed(videoTimeoutRunnable, videoBufferTimeout);
    }

    private void cancelVideoTimeout() {
        if (videoTimeoutRunnable != null) {
            videoTimeoutHandler.removeCallbacks(videoTimeoutRunnable);
            videoTimeoutRunnable = null;
        }
    }

    /**
     * Fixes hangup found on Android 4.0-4.3 when the MediaPlayer hangs the whole UI before the server responds with a video stream
     */
    private void executeAsyncSetVideoUri(final String targetUrl) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean needsFallback = false;
                try {
                    videoView.setVideoURI(Uri.parse(targetUrl));
                } catch (RuntimeException e) {
                    if (!e.getClass().getSimpleName().contains("CalledFromWrongThreadException")) {
                        needsFallback = true;
                    }
                } catch (Exception e) {
                    needsFallback = true;
                }

                if (needsFallback) {
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                videoView.setVideoURI(Uri.parse(targetUrl));
                            } catch (Exception e) { e.printStackTrace(); }
                            videoView.requestFocus(0);
                            setupVideoTimeout();
                            videoView.requestLayout();
                            videoView.invalidate();
                        }
                    });
                } else {
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            videoView.requestFocus(0);
                            setupVideoTimeout();
                            videoView.requestLayout();
                            videoView.invalidate();
                        }
                    });
                }
            }
        }).start();
    }

    private void loadVideoUri(final String targetUrl) {
        Log.d("VideoActivity", targetUrl);
        if (session.getConfig().isAsyncSetVideoUri()) {
            boolean surfaceReady = false;
            try {
                Surface surface = videoView.getHolder().getSurface();
                if (surface != null) {
                    if (NotPipe.SDK >= 9) {
                        surfaceReady = (Boolean) surface.getClass().getMethod("isValid").invoke(surface);
                    } else {
                        surfaceReady = true; // For archaic devices, assuming non-null surface is ready
                    }
                }
            } catch (Exception ignored) {}

            if (surfaceReady) {
                // Surface is fully ready right now, safe to run async
                executeAsyncSetVideoUri(targetUrl);
            } else {
                // If the surface isn't ready, wait for surfaceCreated first
                videoView.getHolder().addCallback(new SurfaceHolder.Callback() {
                    @Override
                    public void surfaceCreated(SurfaceHolder holder) {
                        videoView.getHolder().removeCallback(this);
                        // Post inside UI queue to guarantee VideoView's own surfaceCreated finishes first
                        videoView.post(new Runnable() {
                            @Override
                            public void run() {
                                executeAsyncSetVideoUri(targetUrl);
                            }
                        });
                    }

                    @Override
                    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

                    @Override
                    public void surfaceDestroyed(SurfaceHolder holder) {}
                });
            }
        } else {
            videoView.setVideoURI(Uri.parse(targetUrl));
            videoView.requestFocus(0);
            setupVideoTimeout();
            videoView.requestLayout();
            videoView.invalidate();
        }
    }

    /**
     * Launches an external player for the given video URI.
     * The loading spinner stays visible briefly so the video box shows as loading
     * while the system "Open with" dialog is up; once the delay elapses the
     * thumbnail and play button are restored, so returning from the player
     * does not leave a blank box.
     *
     * @param data the video URI to open with an external application
     */
    private void launchExternalPlayer(Uri data) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(data, "video/mp4");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(intent);
            listener.onPlaybackStarted();
        } catch (Exception e) {
            e.printStackTrace();
        }
        externalPlayerHandler.removeCallbacks(externalPlayerRestoreRunnable);
        externalPlayerHandler.postDelayed(externalPlayerRestoreRunnable, EXTERNAL_PLAYER_RESTORE_DELAY);
    }

    private void proceedPlay(final String targetUrl) {
        Config config = session.getConfig();
        String playableUrl = VideoStorage.toPlayableUri(activity, targetUrl);
        boolean isLocal = VideoStorage.isCachedVideoPath(activity, targetUrl);
        boolean shouldStream = config.isStreamPlayback() || isLocal;

        if (isLocal)
            listener.onPlaybackHostChanged(activity.getString(R.string.cache));
        else if (isUsingMetadataUrl)
            listener.onPlaybackHostChanged(session.getApi().getHost());
        else if (videoStream != null)
            listener.onPlaybackHostChanged(videoStream.getHost());

        if (config.isUseExternalPlayer()) {
            if (shouldStream) {
                launchExternalPlayer(Uri.parse(playableUrl));
            } else {
                downloadVideoTask = new DownloadVideoTask();
                downloadVideoTask.execute(targetUrl);
            }
        } else {
            resetVideo();
            videoPlaying = true;

            if (isActivityStopped) {
                // Keep the background resolution running, but do not touch the UI/player yet.
                // Save the URL, and let onResume handle the playback when the user returns.
                videoUrl = shouldStream ? playableUrl : null;
                if (!shouldStream) {
                    downloadVideoTask = new DownloadVideoTask();
                    downloadVideoTask.execute(targetUrl);
                }
                return;
            }

            applyOpenCoreLayoutFix();
            attachVideoListeners();

            if (shouldStream) {
                videoUrl = playableUrl;
                videoView.setVisibility(View.VISIBLE);
                loadVideoUri(playableUrl);
            } else {
                videoUrl = null;
                downloadVideoTask = new DownloadVideoTask();
                downloadVideoTask.execute(targetUrl);
            }
        }
    }

    private class ResolveStreamTask extends LegacyTask<String, String, String> {
        private VideoStream targetInstance;
        private VideoStream[] successInstance = new VideoStream[1];
        private Throwable lastError;
        private String errorMessage;
        private boolean isFileNotFound;
        private String requestedQuality;
        private String taskQuality;
        private final Manager.InstanceAttemptListener attemptListener = new Manager.InstanceAttemptListener() {
            @Override
            public void onInstanceAttempt(VideoStream instance) {
                publishProgress(instance.getHost());
            }
        };

        ResolveStreamTask(VideoStream targetInstance) {
            this.targetInstance = targetInstance;
        }

        ResolveStreamTask(VideoStream targetInstance, String quality) {
            this.targetInstance = targetInstance;
            this.taskQuality = quality;
        }

        @Override
        protected void onPreExecute() {
            if (targetInstance == null) {
                if (videoStream == null) {
                    String quality = taskQuality != null ? taskQuality : session.getConfig().getPreferredQuality();
                    videoStream = selectVideoStream(quality);
                }
            } else {
                videoStream = targetInstance;
            }
            if (videoStream != null) {
                listener.onPlaybackHostChanged(videoStream.getHost());
            } else {
                listener.onPlaybackHostChanged(session.getApi().getHost());
            }
        }

        @Override
        protected String doInBackground(String... params) {
            Config config = session.getConfig();
            try {
                Utils.waitForConnection(activity);
            } catch (IOException e) {
                errorMessage = Utils.getErrorMessage(e, activity.getString(R.string.fetch_video_url_failed));
                return null;
            }
            try {
                String id = params[0];
                if (isCancelled()) return null;
                File cachedVideo = getCachedVideoFile(id);
                if (cachedVideo.exists()) return cachedVideo.getAbsolutePath();
                String quality = params.length > 1 ? params[1] : (taskQuality != null ? taskQuality : (resolvedQuality != null ? resolvedQuality : config.getPreferredQuality()));
                if (quality == null) {
                    quality = "360";
                }
                requestedQuality = quality;
                int timeout = getTimeoutForQuality(session.getVideo(), quality, config);
                if (config.isConvertVideos() && targetInstance != null && !(targetInstance instanceof Conversion)) {
                    targetInstance = null;
                }
                if (targetInstance != null) {
                    try {
                        if (config.isConvertVideos()) {
                            if (isCancelled()) return null;
                            return ((Conversion) targetInstance).getConvUrl(id, Codec.fromIndex(config.getConvertCodec()));
                        }
                        if (isCancelled()) return null;
                        return targetInstance.getVideoUrl(id, quality, timeout);
                    } catch (Exception e) {
                        if (isCancelled()) return null;
                        // If it is a FileNotFoundException and conversion is NOT enabled,
                        // it means the video itself is missing (404), so we should rethrow it.
                        if (e instanceof java.io.FileNotFoundException && !config.isConvertVideos()) {
                            throw e;
                        }
                        // Exclude this instance from conversion list on any failure
                        if (config.isConvertVideos() && targetInstance instanceof Conversion) {
                            Manager.getInstance().removeConversionInstance(targetInstance);
                        }
                        Manager.getInstance().reportInstanceFailure(targetInstance, e);
                        targetInstance = null;
                    }
                }
                if (isCancelled()) return null;
                if (config.isConvertVideos())
                    return Manager.getInstance().getConvUrl(id, quality, Codec.fromIndex(config.getConvertCodec()), successInstance, attemptListener);
                return Manager.getInstance().getVideoUrl(id, quality, timeout, successInstance, attemptListener);
            } catch (java.io.FileNotFoundException e) {
                isFileNotFound = true;
                lastError = e;
                errorMessage = Utils.getErrorMessage(e, activity.getString(R.string.content_unavailable));
                return null;
            } catch (Exception e) {
                lastError = e;
                errorMessage = Utils.getErrorMessage(e, activity.getString(R.string.fetch_video_url_failed));
                return null;
            }
        }

        @Override
        protected void onProgressUpdate(String... values) {
            if (isCancelled()) return;
            if (values != null && values.length > 0 && values[0] != null) {
                listener.onPlaybackHostChanged(values[0]);
            }
        }

        @Override
        protected void onPostExecute(String resultUrl) {
            if (isCancelled()) return;
            isUsingMetadataUrl = false;

            Config config = session.getConfig();
            Video video = session.getVideo();
            String videoId = session.getVideoId();

            if (resultUrl != null) {
                if (successInstance[0] != null) {
                    videoStream = successInstance[0];
                }
                VideoCache.putStream(videoId, resultUrl, requestedQuality, videoStream);
                if (VideoStorage.isCachedVideoPath(activity, resultUrl)) {
                    listener.onPlaybackHostChanged(activity.getString(R.string.cache));
                    proceedPlay(resultUrl);
                } else {
                    if (videoStream != null) listener.onPlaybackHostChanged(videoStream.getHost());
                    TextView progressView = (TextView) activity.findViewById(R.id.video_progress);
                    if (config.isConvertVideos()) {
                        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        if (progressView != null) {
                            progressView.setText(R.string.conv_long);
                            progressView.setVisibility(View.VISIBLE);
                        }
                        proceedPlay(resultUrl);
                    } else {
                        proceedPlay(resultUrl);
                    }
                }
            } else if (isFileNotFound) {
                if ("360".equals(requestedQuality)) {
                    resetVideo();
                    restoreVideoUI();
                    // A 404 means the video is unavailable, not that the instance is dead
                    Toast.makeText(activity, R.string.content_unavailable, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(activity, R.string.no_quality, Toast.LENGTH_SHORT).show();
                    /*resolvedQuality = "360";*/
                    videoBufferTimeout = 60000;
                    if (!config.isConvertVideos() && video != null && video.videoUrl != null && video.videoUrl.length() > 0) {
                        listener.onPlaybackHostChanged(session.getApi().getHost());
                        playMetadataUrl(video);
                    } else {
                        isUsingMetadataUrl = false;
                        resolveStreamTask = new ResolveStreamTask(null, "360");
                        resolveStreamTask.execute(videoId, "360");
                    }
                }
            } else {
                resetVideo();
                restoreVideoUI();
                listener.onPlaybackHostChanged(videoStream != null ? videoStream.getHost() : session.getApi().getHost());

                if (errorMessage != null && errorMessage.length() > 0) {
                    Toast.makeText(activity, errorMessage, Toast.LENGTH_SHORT).show();
                } else if (targetInstance != null) {
                    Manager.getInstance().reportInstanceFailure(
                            targetInstance, lastError != null ? lastError : new IOException("Instance failed"));
                    Toast.makeText(activity, R.string.instance_connect_failed, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(activity, R.string.fetch_video_url_failed, Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    private class DownloadVideoTask extends LegacyTask<String, Integer, File> {
        private TextView progressView;
        private boolean storageUnavailable = false;
        private boolean noSpaceError = false;

        @Override
        protected void onPreExecute() {
            progressView = (TextView) activity.findViewById(R.id.video_progress);
            progressView.setVisibility(View.VISIBLE);
            // Prevent the screen from going to sleep while downloading
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        @Override
        protected File doInBackground(String... params) {
            try {
                String downloadUrl = params[0];
                File videoFile = VideoStorage.getDownloadFile(activity, session.getVideoId());
                if (videoFile == null) {
                    storageUnavailable = !VideoStorage.hasWritableStorage(activity);
                    noSpaceError = !storageUnavailable;
                    return null;
                }
                if (!videoFile.exists()) {
                    int timeout = session.getConfig().isConvertVideos() ? HttpClient.CONVERSION_TIMEOUT : videoBufferTimeout;
                    HttpClient.downloadToFile(downloadUrl, videoFile.getAbsolutePath(), timeout, new HttpClient.DownloadProgressListener() {
                        private long lastUpdateTime = 0;
                        private long lastUpdateBytes = 0;

                        @Override
                        public boolean onProgress(final long bytesDownloaded, final long totalBytes) {
                            if (isCancelled()) return false;

                            // Don't overwrite the "Converting..." label until the server starts sending data
                            if (bytesDownloaded == 0) return true;

                            long currentTime = System.currentTimeMillis();
                            if (lastUpdateTime == 0) {
                                lastUpdateTime = currentTime;
                                lastUpdateBytes = bytesDownloaded;
                                return true;
                            }

                            long timeElapsed = currentTime - lastUpdateTime;
                            if (timeElapsed >= 500) {
                                long bytesSentInInterval = bytesDownloaded - lastUpdateBytes;
                                int speedKB = 0;
                                if (timeElapsed > 0) {
                                    speedKB = (int) ((bytesSentInInterval * 1000) / (timeElapsed * 1024));
                                }
                                int percent = -1;
                                if (totalBytes > 0) {
                                    percent = (int) ((bytesDownloaded * 100) / totalBytes);
                                }

                                // Pass current progress, instantaneous speed, and total KB downloaded
                                publishProgress(percent, speedKB, (int) (bytesDownloaded / 1024));

                                lastUpdateTime = currentTime;
                                lastUpdateBytes = bytesDownloaded;
                            }
                            return true;
                        }
                    });
                }
                if (isCancelled()) return null;
                return videoFile;
            } catch (Exception e) {
                e.printStackTrace();
                String msg = e.getMessage();
                if (e instanceof IOException && msg != null &&
                        (msg.toLowerCase().contains("no space left") || msg.contains("ENOSPC"))) {
                    noSpaceError = true;
                }
                return null;
            }
        }

        @Override
        protected void onProgressUpdate(Integer... values) {
            if (values.length >= 2) {
                int percent = values[0];
                int speedKB = values[1];
                if (percent >= 0) {
                    progressView.setText(activity.getString(R.string.download_progress_percent, percent, speedKB));
                } else {
                    if (values.length >= 3) {
                        double downloadedMB = values[2] / 1024.0;
                        progressView.setText(String.format(activity.getString(R.string.download_progress_mb), downloadedMB, speedKB));
                    } else {
                        progressView.setText(activity.getString(R.string.download_speed, speedKB));
                    }
                }
            } else if (values.length == 1) {
                progressView.setText(activity.getString(R.string.percent, values[0]));
            }
        }

        @Override
        protected void onCancelled() {
            // Restore screen sleep behavior if download was aborted
            activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (progressView != null) {
                progressView.setVisibility(View.GONE);
            }
        }

        @Override
        protected void onPostExecute(File videoFile) {
            if (isCancelled()) return;
            if (progressView != null) progressView.setVisibility(View.GONE);

            if (storageUnavailable) {
                resetVideo();
                restoreVideoUI();
                Toast.makeText(activity, R.string.storage_unavailable, Toast.LENGTH_LONG).show();
                return;
            } else if (noSpaceError) {
                resetVideo();
                restoreVideoUI();
                Toast.makeText(activity, R.string.storage_space, Toast.LENGTH_LONG).show();
                return;
            }

            if (videoFile != null) {
                String playableUrl = VideoStorage.toPlayableUri(activity, videoFile.getAbsolutePath());
                if (session.getConfig().isUseExternalPlayer()) {
                    launchExternalPlayer(Uri.parse(playableUrl));
                } else {
                    resetVideo();
                    videoUrl = playableUrl;
                    videoPlaying = true;
                    if (isActivityStopped) return;
                    applyOpenCoreLayoutFix();
                    attachVideoListeners();

                    videoView.setVisibility(View.VISIBLE);
                    loadVideoUri(videoUrl);
                }
            } else {
                boolean isOffline = !Utils.hasConnection(activity);
                Object instanceToRemove = isUsingMetadataUrl ? session.getApi() : videoStream;
                if (instanceToRemove != null && !isOffline) {
                    Manager.getInstance().reportInstanceFailure(
                            instanceToRemove, new IOException("Download failed"));
                }
                isUsingMetadataUrl = false;
                resetVideo();

                if (isOffline || streamRetryCount < MAX_STREAM_RETRIES) {
                    if (!isOffline) streamRetryCount++;
                    showVideoLoadingUI();
                    resolveStreamTask = new ResolveStreamTask(null);
                    resolveStreamTask.execute(session.getVideoId());
                } else {
                    restoreVideoUI();
                    Toast.makeText(activity, R.string.download_failed_retries, Toast.LENGTH_SHORT).show();
                }
            }
        }
    }
}