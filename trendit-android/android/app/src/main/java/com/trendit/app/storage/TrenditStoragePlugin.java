package com.trendit.app.storage;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;

@CapacitorPlugin(name = "TrenditStorage")
public class TrenditStoragePlugin extends Plugin {
    @PluginMethod
    public void initialize(PluginCall call) {
        try {
            BackupEngine.initialize(getContext());
            BackupEngine.scheduleFromPreferences(getContext());
            call.resolve(status());
        } catch (Exception error) {
            call.reject("Could not initialise encrypted Trendit storage.", error);
        }
    }

    @PluginMethod
    public void getBackupSettings(PluginCall call) {
        try {
            BackupEngine.initialize(getContext());
            call.resolve(status());
        } catch (Exception error) {
            call.reject("Could not read Trendit backup settings.", error);
        }
    }

    @PluginMethod
    public void setBackupSettings(PluginCall call) {
        Boolean enabled = call.getBoolean("enabled");
        Integer days = call.getInt("intervalDays");
        if (enabled == null) {
            call.reject("The enabled setting is required.");
            return;
        }
        int interval = days == null ? 1 : days;
        if (interval != 1 && interval != 7 && interval != 30 && interval != 90) {
            call.reject("Backup interval must be 1, 7, 30, or 90 days.");
            return;
        }
        try {
            BackupEngine.initialize(getContext());
            BackupEngine.preferences(getContext()).edit()
                .putBoolean(BackupEngine.KEY_ENABLED, enabled)
                .putInt(BackupEngine.KEY_INTERVAL_DAYS, interval).apply();
            BackupEngine.scheduleFromPreferences(getContext());
            call.resolve(status());
        } catch (Exception error) {
            call.reject("Could not update automatic backup settings.", error);
        }
    }

    @PluginMethod
    public void createBackup(PluginCall call) {
        getBridge().execute(() -> {
            try {
                File file = BackupEngine.createBackup(getContext());
                JSObject result = status();
                result.put("createdFile", file.getName());
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Encrypted backup could not be created.", error);
            }
        });
    }




    @PluginMethod
    public void saveToDownloads(PluginCall call) {
        String url = call.getString("url");
        String requestedName = call.getString("fileName", "trendit_download");
        String fileName = requestedName == null ? "trendit_download" : requestedName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (fileName.isEmpty() || fileName.equals(".") || fileName.equals("..")) fileName = "trendit_download";
        String mimeType = call.getString("mimeType", "application/octet-stream");
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            call.reject("A valid media URL is required.");
            return;
        }
        getBridge().execute(() -> {
            java.net.HttpURLConnection connection = null;
            try {
                connection = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(60000);
                connection.setInstanceFollowRedirects(true);
                connection.connect();
                if (connection.getResponseCode() < 200 || connection.getResponseCode() >= 300)
                    throw new java.io.IOException("Download failed with HTTP " + connection.getResponseCode());
                android.content.ContentValues values = new android.content.ContentValues();
                values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType);
                android.net.Uri collection = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_DOWNLOADS);
                    values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
                    android.net.Uri item = getContext().getContentResolver().insert(collection, values);
                    if (item == null) throw new java.io.IOException("Could not create a Downloads entry.");
                    try (java.io.InputStream input = connection.getInputStream();
                         java.io.OutputStream output = getContext().getContentResolver().openOutputStream(item)) {
                        if (output == null) throw new java.io.IOException("Could not open the Downloads file.");
                        byte[] buffer = new byte[8192]; int n; long total = 0;
                        while ((n = input.read(buffer)) != -1) {
                            total += n;
                            if (total > 500L * 1024L * 1024L) throw new java.io.IOException("Download exceeds the 500 MB limit.");
                            output.write(buffer, 0, n);
                        }
                    } catch (Exception error) {
                        getContext().getContentResolver().delete(item, null, null);
                        throw error;
                    }
                    android.content.ContentValues ready = new android.content.ContentValues();
                    ready.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
                    getContext().getContentResolver().update(item, ready, null, null);
                    JSObject result = new JSObject();
                    result.put("saved", true);
                    result.put("location", "Downloads");
                    call.resolve(result);
                } else {
                    java.io.File folder = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
                    if (!folder.exists() && !folder.mkdirs()) throw new java.io.IOException("Could not access Downloads.");
                    java.io.File destination = new java.io.File(folder, fileName);
                    try (java.io.InputStream input = connection.getInputStream();
                         java.io.FileOutputStream output = new java.io.FileOutputStream(destination)) {
                        byte[] buffer = new byte[8192]; int n; long total = 0;
                        while ((n = input.read(buffer)) != -1) {
                            total += n;
                            if (total > 500L * 1024L * 1024L) throw new java.io.IOException("Download exceeds the 500 MB limit.");
                            output.write(buffer, 0, n);
                        }
                    }
                    JSObject result = new JSObject();
                    result.put("saved", true);
                    result.put("location", "Downloads");
                    call.resolve(result);
                }
            } catch (Exception error) {
                call.reject("Could not save media to Downloads.", error);
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    @PluginMethod
    public void cachePrivateAttachment(PluginCall call) {
        String messageId = call.getString("messageId");
        String url = call.getString("url");
        getBridge().execute(() -> {
            try {
                String path = BackupEngine.cachePrivateAttachment(getContext(), messageId, url);
                JSObject result = new JSObject();
                result.put("saved", true);
                result.put("encrypted", true);
                result.put("fileName", new File(path).getName());
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Could not cache the private attachment securely.", error);
            }
        });
    }

    @PluginMethod
    public void createPortableBackup(PluginCall call) {
        String password = call.getString("password");
        getBridge().execute(() -> {
            try {
                File file = BackupEngine.createPortableBackup(getContext(), password);
                JSObject result = status();
                result.put("createdFile", file.getName());
                result.put("portable", true);
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Portable encrypted backup could not be created.", error);
            }
        });
    }

    @PluginMethod
    public void verifyPortableBackup(PluginCall call) {
        String password = call.getString("password");
        getBridge().execute(() -> {
            try {
                boolean valid = BackupEngine.verifyPortableBackup(getContext(), password);
                JSObject result = new JSObject();
                result.put("valid", valid);
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Backup verification failed. Check the password and backup file.", error);
            }
        });
    }

    @PluginMethod
    public void restorePortableBackup(PluginCall call) {
        String password = call.getString("password");
        getBridge().execute(() -> {
            try {
                BackupEngine.restorePortableBackup(getContext(), password);
                JSObject result = status();
                result.put("restored", true);
                call.resolve(result);
            } catch (Exception error) {
                call.reject("Backup restore failed. Existing messages were not intentionally cleared.", error);
            }
        });
    }

    @PluginMethod
    public void archiveMessages(PluginCall call) {
        String threadId = call.getString("threadId");
        String messages = call.getString("messages");
        if (threadId == null || messages == null) {
            call.reject("Thread ID and message payload are required.");
            return;
        }
        getBridge().execute(() -> {
            try {
                BackupEngine.archiveThread(getContext(), threadId, messages);
                call.resolve();
            } catch (Exception error) {
                call.reject("Could not encrypt and save the local message archive.", error);
            }
        });
    }

    private JSObject status() {
        JSObject result = new JSObject();
        android.content.SharedPreferences prefs = BackupEngine.preferences(getContext());
        File root = BackupEngine.getRoot(getContext());
        result.put("available", true);
        result.put("enabled", prefs.getBoolean(BackupEngine.KEY_ENABLED, true));
        result.put("intervalDays", prefs.getInt(BackupEngine.KEY_INTERVAL_DAYS, 1));
        result.put("lastBackupAt", prefs.getLong(BackupEngine.KEY_LAST_BACKUP, 0));
        result.put("lastBackupFile", prefs.getString(BackupEngine.KEY_LAST_FILE, ""));
        result.put("storagePath", root.getAbsolutePath());
        return result;
    }
}
