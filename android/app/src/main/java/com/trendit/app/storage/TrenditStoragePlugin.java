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
        try {
            File file = BackupEngine.createBackup(getContext());
            JSObject result = status();
            result.put("createdFile", file.getName());
            call.resolve(result);
        } catch (Exception error) {
            call.reject("Encrypted backup could not be created.", error);
        }
    }

    @PluginMethod
    public void archiveMessages(PluginCall call) {
        String threadId = call.getString("threadId");
        String messages = call.getString("messages");
        if (threadId == null || messages == null) {
            call.reject("Thread ID and message payload are required.");
            return;
        }
        try {
            BackupEngine.archiveThread(getContext(), threadId, messages);
            call.resolve();
        } catch (Exception error) {
            call.reject("Could not encrypt and save the local message archive.", error);
        }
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
