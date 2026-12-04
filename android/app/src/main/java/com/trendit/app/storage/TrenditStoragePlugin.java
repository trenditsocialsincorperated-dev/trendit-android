
package com.trendit.app.storage;

import android.app.Activity;
import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Callback;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.WritableMap;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trendit native storage and backup bridge.
 *
 * Exposes encrypted local backup and Google Drive operations
 * to the React Native application.
 */
public final class TrenditStoragePlugin
        extends ReactContextBaseJavaModule {

    private static final String TAG = "TrenditStoragePlugin";

    private final ReactApplicationContext reactContext;
    private final DriveBackupClient driveClient;
    private final ExecutorService executor;

    public TrenditStoragePlugin(
            ReactApplicationContext context
    ) {
        super(context);

        this.reactContext = context;
        this.driveClient = new DriveBackupClient(context);
        this.executor = Executors.newSingleThreadExecutor();
    }

    @NonNull
    @Override
    public String getName() {
        return "TrenditStorage";
    }

    /**
     * Set the Google account used for automatic fallback.
     * Call after successful existing Trendit Google authentication.
     */
    @ReactMethod
    public void setTrenditGoogleAccount(
            String email,
            Promise promise
    ) {

        try {

            if (email == null || email.trim().isEmpty()) {
                promise.reject(
                        "INVALID_EMAIL",
                        "A valid Google account email is required."
                );
                return;
            }

            driveClient.setTrenditGoogleAccount(email.trim());

            promise.resolve(true);

        } catch (Exception e) {
            promise.reject("ACCOUNT_ERROR", e);
        }
    }

    /**
     * Select a dedicated backup account.
     *
     * Authorization must subsequently be completed through
     * the Google Drive consent flow.
     */
    @ReactMethod
    public void setBackupAccount(
            String email,
            Promise promise
    ) {

        try {

            if (email == null || email.trim().isEmpty()) {
                promise.reject(
                        "INVALID_EMAIL",
                        "Backup account email is required."
                );
                return;
            }

            driveClient.setDedicatedBackupAccount(email.trim());

            promise.resolve(true);

        } catch (Exception e) {
            promise.reject("ACCOUNT_ERROR", e);
        }
    }

    /**
     * Clear dedicated account and enable fallback.
     */
    @ReactMethod
    public void useTrenditGoogleAccount(
            Promise promise
    ) {

        try {
            driveClient.clearDedicatedBackupAccount();
            promise.resolve(true);

        } catch (Exception e) {
            promise.reject("ACCOUNT_ERROR", e);
        }
    }

    /**
     * Return the currently selected backup account.
     */
    @ReactMethod
    public void getBackupAccount(Promise promise) {

        try {

            DriveBackupClient.AccountInfo account =
                    driveClient.getSelectedAccount();

            WritableMap result = Arguments.createMap();

            if (account == null) {

                result.putBoolean("configured", false);

            } else {

                result.putBoolean("configured", true);
                result.putString("email", account.email);
                result.putBoolean(
                        "dedicated",
                        account.dedicatedAccount
                );

                result.putString(
                        "source",
                        account.dedicatedAccount
                                ? "dedicated"
                                : "trendit_google"
                );
            }

            promise.resolve(result);

        } catch (Exception e) {
            promise.reject("ACCOUNT_ERROR", e);
        }
    }

    /**
     * Create a local encrypted backup.
     *
     * The source directory must be supplied by the native
     * storage integration, not an arbitrary JS path.
     */
    @ReactMethod
    public void createLocalBackup(
            String password,
            Promise promise
    ) {

        if (!validPassword(password, promise)) {
            return;
        }

        executor.execute(() -> {

            File source = getBackupSourceDirectory();

            File destination = new File(
                    getBackupDirectory(),
                    "trendit-local-" +
                            System.currentTimeMillis() +
                            ".tdrivebackup"
            );

            char[] secret = password.toCharArray();

            try {

                BackupEngine.createBackup(
                        source,
                        destination,
                        secret
                );

                WritableMap result = Arguments.createMap();

                result.putBoolean("success", true);
                result.putString(
                        "fileName",
                        destination.getName()
                );
                result.putString(
                        "location",
                        "private"
                );
                result.putLong(
                        "size",
                        destination.length()
                );

                promise.resolve(result);

            } catch (Exception e) {

                Log.e(TAG, "Local backup failed", e);

                promise.reject(
                        "BACKUP_FAILED",
                        "Unable to create encrypted local backup.",
                        e
                );

            } finally {
                java.util.Arrays.fill(secret, '\0');
            }
        });
    }

    /**
     * Restore a local encrypted backup.
     *
     * This operation should only be called after the app
     * has coordinated database access and stopped active writes.
     */
    @ReactMethod
    public void restoreLocalBackup(
            String fileName,
            String password,
            Promise promise
    ) {

        if (!validPassword(password, promise)) {
            return;
        }

        if (fileName == null ||
                !fileName.matches(
                        "trendit-local-[0-9]+\\.tdrivebackup"
                )) {

            promise.reject(
                    "INVALID_FILE",
                    "Invalid Trendit backup filename."
            );

            return;
        }

        executor.execute(() -> {

            File backup = new File(
                    getBackupDirectory(),
                    fileName
            );

            File destination = getBackupSourceDirectory();

            char[] secret = password.toCharArray();

            try {

                BackupEngine.restoreBackup(
                        backup,
                        destination,
                        secret
                );

                promise.resolve(true);

            } catch (Exception e) {

                Log.e(TAG, "Local restore failed", e);

                promise.reject(
                        "RESTORE_FAILED",
                        "Unable to restore encrypted backup.",
                        e
                );

            } finally {
                java.util.Arrays.fill(secret, '\0');
            }
        });
    }

    /**
     * List locally stored encrypted backups.
     */
    @ReactMethod
    public void listLocalBackups(Promise promise) {

        try {

            File directory = getBackupDirectory();

            File[] files = directory.listFiles(
                    (dir, name) ->
                            name.endsWith(".tdrivebackup")
            );

            com.facebook.react.bridge.WritableArray results =
                    Arguments.createArray();

            if (files != null) {

                for (File file : files) {

                    WritableMap item = Arguments.createMap();

                    item.putString("name", file.getName());
                    item.putLong("size", file.length());
                    item.putLong(
                            "modified",
                            file.lastModified()
                    );

                    results.pushMap(item);
                }
            }

            promise.resolve(results);

        } catch (Exception e) {
            promise.reject("LIST_FAILED", e);
        }
    }

    /**
     * Remove a local encrypted backup.
     */
    @ReactMethod
    public void deleteLocalBackup(
            String fileName,
            Promise promise
    ) {

        if (fileName == null ||
                !fileName.matches(
                        "trendit-local-[0-9]+\\.tdrivebackup"
                )) {

            promise.reject(
                    "INVALID_FILE",
                    "Invalid backup filename."
            );

            return;
        }

        File file = new File(
                getBackupDirectory(),
                fileName
        );

        if (!file.exists()) {
            promise.reject(
                    "NOT_FOUND",
                    "Backup file does not exist."
            );
            return;
        }

        promise.resolve(file.delete());
    }

    /**
     * Get the actual local backup source.
     *
     * TODO: Connect this to Trendit's existing storage/database
     * services. Do not assume that getFilesDir() contains
     * all private chat attachments or database files.
     */
    private File getBackupSourceDirectory() {

        File source = new File(
                reactContext.getFilesDir(),
                "trendit-backup-source"
        );

        if (!source.exists()) {
            source.mkdirs();
        }

        return source;
    }

    /**
     * Backups are kept in private app storage.
     */
    private File getBackupDirectory() {

        File directory = new File(
                reactContext.getFilesDir(),
                "Trendit/Backups"
        );

        if (!directory.exists()) {
            directory.mkdirs();
        }

        return directory;
    }

    private boolean validPassword(
            String password,
            Promise promise
    ) {

        if (password == null || password.length() < 10) {

            promise.reject(
                    "INVALID_PASSWORD",
                    "Backup password must contain at least 10 characters."
            );

            return false;
        }

        return true;
    }

    @Override
    public void invalidate() {

        super.invalidate();

        executor.shutdown();
        driveClient.shutdown();
    }
}
