package io.github.gohoski.notpipe.util;

import android.content.Context;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import cc.nnproject.json.JSON;
import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;
import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.Utils;
import io.github.gohoski.notpipe.api.Manager;
import io.github.gohoski.notpipe.config.Config;
import io.github.gohoski.notpipe.config.ConfigManager;
import io.github.gohoski.notpipe.http.HttpClient;
import io.github.gohoski.notpipe.http.HttpRequest;
import io.github.gohoski.notpipe.ui.Loading;

/**
 * Created by Qwen on 2026.
 * Utility class for updating API instances from a remote URL.
 */
public class InstancesUpdater {

    private final Context context;
    private final Config config;
    private final OnInstancesUpdatedListener listener;

    public InstancesUpdater(Context context, OnInstancesUpdatedListener listener) {
        this.context = context;
        this.config = ConfigManager.getInstance().getConfig();
        this.listener = listener;
    }

    /**
     * Updates instances from the configured URL.
     * Shows a loading dialog and toast messages for errors.
     */
    public void updateInstances() {
        new UpdateInstancesTask().execute();
    }

    /**
     * Callback interface for when an instance update finishes.
     */
    public interface OnInstancesUpdatedListener {
        void onInstancesUpdated(boolean success);
    }

    private class UpdateInstancesTask extends LegacyTask<Void, Void, Boolean> {
        private Loading load;
        private Exception error;

        @Override
        protected void onPreExecute() {
            load = new Loading(context, R.string.updating_instances);
        }

        @Override
        protected Boolean doInBackground(Void... params) {
            try {
                String updateUrl = config.getInstancesUpdateUrl();
                if (!Utils.isValidHttpUrl(updateUrl)) {
                    throw new IOException("Invalid instances update URL");
                }
                JSONObject obj;
                try {
                    obj = JSON.getObject(HttpClient.executeToString(new HttpRequest(updateUrl)));
                } catch (RuntimeException e) {
                    throw createIOException("Malformed instances response", e);
                }
                if (obj == null) {
                    throw new IOException("Empty instances response");
                }

                List<String> invidious = readInstanceList(obj, "invidious", true, false);
                List<String> yt2009 = readInstanceList(obj, "yt2009", true, false);
                List<String> piped = readInstanceList(obj, "piped", true, true);
                List<String> ytApiLegacy = readInstanceList(obj, "ytapilegacy", true, false);
                List<String> typeType = readInstanceList(obj, "typetype", false, false);

                config.setInvidiousInstances(invidious);
                config.setYt2009Instances(yt2009);
                config.setPipedInstances(piped);
                config.setYtApiLegacyInstances(ytApiLegacy);
                if (typeType != null) {
                    config.setTypeTypeInstances(typeType);
                }
                config.setLastUpdate(System.currentTimeMillis());
                ConfigManager.getInstance().saveConfig(config);

                Manager.getInstance().reloadInstances();
                return Boolean.TRUE;
            } catch (Exception e) {
                error = e;
                return Boolean.FALSE;
            }
        }

        @Override
        protected void onPostExecute(Boolean success) {
            if (load != null) {
                load.dismiss();
            }
            boolean updated = Boolean.TRUE.equals(success);
            if (!updated) {
                String message = Utils.getErrorMessage(error, "Unknown error");
                Toast.makeText(context, context.getString(R.string.update_failed, message), Toast.LENGTH_LONG).show();
            }
            if (listener != null) {
                listener.onInstancesUpdated(updated);
            }
        }

        @Override
        protected void onCancelled() {
            if (load != null) {
                load.dismiss();
            }
        }
    }

    /**
     * Parses and validates an instance array from the remote JSON document.
     * Invalid entries are skipped; required arrays must be present but may be
     * empty. Returns null for missing optional arrays.
     */
    private List<String> readInstanceList(JSONObject obj, String key, boolean required, boolean piped) throws IOException {
        JSONArray array;
        try {
            array = obj.getNullableArray(key);
        } catch (RuntimeException e) {
            throw createIOException("Invalid '" + key + "' list", e);
        }
        if (array == null) {
            if (required) {
                throw new IOException("Missing '" + key + "' list");
            }
            return null;
        }
        List<String> result = new ArrayList<String>();
        for (int i = 0; i < array.size(); i++) {
            String raw;
            try {
                raw = array.getString(i);
            } catch (RuntimeException e) {
                throw createIOException("Invalid entry in '" + key + "' list", e);
            }
            String entry = Utils.normalizeInstanceEntry(raw, piped);
            if (entry.length() > 0) {
                result.add(entry);
            }
        }
        return result;
    }

    private static IOException createIOException(String message, Throwable cause) {
        IOException error = new IOException(message);
        error.initCause(cause);
        return error;
    }
}
