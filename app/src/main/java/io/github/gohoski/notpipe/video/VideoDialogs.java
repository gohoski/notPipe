package io.github.gohoski.notpipe.video;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.gohoski.notpipe.NotPipe;
import io.github.gohoski.notpipe.R;
import io.github.gohoski.notpipe.api.Manager;
import io.github.gohoski.notpipe.api.VideoStream;
import io.github.gohoski.notpipe.config.Config;
import io.github.gohoski.notpipe.config.ConfigManager;
import io.github.gohoski.notpipe.data.Video;

/**
 * Created by Gleb on 25.12.2026.
 */

public final class VideoDialogs {
    public interface ShareActionListener {
        void onDownloadRequested();
    }

    public interface InstanceSelectedListener {
        void onInstanceSelected(Manager.InstanceInfo info);
    }

    public interface QualitySelectedListener {
        void onQualitySelected(String selectedQuality);
    }

    public interface DownloadOptionsListener {
        void onStartDownload(String quality, VideoStream pinnedInstance);
    }

    private VideoDialogs() {}

    public static void showDescriptionDialog(Context context, Video video) {
        if (video == null) return;
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(15, 15, 15, 15);

        TextView viewsAndDate = new TextView(context);
        viewsAndDate.setText(context.getString(R.string.views, NumberFormat.getNumberInstance().format(video.views))
                + "   " + DateFormat.getDateInstance(DateFormat.LONG, Locale.getDefault()).format(video.publishedAt));
        viewsAndDate.setTypeface(null, Typeface.BOLD);
        viewsAndDate.setPadding(0, 0, 0, 10);
        layout.addView(viewsAndDate);

        TextView desc = new TextView(context);
        desc.setText(video.description);
        desc.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        layout.addView(desc);

        ScrollView scroll = new ScrollView(context);
        scroll.addView(layout);

        new AlertDialog.Builder(context).setTitle(R.string.desc).setView(scroll).show();
    }

    public static void showInstancePickerDialog(Context context, final InstanceSelectedListener listener) {
        List<Manager.InstanceInfo> instances = Manager.getInstance().videoInstancesInfo();
        if (instances.isEmpty()) return;
        final List<Object> dialogItems = new ArrayList<Object>();
        Config config = ConfigManager.getInstance().getConfig();
        String preferredQuality = config.getPreferredQuality();
        String currentApiType = "";
        for (int i = 0; i < instances.size(); i++) {
            Manager.InstanceInfo info = instances.get(i);
            if (!info.name.equals(currentApiType)) {
                currentApiType = info.name;
                if (!info.supportsAllQualities && !"360".equals(preferredQuality)) {
                    dialogItems.add(currentApiType + " (360p)");
                } else {
                    dialogItems.add(currentApiType);
                }
            }
            dialogItems.add(info);
        }

        new AlertDialog.Builder(context)
                .setTitle(R.string.select_ins)
                .setAdapter(buildInstanceAdapter(context, dialogItems), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Object selected = dialogItems.get(which);
                        if (selected instanceof Manager.InstanceInfo) {
                            listener.onInstanceSelected((Manager.InstanceInfo) selected);
                        }
                    }
                }).show();
    }

    public static void showShareMenuDialog(final Context context, final String videoId, final Video video,
                                           final ShareActionListener listener) {
        final String[] options = new String[] {
                context.getString(R.string.copy_link),
                context.getString(R.string.download),
                context.getString(R.string.share)
        };

        new AlertDialog.Builder(context)
                .setTitle(R.string.share_menu_title)
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        switch (which) {
                            case 0: // Copy link
                                copyVideoLink(context, videoId);
                                break;
                            case 1: // Download
                                listener.onDownloadRequested();
                                break;
                            case 2: // Share in apps
                                shareVideoIntent(context, videoId, video);
                                break;
                        }
                    }
                })
                .show();
    }

    @SuppressWarnings("deprecation")
    private static void copyVideoLink(Context context, String videoId) {
        String url = "https://youtu.be/" + videoId;
        // android.text.ClipboardManager is compatible from Android 1.5 all the way to modern Android
        android.text.ClipboardManager clipboard = (android.text.ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setText(url);
            Toast.makeText(context, R.string.link_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private static void shareVideoIntent(Context context, String videoId, Video video) {
        try {
            context.startActivity(Intent.createChooser(
                    new Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/" + videoId)
                            .putExtra(Intent.EXTRA_SUBJECT, video != null ? video.title : ""),
                    context.getString(R.string.share)));
        } catch (ActivityNotFoundException ignored) {}
    }

    /**
     * Renders quality options selection dialog. Includes warning prompts for high quality choices
     * and duration restriction validations based on standard player behavior.
     */
    public static void showQualityDialog(final Context context, Video video,
                                         final QualitySelectedListener listener) {
        if (video == null) {
            Toast.makeText(context, R.string.wait_for_load, Toast.LENGTH_SHORT).show();
            return;
        }

        final Config config = ConfigManager.getInstance().getConfig();
        if (video.length > 3600 && !config.isAllowLongHqVideos()) {
            Toast.makeText(context, R.string.long_360, Toast.LENGTH_LONG).show();
            return;
        }
        String currentQuality = config.getPreferredQuality();
        if (currentQuality == null) {
            currentQuality = "360";
        }

        final String[] displayQualities = context.getResources().getStringArray(R.array.qualities);
        final String[] qualities = new String[displayQualities.length];
        for (int i = 0; i < displayQualities.length; i++) {
            qualities[i] = displayQualities[i].replace("p", "");
        }

        int checkedItem = 0;
        for (int i = 0; i < qualities.length; i++) {
            if (qualities[i].equals(currentQuality)) {
                checkedItem = i;
                break;
            }
        }

        new AlertDialog.Builder(context)
                .setTitle(R.string.select_quality)
                .setSingleChoiceItems(displayQualities, checkedItem, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        final String selectedQuality = qualities[which];
                        if (selectedQuality.equals(config.getPreferredQuality())) return; // Avoid unnecessary reloads if selecting the same quality

                        if ("1080".equals(selectedQuality)) {
                            new AlertDialog.Builder(context)
                                    .setTitle(android.R.string.dialog_alert_title)
                                    .setMessage(R.string.experimental_1080)
                                    .setPositiveButton(android.R.string.yes, new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int w) {
                                            listener.onQualitySelected(selectedQuality);
                                        }
                                    })
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show();
                        } else {
                            listener.onQualitySelected(selectedQuality);
                        }
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    /**
     * Renders the download options dialog: a folder path input persisted into the
     * configuration, quality spinner, and an instance picker button that opens a selection dialog.
     */
    public static void showDownloadOptionsDialog(final Context context, Video video,
                                                 VideoStream currentStream, final DownloadOptionsListener listener) {
        if (video == null) {
            Toast.makeText(context, R.string.wait_for_load, Toast.LENGTH_SHORT).show();
            return;
        }

        final Config config = ConfigManager.getInstance().getConfig();
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 16, context.getResources().getDisplayMetrics());

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(pad, pad / 2, pad, 0);

        TextView folderLabel = new TextView(context);
        folderLabel.setText(R.string.download_folder);
        folderLabel.setTypeface(null, Typeface.BOLD);
        folderLabel.setPadding(0, pad / 2, 0, 0);
        layout.addView(folderLabel);

        String savedFolder = config.getDownloadFolder();
        if (savedFolder == null || savedFolder.trim().length() == 0) {
            savedFolder = Config.DEFAULT_DOWNLOAD_FOLDER;
        }
        final EditText folderEdit = new EditText(context);
        folderEdit.setSingleLine(true);
        folderEdit.setText(savedFolder);
        folderEdit.setSelection(savedFolder.length());
        layout.addView(folderEdit);

        final String[] displayQualities = context.getResources().getStringArray(R.array.qualities);
        final String[] qualities = new String[displayQualities.length];
        for (int i = 0; i < displayQualities.length; i++) {
            qualities[i] = displayQualities[i].replace("p", "");
        }

        LinearLayout qualityRow = new LinearLayout(context);
        qualityRow.setOrientation(LinearLayout.HORIZONTAL);
        qualityRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView qualityLabel = new TextView(context);
        qualityLabel.setText(R.string.video_quality);
        qualityLabel.setTypeface(null, Typeface.BOLD);
        qualityLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        qualityRow.addView(qualityLabel);
        final Spinner qualitySpinner = new Spinner(context);
        ArrayAdapter<CharSequence> qualityAdapter = ArrayAdapter.createFromResource(context, R.array.qualities, android.R.layout.simple_spinner_item);
        qualityAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        qualitySpinner.setAdapter(qualityAdapter);
        setSpinnerSelection(qualitySpinner, config.getPreferredQuality() + "p");
        qualityRow.addView(qualitySpinner, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        layout.addView(qualityRow);

        final List<Manager.InstanceInfo> instances = Manager.getInstance().videoInstancesInfo();
        final List<Object> instanceItems = new ArrayList<Object>();
        Manager.InstanceInfo autoEntry = new Manager.InstanceInfo();
        autoEntry.host = context.getString(R.string.auto);
        instanceItems.add(autoEntry);
        String currentApiType = "";
        for (int i = 0; i < instances.size(); i++) {
            Manager.InstanceInfo info = instances.get(i);
            if (!info.name.equals(currentApiType)) {
                currentApiType = info.name;
                instanceItems.add(currentApiType);
            }
            instanceItems.add(info);
        }

        int initialPos = resolvePinnedInstancePosition(instanceItems, currentStream);
        final Manager.InstanceInfo[] selectedInstance = new Manager.InstanceInfo[] {
                (Manager.InstanceInfo) instanceItems.get(initialPos)
        };

        LinearLayout instanceRow = new LinearLayout(context);
        instanceRow.setOrientation(LinearLayout.HORIZONTAL);
        instanceRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView instanceLabel = new TextView(context);
        instanceLabel.setText(R.string.instance);
        instanceLabel.setTypeface(null, Typeface.BOLD);
        instanceLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        instanceRow.addView(instanceLabel);

        final Button instanceButton = new Button(context);
        instanceButton.setText(selectedInstance[0].host);
        instanceButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(context)
                        .setTitle(R.string.select_ins)
                        .setAdapter(buildInstanceAdapter(context, instanceItems), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                Object selected = instanceItems.get(which);
                                if (selected instanceof Manager.InstanceInfo) {
                                    selectedInstance[0] = (Manager.InstanceInfo) selected;
                                    instanceButton.setText(selectedInstance[0].host);
                                }
                            }
                        })
                        .show();
            }
        });
        instanceRow.addView(instanceButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        layout.addView(instanceRow);

        final Button confirmButton = new Button(context);
        confirmButton.setText(android.R.string.ok);
        layout.addView(confirmButton);

        ScrollView scroll = new ScrollView(context);
        scroll.addView(layout);

        AlertDialog.Builder builder = new AlertDialog.Builder(context)
                .setTitle(R.string.download)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialogInterface, int i) {}
                });
        final AlertDialog dialog = builder.create();
        dialog.show();

        confirmButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String path = folderEdit.getText().toString().trim();
                if (path.length() == 0 || !path.startsWith("/")) {
                    Toast.makeText(context, R.string.invalid_path, Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!path.equals(config.getDownloadFolder())) {
                    config.setDownloadFolder(path);
                    ConfigManager.getInstance().saveConfig(config);
                }
                String selectedQuality = qualities[qualitySpinner.getSelectedItemPosition()];
                VideoStream pinnedInstance = selectedInstance[0] != null ? selectedInstance[0].instance : null;
                dialog.dismiss();
                listener.onStartDownload(selectedQuality, pinnedInstance);
            }
        });
    }

    private static BaseAdapter buildInstanceAdapter(final Context context, final List<Object> items) {
        return new BaseAdapter() {
            @Override
            public int getCount() {
                return items.size();
            }

            @Override
            public Object getItem(int position) {
                return items.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public boolean isEnabled(int position) {
                return items.get(position) instanceof Manager.InstanceInfo;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                Object item = items.get(position);
                TextView textView = new TextView(context);
                int padding = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12, context.getResources().getDisplayMetrics());
                if (item instanceof String) {
                    textView.setText((String) item);
                    textView.setPadding(padding, padding, padding, padding / 2);
                    textView.setTypeface(null, Typeface.BOLD);
                    textView.setTextColor(Color.WHITE);
                    textView.setBackgroundColor(Color.DKGRAY);
                    textView.setTextSize(12);
                } else {
                    Manager.InstanceInfo info = (Manager.InstanceInfo) item;
                    textView.setText(info.host);
                    textView.setPadding(padding * 2, padding, padding, padding);
                    textView.setTextSize(16);
                    if (NotPipe.SDK < 11) textView.setTextColor(Color.BLACK);
                }
                return textView;
            }
        };
    }

    /**
     * Finds the dropdown index of the stream instance currently serving this video,
     * falling back to the leading synthetic "Auto" entry. Heading rows are skipped.
     */
    private static int resolvePinnedInstancePosition(List<Object> items, VideoStream currentStream) {
        String currentHost = currentStream != null ? currentStream.getHost() : null;
        int fallback = 0;
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (!(item instanceof Manager.InstanceInfo)) continue;
            Manager.InstanceInfo info = (Manager.InstanceInfo) item;
            if (info.instance == null) {
                fallback = i;
            } else if (currentHost != null && currentHost.equals(info.host)) {
                return i;
            }
        }
        return fallback;
    }

    private static void setSpinnerSelection(Spinner spinner, String value) {
        for (int i = 0; i < spinner.getCount(); i++) {
            if (spinner.getItemAtPosition(i).toString().equals(value)) {
                spinner.setSelection(i);
                return;
            }
        }
    }
}