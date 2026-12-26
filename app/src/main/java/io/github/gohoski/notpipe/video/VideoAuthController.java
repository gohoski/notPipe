package io.github.gohoski.notpipe.video;

import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.Toast;

import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.Utils;
import io.github.gohoski.notpipe.api.Auth;
import io.github.gohoski.notpipe.auth.AuthManager;
import io.github.gohoski.notpipe.data.Account;
import io.github.gohoski.notpipe.data.Video;
import io.github.gohoski.notpipe.util.LegacyTask;

/**
 * Created by Gleb on 25.12.2026.
 */

public class VideoAuthController {
    private final Activity activity;
    private final VideoSession session;
    private Button likeButton;
    private View dislikeButton;
    private Button subscribeButton;

    private boolean hasAddedToHistory = false;
    private String watchtimeToken = null;
    private boolean watchtimeReady = false;
    private int lastWatchtimePosition = 0;

    private int currentRating = 0;
    private int displayedLikes = 0;
    private boolean ratingTaskRunning = false;
    private boolean isSubscribedState = false;
    private boolean subscriptionTaskRunning = false;
    private boolean authStateLoaded = false;

    private RateVideoTask rateVideoTask;
    private LoadRatingTask loadRatingTask;
    private LoadSubscriptionTask loadSubscriptionTask;
    private SubscribeTask subscribeTask;

    public VideoAuthController(Activity activity, VideoSession session,
                               Button likeButton, View dislikeButton, Button subscribeButton) {
        this.activity = activity;
        this.session = session;
        this.likeButton = likeButton;
        this.dislikeButton = dislikeButton;
        this.subscribeButton = subscribeButton;
    }

    public void onVideoLoaded() {
        Video video = session.getVideo();
        if (video == null) return;
        this.displayedLikes = video.likes;
        updateLikeCountUI();
    }

    public void bindClickListeners() {
        updateLikeDislikeUI();
        updateSubscribeUI();

        if (likeButton != null) {
            likeButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (!isAuthorized() || ratingTaskRunning) return;
                    int newRating = (currentRating == 1) ? 0 : 1;
                    rateVideoTask = new RateVideoTask(newRating);
                    rateVideoTask.execute(session.getVideoId());
                }
            });
        }
        if (dislikeButton != null) {
            dislikeButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (!isAuthorized() || ratingTaskRunning) return;
                    int newRating = (currentRating == -1) ? 0 : -1;
                    rateVideoTask = new RateVideoTask(newRating);
                    rateVideoTask.execute(session.getVideoId());
                }
            });
        }
        if (subscribeButton != null) {
            subscribeButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (!isAuthorized() || subscriptionTaskRunning) return;
                    Video video = session.getVideo();
                    if (video == null || video.channelId == null || video.channelId.length() == 0) return;
                    boolean targetSubscribe = !isSubscribedState;
                    subscribeTask = new SubscribeTask(targetSubscribe);
                    subscribeTask.execute(video.channelId);
                }
            });
        }
    }

    public void saveState(Bundle outState) {
        outState.putBoolean("hasAddedToHistory", hasAddedToHistory);
        outState.putString("watchtimeToken", watchtimeToken);
        outState.putBoolean("watchtimeReady", watchtimeReady);
        outState.putInt("lastWatchtimePosition", lastWatchtimePosition);
        outState.putInt("currentRating", currentRating);
        outState.putBoolean("isSubscribedState", isSubscribedState);
        outState.putBoolean("authStateLoaded", authStateLoaded);
    }

    public void restoreState(Bundle savedInstanceState) {
        hasAddedToHistory = savedInstanceState.getBoolean("hasAddedToHistory", false);
        watchtimeToken = savedInstanceState.getString("watchtimeToken");
        watchtimeReady = savedInstanceState.getBoolean("watchtimeReady", false);
        lastWatchtimePosition = savedInstanceState.getInt("lastWatchtimePosition", 0);
        currentRating = savedInstanceState.getInt("currentRating", 0);
        isSubscribedState = savedInstanceState.getBoolean("isSubscribedState", false);
        authStateLoaded = savedInstanceState.getBoolean("authStateLoaded", false);
    }

    public void onDestroy() {
        if (rateVideoTask != null) rateVideoTask.cancel(true);
        if (loadRatingTask != null) loadRatingTask.cancel(true);
        if (loadSubscriptionTask != null) loadSubscriptionTask.cancel(true);
        if (subscribeTask != null) subscribeTask.cancel(true);
    }

    /**
     * Returns true if a user is currently authorized via AuthManager.
     */
    public boolean isAuthorized() {
        try {
            return AuthManager.getInstance().isLoggedIn();
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /**
     * If the user is logged into a YouTube account, adds the current video to history
     */
    public void addToHistory() {
        if (hasAddedToHistory) return;
        try {
            if (AuthManager.getInstance().isLoggedIn()) {
                final Account account = AuthManager.getInstance().getAccount();
                final Auth auth = AuthManager.getInstance().getAuth();
                final String currentVideoId = session.getVideoId();
                if (account != null && auth != null && currentVideoId != null && currentVideoId.length() > 0) {
                    hasAddedToHistory = true;
                    watchtimeReady = false;
                    watchtimeToken = null;
                    lastWatchtimePosition = 0;
                    new LegacyTask<Void, Void, Void>() {
                        @Override
                        protected Void doInBackground(Void... params) {
                            try {
                                watchtimeToken = auth.addToHistory(account, currentVideoId);
                            } catch (Exception e) {
                                e.printStackTrace();
                            }
                            watchtimeReady = true;
                            return null;
                        }
                    }.execute();
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void updateWatchtimeIfChanged(int positionMs, boolean isFinal) {
        if (positionMs > 0 && positionMs != lastWatchtimePosition) {
            lastWatchtimePosition = positionMs;
            updateWatchtime(positionMs, isFinal);
        }
    }

    public void updateWatchtimeForce(int positionMs, boolean isFinal) {
        lastWatchtimePosition = positionMs;
        updateWatchtime(positionMs, isFinal);
    }

    /**
     * Sends a watchtime update for the current video in the background.
     * Only the final report is sent (on completion/pause); there is no
     * periodic reporting during playback.
     *
     * @param positionMs current video position in milliseconds
     * @param isFinal true if this is the final report (pause/completion)
     */
    private void updateWatchtime(final int positionMs, final boolean isFinal) {
        try {
            if (!AuthManager.getInstance().isLoggedIn()) return;
            final Account account = AuthManager.getInstance().getAccount();
            final Auth auth = AuthManager.getInstance().getAuth();
            if (account == null || auth == null) return;
            final String currentVideoId = session.getVideoId();
            if (currentVideoId == null || currentVideoId.length() == 0) return;
            if (!watchtimeReady) return;
            final String token = watchtimeToken;
            final String id = currentVideoId;
            new LegacyTask<Void, Void, Void>() {
                @Override
                protected Void doInBackground(Void... params) {
                    try {
                        auth.updateWatchtime(account, id, positionMs, token, isFinal);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                    return null;
                }
            }.execute();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * Shows or hides auth-gated controls and kicks off background loads
     * for the current rating and subscription state.
     */
    public void setupUI() {
        Video video = session.getVideo();
        String videoId = session.getVideoId();
        if (likeButton == null) {
            likeButton = (Button) activity.findViewById(R.id.like);
        }
        if (dislikeButton == null) {
            dislikeButton = activity.findViewById(R.id.dislike);
        }
        if (subscribeButton == null) {
            subscribeButton = (Button) activity.findViewById(R.id.subscribe);
        }
        boolean loggedIn = isAuthorized();
        if (subscribeButton != null) {
            boolean showSubscribe = loggedIn && video != null
                    && video.channelId != null && video.channelId.length() > 0;
            subscribeButton.setVisibility(showSubscribe ? View.VISIBLE : View.GONE);
        }
        updateLikeDislikeUI();
        updateSubscribeUI();
        if (loggedIn && video != null && !authStateLoaded) {
            authStateLoaded = true;
            if (videoId != null && videoId.length() > 0) {
                loadRatingTask = new LoadRatingTask();
                loadRatingTask.execute(videoId);
            }
            if (video.channelId != null && video.channelId.length() > 0) {
                if (subscribeButton != null) subscribeButton.setEnabled(false);
                loadSubscriptionTask = new LoadSubscriptionTask();
                loadSubscriptionTask.execute(video.channelId);
            }
        } else if (!loggedIn) {
            currentRating = 0;
            isSubscribedState = false;
            authStateLoaded = false;
            updateLikeDislikeUI();
            updateSubscribeUI();
        }
    }

    /**
     * Updates like/dislike icons from the current rating.
     * Like is a Button with drawableLeft, dislike is an ImageButton with src.
     */
    private void updateLikeDislikeUI() {
        if (likeButton == null) {
            likeButton = (Button) activity.findViewById(R.id.like);
        }
        if (dislikeButton == null) {
            dislikeButton = activity.findViewById(R.id.dislike);
        }
        if (likeButton != null) {
            int likeRes = currentRating == 1 ? R.drawable.ic_liked : R.drawable.ic_like;
            try {
                Drawable likeDrawable = activity.getResources().getDrawable(likeRes);
                likeDrawable.setBounds(0, 0, likeDrawable.getIntrinsicWidth(), likeDrawable.getIntrinsicHeight());
                likeButton.setCompoundDrawables(likeDrawable, null, null, null);
            } catch (Exception ignored) {}
        }
        if (dislikeButton instanceof ImageView) {
            try {
                ((ImageView) dislikeButton).setImageResource(R.drawable.ic_dislike);
            } catch (Exception ignored) {}
        }
    }

    /**
     * Enables or disables both rating buttons to prevent race conditions.
     */
    private void setRatingButtonsEnabled(boolean enabled) {
        if (likeButton != null) likeButton.setEnabled(enabled);
        if (dislikeButton != null) dislikeButton.setEnabled(enabled);
    }

    /**
     * Shows the currently displayed like count on the like button.
     * Counts of 0 or less mean the amount is unknown, so the text is left alone.
     */
    private void updateLikeCountUI() {
        if (likeButton == null) {
            likeButton = (Button) activity.findViewById(R.id.like);
        }
        if (likeButton == null || displayedLikes <= 0) return;
        try {
            likeButton.setText(Utils.formatNumber(activity, displayedLikes));
        } catch (Exception ignored) {}
    }

    /**
     * Updates the subscribe button text from the current subscription state.
     */
    private void updateSubscribeUI() {
        if (subscribeButton == null) {
            subscribeButton = (Button) activity.findViewById(R.id.subscribe);
        }
        if (subscribeButton != null) {
            subscribeButton.setText(isSubscribedState ? R.string.subscribed : R.string.subscribe);
        }
    }

    private class LoadRatingTask extends LegacyTask<String, Void, Integer> {
        @Override
        protected Integer doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                Account account = AuthManager.getInstance().getAccount();
                Auth auth = AuthManager.getInstance().getAuth();
                if (account == null || auth == null) return null;
                return auth.getRating(account, params[0]);
            } catch (Exception e) {
                e.printStackTrace();
                return null;
            }
        }

        @Override
        protected void onPostExecute(Integer result) {
            if (isCancelled()) return;
            if (result != null) {
                int rating = result;
                if (rating != 1 && rating != -1) rating = 0;
                currentRating = rating;
                updateLikeDislikeUI();
            }
        }
    }

    private class RateVideoTask extends LegacyTask<String, Void, Boolean> {
        private final int targetRating;

        RateVideoTask(int targetRating) {
            this.targetRating = targetRating;
        }

        @Override
        protected void onPreExecute() {
            ratingTaskRunning = true;
            setRatingButtonsEnabled(false);
        }

        @Override
        protected Boolean doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                Account account = AuthManager.getInstance().getAccount();
                Auth auth = AuthManager.getInstance().getAuth();
                if (account == null || auth == null) return null;
                auth.rateVideo(account, params[0], targetRating);
                return Boolean.TRUE;
            } catch (Exception e) {
                e.printStackTrace();
                return Boolean.FALSE;
            }
        }

        @Override
        protected void onPostExecute(Boolean success) {
            if (isCancelled()) return;
            ratingTaskRunning = false;
            if (success != null && success) {
                boolean wasLiked = currentRating == 1;
                currentRating = targetRating;
                if (displayedLikes > 0 && wasLiked != (targetRating == 1)) {
                    displayedLikes += targetRating == 1 ? 1 : -1;
                }
                updateLikeDislikeUI();
                updateLikeCountUI();
            } else if (success != null) {
                Toast.makeText(activity, R.string.rating_failed, Toast.LENGTH_SHORT).show();
            }
            setRatingButtonsEnabled(true);
        }

        @Override
        protected void onCancelled() {
            ratingTaskRunning = false;
            setRatingButtonsEnabled(true);
        }
    }

    private class LoadSubscriptionTask extends LegacyTask<String, Void, Boolean> {
        @Override
        protected void onPreExecute() {
            if (subscribeButton != null) subscribeButton.setEnabled(false);
        }

        @Override
        protected Boolean doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                Account account = AuthManager.getInstance().getAccount();
                Auth auth = AuthManager.getInstance().getAuth();
                if (account == null || auth == null) return null;
                return auth.isSubscribed(account, params[0]) ? Boolean.TRUE : Boolean.FALSE;
            } catch (Exception e) {
                e.printStackTrace();
                return null;
            }
        }

        @Override
        protected void onPostExecute(Boolean result) {
            if (isCancelled()) return;
            if (result != null) {
                isSubscribedState = result;
                updateSubscribeUI();
            }
            if (subscribeButton != null && !subscriptionTaskRunning) subscribeButton.setEnabled(true);
        }

        @Override
        protected void onCancelled() {
            if (subscribeButton != null && !subscriptionTaskRunning) subscribeButton.setEnabled(true);
        }
    }

    private class SubscribeTask extends LegacyTask<String, Void, Boolean> {
        private final boolean targetSubscribe;

        SubscribeTask(boolean targetSubscribe) {
            this.targetSubscribe = targetSubscribe;
        }

        @Override
        protected void onPreExecute() {
            subscriptionTaskRunning = true;
            if (subscribeButton != null) subscribeButton.setEnabled(false);
        }

        @Override
        protected Boolean doInBackground(String... params) {
            try {
                if (isCancelled()) return null;
                Account account = AuthManager.getInstance().getAccount();
                Auth auth = AuthManager.getInstance().getAuth();
                if (account == null || auth == null) return null;
                auth.manageSubscription(account, params[0], targetSubscribe);
                return Boolean.TRUE;
            } catch (Exception e) {
                e.printStackTrace();
                return Boolean.FALSE;
            }
        }

        @Override
        protected void onPostExecute(Boolean success) {
            if (isCancelled()) return;
            subscriptionTaskRunning = false;
            if (success != null && success) {
                isSubscribedState = targetSubscribe;
                updateSubscribeUI();
            } else if (success != null) {
                Toast.makeText(activity, R.string.subscription_failed, Toast.LENGTH_SHORT).show();
            }
            if (subscribeButton != null) subscribeButton.setEnabled(true);
        }

        @Override
        protected void onCancelled() {
            subscriptionTaskRunning = false;
            if (subscribeButton != null) subscribeButton.setEnabled(true);
        }
    }
}