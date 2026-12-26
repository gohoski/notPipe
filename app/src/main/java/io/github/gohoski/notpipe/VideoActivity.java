package io.github.gohoski.notpipe;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import io.github.gohoski.notpipe.api.ContentUnavailableException;
import io.github.gohoski.notpipe.api.Manager;
import io.github.gohoski.notpipe.api.VideoStream;
import io.github.gohoski.notpipe.data.Video;
import io.github.gohoski.notpipe.util.ChannelIconResolver;
import io.github.gohoski.notpipe.util.ImageLoader;
import io.github.gohoski.notpipe.util.LegacyTask;
import io.github.gohoski.notpipe.video.VideoAuthController;
import io.github.gohoski.notpipe.video.VideoCache;
import io.github.gohoski.notpipe.video.VideoDialogs;
import io.github.gohoski.notpipe.video.VideoDownloadTask;
import io.github.gohoski.notpipe.video.VideoFullscreenController;
import io.github.gohoski.notpipe.video.VideoPlayerController;
import io.github.gohoski.notpipe.video.VideoSession;
import io.github.gohoski.notpipe.video.VideoTabsController;

public class VideoActivity extends Activity {
    Context context;
    LinearLayout videoLayout;
    FrameLayout videoFrame;
    ImageView thumbnail, channelThumbnail, play;
    VideoView videoView;
    ScrollView scrollView;
    View tabsScrollView;

    private VideoSession session;

    protected boolean isOpencore = NotPipe.SDK < 8; // OpenCORE—multimedia framework used on Android <2.2—has some bugs that need to be catched, hence this boolean

    private LoadVideoTask loadVideoTask;
    private VideoDownloadTask userDownloadTask;

    private VideoPlayerController playerController;
    private VideoFullscreenController fullscreenController;
    private VideoAuthController authController;
    private VideoTabsController tabsController;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_video);

        context = this;
        session = new VideoSession();
        session.setApi(Manager.getInstance().getMetadata());

        Intent intent = getIntent();
        Uri uri = intent.getData();
        String videoId;
        if (uri == null) {
            videoId = intent.getStringExtra("ID");
        } else {
            videoId = uri.getHost().contains("youtube.com") ? uri.getQueryParameter("v") : uri.getLastPathSegment();
        }
        session.setVideoId(videoId);

        setupViewReferences();
        initControllers();

        tabsController.setup();
        // Hide the tabs panel initially so we don't start loading tabs before the main video loads
        View tabHost = findViewById(android.R.id.tabhost);
        if (tabHost != null) {
            tabHost.setVisibility(View.GONE);
        }

        // Apply orientation configuration
        if (fullscreenController.isTablet()) {
            fullscreenController.applyTabletLayout(getResources().getConfiguration().orientation);
        } else {
            View fsButton = findViewById(R.id.full_screen);
            if (fsButton != null) fsButton.setVisibility(View.GONE);
        }

        playerController.init();
        setupClickListeners();
        tabsController.startScrollHandler();

        if (getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE && !fullscreenController.isTablet()) {
            fullscreenController.enterFullscreenMode();
        }

        if (VideoCache.hasValidMetadata(session.getVideoId())) {
            session.setApi(VideoCache.getMetadataInstance());
            onVideoDataLoaded(VideoCache.getVideo());
        } else {
            if (ImageLoader.isLowRam()) {
                VideoCache.clearAll();
            }
            loadVideoTask = new LoadVideoTask();
            loadVideoTask.execute(session.getVideoId());
        }
    }

    private void setupViewReferences() {
        videoView = (VideoView) findViewById(R.id.video);
        videoLayout = (LinearLayout) findViewById(R.id.video_layout);
        videoFrame = (FrameLayout) findViewById(R.id.video_frame);
        thumbnail = (ImageView) findViewById(R.id.thumbnail);
        channelThumbnail = (ImageView) findViewById(R.id.channel_thumbnail);
        play = (ImageView) findViewById(R.id.play);
        scrollView = (ScrollView) findViewById(R.id.scroll_view);
        tabsScrollView = findViewById(R.id.tabs_scroll_view);
    }

    private void initControllers() {
        authController = new VideoAuthController(
                this,
                session,
                (Button) findViewById(R.id.like),
                findViewById(R.id.dislike),
                (Button) findViewById(R.id.subscribe)
        );

        playerController = new VideoPlayerController(
                this,
                videoView,
                thumbnail,
                play,
                session,
                isOpencore,
                new VideoPlayerController.Listener() {
                    @Override
                    public void onPlaybackStarted() {
                        authController.addToHistory();
                    }

                    @Override
                    public void onVideoPaused(int positionMs) {
                        authController.updateWatchtimeIfChanged(positionMs, true);
                    }

                    @Override
                    public void onVideoCompleted(int positionMs) {
                        authController.updateWatchtimeForce(positionMs, true);
                    }

                    @Override
                    public void onPlaybackHostChanged(String host) {
                        updatePlaybackViaText(host);
                    }
                }
        );

        fullscreenController = new VideoFullscreenController(
                this,
                videoLayout,
                videoFrame,
                videoView,
                scrollView,
                isOpencore,
                new VideoFullscreenController.Listener() {
                    @Override
                    public void onTriggerLayoutFix(View targetView) {
                        tabsController.triggerLayoutFix(targetView);
                    }
                }
        );

        tabsController = new VideoTabsController(
                this,
                session,
                scrollView,
                tabsScrollView,
                fullscreenController.isTablet(),
                new VideoTabsController.Listener() {
                    @Override
                    public void onVideoClicked(String clickedVideoId) {
                        Intent intent = new Intent(context, VideoActivity.class);
                        intent.putExtra("ID", clickedVideoId);
                        context.startActivity(intent);
                    }

                    @Override
                    public void onChannelClicked(String channelId) {
                        openChannel(channelId);
                    }

                    @Override
                    public void onHideDummyTab() {
                        fullscreenController.hideDummyTab();
                    }
                }
        );
    }

    private void updatePlaybackViaText(String host) {
        TextView playbackInfo = (TextView) findViewById(R.id.playback_info);
        if (playbackInfo != null) playbackInfo.setText(getString(R.string.playback_via, host));
    }

    private void openChannel(String channelId) {
        if (channelId == null || channelId.length() == 0) return;
        Intent intent = new Intent(VideoActivity.this, ChannelActivity.class);
        intent.putExtra("ID", channelId);
        startActivity(intent);
    }

    private void setupClickListeners() {
        authController.bindClickListeners();

        findViewById(R.id.share).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                VideoDialogs.showShareMenuDialog(context, session.getVideoId(), session.getVideo(), new VideoDialogs.ShareActionListener() {
                    @Override
                    public void onDownloadRequested() {
                        showDownloadOptions();
                    }
                });
            }
        });

        TextView playbackInfo = (TextView) findViewById(R.id.playback_info);
        playbackInfo.setText(getString(R.string.playback_via, getString(R.string.loading_)));
        playbackInfo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VideoDialogs.showInstancePickerDialog(context, new VideoDialogs.InstanceSelectedListener() {
                    @Override
                    public void onInstanceSelected(Manager.InstanceInfo info) {
                        playerController.switchStreamInstance(info);
                    }
                });
            }
        });

        findViewById(R.id.video_meta).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                VideoDialogs.showDescriptionDialog(context, session.getVideo());
            }
        });

        findViewById(R.id.channel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                Video video = session.getVideo();
                if (video == null) return;
                openChannel(video.channelId);
            }
        });

        View.OnClickListener playVideoListener = new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                playerController.playVideo();
            }
        };
        if (thumbnail != null) thumbnail.setOnClickListener(playVideoListener);
        if (play != null) play.setOnClickListener(playVideoListener);

        View fullScreenBtn = findViewById(R.id.full_screen);
        if (fullScreenBtn != null) {
            fullScreenBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    fullscreenController.enterFullscreenByConfig(session.getConfig());
                }
            });
        }

        if (videoFrame != null) {
            videoFrame.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    fullscreenController.onVideoFrameTouch(event);
                    return false;
                }
            });
        }
    }

    private void showDownloadOptions() {
        VideoDialogs.showDownloadOptionsDialog(
                context,
                session.getVideo(),
                playerController.getVideoStream(),
                new VideoDialogs.DownloadOptionsListener() {
                    @Override
                    public void onStartDownload(String quality, VideoStream pinnedInstance) {
                        startVideoDownload(quality, pinnedInstance);
                    }
                }
        );
    }

    private void startVideoDownload(String quality, VideoStream pinnedInstance) {
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            Toast.makeText(context, R.string.sd_card, Toast.LENGTH_LONG).show();
            return;
        }
        userDownloadTask = new VideoDownloadTask(this, session, quality, pinnedInstance);
        userDownloadTask.execute(session.getVideoId());
    }

    private void onVideoDataLoaded(final Video fetchedVideo) {
        session.setVideo(fetchedVideo);
        Video video = session.getVideo();

        if (video.channelId != null && video.channelThumbnail != null && video.channelThumbnail.length() > 0)
            ChannelIconResolver.setResolved(video.channelId, video.channelThumbnail);
        findViewById(R.id.loading).setVisibility(View.GONE);
        videoLayout.setVisibility(View.VISIBLE);

        ((TextView) findViewById(R.id.title)).setText(video.title);
        ((TextView) findViewById(R.id.channel_title)).setText(video.channel);
        ((TextView) findViewById(R.id.subscribers)).setText(Utils.formatNumber(context, video.subscribers));
        authController.onVideoLoaded();
        ((TextView) findViewById(R.id.views)).setText(getString(R.string.views, Utils.formatNumber(context, video.views)) +
                "   " + Utils.formatTimeAgo(context, video.publishedAt));

        playerController.prepareForVideo();

        ImageLoader.loadImage(video.thumbnail, thumbnail, false);
        ImageLoader.loadImage(video.channelThumbnail, channelThumbnail, false);

        View tabHostView = findViewById(android.R.id.tabhost);
        if (tabHostView != null) {
            tabHostView.setVisibility(View.VISIBLE);
        }

        authController.setupUI();
        tabsController.loadRelatedVideos();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("videoId", session.getVideoId());

        playerController.saveState(outState);
        fullscreenController.saveState(outState);
        authController.saveState(outState);

        Video video = session.getVideo();
        if (video != null) {
            outState.putString("title", video.title);
            outState.putString("channel", video.channel);
            outState.putString("channelThumbnail", video.channelThumbnail);
            outState.putString("thumbnail", video.thumbnail);
        }
    }

    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        session.setVideoId(savedInstanceState.getString("videoId"));

        playerController.restoreState(savedInstanceState);
        authController.restoreState(savedInstanceState);
        fullscreenController.restoreState(savedInstanceState);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.getRepeatCount() == 0) {
            if (fullscreenController.handleBackPressed()) {
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onStart() {
        super.onStart();
        playerController.onStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Video video = session.getVideo();
        if (video != null) {
            authController.setupUI();
            if (!playerController.isVideoPlaying() && thumbnail != null) {
                ImageLoader.loadImage(video.thumbnail, thumbnail, false);
            }
            if (channelThumbnail != null) {
                ImageLoader.loadImage(video.channelThumbnail, channelThumbnail, false);
            }
        }
        playerController.onResume();
        tabsController.onResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        playerController.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        playerController.onStop();
        tabsController.onStop();
        releaseActivityImageViews();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        fullscreenController.onDestroy();
        tabsController.onDestroy();
        playerController.onDestroy();
        authController.onDestroy();
        releaseActivityImageViews();

        if (loadVideoTask != null) loadVideoTask.cancel(true);
        if (userDownloadTask != null) userDownloadTask.cancel(true);
    }

    /**
     * Detaches image views and cancels their pending loads so this activity
     * can be collected after navigation. Bitmaps held by the shared
     * ImageLoader cache are kept for the next activity to reuse.
     */
    private void releaseActivityImageViews() {
        ImageLoader.releaseView(thumbnail);
        ImageLoader.releaseView(channelThumbnail);
        tabsController.releaseImageViews();
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        ImageLoader.clearCache();
        VideoCache.clearAll();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        fullscreenController.onConfigurationChanged(newConfig, session.getConfig());
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_video, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem qualityItem = menu.findItem(R.id.action_video_quality);
        if (qualityItem != null) {
            qualityItem.setVisible(!session.getConfig().isConvertVideos());
        }

        MenuItem fullscreenItem = menu.findItem(R.id.action_full_screen);
        if (fullscreenItem != null) {
            boolean isPortrait = getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
            fullscreenItem.setVisible(isPortrait && !fullscreenController.isFullscreenMode());
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int itemId = item.getItemId();

        if (itemId == R.id.action_video_quality) {
            VideoDialogs.showQualityDialog(context, session.getVideo(), new VideoDialogs.QualitySelectedListener() {
                @Override
                public void onQualitySelected(String selectedQuality) {
                    playerController.applyQuality(selectedQuality);
                }
            });
            return true;
        } else if (itemId == R.id.action_full_screen) {
            fullscreenController.enterFullscreenByConfig(session.getConfig());
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private class LoadVideoTask extends LegacyTask<String, Void, Video> {
        private boolean contentUnavailable;

        @Override
        protected Video doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                return session.getApi().getVideo(params[0]);
            } catch (ContentUnavailableException e) {
                contentUnavailable = true;
                e.printStackTrace();
                return null;
            } catch (Exception e) {
                e.printStackTrace();
                return null;
            }
        }

        @Override
        protected void onPostExecute(final Video fetchedVideo) {
            if (isCancelled()) return;
            if (fetchedVideo == null) {
                findViewById(R.id.loading).setVisibility(View.GONE);
                if (contentUnavailable) {
                    Toast.makeText(context, R.string.content_unavailable, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(context, R.string.metadata_fail, Toast.LENGTH_SHORT).show();
                }
                return;
            }

            VideoCache.put(session.getVideoId(), fetchedVideo, session.getApi());
            onVideoDataLoaded(fetchedVideo);
        }
    }
}