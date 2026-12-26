package io.github.gohoski.notpipe.video;

import io.github.gohoski.notpipe.api.Metadata;
import io.github.gohoski.notpipe.config.Config;
import io.github.gohoski.notpipe.config.ConfigManager;
import io.github.gohoski.notpipe.data.Video;

/**
 * Created by Gleb on 26.12.2026.
 * Holds the current video id, metadata, and API instance for a video screen.
 */
public class VideoSession {
    private String videoId;
    private Video video;
    private Metadata api;

    public String getVideoId() {
        return videoId;
    }

    public void setVideoId(String videoId) {
        this.videoId = videoId;
    }

    public Video getVideo() {
        return video;
    }

    public void setVideo(Video video) {
        this.video = video;
    }

    public Metadata getApi() {
        return api;
    }

    public void setApi(Metadata api) {
        this.api = api;
    }

    public Config getConfig() {
        return ConfigManager.getInstance().getConfig();
    }
}
