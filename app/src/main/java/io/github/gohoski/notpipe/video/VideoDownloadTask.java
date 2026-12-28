package io.github.gohoski.notpipe.video;

import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.StatFs;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;

import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.Utils;
import io.github.gohoski.notpipe.api.ContentUnavailableException;
import io.github.gohoski.notpipe.api.InvidiousCompanion;
import io.github.gohoski.notpipe.api.Manager;
import io.github.gohoski.notpipe.api.VideoStream;
import io.github.gohoski.notpipe.config.Config;
import io.github.gohoski.notpipe.data.Video;
import io.github.gohoski.notpipe.http.HttpClient;
import io.github.gohoski.notpipe.util.LegacyTask;

/**
 * Created by Gleb on 25.12.2026.
 */

public class VideoDownloadTask extends LegacyTask<String, Integer, File> {
    private final Context context;
    private final VideoSession session;
    private final String quality;
    private final VideoStream pinnedInstance;

    private ProgressDialog progressDialog;
    private String errorMessage = null;
    private boolean isNoSpaceError = false;

    public VideoDownloadTask(Context context, VideoSession session,
                             String quality, VideoStream pinnedInstance) {
        this.context = context;
        this.session = session;
        this.quality = quality;
        this.pinnedInstance = pinnedInstance;
    }

    @Override
    protected void onPreExecute() {
        progressDialog = new ProgressDialog(context);
        progressDialog.setTitle(context.getString(R.string.download));
        progressDialog.setMessage(context.getString(R.string.resolving_stream));
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progressDialog.setMax(100);
        progressDialog.setIndeterminate(true);
        progressDialog.setCancelable(true);
        progressDialog.setButton(DialogInterface.BUTTON_NEGATIVE, context.getString(android.R.string.cancel), new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                cancel(true);
            }
        });
        progressDialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialog) {
                cancel(true);
            }
        });
        progressDialog.show();
    }

    @Override
    protected File doInBackground(String... params) {
        String targetVideoId = params[0];
        String streamUrl = null;
        Video video = session.getVideo();
        int timeout = VideoPlayerController.getTimeoutForQuality(video, quality, session.getConfig());

        try {
            Utils.waitForConnection(context);

            // 1. Resolve the stream URL
            if (pinnedInstance != null) {
                try {
                    streamUrl = pinnedInstance.getVideoUrl(targetVideoId, quality, timeout);
                } catch (ContentUnavailableException e) {
                    e.printStackTrace();
                    errorMessage = Utils.getErrorMessage(e, context.getString(R.string.content_unavailable));
                    return null;
                } catch (Exception e) {
                    e.printStackTrace();
                    Manager.getInstance().reportInstanceFailure(pinnedInstance, e);
                    errorMessage = context.getString(R.string.download_instance_failed, pinnedInstance.getHost());
                    return null;
                }
            } else if ("360".equals(quality)) {
                if (video != null && video.videoUrl != null && video.videoUrl.length() > 0) {
                    streamUrl = video.videoUrl;
                    if ("Invidious".equals(session.getApi().getName())) {
                        streamUrl = InvidiousCompanion.resolvePlayableUrl(streamUrl, "download(" + targetVideoId + ")");
                    }
                } else {
                    VideoStream stream = Manager.getInstance().resolveVideoStream(session.getApi());
                    if (stream != null) {
                        try {
                            streamUrl = stream.getVideoUrl(targetVideoId, "360", timeout);
                        } catch (Exception e) {
                            Manager.getInstance().reportInstanceFailure(stream, e);
                        }
                    }
                    if (streamUrl == null) {
                        streamUrl = Manager.getInstance().getVideoUrl(targetVideoId, "360", timeout, null);
                    }
                }
            } else {
                streamUrl = Manager.getInstance().getVideoUrl(targetVideoId, quality, timeout, null);
            }

            if (isCancelled() || streamUrl == null) return null;

            // 2. Prepare destination directory & filename
            String folderPath = session.getConfig().getDownloadFolder();
            if (folderPath == null || folderPath.trim().length() == 0 || !folderPath.startsWith("/")) {
                folderPath = Config.DEFAULT_DOWNLOAD_FOLDER;
            }
            File downloadDir = new File(folderPath.trim());
            if (!downloadDir.exists()) downloadDir.mkdirs();

            StatFs stat = new StatFs(downloadDir.getPath());
            long availableSpace = (long) stat.getBlockSize() * (long) stat.getAvailableBlocks();
            if (availableSpace < VideoStorage.MIN_FREE_BYTES) {
                isNoSpaceError = true;
                return null;
            }

            String sanitizedTitle = (video != null && video.title != null)
                    ? video.title.replaceAll("[\\\\/:*?\"<>|]", "_").trim()
                    : targetVideoId;
            if (sanitizedTitle.length() == 0) sanitizedTitle = targetVideoId;

            File destinationFile = new File(downloadDir, sanitizedTitle + "_" + quality + "p.mp4");

            // 3. Download using HttpClient with progress reporting
            HttpClient.downloadToFile(streamUrl, destinationFile.getAbsolutePath(), timeout, new HttpClient.DownloadProgressListener() {
                private long lastUpdateTime = 0;
                private long lastUpdateBytes = 0;

                @Override
                public boolean onProgress(long bytesDownloaded, long totalBytes) {
                    if (isCancelled()) return false;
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
                        publishProgress(percent, speedKB, (int) (bytesDownloaded / 1024));
                        lastUpdateTime = currentTime;
                        lastUpdateBytes = bytesDownloaded;
                    }
                    return true;
                }
            });

            if (isCancelled()) return null;
            return destinationFile;

        } catch (Exception e) {
            e.printStackTrace();
            String rawMessage = e.getMessage();
            if (e instanceof IOException && rawMessage != null &&
                    (rawMessage.toLowerCase().contains("no space left") || rawMessage.contains("ENOSPC"))) {
                isNoSpaceError = true;
            }
            errorMessage = Utils.getErrorMessage(e, context.getString(R.string.download_failed));
            return null;
        }
    }

    @Override
    protected void onProgressUpdate(Integer... values) {
        if (isCancelled() || progressDialog == null || !progressDialog.isShowing()) return;

        if (progressDialog.isIndeterminate()) {
            progressDialog.setIndeterminate(false);
            progressDialog.setMessage(context.getString(R.string.downloading));
        }

        if (values.length >= 2) {
            int percent = values[0];
            int speedKB = values[1];
            if (percent >= 0) {
                progressDialog.setProgress(percent);
                progressDialog.setMessage(context.getString(R.string.download_speed_only, speedKB));
            } else if (values.length >= 3) {
                double downloadedMB = values[2] / 1024.0;
                progressDialog.setMessage(String.format(context.getString(R.string.download_progress_mb), downloadedMB, speedKB));
            }
        }
    }

    @Override
    protected void onPostExecute(File resultFile) {
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }

        if (isNoSpaceError) {
            Toast.makeText(context, R.string.sd_card_space, Toast.LENGTH_LONG).show();
            return;
        }

        if (resultFile != null && resultFile.exists()) {
            Toast.makeText(context, context.getString(R.string.download_complete, resultFile.getName()), Toast.LENGTH_LONG).show();
            // Notify system media scanner so the video appears in the Gallery/Videos app
            try {
                context.sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(resultFile)));
            } catch (Exception ignored) {}
        } else {
            if (errorMessage != null && errorMessage.length() > 0) {
                Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onCancelled() {
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }
    }
}