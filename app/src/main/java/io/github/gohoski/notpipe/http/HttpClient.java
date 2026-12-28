package io.github.gohoski.notpipe.http;

import android.util.Log;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

import io.github.gohoski.notpipe.BuildConfig;
import io.github.gohoski.notpipe.NotPipe;
import io.github.gohoski.notpipe.Utils;

/**
 * Created by Gleb on 21.08.2025.
 * HTTP Client
 */
public class HttpClient {
    public static final String USER_AGENT = "notPipe/" + BuildConfig.VERSION_NAME + " (https://github.com/gohoski/notPipe)";
    private static final int TIMEOUT = 15000;
    public static final int VIDEO_TIMEOUT = 60000;
    public static final int CONVERSION_TIMEOUT = 90000;

    public interface DownloadProgressListener {
        /**
         * Invoked to publish downloaded bytes progression.
         * @return true to continue downloading, false to abort and clean up.
         */
        boolean onProgress(long bytesDownloaded, long totalBytes);
    }

    public static InputStream execute(HttpRequest request) throws IOException {
        return execute(request, TIMEOUT);
    }

    /**
     * Executes an HTTP request with a custom timeout
     * @param request The request to execute
     * @param timeout Timeout in milliseconds
     * @return InputStream with the response
     * @throws IOException If there's an error executing the request
     */
    public static InputStream execute(HttpRequest request, int timeout) throws IOException {
        return execute(request, timeout, 0);
    }

    private static InputStream execute(HttpRequest request, int timeout, int retryCount) throws IOException {
        Utils.waitForConnection(NotPipe.getAppContext());
        HttpURLConnection connection = null;
        try {
            URL url = new URL(request.getBaseUrl() + request.getEndpoint());
            Log.d("HttpClient", url.toString());
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod(request.getMethod());
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(timeout);

            connection.setRequestProperty("User-Agent", USER_AGENT);

            // Apply all custom headers from HttpRequest
            for (Map.Entry<String, String> entry : request.getHeaders().entrySet()) {
                connection.setRequestProperty(entry.getKey(), entry.getValue());
            }

            // Write POST/PUT body if present
            if (request.getBody() != null && request.getBody().length() > 0) {
                connection.setDoOutput(true);
                if (!request.getHeaders().containsKey("Content-Type"))
                    connection.setRequestProperty("Content-Type", "application/json");
                byte[] postData = request.getBody().getBytes("UTF-8");
                connection.setFixedLengthStreamingMode(postData.length);
                OutputStream os = connection.getOutputStream();
                os.write(postData);
                os.flush();
                os.close();
            }

            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException e) {
                String msg = e.getMessage();
                if (msg != null && msg.toLowerCase().contains("authentication challenge")) {
                    String errorBody = null;
                    try { errorBody = streamToString(connection.getErrorStream()); } catch (Exception ignored) {}
                    connection.disconnect();
                    throw new HttpException(401, "HTTP 401 " + url + " (authentication challenge is null)", errorBody);
                }
                throw e;
            }

            // If the socket was dropped by the server or connection pool, retry once with full request data
            if (status == -1) {
                connection.disconnect();
                if (retryCount < 1) {
                    Log.w("HttpClient", "Received HTTP -1 (stale connection), retrying request: " + url);
                    return execute(request, timeout, retryCount + 1);
                }
                throw new HttpException(-1, "HTTP -1 (Connection dropped or invalid response) " + url, null);
            }

            if (status >= 200 && status < 300) {
                return new ConnectionInputStream(connection.getInputStream(), connection, status);
            } else {
                InputStream errorStream = connection.getErrorStream();
                String errorBody = streamToString(errorStream);
                connection.disconnect();
                throw new HttpException(status, "HTTP " + status + " " + url, errorBody);
            }
        } catch (IOException e) {
            if (e instanceof HttpException) {
                throw e;
            }
            if (connection != null) {
                connection.disconnect();
            }
            throw e;
        }
    }

    /**
     * Probes the request and returns the final HTTP status code without reading
     * the response body. Redirects are followed like a normal GET request and
     * the connection is closed immediately after the headers are received.
     *
     * @param request The request to probe (for example a Range-limited GET)
     * @param timeout Read timeout in milliseconds
     * @return The HTTP status code (always in the 2xx range on success)
     * @throws HttpException when the server responds with a non-2xx status
     * @throws IOException on network errors
     */
    public static int probeStatus(HttpRequest request, int timeout) throws IOException {
        InputStream in = null;
        try {
            in = execute(request, timeout);
            if (in instanceof ConnectionInputStream) {
                return ((ConnectionInputStream) in).getStatusCode();
            }
            return 200;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Executes the API request and returns the response body as a String
     *
     * @param request The API request to execute
     * @return The response body as a String
     * @throws HttpException If there's an error executing the request
     */
    @SuppressWarnings("ConstantConditions")
    public static String executeToString(HttpRequest request) throws IOException {
        return executeToString(request, TIMEOUT);
    }

    /**
     * Executes the API request with custom timeout and returns the response body as a String
     *
     * @param request The API request to execute
     * @param timeout Timeout in milliseconds
     * @return The response body as a String
     * @throws HttpException If there's an error executing the request
     */
    @SuppressWarnings("ConstantConditions")
    public static String executeToString(HttpRequest request, int timeout) throws IOException {
        InputStream in = null;
        try {
            in = execute(request, timeout);
            return streamToString(in);
        } catch (HttpException e) {
            // If the server threw a 4xx/5xx but handed us a structured JSON error payload,
            // return it as a normal String so the API classes can extract "error" or "message".
            String body = e.getResponseBody();
            if (body != null) body = body.trim();
            if (body != null && body.startsWith("{") && body.endsWith("}")) {
                return body;
            }
            throw e;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Makes a GET request and returns the redirect URL from the Location header.
     *
     * @param baseUrl The base URL
     * @param urlString The URL path to request
     * @return The redirect URL from the Location header
     * @throws IOException If there's an error making the request
     */
    public static String getRedirectUrl(String baseUrl, String urlString) throws IOException {
        return getRedirectUrl(baseUrl, urlString, 40000);
    }

    /**
     * Makes a GET request and returns the redirect URL from the Location header with custom timeout.
     *
     * @param baseUrl The base URL
     * @param urlString The URL path to request
     * @param timeout Timeout in milliseconds
     * @return The redirect URL from the Location header
     * @throws IOException If there's an error making the request
     */
    public static String getRedirectUrl(String baseUrl, String urlString, int timeout) throws IOException {
        Utils.waitForConnection(NotPipe.getAppContext());
        HttpURLConnection connection = null;
        try {
            URL url = new URL(baseUrl+urlString);
            Log.d("HttpClient", url.toString());
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(timeout);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setInstanceFollowRedirects(false);
            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException e) {
                String msg = e.getMessage();
                if (msg != null && msg.toLowerCase().indexOf("authentication challenge") != -1) {
                    throw new HttpException(401, "HTTP 401 " + url + " (authentication challenge is null)", null);
                }
                throw e;
            }
            if (status == 404) {
                throw new FileNotFoundException("Video quality not available (HTTP 404)");
            }
            if (status >= 400) {
                String errorBody = null;
                try { errorBody = streamToString(connection.getErrorStream()); } catch (Exception ignored) {}
                throw new HttpException(status, "HTTP " + status + " " + url, errorBody);
            }
            String loc = connection.getHeaderField("Location");
            if (loc == null || loc.trim().length() == 0)
                throw new IOException("No video url returned");
            loc = loc.trim();
            String resultUrl;
            if (loc.regionMatches(true, 0, "http://", 0, 7) || loc.regionMatches(true, 0, "https://", 0, 8)) {
                resultUrl = loc;
            } else if (loc.startsWith("/")) {
                resultUrl = baseUrl + loc;
            } else {
                resultUrl = baseUrl + "/" + loc;
            }
            if (!Utils.isValidHttpUrl(resultUrl)) {
                throw new IOException("Invalid video URL returned by instance");
            }
            return resultUrl;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Helper method to convert InputStream to String
     */
    private static String streamToString(InputStream is) throws IOException {
        if (is == null) return "";
        InputStreamReader reader = new InputStreamReader(is, "UTF-8");
        StringBuilder sb = new StringBuilder(4096);
        char[] buf = new char[4096];
        int nRead;
        while ((nRead = reader.read(buf, 0, buf.length)) != -1) {
            sb.append(buf, 0, nRead);
        }
        return sb.toString();
    }

    /**
     * Downloads a file from URL and saves it to the specified path.
     * If download fails, the partially downloaded file is deleted.
     *
     * @param urlString The URL to download from
     * @param outputPath The file path to save to
     * @throws IOException If there's an error downloading or saving
     */
    public static void downloadToFile(String urlString, String outputPath) throws IOException {
        downloadToFile(urlString, outputPath, urlString.contains("&codec=") ? CONVERSION_TIMEOUT : VIDEO_TIMEOUT, null);
    }

    /**
     * Downloads a file from URL and saves it to the specified path with progress reporting.
     * If download fails, the partially downloaded file is deleted.
     *
     * @param urlString The URL to download from
     * @param outputPath The file path to save to
     * @param listener Callback for download progress updates
     * @throws IOException If there's an error downloading or saving
     */
    public static void downloadToFile(String urlString, String outputPath, DownloadProgressListener listener) throws IOException {
        downloadToFile(urlString, outputPath, urlString.contains("&codec=") ? CONVERSION_TIMEOUT : VIDEO_TIMEOUT, listener);
    }

    /**
     * Downloads a file from URL and saves it to the specified path with custom timeout and progress reporting.
     * If download fails, the partially downloaded file is deleted.
     *
     * @param urlString The URL to download from
     * @param outputPath The file path to save to
     * @param timeout Timeout in milliseconds
     * @param listener Callback for download progress updates
     * @throws IOException If there's an error downloading or saving
     */
    public static void downloadToFile(String urlString, String outputPath, int timeout, DownloadProgressListener listener) throws IOException {
        HttpRequest request = new HttpRequest(urlString, "");
        InputStream in = null;
        java.io.FileOutputStream fos = null;
        java.io.BufferedOutputStream bout = null;
        java.io.File file = new java.io.File(outputPath);
        boolean success = false;

        // Read in up to 16 KB chunks, collect them into a 64 KB memory buffer before writing to disk
        final int READ_BUFFER_SIZE = 16384;
        final int WRITE_BUFFER_SIZE = 65536;

        try {
            in = execute(request, timeout);
            long totalBytes = -1;
            if (in instanceof ConnectionInputStream) {
                totalBytes = ((ConnectionInputStream) in).getContentLength();
            }
            java.io.File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }

            fos = new java.io.FileOutputStream(file);
            bout = new java.io.BufferedOutputStream(fos, WRITE_BUFFER_SIZE);

            byte[] buffer = new byte[READ_BUFFER_SIZE];
            int bytesRead;
            long bytesDownloaded = 0;

            while ((bytesRead = in.read(buffer, 0, READ_BUFFER_SIZE)) != -1) {
                bout.write(buffer, 0, bytesRead);
                bytesDownloaded += bytesRead;
                if (listener != null) {
                    if (!listener.onProgress(bytesDownloaded, totalBytes)) {
                        throw new IOException("Download aborted by client request.");
                    }
                }
            }

            // Push any remaining bytes from the 64 KB Java buffer out to the file
            bout.flush();
            // Sync file descriptor to ensure data is committed to SD card before returning
            try {
                fos.getFD().sync();
            } catch (Exception ignored) {}

            success = true;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) {}
            }
            if (bout != null) {
                try { bout.close(); } catch (IOException ignored) {}
            } else if (fos != null) {
                try { fos.close(); } catch (IOException ignored) {}
            }
            if (!success && file.exists()) {
                file.delete();
            }
        }
    }
}