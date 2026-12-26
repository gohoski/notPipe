package io.github.gohoski.notpipe.video;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TabHost;
import android.widget.VideoView;

import io.github.gohoski.notpipe.NotPipe;
import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.config.Config;
import io.github.gohoski.notpipe.ui.AspectRatioVideoView;

/**
 * Created by Gleb on 25.12.2026.
 */

public class VideoFullscreenController {
    public interface Listener {
        void onTriggerLayoutFix(View targetView);
    }

    private final Activity activity;
    private final LinearLayout videoLayout;
    private final FrameLayout videoFrame;
    private final VideoView videoView;
    private final ScrollView scrollView;
    private final boolean isOpencore;
    private final Listener listener;

    private boolean isTabletFullscreen = false;
    private boolean isFullscreenMode = false; // Unified field tracking active full screen state

    private final Handler systemUiHandler = new Handler();
    private final Runnable hideSystemUiRunnable = new Runnable() {
        @Override
        public void run() {
            if (isTabletFullscreen || isFullscreenMode) {
                hideSystemUI();
            }
        }
    };

    public VideoFullscreenController(Activity activity, LinearLayout videoLayout, FrameLayout videoFrame,
                                     VideoView videoView, ScrollView scrollView, boolean isOpencore,
                                     Listener listener) {
        this.activity = activity;
        this.videoLayout = videoLayout;
        this.videoFrame = videoFrame;
        this.videoView = videoView;
        this.scrollView = scrollView;
        this.isOpencore = isOpencore;
        this.listener = listener;
    }

    public boolean isTablet() {
        return "true".equals(activity.getResources().getString(R.string.is_tablet));
    }

    public boolean isFullscreenMode() {
        return isFullscreenMode;
    }

    public void saveState(Bundle outState) {
        outState.putBoolean("isTabletFullscreen", isTabletFullscreen);
        outState.putBoolean("isFullscreenMode", isFullscreenMode);
    }

    public void restoreState(Bundle savedInstanceState) {
        isTabletFullscreen = savedInstanceState.getBoolean("isTabletFullscreen", false);
        isFullscreenMode = savedInstanceState.getBoolean("isFullscreenMode", false);

        if (isFullscreenMode) {
            enterFullscreenMode();
        } else if (isTabletFullscreen && isTablet()) {
            enterFullscreenMode();
        }
    }

    public void onDestroy() {
        systemUiHandler.removeCallbacks(hideSystemUiRunnable);
    }

    public void onVideoFrameTouch(MotionEvent event) {
        if (isFullscreenMode && event.getAction() == MotionEvent.ACTION_DOWN) {
            showSystemUI();
            systemUiHandler.removeCallbacks(hideSystemUiRunnable);
            systemUiHandler.postDelayed(hideSystemUiRunnable, 5000);
        }
    }

    public boolean handleBackPressed() {
        if (!isFullscreenMode) return false;

        if (isTablet()) {
            exitFullscreenMode();
            return true;
        } else {
            // Phone logic
            int currentOrientation = activity.getResources().getConfiguration().orientation;
            if (currentOrientation == Configuration.ORIENTATION_LANDSCAPE) {
                activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                return true;
            } else {
                exitFullscreenMode();
                return true;
            }
        }
    }

    public void onConfigurationChanged(Configuration newConfig, Config config) {
        // Only release sensor locks once back in normal portrait orientation
        if (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT && !isFullscreenMode) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }

        if (isTablet()) {
            applyTabletLayout(newConfig.orientation);

            // Tablets stay in fullscreen on rotation if manually toggled
            if (isFullscreenMode) {
                enterFullscreenMode();
            } else {
                if (videoView != null) {
                    videoView.requestLayout();
                    videoView.invalidate();
                    ((AspectRatioVideoView) videoView).forceLayoutUpdate();
                }
            }
        } else {
            // For phones:
            if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                enterFullscreenMode();
            } else {
                // If exiting landscape fullscreen, or portrait fullscreen is active
                if (isFullscreenMode && !config.isFullscreenRotateLandscape()) {
                    enterFullscreenMode();
                } else {
                    exitFullscreenMode();
                }
            }
        }
    }

    public void enterFullscreenByConfig(Config config) {
        isFullscreenMode = true;
        isTabletFullscreen = true;
        if (config.isFullscreenRotateLandscape()) {
            // Lock the orientation to landscape first to block sensor rotation
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            if (activity.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
                // Already in landscape, enter fullscreen directly
                enterFullscreenMode();
            }
            // If in portrait, setRequestedOrientation will trigger onConfigurationChanged,
            // which will subsequently handle entering fullscreen.
        } else {
            enterFullscreenMode();
        }
    }

    public void enterFullscreenMode() {
        isFullscreenMode = true;
        isTabletFullscreen = true;
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
        toggleActionBar(false);

        hideSystemUI();
        systemUiHandler.removeCallbacks(hideSystemUiRunnable);
        systemUiHandler.postDelayed(hideSystemUiRunnable, 5000);

        if (scrollView != null) scrollView.setVisibility(View.GONE);
        if (videoFrame != null) videoFrame.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT, 1.0f));

        View tabHost = activity.findViewById(android.R.id.tabhost);
        if (tabHost != null && tabHost.getParent() instanceof View) {
            ((View) tabHost.getParent()).setVisibility(View.GONE);
        }

        FrameLayout.LayoutParams videoParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT);
        videoParams.gravity = android.view.Gravity.CENTER;
        videoView.setLayoutParams(videoParams);
        ((AspectRatioVideoView) videoView).setFullscreen(true);

        // Fix for the Action Bar Gap & SurfaceView bug.
        // Wait ~300ms for the Action Bar hide animation to finish, then force the layout to snap to the new bounds.
        if (NotPipe.SDK >= 11) {
            videoView.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (videoLayout != null) {
                        videoLayout.requestLayout();
                        videoLayout.invalidate();
                    }
                    if (videoFrame != null) {
                        videoFrame.requestLayout();
                        videoFrame.invalidate();
                    }
                    videoView.requestLayout();
                    videoView.invalidate();
                    ((AspectRatioVideoView) videoView).forceLayoutUpdate();
                }
            }, 300);
        }
    }

    public void exitFullscreenMode() {
        isFullscreenMode = false;
        isTabletFullscreen = false;
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
        toggleActionBar(true);
        showSystemUI();
        systemUiHandler.removeCallbacks(hideSystemUiRunnable);
        if (scrollView != null) scrollView.setVisibility(View.VISIBLE);
        if (videoFrame != null) videoFrame.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View tabHost = activity.findViewById(android.R.id.tabhost);
        if (tabHost != null && tabHost.getParent() instanceof View) {
            ((View) tabHost.getParent()).setVisibility(View.VISIBLE);
        }
        if (isTablet()) {
            applyTabletLayout(activity.getResources().getConfiguration().orientation);
        }
        FrameLayout.LayoutParams videoParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.FILL_PARENT);
        videoParams.gravity = android.view.Gravity.CENTER;
        videoView.setLayoutParams(videoParams);
        Runnable updateLayout = new Runnable() {
            @Override
            public void run() {
                if (videoLayout != null) {
                    videoLayout.requestLayout();
                    videoLayout.invalidate();
                }
                videoView.requestLayout();
                videoView.invalidate();
                ((AspectRatioVideoView) videoView).forceLayoutUpdate();
            }
        };
        if (isOpencore) {
            videoView.post(updateLayout);
        } else {
            // Force re-layout after Action Bar expands so bounds snap properly
            videoView.postDelayed(updateLayout, 300);
        }
        ((AspectRatioVideoView) videoView).setFullscreen(false);
        videoView.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!activity.isFinishing()) {
                    activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                }
            }
        }, 3000);
    }

    public void applyTabletLayout(int orientation) {
        LinearLayout mainContentLayout = (LinearLayout) activity.findViewById(R.id.main_content_layout);
        View layoutVideo = activity.findViewById(R.id.video_layout);
        ViewGroup portraitTabContainer = (ViewGroup) activity.findViewById(R.id.portrait_tab_container);
        ViewGroup landscapeTabContainer = (ViewGroup) activity.findViewById(R.id.landscape_tab_container);
        TabHost tabHost = (TabHost) activity.findViewById(android.R.id.tabhost);
        View tabsScrollView = activity.findViewById(R.id.tabs_scroll_view);
        View fsButton = activity.findViewById(R.id.full_screen);

        if (mainContentLayout == null || layoutVideo == null || portraitTabContainer == null
                || landscapeTabContainer == null || tabHost == null) {
            return;
        }

        if (fsButton != null) {
            // Only visible in tablet landscape layout, and only if NOT currently in fullscreen
            if (orientation == Configuration.ORIENTATION_LANDSCAPE && !isFullscreenMode) {
                fsButton.setVisibility(View.VISIBLE);
            } else {
                fsButton.setVisibility(View.GONE);
            }
        }

        // Detach TabHost from its current parent
        ViewGroup currentParent = (ViewGroup) tabHost.getParent();
        if (currentParent != null) {
            currentParent.removeView(tabHost);
        }

        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            mainContentLayout.setOrientation(LinearLayout.HORIZONTAL);

            LinearLayout.LayoutParams videoParams = new LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.FILL_PARENT,
                    6.0f
            );
            layoutVideo.setLayoutParams(videoParams);

            LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.FILL_PARENT,
                    3.5f
            );
            landscapeTabContainer.setLayoutParams(tabParams);

            landscapeTabContainer.setVisibility(isFullscreenMode ? View.GONE : View.VISIBLE);
            portraitTabContainer.setVisibility(View.GONE);

            landscapeTabContainer.addView(tabHost, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.FILL_PARENT,
                    ViewGroup.LayoutParams.FILL_PARENT
            ));

            if (tabsScrollView != null) {
                tabsScrollView.getLayoutParams().height = ViewGroup.LayoutParams.FILL_PARENT;
                tabsScrollView.requestLayout();
            }
        } else {
            mainContentLayout.setOrientation(LinearLayout.VERTICAL);

            LinearLayout.LayoutParams videoParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.FILL_PARENT,
                    ViewGroup.LayoutParams.FILL_PARENT,
                    1.0f
            );
            layoutVideo.setLayoutParams(videoParams);

            landscapeTabContainer.setVisibility(View.GONE);
            portraitTabContainer.setVisibility(isFullscreenMode ? View.GONE : View.VISIBLE);

            portraitTabContainer.addView(tabHost, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.FILL_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));

            if (tabsScrollView != null) {
                tabsScrollView.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
                tabsScrollView.requestLayout();
            }
        }

        hideDummyTab();
        listener.onTriggerLayoutFix(tabHost);
    }

    public void hideDummyTab() {
        // The dummy tab is only added on tablets running Android 3.0+ (see setupTabHost); elsewhere the first tab is a real one
        if (!isTablet() || NotPipe.SDK < 11) return;
        final TabHost tabHost = (TabHost) activity.findViewById(android.R.id.tabhost);
        if (tabHost != null && tabHost.getTabWidget() != null && tabHost.getTabWidget().getChildCount() > 0) {
            tabHost.getTabWidget().post(new Runnable() {
                @Override
                public void run() {
                    View dummyTab = tabHost.getTabWidget().getChildAt(0);
                    dummyTab.setVisibility(View.GONE);
                    ViewGroup.LayoutParams params = dummyTab.getLayoutParams();
                    if (params != null) {
                        params.width = 0;
                        params.height = 0;
                        dummyTab.setLayoutParams(params);
                    }
                }
            });
        }
    }

    private boolean hasSoftwareKeys() {
        if (NotPipe.SDK < 14) return false;
        try {
            // If the device has physical Menu and Back buttons, it does not use an on-screen nav bar.
            // This prevents the black bar glitch on devices like Samsung tablets.
            Class viewConfigurationClass = Class.forName("android.view.ViewConfiguration");
            android.view.ViewConfiguration viewConfig = (android.view.ViewConfiguration) viewConfigurationClass
                    .getMethod("get", Context.class).invoke(null, activity);
            boolean hasMenuKey = ((Boolean) viewConfig.getClass().getMethod("hasPermanentMenuKey").invoke(viewConfig));
            Class keyCharacterMapClass = Class.forName("android.view.KeyCharacterMap");
            boolean hasBackKey = ((Boolean) keyCharacterMapClass.getMethod("deviceHasKey", int.class)
                    .invoke(null, KeyEvent.KEYCODE_BACK));
            return !hasMenuKey && !hasBackKey;
        } catch (Exception e) {
            return true;
        }
    }

    private void hideSystemUI() {
        try {
            View decorView = activity.getWindow().getDecorView();
            if (NotPipe.SDK >= 14) {
                int flags = 1 | 4; // SYSTEM_UI_FLAG_LOW_PROFILE | SYSTEM_UI_FLAG_FULLSCREEN
                if (hasSoftwareKeys()) {
                    flags |= 2; // SYSTEM_UI_FLAG_HIDE_NAVIGATION
                }
                if (NotPipe.SDK >= 19) {
                    flags |= 4096; // SYSTEM_UI_FLAG_IMMERSIVE_STICKY (Better than standard IMMERSIVE)
                }
                decorView.getClass().getMethod("setSystemUiVisibility", int.class).invoke(decorView, flags);
            } else if (NotPipe.SDK >= 11) {
                decorView.getClass().getMethod("setSystemUiVisibility", int.class).invoke(decorView, 1);
            }
        } catch (Exception ignored) {}
    }

    private void showSystemUI() {
        try {
            View decorView = activity.getWindow().getDecorView();
            if (NotPipe.SDK >= 11) {
                decorView.getClass().getMethod("setSystemUiVisibility", int.class).invoke(decorView, 0);
            }
        } catch (Exception ignored) {}
    }

    private void toggleActionBar(boolean show) {
        if (NotPipe.SDK >= 11) {
            try {
                Object actionBar = Activity.class.getMethod("getActionBar").invoke(activity);
                if (actionBar != null) {
                    actionBar.getClass().getMethod(show ? "show" : "hide").invoke(actionBar);
                }
            } catch (Exception ignored) {}
        }
        try {
            View titleView = activity.getWindow().findViewById(android.R.id.title);
            if (titleView != null) {
                titleView.setVisibility(show ? View.VISIBLE : View.GONE);
                if (titleView.getParent() instanceof View) {
                    ((View) titleView.getParent()).setVisibility(show ? View.VISIBLE : View.GONE);
                }
            }
        } catch (Exception ignored) {}
    }
}