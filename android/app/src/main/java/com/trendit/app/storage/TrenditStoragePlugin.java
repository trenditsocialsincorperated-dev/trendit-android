
package com.trendit.app.storage;

import android.app.Activity;
import android.util.Log;

import androidx.annotation.NonNull;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.WritableArray;
import com.facebook.react.bridge.WritableMap;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
        reactContext = context;
        driveClient = new DriveBackupClient(context);
        executor = Executors.newSingleThreadExecutor();
    }

    @NonNull
    @Override
    public String getName() {
        return "TrenditStorage";
    }

    // ---------------------------------------------------------
    // GOOGLE ACCOUNT SETTINGS
    // ---------------------------------------------------------

    @ReactMethod
    public void setTrenditGoogleAccount(
            String email,
            Promise promise
    ) {
        if (!validEmail(email, promise)) return;

        driveClient.setTrenditGoogleAccount(email.trim());
        promise.resolve(true);
    }

    @ReactMethod
    public void setBackupAccount(
            String email,
            Promise promise
    ) {
        if (!validEmail(email, promise)) return;

        driveClient.setDedicatedBackupAccount(email.trim());
        promise.resolve(true);
    }

    @ReactMethod
    public void useTrenditGoogleAccount(Promise promise) {
        driveClient.clearDedicatedBackupAccount();
        promise.resolve(true);
    }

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
                result.putBoolean("dedicated", account.dedicatedAccount);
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

    @ReactMethod
    public void disconnectBackupAccount(Promise promise) {
        driveClient.disconnectBackupAccount();
        promise.resolve(true);
    }

    // ---------------------------------------------------------
    // LOCAL ENCRYPTED BACKUPS
    // ---------------------------------------------------------

    @ReactMethod
    public void createLocalBackup(
            String password,
            Promise promise
    ) {
        if (!validPassword(password, promise)) return;

        executor.execute(() -> {
            char[] secret = password.toCharArray();

            try {
                File source = getBackupSourceDirectory();

                if (!source.exists() || !source.isDirectory()) {
                    throw new IllegalStateException(
                            "Trendit backup source is unavailable."
                    );
                }

                File destination = new File(
                        getBackupDirectory(),
                        "trendit-local-" +
                                System.currentTimeMillis() +
                                ".tdrivebackup"
                );

                BackupEngine.createBackup(
                        source,
                        destination,
                        secret
                );

                WritableMap result = Arguments.createMap();
                result.putBoolean("success", true);
                result.putString("fileName", destination.getName());
                result.putString("location", "private");
                result.putLong("size", destination.length());

                promise.resolve(result);

            } catch (Exception e) {
                Log.e(TAG, "Local backup failed", e);
                promise.reject(
                        "BACKUP_FAILED",
                        "Unable to create encrypted local backup.",
                        e
                );
            } finally {
                Arrays.fill(secret, '\0');
            }
        });
    }

    @ReactMethod
    public void restoreLocalBackup(
            String fileName,
            String password,
            Promise promise
    ) {
        if (!validPassword(password, promise)) return;
        if (!validLocalFilename(fileName, promise)) return;

        executor.execute(() -> {
            char[] secret = password.toCharArray();

            try {
                File backup = new File(getBackupDirectory(), fileName);

                if (!backup.isFile()) {
                    throw new IllegalArgumentException(
                            "Backup file does not exist."
                    );
                }

                BackupEngine.restoreBackup(
                        backup,
                        getBackupSourceDirectory(),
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
                Arrays.fill(secret, '\0');
            }
        });
    }

    @ReactMethod
    public void listLocalBackups(Promise promise) {
        try {
            File[] files = getBackupDirectory().listFiles(
                    (directory, name) ->
                            name.endsWith(".tdrivebackup")
            );

            WritableArray results = Arguments.createArray();

            if (files != null) {
                for (File file : files) {
                    WritableMap item = Arguments.createMap();
                    item.putString("name", file.getName());
                    item.putLong("size", file.length());
                    item.putLong("modified", file.lastModified());
                    results.pushMap(item);
                }
            }

            promise.resolve(results);
        } catch (Exception e) {
            promise.reject("LIST_FAILED", e);
        }
    }

    @ReactMethod
    public void deleteLocalBackup(
            String fileName,
            Promise promise
    ) {
        if (!validLocalFilename(fileName, promise)) return;

        File file = new File(getBackupDirectory(), fileName);

        if (!file.isFile()) {
            promise.reject("NOT_FOUND", "Backup file does not exist.");
            return;
        }

        promise.resolve(file.delete());
    }

    // ---------------------------------------------------------
    // GOOGLE DRIVE AUTHORIZATION
    // ---------------------------------------------------------

    @ReactMethod
    public void authorizeDriveAccess(Promise promise) {
        Activity activity = getCurrentActivity();

        if (activity == null) {
            promise.reject(
                    "NO_ACTIVITY",
                    "Open Trendit before connecting Google Drive."
            );
            return;
        }

        if (driveClient.getSelectedAccount() == null) {
            promise.reject(
                    "NO_BACKUP_ACCOUNT",
                    "Select a Google backup account first."
            );
            return;
        }

        driveClient.requestDriveAccess(
                activity,
                new DriveBackupClient.Callback<String>() {
                    @Override
                    public void onSuccess(String token) {
                        // The token is intentionally not persisted.
                        promise.resolve(true);
                    }

                    @Override
                    public void onError(Exception error) {
                        promise.reject(
                                "DRIVE_AUTH_FAILED",
                                error.getMessage(),
                                error
                        );
                    }
                }
        );
    }

    // ---------------------------------------------------------
    // GOOGLE DRIVE UPLOAD
    // ---------------------------------------------------------

    @ReactMethod
    public void uploadLocalBackupToDrive(
            String fileName,
            Promise promise
    ) {
        if (!validLocalFilename(fileName, promise)) return;

        File backup = new File(getBackupDirectory(), fileName);

        if (!backup.isFile()) {
            promise.reject("NOT_FOUND", "Local backup does not exist.");
            return;
        }

        withDriveAccess(promise, token ->
                driveClient.uploadBackup(
                        token,
                        backup,
                        new DriveBackupClient.Callback<DriveBackupClient.BackupFile>() {
                            @Override
                            public void onSuccess(
                                    DriveBackupClient.BackupFile file
                            ) {
                                WritableMap result = Arguments.createMap();
                                result.putBoolean("success", true);
                                result.putString("id", file.id);
                                result.putString("name", file.name);
                                result.putString("createdTime", file.createdTime);
                                result.putLong("size", file.size);
                                promise.resolve(result);
                            }

                            @Override
                            public void onError(Exception error) {
                                promise.reject("DRIVE_UPLOAD_FAILED", error);
                            }
                        }
                )
        );
    }

    // ---------------------------------------------------------
    // GOOGLE DRIVE LIST
    // ---------------------------------------------------------

    @ReactMethod
    public void listDriveBackups(Promise promise) {
        withDriveAccess(promise, token ->
                driveClient.listBackups(
                        token,
                        new DriveBackupClient.Callback<List<DriveBackupClient.BackupFile>>() {
                            @Override
                            public void onSuccess(
                                    List<DriveBackupClient.BackupFile> files
                            ) {
                                WritableArray results = Arguments.createArray();

                                for (DriveBackupClient.BackupFile file : files) {
                                    WritableMap item = Arguments.createMap();
                                    item.putString("id", file.id);
                                    item.putString("name", file.name);
                                    item.putString("createdTime", file.createdTime);
                                    item.putLong("size", file.size);
                                    results.pushMap(item);
                                }

                                promise.resolve(results);
                            }

                            @Override
                            public void onError(Exception error) {
                                promise.reject("DRIVE_LIST_FAILED", error);
                            }
                        }
                )
        );
    }

    // ---------------------------------------------------------
    // GOOGLE DRIVE DOWNLOAD
    // ---------------------------------------------------------

    @ReactMethod
    public void downloadDriveBackup(
            String fileId,
            String fileName,
            Promise promise
    ) {
        if (fileId == null || fileId.trim().isEmpty()) {
            promise.reject("INVALID_FILE_ID", "A Drive file ID is required.");
            return;
        }

        if (!validLocalFilename(fileName, promise)) return;

        File destination = new File(getBackupDirectory(), fileName);

        withDriveAccess(promise, token ->
                driveClient.downloadBackup(
                        token,
                        fileId,
                        destination,
                        new DriveBackupClient.Callback<File>() {
                            @Override
                            public void onSuccess(File file) {
                                WritableMap result = Arguments.createMap();
                                result.putBoolean("success", true);
                                result.putString("name", file.getName());
                                result.putLong("size", file.length());
                                promise.resolve(result);
                            }

                            @Override
                            public void onError(Exception error) {
                                promise.reject("DRIVE_DOWNLOAD_FAILED", error);
                            }
                        }
                )
        );
    }

    // ---------------------------------------------------------
    // GOOGLE DRIVE RESTORE
    // ---------------------------------------------------------

    @ReactMethod
    public void restoreDriveBackup(
            String fileId,
            String fileName,
            String password,
            Promise promise
    ) {
        if (!validPassword(password, promise)) return;

        if (fileId == null || fileId.trim().isEmpty()) {
            promise.reject("INVALID_FILE_ID", "A Drive file ID is required.");
            return;
        }

        if (!validLocalFilename(fileName, promise)) return;

        withDriveAccess(promise, token ->
                driveClient.downloadBackup(
                        token,
                        fileId,
                        new File(getBackupDirectory(), fileName),
                        new DriveBackupClient.Callback<File>() {
                            @Override
                            public void onSuccess(File backup) {
                                executor.execute(() -> {
                                    char[] secret = password.toCharArray();

                                    try {
                                        BackupEngine.restoreBackup(
                                                backup,
                                                getBackupSourceDirectory(),
                                                secret
                                        );

                                        promise.resolve(true);
                                    } catch (Exception e) {
                                        Log.e(TAG, "Drive restore failed", e);
                                        promise.reject(
                                                "DRIVE_RESTORE_FAILED",
                                                "Unable to restore Drive backup.",
                                                e
                                        );
                                    } finally {
                                        Arrays.fill(secret, '\0');
                                    }
                                });
                            }

                            @Override
                            public void onError(Exception error) {
                                promise.reject("DRIVE_DOWNLOAD_FAILED", error);
                            }
                        }
                )
        );
    }

    // ---------------------------------------------------------
    // GOOGLE DRIVE DELETE
    // ---------------------------------------------------------

    @ReactMethod
    public void deleteDriveBackup(
            String fileId,
            Promise promise
    ) {
        if (fileId == null || fileId.trim().isEmpty()) {
            promise.reject("INVALID_FILE_ID", "A Drive file ID is required.");
            return;
        }

        withDriveAccess(promise, token ->
                driveClient.deleteBackup(
                        token,
                        fileId,
                        new DriveBackupClient.Callback<Boolean>() {
                            @Override
                            public void onSuccess(Boolean deleted) {
                                promise.resolve(deleted);
                            }

                            @Override
                            public void onError(Exception error) {
                                promise.reject("DRIVE_DELETE_FAILED", error);
                            }
                        }
                )
        );
    }

    // ---------------------------------------------------------
    // INTERNAL HELPERS
    // ---------------------------------------------------------

    private interface DriveOperation {
        void run(String token);
    }

    private void withDriveAccess(
            Promise promise,
            DriveOperation operation
    ) {
        Activity activity = getCurrentActivity();

        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Trendit has no active Activity.");
            return;
        }

        if (driveClient.getSelectedAccount() == null) {
            promise.reject(
                    "NO_BACKUP_ACCOUNT",
                    "No Google backup account is configured."
            );
            return;
        }

        driveClient.requestDriveAccess(
                activity,
                new DriveBackupClient.Callback<String>() {
                    @Override
                    public void onSuccess(String token) {
                        operation.run(token);
                    }

                    @Override
                    public void onError(Exception error) {
                        promise.reject("DRIVE_AUTH_FAILED", error);
                    }
                }
        );
    }

    private boolean validEmail(String email, Promise promise) {
        if (email == null ||
                !android.util.Patterns.EMAIL_ADDRESS
                        .matcher(email.trim()).matches()) {
            promise.reject("INVALID_EMAIL", "A valid email address is required.");
            return false;
        }
        return true;
    }

    private boolean validPassword(String password, Promise promise) {
        if (password == null || password.length() < 10) {
            promise.reject(
                    "INVALID_PASSWORD",
                    "Backup password must contain at least 10 characters."
            );
            return false;
        }
        return true;
    }

    private boolean validLocalFilename(String name, Promise promise) {
        if (name == null ||
                !name.matches("trendit-local-[0-9]+\\.tdrivebackup")) {
            promise.reject("INVALID_FILE", "Invalid Trendit backup filename.");
            return false;
        }
        return true;
    }

    private File getBackupSourceDirectory() {
        File source = new File(
                reactContext.getFilesDir(),
                "trendit-backup-source"
        );

        if (!source.exists() && !source.mkdirs()) {
            throw new IllegalStateException(
                    "Could not create Trendit backup source directory."
            );
        }

        return source;
    }

    private File getBackupDirectory() {
        File directory = new File(
                reactContext.getFilesDir(),
                "Trendit/Backups"
        );

        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException(
                    "Could not create Trendit backup directory."
            );
        }

        return directory;
    }

    @Override
    public void invalidate() {
        super.invalidate();
        executor.shutdown();
        driveClient.shutdown();
    }
}
