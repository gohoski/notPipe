package io.github.gohoski.notpipe.video;

import android.app.Activity;
import android.os.Handler;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.AdapterView;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TabHost;
import android.widget.TabWidget;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import io.github.gohoski.notpipe.NotPipe;
import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.api.Auth;
import io.github.gohoski.notpipe.auth.AuthManager;
import io.github.gohoski.notpipe.data.Account;
import io.github.gohoski.notpipe.data.Comment;
import io.github.gohoski.notpipe.data.Video;
import io.github.gohoski.notpipe.data.VideoInfo;
import io.github.gohoski.notpipe.ui.AdapterLinearLayout;
import io.github.gohoski.notpipe.ui.ChannelIconRefreshable;
import io.github.gohoski.notpipe.ui.CommentAdapter;
import io.github.gohoski.notpipe.ui.VideoAdapter;
import io.github.gohoski.notpipe.util.ChannelIconResolver;
import io.github.gohoski.notpipe.util.LegacyTask;

/**
 * Created by Gleb on 25.12.2026.
 */

public class VideoTabsController {
    public interface Listener {
        void onVideoClicked(String videoId);
        void onChannelClicked(String channelId);
        void onHideDummyTab();
    }

    private final Activity activity;
    private final VideoSession session;
    private final ScrollView scrollView;
    private final View tabsScrollView;
    private final boolean isTablet;
    private final Listener listener;

    private View relatedList, commentsList;
    private ProgressBar relatedLoading, commentsLoading;

    private final List<VideoInfo> relatedVideos = new ArrayList<VideoInfo>();
    private final List<Comment> comments = new ArrayList<Comment>();
    private VideoAdapter relatedAdapter;
    private CommentAdapter commentsAdapter;

    private boolean relatedLoaded = false;
    private boolean commentsLoaded = false;

    private LoadCommentsTask loadCommentsTask;
    private LoadRelatedTask loadRelatedTask;
    private LoadPersonalizedRelatedTask loadPersonalizedRelatedTask;

    private int lastScrollY = -1;
    private int lastTabsScrollY = -1;
    private int lastListHeight = -1;
    private final Handler scrollHandler = new Handler();
    private final Runnable scrollCheckRunnable = new Runnable() {
        @Override
        public void run() {
            boolean shouldCheck = false;
            if (scrollView != null) {
                int currentScrollY = scrollView.getScrollY();
                if (currentScrollY != lastScrollY || lastScrollY == -1) {
                    lastScrollY = currentScrollY;
                    shouldCheck = true;
                }
            }
            if (tabsScrollView != null) {
                int currentTabsScrollY = tabsScrollView.getScrollY();
                if (currentTabsScrollY != lastTabsScrollY || lastTabsScrollY == -1) {
                    lastTabsScrollY = currentTabsScrollY;
                    shouldCheck = true;
                }
            }
            int currentListHeight = 0;
            TabHost tabHost = (TabHost) activity.findViewById(android.R.id.tabhost);
            if (tabHost != null) {
                String currentTab = tabHost.getCurrentTabTag();
                View activeView = null;
                if ("related".equals(currentTab) && relatedLoaded) {
                    activeView = relatedList;
                } else if ("comments".equals(currentTab) && commentsLoaded) {
                    activeView = commentsList;
                }
                if (activeView != null) currentListHeight = activeView.getHeight();
            }
            if (currentListHeight != lastListHeight || lastListHeight == -1) {
                lastListHeight = currentListHeight;
                shouldCheck = true;
            }
            if (shouldCheck) checkVisibleItems();
            scrollHandler.postDelayed(this, 100);
        }
    };

    public VideoTabsController(Activity activity, VideoSession session, ScrollView scrollView, View tabsScrollView,
                               boolean isTablet, Listener listener) {
        this.activity = activity;
        this.session = session;
        this.scrollView = scrollView;
        this.tabsScrollView = tabsScrollView;
        this.isTablet = isTablet;
        this.listener = listener;
    }

    public void setup() {
        relatedList = activity.findViewById(R.id.related_list);
        commentsList = activity.findViewById(R.id.comments_list);
        relatedLoading = (ProgressBar) activity.findViewById(R.id.related_loading);
        commentsLoading = (ProgressBar) activity.findViewById(R.id.comments_loading);

        relatedAdapter = new VideoAdapter(activity, R.layout.item_video, relatedVideos);
        commentsAdapter = new CommentAdapter(activity, R.layout.item_comment, comments);

        ChannelIconResolver.OnIconResolvedListener iconListener = createChannelIconRefreshListener();
        relatedAdapter.setChannelIconResolveListener(iconListener);
        commentsAdapter.setChannelIconResolveListener(iconListener);

        setupAdapters();
        setupTabHost();
    }

    public void startScrollHandler() {
        scrollHandler.post(scrollCheckRunnable);
    }

    public void onResume() {
        lastScrollY = -1;
        lastTabsScrollY = -1;
        scrollHandler.removeCallbacks(scrollCheckRunnable);
        scrollHandler.post(scrollCheckRunnable);
        if (relatedLoaded || commentsLoaded) {
            checkVisibleItems();
        }
    }

    public void onStop() {
        scrollHandler.removeCallbacks(scrollCheckRunnable);
    }

    public void onDestroy() {
        scrollHandler.removeCallbacks(scrollCheckRunnable);
        if (loadCommentsTask != null) loadCommentsTask.cancel(true);
        if (loadRelatedTask != null) loadRelatedTask.cancel(true);
        if (loadPersonalizedRelatedTask != null) loadPersonalizedRelatedTask.cancel(true);
    }

    public void releaseImageViews() {
        if (relatedList instanceof ViewGroup) {
            ViewGroup relatedViewGroup = (ViewGroup) relatedList;
            for (int i = 0; i < relatedViewGroup.getChildCount(); i++) {
                relatedAdapter.resetImageView(relatedViewGroup.getChildAt(i));
            }
        }
        if (commentsList instanceof ViewGroup) {
            ViewGroup commentsViewGroup = (ViewGroup) commentsList;
            for (int i = 0; i < commentsViewGroup.getChildCount(); i++) {
                commentsAdapter.resetImageView(commentsViewGroup.getChildAt(i));
            }
        }
    }

    private void setupAdapters() {
        if (relatedList instanceof ListView) {
            ListView lv = (ListView) relatedList;
            lv.setAdapter(relatedAdapter);
            lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                @Override
                public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                    listener.onVideoClicked(relatedVideos.get(position).id);
                }
            });
        } else if (relatedList instanceof AdapterLinearLayout) {
            AdapterLinearLayout all = (AdapterLinearLayout) relatedList;
            all.setAdapter(relatedAdapter);
            all.setOnItemClickListener(new AdapterLinearLayout.OnItemClickListener() {
                @Override
                public void onItemClick(AdapterLinearLayout parent, View view, int position, long id) {
                    listener.onVideoClicked(relatedVideos.get(position).id);
                }
            });
        }

        if (commentsList instanceof ListView) {
            ((ListView) commentsList).setAdapter(commentsAdapter);
        } else if (commentsList instanceof AdapterLinearLayout) {
            ((AdapterLinearLayout) commentsList).setAdapter(commentsAdapter);
        }

        commentsAdapter.setOnChannelClickListener(new CommentAdapter.OnChannelClickListener() {
            @Override
            public void onChannelClick(String channelId) {
                listener.onChannelClicked(channelId);
            }
        });
    }

    private void setupTabHost() {
        final TabHost tabHost = (TabHost) activity.findViewById(android.R.id.tabhost);
        if (tabHost == null) return;
        if (tabHost.getTabWidget() != null && tabHost.getTabWidget().getChildCount() > 0) {
            tabHost.clearAllTabs();
        }
        tabHost.setup();
        // Android Holo has a bug where the first tab gets randomly removed in landscape orientation. It gets back again when the user enters and
        // exits full screen mode, and it isn't present in normal non-tablet UI, so we use a dummy tab as a tablet workaround
        boolean hasDummy = false;
        if (isTablet && NotPipe.SDK >= 11) {
            tabHost.addTab(tabHost.newTabSpec("dummy").setIndicator("").setContent(new TabHost.TabContentFactory() {
                public View createTabContent(String tag) {
                    return new View(activity);
                }
            }));
            hasDummy = true;
        }
        tabHost.addTab(tabHost.newTabSpec("related").setIndicator(activity.getString(R.string.related)).setContent(R.id.related));
        tabHost.addTab(tabHost.newTabSpec("comments").setIndicator(activity.getString(R.string.comments)).setContent(R.id.comments));

        TabWidget widget = tabHost.getTabWidget();
        if (widget != null) {
            if (isTablet && NotPipe.SDK >= 11) {
                listener.onHideDummyTab();
            } else if (NotPipe.SDK < 11) {
                int height = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 33f, activity.getResources().getDisplayMetrics());
                for (int i = 0; i < widget.getChildCount(); i++) {
                    View child = widget.getChildAt(i);
                    if (child != null && child.getLayoutParams() != null) {
                        child.getLayoutParams().height = height;
                    }
                }
            }
        }
        tabHost.setOnTabChangedListener(new TabHost.OnTabChangeListener() {
            public void onTabChanged(final String tabId) {
                tabHost.post(new Runnable() {
                    @Override
                    public void run() {
                        if ("related".equals(tabId)) loadRelatedVideos();
                        else loadComments();
                    }
                });

                Runnable layoutFix = new Runnable() {
                    @Override
                    public void run() {
                        if (scrollView != null) {
                            scrollView.requestLayout();
                            scrollView.invalidate();
                        }
                        if (tabsScrollView != null) {
                            tabsScrollView.requestLayout();
                            tabsScrollView.invalidate();
                        }
                        checkVisibleItems();
                    }
                };
                if (tabsScrollView != null) {
                    tabsScrollView.post(layoutFix);
                } else if (scrollView != null) {
                    scrollView.post(layoutFix);
                }
            }
        });

        // If a dummy tab was inserted at index 0, select the "related" tab (index 1) explicitly
        if (hasDummy) tabHost.setCurrentTab(1);
    }

    /**
     * Creates a shared fallback listener that reloads channel icons of visible rows
     * in the currently active tab once a background resolution completes.
     */
    private ChannelIconResolver.OnIconResolvedListener createChannelIconRefreshListener() {
        return new ChannelIconResolver.OnIconResolvedListener() {
            @Override
            public void onIconResolved(final String channelId, final String url) {
                if (url == null || url.length() == 0) return;
                TabHost tabHost = (TabHost) activity.findViewById(android.R.id.tabhost);
                if (tabHost == null) return;
                String currentTab = tabHost.getCurrentTabTag();
                if ("related".equals(currentTab)) {
                    refreshChannelIcons(relatedAdapter, relatedList, relatedLoaded, channelId);
                } else if ("comments".equals(currentTab)) {
                    refreshChannelIcons(commentsAdapter, commentsList, commentsLoaded, channelId);
                }
            }
        };
    }

    /**
     * Reloads channel icons of all children of the given list that belong to the resolved channel.
     */
    private void refreshChannelIcons(ChannelIconRefreshable adapter, View listView, boolean loaded, String channelId) {
        if (!loaded || !(listView instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) listView;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child != null) {
                adapter.updateChannelIconForView(child, channelId);
            }
        }
    }

    /**
     * Identifies exactly which views are on the screen and loads their images.
     */
    private void checkVisibleItems() {
        TabHost tabHost = (TabHost) activity.findViewById(android.R.id.tabhost);
        if (tabHost == null) return;

        String currentTab = tabHost.getCurrentTabTag();
        View activeView = null;

        if ("related".equals(currentTab) && relatedLoaded) {
            activeView = relatedList;
        } else if ("comments".equals(currentTab) && commentsLoaded) {
            activeView = commentsList;
        }

        if (activeView instanceof AdapterLinearLayout) {
            AdapterLinearLayout activeList = (AdapterLinearLayout) activeView;
            if (activeList.getChildCount() == 0) return;

            // Find the outermost ScrollView ancestor of the active list.
            // In portrait, this will traverse past the inner tabs_scroll_view and select scroll_view.
            // In landscape, scroll_view is in a sibling branch, so it selects tabs_scroll_view.
            ScrollView activeScrollView = null;
            ViewParent parent = activeList.getParent();
            while (parent != null) {
                if (parent instanceof ScrollView) {
                    activeScrollView = (ScrollView) parent;
                }
                parent = parent.getParent();
            }

            if (activeScrollView == null || activeScrollView.getHeight() == 0) return;

            int visibleTop = activeScrollView.getScrollY();
            int visibleBottom = visibleTop + activeScrollView.getHeight();

            for (int i = 0; i < activeList.getChildCount(); i++) {
                View child = activeList.getChildAt(i);
                // Prevent zero-height unlaid-out children from prematurely evaluating as visible
                if (child == null || child.getHeight() == 0) continue;

                // Calculate the child's top position relative to the selected activeScrollView
                int childTop = 0;
                View curr = child;
                while (curr != null && curr != activeScrollView) {
                    childTop += curr.getTop();
                    ViewParent currParent = curr.getParent();
                    if (currParent instanceof View) {
                        curr = (View) currParent;
                    } else {
                        curr = null;
                    }
                }

                int childBottom = childTop + child.getHeight();

                if (childBottom > visibleTop && childTop < visibleBottom) {
                    if ("related".equals(currentTab)) {
                        relatedAdapter.loadImagesForView(child);
                    } else {
                        commentsAdapter.loadImagesForView(child);
                    }
                } else {
                    // Free native memory when items scroll off-screen
                    if ("related".equals(currentTab)) {
                        relatedAdapter.resetImageView(child);
                    } else {
                        commentsAdapter.resetImageView(child);
                    }
                }
            }
        }
    }

    /**
     * Android 4.1 has a weird bug with tabs, where if the video is currently playing, the tab contents can disappear.
     * This is especially visible on TouchWiz. This method fixes this issue.
     * @param targetView view to fix
     */
    public void triggerLayoutFix(final View targetView) {
        if (targetView == null) return;
        targetView.post(new Runnable() {
            @Override
            public void run() {
                // 1. Invalidate and lay out the target view
                targetView.requestLayout();
                targetView.invalidate();

                // On tablets, the layout is side-by-side and more stable.
                // We bypass the scroll-nudge and full decor-view invalidations to prevent scrolling stutter.
                if (!isTablet) {
                    // 2. Invalidate parent scroll views & execute a 1-pixel scroll nudge to force rendering
                    if (scrollView != null) {
                        scrollView.requestLayout();
                        scrollView.invalidate();
                        scrollView.scrollBy(0, 1);
                        scrollView.scrollBy(0, -1);
                    }
                    if (tabsScrollView != null) {
                        tabsScrollView.requestLayout();
                        tabsScrollView.invalidate();
                        tabsScrollView.scrollBy(0, 1);
                        tabsScrollView.scrollBy(0, -1);
                    }

                    // 3. Force the absolute window root to re-evaluate all child views
                    if (activity.getWindow() != null && activity.getWindow().getDecorView() != null) {
                        activity.getWindow().getDecorView().requestLayout();
                        activity.getWindow().getDecorView().invalidate();
                    }
                }

                checkVisibleItems();
            }
        });
    }

    private boolean isAuthorized() {
        try {
            return AuthManager.getInstance().isLoggedIn();
        } catch (IllegalStateException e) {
            return false;
        }
    }

    public void loadRelatedVideos() {
        Video video = session.getVideo();
        if (relatedLoaded || video == null) return;
        String videoId = session.getVideoId();
        TextView noRelatedView = (TextView) activity.findViewById(R.id.no_related);
        if (isAuthorized()) {
            if (loadPersonalizedRelatedTask != null
                    && loadPersonalizedRelatedTask.getStatus() != LegacyTask.Status.FINISHED) return;
            relatedLoading.setVisibility(View.VISIBLE);
            if (noRelatedView != null) noRelatedView.setVisibility(View.GONE);
            triggerLayoutFix(relatedLoading);
            loadPersonalizedRelatedTask = new LoadPersonalizedRelatedTask();
            loadPersonalizedRelatedTask.execute(videoId);
            return;
        }
        if (video.related != null && !video.related.isEmpty()) {
            relatedVideos.clear();
            relatedVideos.addAll(video.related);
            relatedAdapter.notifyDataSetChanged();
            relatedLoading.setVisibility(View.GONE);
            relatedLoaded = true;
            if (noRelatedView != null) noRelatedView.setVisibility(View.GONE);
            triggerLayoutFix(relatedList);
        } else {
            if (loadRelatedTask != null && loadRelatedTask.getStatus() != LegacyTask.Status.FINISHED) return;
            relatedLoading.setVisibility(View.VISIBLE);
            if (noRelatedView != null) noRelatedView.setVisibility(View.GONE);
            triggerLayoutFix(relatedLoading);
            loadRelatedTask = new LoadRelatedTask();
            loadRelatedTask.execute(videoId);
        }
    }

    private void loadComments() {
        Video video = session.getVideo();
        if (commentsLoaded || video == null) return;
        String videoId = session.getVideoId();
        if (video.comments != null && !video.comments.isEmpty()) {
            comments.clear();
            comments.addAll(video.comments);
            commentsAdapter.notifyDataSetChanged();
            commentsLoading.setVisibility(View.GONE);
            commentsLoaded = true;
            triggerLayoutFix(commentsList);
        } else {
            if (loadCommentsTask != null && loadCommentsTask.getStatus() != LegacyTask.Status.FINISHED) return;
            commentsLoading.setVisibility(View.VISIBLE);
            triggerLayoutFix(commentsLoading);
            loadCommentsTask = new LoadCommentsTask();
            loadCommentsTask.execute(videoId);
        }
    }

    private class LoadCommentsTask extends LegacyTask<String, Void, List<Comment>> {
        @Override
        protected List<Comment> doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                return session.getApi().getComments(params[0]);
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        protected void onPostExecute(List<Comment> result) {
            if (isCancelled()) return;
            TextView noCommentsView = (TextView) activity.findViewById(R.id.no_comments);

            if (result != null) {
                comments.clear();
                comments.addAll(result);
                commentsAdapter.notifyDataSetChanged();
                commentsLoaded = true;

                if (noCommentsView != null) {
                    if (comments.isEmpty()) {
                        noCommentsView.setVisibility(View.VISIBLE);
                    } else {
                        noCommentsView.setVisibility(View.GONE);
                    }
                }
            } else {
                if (noCommentsView != null) noCommentsView.setVisibility(View.GONE);
            }
            commentsLoading.setVisibility(View.GONE);

            triggerLayoutFix(commentsList);
        }
    }

    private class LoadPersonalizedRelatedTask extends LegacyTask<String, Void, List<VideoInfo>> {
        @Override
        protected List<VideoInfo> doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                Account account = AuthManager.getInstance().getAccount();
                Auth auth = AuthManager.getInstance().getAuth();
                if (account == null || auth == null) return null;
                return auth.getPersonalizedRelated(account, params[0]);
            } catch (Exception e) {
                e.printStackTrace();
                return null;
            }
        }

        @Override
        protected void onPostExecute(List<VideoInfo> result) {
            if (isCancelled()) return;
            if (result != null && !result.isEmpty()) {
                TextView noRelatedView = (TextView) activity.findViewById(R.id.no_related);
                relatedVideos.clear();
                relatedVideos.addAll(result);
                relatedAdapter.notifyDataSetChanged();
                relatedLoaded = true;
                if (noRelatedView != null) noRelatedView.setVisibility(View.GONE);
                relatedLoading.setVisibility(View.GONE);
                triggerLayoutFix(relatedList);
                return;
            }
            TextView noRelatedView = (TextView) activity.findViewById(R.id.no_related);
            Video video = session.getVideo();
            if (video != null && video.related != null && !video.related.isEmpty()) {
                relatedVideos.clear();
                relatedVideos.addAll(video.related);
                relatedAdapter.notifyDataSetChanged();
                relatedLoading.setVisibility(View.GONE);
                relatedLoaded = true;
                if (noRelatedView != null) noRelatedView.setVisibility(View.GONE);
                triggerLayoutFix(relatedList);
            } else {
                if (loadRelatedTask != null && loadRelatedTask.getStatus() != LegacyTask.Status.FINISHED) return;
                loadRelatedTask = new LoadRelatedTask();
                loadRelatedTask.execute(session.getVideoId());
            }
        }
    }

    private class LoadRelatedTask extends LegacyTask<String, Void, List<VideoInfo>> {
        @Override
        protected List<VideoInfo> doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                return session.getApi().getRelated(params[0]);
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        protected void onPostExecute(List<VideoInfo> result) {
            if (isCancelled()) return;
            TextView noRelatedView = (TextView) activity.findViewById(R.id.no_related);
            if (result != null) {
                relatedVideos.clear();
                relatedVideos.addAll(result);
                relatedAdapter.notifyDataSetChanged();
                relatedLoaded = true;
                if (noRelatedView != null) {
                    if (relatedVideos.isEmpty()) {
                        noRelatedView.setVisibility(View.VISIBLE);
                    } else {
                        noRelatedView.setVisibility(View.GONE);
                    }
                }
            } else {
                if (noRelatedView != null) noRelatedView.setVisibility(View.GONE);
            }
            relatedLoading.setVisibility(View.GONE);
            triggerLayoutFix(relatedList);
        }
    }
}