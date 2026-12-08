package com.trendit.app.storage;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

@CapacitorPlugin(name = "TrenditStorage")
public final class TrenditStoragePlugin extends Plugin {
    private static final String TAG = "TrenditStorage";
    private static final String PREFS = BackupEngine.PREFS;
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String ARCHIVE_KEY_ALIAS = "trendit_local_archive_key";

    private static final String DRIVE_APPDATA_SCOPE =
            "https://www.googleapis.com/auth/drive.appdata";

    private static final String DRIVE_PREFS = "trendit_drive_account";
    private static final String PREF_DRIVE_LINKED = "drive_linked";

    private ExecutorService executor;
    private DriveBackupClient driveClient;
    private volatile String driveAccessToken;

    @Override
    public void load() {
        super.load();
        executor = Executors.newSingleThreadExecutor();
        driveClient = new DriveBackupClient(getContext());

        try {
            TrenditStoragePaths.initialize(getContext());
            BackupEngine.initialize(getContext());
            BackupEngine.scheduleFromPreferences(getContext());
        } catch (Exception error) {
            Log.e(TAG, "Storage initialization failed.", error);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private void runAsync(PluginCall call, ThrowingRunnable operation) {
        if (executor == null || executor.isShutdown()) {
            call.reject("Trendit storage is not initialized.");
            return;
        }

        executor.execute(() -> {
            try {
                operation.run();
            } catch (Exception error) {
                Log.e(TAG, "Storage operation failed.", error);
                call.reject(error.getMessage() == null
                        ? "Storage operation failed."
                        : error.getMessage(), error);
            }
        });
    }

    @PluginMethod
    public void initializeTrenditStorage(PluginCall call) {
        runAsync(call, () -> {
            TrenditStoragePaths.initialize(getContext());
            BackupEngine.scheduleFromPreferences(getContext());
            call.resolve(buildStatus(true));
        });
    }

    @PluginMethod
    public void isTrenditNativeStorageAvailable(PluginCall call) {
        JSObject result = new JSObject();
        result.put("available", true);
        call.resolve(result);
    }

    @PluginMethod
    public void updateTrenditBackupSettings(PluginCall call) {
        Boolean enabled = call.getBoolean("automaticEnabled");
        Integer frequency = call.getInt("frequencyDays");

        if (enabled == null) {
            call.reject("automaticEnabled is required.");
            return;
        }

        if (frequency == null || (frequency != 1 && frequency != 7
                && frequency != 30 && frequency != 90)) {
            call.reject("Backup frequency must be 1, 7, 30, or 90 days.");
            return;
        }

        getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(BackupEngine.PREF_ENABLED, enabled)
                .putInt(BackupEngine.PREF_FREQUENCY, frequency)
                .apply();

        BackupEngine.scheduleFromPreferences(getContext());
        call.resolve(buildStatus(true));
    }

    /**
     * No password: create an immediate device-bound Keystore backup (.tbackup).
     * With a password: create a portable password-protected backup (.trnd).
     */
    @PluginMethod
    public void createLocalBackup(PluginCall call) {
        String password = call.getString("password");

        runAsync(call, () -> {
            TrenditStoragePaths.initialize(getContext());
            File created;

            if (password == null || password.isEmpty()) {
                created = BackupEngine.createAutomaticBackup(getContext());
            } else {
                char[] chars = password.toCharArray();

                try {
                    String name = "trendit-backup-"
                            + System.currentTimeMillis() + ".trnd";

                    created = new File(
                            TrenditStoragePaths.backups(getContext()),
                            name
                    );

                    BackupEngine.createBackup(
                            TrenditStoragePaths.data(getContext()),
                            created,
                            chars
                    );
                } finally {
                    java.util.Arrays.fill(chars, '\0');
                }
            }

            JSObject result = buildStatus(true);
            result.put("success", true);
            result.put("fileName", created.getName());
            result.put("size", created.length());
            call.resolve(result);
        });
    }

    @PluginMethod
    public void restoreLocalBackup(PluginCall call) {
        String fileName = call.getString("fileName");
        String password = call.getString("password");

        if (!isSafeFileName(fileName)) {
            call.reject("Invalid backup file name.");
            return;
        }

        runAsync(call, () -> {
            File backup = new File(
                    TrenditStoragePaths.backups(getContext()),
                    fileName
            );

            if (!backup.isFile()) {
                throw new Exception("Backup file was not found.");
            }

            if (fileName.endsWith(".tbackup")) {
                BackupEngine.restoreAutomaticBackup(
                        getContext(),
                        backup,
                        TrenditStoragePaths.data(getContext())
                );
            } else if (fileName.endsWith(".trnd")) {
                if (password == null || password.length() < 10) {
                    throw new Exception(
                            "A backup password of at least 10 characters is required."
                    );
                }

                char[] chars = password.toCharArray();

                try {
                    BackupEngine.restoreBackup(
                            getContext(),
                            backup,
                            TrenditStoragePaths.data(getContext()),
                            chars
                    );
                } finally {
                    java.util.Arrays.fill(chars, '\0');
                }
            } else {
                throw new Exception("Unsupported Trendit backup file.");
            }

            JSObject result = buildStatus(true);
            result.put("success", true);
            result.put("restored", true);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void listLocalBackups(PluginCall call) {
        runAsync(call, () -> {
            JSArray backups = new JSArray();

            File[] files = TrenditStoragePaths.backups(getContext())
                    .listFiles();

            if (files != null) {
                for (File file : files) {
                    if (!file.isFile()) continue;

                    String name = file.getName();

                    if (!name.endsWith(".trnd")
                            && !name.endsWith(".tbackup")) {
                        continue;
                    }

                    JSObject item = new JSObject();
                    item.put("fileName", name);
                    item.put("size", file.length());
                    item.put("createdTime", file.lastModified());
                    item.put("deviceBound", name.endsWith(".tbackup"));
                    backups.put(item);
                }
            }

            JSObject result = new JSObject();
            result.put("backups", backups);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void deleteLocalBackup(PluginCall call) {
        String fileName = call.getString("fileName");

        if (!isSafeFileName(fileName)) {
            call.reject("Invalid backup file name.");
            return;
        }

        runAsync(call, () -> {
            File file = new File(
                    TrenditStoragePaths.backups(getContext()),
                    fileName
            );

            if (file.exists() && !file.delete()) {
                throw new Exception("Could not delete backup file.");
            }

            JSObject result = new JSObject();
            result.put("success", true);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void archiveThreadMessages(PluginCall call) {
        String threadId = call.getString("threadId");
        JSArray messages = call.getArray("messages");

        if (threadId == null || threadId.trim().isEmpty()) {
            call.reject("A thread ID is required.");
            return;
        }

        if (messages == null) {
            call.reject("Message data is required.");
            return;
        }

        runAsync(call, () -> {
            TrenditStoragePaths.initialize(getContext());

            File directory = TrenditStoragePaths.databases(getContext());
            String name = sha256(threadId) + ".tdb.enc";

            File destination = new File(directory, name);
            File temporary = new File(directory, name + ".tmp");

            byte[] plaintext = messages.toString()
                    .getBytes(StandardCharsets.UTF_8);

            try {
                SecretKey key = getOrCreateArchiveKey();

                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key);

                byte[] iv = cipher.getIV();
                byte[] ciphertext = cipher.doFinal(plaintext);

                try (java.io.FileOutputStream output =
                             new java.io.FileOutputStream(temporary)) {

                    output.write(new byte[] {'T', 'R', 'N', '1'});
                    output.write(iv);
                    output.write(ciphertext);
                    output.flush();
                    output.getFD().sync();
                }

                replaceFile(temporary, destination);
            } finally {
                java.util.Arrays.fill(plaintext, (byte) 0);

                if (temporary.exists()) {
                    temporary.delete();
                }
            }

            JSObject result = new JSObject();
            result.put("success", true);
            result.put("threadId", threadId);
            result.put("messageCount", messages.length());
            result.put("encrypted", true);
            call.resolve(result);
        });
    }

    /**
     * Starts the interactive Google Drive authorization flow.
     * Only a connection marker is persisted; access tokens remain in memory.
     */
    @PluginMethod
    public void authorizeDriveAccess(PluginCall call) {
        AuthorizationRequest request = AuthorizationRequest.builder()
                .setRequestedScopes(
                        Collections.singletonList(new Scope(DRIVE_APPDATA_SCOPE))
                )
                .build();

        Identity.getAuthorizationClient(getActivity())
                .authorize(request)
                .addOnSuccessListener(result ->
                        handleAuthorizationResult(call, result)
                )
                .addOnFailureListener(error -> {
                    Log.e(TAG, "Google Drive authorization failed.", error);
                    call.reject(
                            "Could not authorize Google Drive access.",
                            error
                    );
                });
    }

    /**
     * Checks whether Drive was previously linked and attempts to obtain
     * a fresh access token without forcing an interactive consent screen.
     */
    @PluginMethod
    public void checkDriveConnection(PluginCall call) {
        boolean previouslyLinked = getContext()
                .getSharedPreferences(DRIVE_PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_DRIVE_LINKED, false);

        JSObject response = new JSObject();

        if (!previouslyLinked) {
            response.put("connected", false);
            response.put("requiresAuthorization", false);
            call.resolve(response);
            return;
        }

        AuthorizationRequest request = AuthorizationRequest.builder()
                .setRequestedScopes(
                        Collections.singletonList(new Scope(DRIVE_APPDATA_SCOPE))
                )
                .build();

        Identity.getAuthorizationClient(getActivity())
                .authorize(request)
                .addOnSuccessListener(result -> {
                    if (result.hasResolution()) {
                        driveAccessToken = null;
                        JSObject pending = new JSObject();
                        pending.put("connected", false);
                        pending.put("requiresAuthorization", true);
                        call.resolve(pending);
                        return;
                    }

                    String token = result.getAccessToken();

                    if (token == null || token.isEmpty()) {
                        driveAccessToken = null;
                        JSObject pending = new JSObject();
                        pending.put("connected", false);
                        pending.put("requiresAuthorization", true);
                        call.resolve(pending);
                        return;
                    }

                    driveAccessToken = token;

                    JSObject connected = new JSObject();
                    connected.put("connected", true);
                    connected.put("requiresAuthorization", false);
                    connected.put("account", "Google account");
                    call.resolve(connected);
                })
                .addOnFailureListener(error -> {
                    Log.e(TAG, "Could not restore Google Drive session.", error);
                    driveAccessToken = null;

                    JSObject failed = new JSObject();
                    failed.put("connected", false);
                    failed.put("requiresAuthorization", true);
                    call.resolve(failed);
                });
    }

    private void handleAuthorizationResult(
            PluginCall call,
            AuthorizationResult result
    ) {
        if (result.hasResolution()) {
            Intent intent = new Intent(
                    getContext(),
                    DriveAuthorizationActivity.class
            );

            intent.putExtra(
                    DriveAuthorizationActivity.EXTRA_PENDING_INTENT,
                    result.getPendingIntent()
            );

            startActivityForResult(
                    call,
                    intent,
                    "driveAuthorizationResult"
            );

            return;
        }

        String token = result.getAccessToken();

        if (token == null || token.isEmpty()) {
            call.reject("Google did not return a Drive access token.");
            return;
        }

        driveAccessToken = token;

        getContext()
                .getSharedPreferences(DRIVE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_DRIVE_LINKED, true)
                .apply();
        DriveBackupWorker.scheduleFromPreferences(getContext());
        DriveBackupWorker.enqueueBackupNow(getContext());

        JSObject response = new JSObject();
        response.put("authorized", true);
        response.put("scope", DRIVE_APPDATA_SCOPE);
        response.put("account", "Google account");
        call.resolve(response);
    }

    // PART 2 STARTS HERE.

    @ActivityCallback
    private void driveAuthorizationResult(
            PluginCall call,
            ActivityResult activityResult
    ) {
        if (call == null) return;

        if (activityResult == null
                || activityResult.getResultCode() != Activity.RESULT_OK
                || activityResult.getData() == null) {
            call.reject("Google Drive authorization was cancelled.");
            return;
        }

        try {
            AuthorizationResult result =
                    Identity.getAuthorizationClient(getActivity())
                            .getAuthorizationResultFromIntent(
                                    activityResult.getData()
                            );

            String token = result.getAccessToken();

            if (token == null || token.isEmpty()) {
                call.reject("Google did not return a Drive access token.");
                return;
            }

            driveAccessToken = token;

            getContext()
                    .getSharedPreferences(
                            DRIVE_PREFS,
                            Context.MODE_PRIVATE
                    )
                    .edit()
                    .putBoolean(PREF_DRIVE_LINKED, true)
                    .apply();
            DriveBackupWorker.scheduleFromPreferences(getContext());
            DriveBackupWorker.enqueueBackupNow(getContext());

            JSObject response = new JSObject();
            response.put("authorized", true);
            response.put("scope", DRIVE_APPDATA_SCOPE);
            response.put("account", "Google account");
            call.resolve(response);

        } catch (Exception error) {
            Log.e(TAG, "Could not finish Google Drive authorization.", error);
            call.reject(
                    "Could not complete Google Drive authorization.",
                    error
            );
        }
    }

    @PluginMethod
    public void uploadLocalBackupToDrive(PluginCall call) {
        String fileName = call.getString("fileName");

        if (!isSafeFileName(fileName)) {
            call.reject("Invalid backup file name.");
            return;
        }

        String token = driveAccessToken;

        if (token == null) {
            call.reject(
                    "Connect Google Drive before uploading a backup."
            );
            return;
        }

        File backup = new File(
                TrenditStoragePaths.backups(getContext()),
                fileName
        );

        driveClient.uploadBackup(
                token,
                backup,
                fileName,
                new DriveBackupClient.Callback<DriveBackupClient.BackupFile>() {
                    @Override
                    public void onSuccess(
                            DriveBackupClient.BackupFile file
                    ) {
                        call.resolve(driveFileToJson(file));
                    }

                    @Override
                    public void onError(Exception error) {
                        call.reject(error.getMessage(), error);
                    }
                }
        );
    }

    @PluginMethod
    public void listDriveBackups(PluginCall call) {
        String token = driveAccessToken;

        if (token == null) {
            call.reject(
                    "Connect Google Drive before listing backups."
            );
            return;
        }

        driveClient.listBackups(
                token,
                new DriveBackupClient.Callback<
                        java.util.List<DriveBackupClient.BackupFile>
                >() {
                    @Override
                    public void onSuccess(
                            java.util.List<DriveBackupClient.BackupFile> files
                    ) {
                        JSArray array = new JSArray();

                        for (DriveBackupClient.BackupFile file : files) {
                            array.put(driveFileToJson(file));
                        }

                        JSObject response = new JSObject();
                        response.put("backups", array);
                        call.resolve(response);
                    }

                    @Override
                    public void onError(Exception error) {
                        call.reject(error.getMessage(), error);
                    }
                }
        );
    }

    @PluginMethod
    public void downloadDriveBackup(PluginCall call) {
        String fileId = call.getString("fileId");
        String fileName = call.getString("fileName");

        if (!isSafeFileName(fileName)) {
            call.reject("Invalid backup file name.");
            return;
        }

        String token = driveAccessToken;

        if (token == null) {
            call.reject(
                    "Connect Google Drive before downloading backups."
            );
            return;
        }

        File destination = new File(
                TrenditStoragePaths.backups(getContext()),
                fileName
        );

        driveClient.downloadBackup(
                token,
                fileId,
                destination,
                new DriveBackupClient.Callback<File>() {
                    @Override
                    public void onSuccess(File file) {
                        JSObject response = new JSObject();
                        response.put("success", true);
                        response.put("fileName", file.getName());
                        response.put("size", file.length());
                        call.resolve(response);
                    }

                    @Override
                    public void onError(Exception error) {
                        call.reject(error.getMessage(), error);
                    }
                }
        );
    }

    @PluginMethod
    public void restoreDriveBackup(PluginCall call) {
        String fileId = call.getString("fileId");
        String fileName = call.getString("fileName");
        String password = call.getString("password");

        if (!isSafeFileName(fileName)
                || !fileName.endsWith(".trnd")
                || password == null
                || password.length() < 10) {
            call.reject(
                    "Restore from Drive requires a password-protected "
                            + ".trnd backup and its password."
            );
            return;
        }

        String token = driveAccessToken;

        if (token == null) {
            call.reject(
                    "Connect Google Drive before restoring backups."
            );
            return;
        }

        File destination = new File(
                TrenditStoragePaths.backups(getContext()),
                fileName
        );

        driveClient.downloadBackup(
                token,
                fileId,
                destination,
                new DriveBackupClient.Callback<File>() {
                    @Override
                    public void onSuccess(File file) {
                        char[] chars = password.toCharArray();

                        try {
                            BackupEngine.restoreBackup(
                                    getContext(),
                                    file,
                                    TrenditStoragePaths.data(getContext()),
                                    chars
                            );

                            JSObject response = new JSObject();
                            response.put("success", true);
                            response.put("restored", true);
                            call.resolve(response);

                        } catch (Exception error) {
                            call.reject(error.getMessage(), error);
                        } finally {
                            java.util.Arrays.fill(chars, '\0');
                        }
                    }

                    @Override
                    public void onError(Exception error) {
                        call.reject(error.getMessage(), error);
                    }
                }
        );
    }

    @PluginMethod
    public void deleteDriveBackup(PluginCall call) {
        String fileId = call.getString("fileId");
        String token = driveAccessToken;

        if (token == null) {
            call.reject(
                    "Connect Google Drive before deleting backups."
            );
            return;
        }

        driveClient.deleteBackup(
                token,
                fileId,
                new DriveBackupClient.Callback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean deleted) {
                        JSObject response = new JSObject();
                        response.put(
                                "success",
                                Boolean.TRUE.equals(deleted)
                        );
                        call.resolve(response);
                    }

                    @Override
                    public void onError(Exception error) {
                        call.reject(error.getMessage(), error);
                    }
                }
        );
    }

    @PluginMethod
    public void updateDriveAutoBackupSettings(PluginCall call) {
        Boolean enabled = call.getBoolean("automaticEnabled");
        Integer frequency = call.getInt("frequencyDays");
        String password = call.getString("password");

        if (enabled == null || frequency == null
                || (frequency != 1 && frequency != 7 && frequency != 30 && frequency != 90)) {
            call.reject("Choose whether automatic Drive backups are enabled and select 1, 7, 30, or 90 days.");
            return;
        }

        boolean linked = getContext().getSharedPreferences(DRIVE_PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_DRIVE_LINKED, false);
        if (enabled && !linked) {
            call.reject("Connect Google Drive before enabling automatic cloud backups.");
            return;
        }

        try {
            if (enabled) DriveBackupWorker.savePassword(getContext(), password);
            else DriveBackupWorker.clearPassword(getContext());

            getContext().getSharedPreferences("trendit_drive_auto_backup", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("automatic_enabled", enabled)
                    .putInt("frequency_days", frequency)
                    .putString("last_error", "")
                    .putBoolean("requires_authorization", false)
                    .apply();

            DriveBackupWorker.scheduleFromPreferences(getContext());
            if (enabled) DriveBackupWorker.enqueueBackupNow(getContext());
            call.resolve(new JSObject(DriveBackupWorker.statusJson(getContext())));
        } catch (Exception error) {
            call.reject(error.getMessage() == null ? "Could not update Drive backup settings." : error.getMessage(), error);
        }
    }

    @PluginMethod
    public void getDriveAutoBackupStatus(PluginCall call) {
        try {
            call.resolve(new JSObject(DriveBackupWorker.statusJson(getContext())));
        } catch (org.json.JSONException error) {
            call.reject("Could not read automatic Drive backup status.", error);
        }
    }

    @PluginMethod
    public void disconnectBackupAccount(PluginCall call) {
        driveAccessToken = null;

        getContext()
                .getSharedPreferences(DRIVE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(PREF_DRIVE_LINKED)
                .apply();
        getContext().getSharedPreferences("trendit_drive_auto_backup", Context.MODE_PRIVATE)
                .edit().putBoolean("automatic_enabled", false).apply();
        DriveBackupWorker.clearPassword(getContext());
        DriveBackupWorker.scheduleFromPreferences(getContext());

        if (driveClient != null) {
            driveClient.disconnect();
        }

        JSObject response = new JSObject();
        response.put("disconnected", true);
        response.put(
                "note",
                "The local Drive session was cleared. "
                        + "Google consent can be revoked in your "
                        + "Google Account settings."
        );

        call.resolve(response);
    }

    private JSObject buildStatus(boolean includeCount) {
        SharedPreferences preferences = getContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        boolean enabled = preferences.getBoolean(
                BackupEngine.PREF_ENABLED,
                true
        );

        int days = preferences.getInt(
                BackupEngine.PREF_FREQUENCY,
                1
        );

        long last = preferences.getLong(
                BackupEngine.PREF_LAST_BACKUP,
                0L
        );

        String lastFile = preferences.getString(
                BackupEngine.PREF_LAST_FILE,
                ""
        );

        long next = enabled
                ? (last <= 0L
                    ? System.currentTimeMillis() + TimeUnitDays.toMillis(days)
                    : last + TimeUnitDays.toMillis(days))
                : 0L;

        JSObject result = new JSObject();
        result.put("automaticEnabled", enabled);
        result.put("frequencyDays", days);
        result.put("lastBackupTime", last);
        result.put("nextBackupTime", next);
        result.put(
                "storagePath",
                TrenditStoragePaths.root(getContext()).getAbsolutePath()
        );

        if (includeCount) {
            result.put("backupCount", countBackupFiles());
        }

        // Compatibility aliases used by the current SettingsPage.
        result.put("enabled", enabled);
        result.put("intervalDays", days);
        result.put("lastBackupAt", last);
        result.put("lastBackupFile", lastFile);

        return result;
    }

    private int countBackupFiles() {
        File[] files = TrenditStoragePaths.backups(getContext())
                .listFiles();

        if (files == null) return 0;

        int count = 0;

        for (File file : files) {
            if (file.isFile()
                    && (file.getName().endsWith(".trnd")
                    || file.getName().endsWith(".tbackup"))) {
                count++;
            }
        }

        return count;
    }

    private SecretKey getOrCreateArchiveKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
        keyStore.load(null);

        if (keyStore.containsAlias(ARCHIVE_KEY_ALIAS)) {
            KeyStore.Entry entry = keyStore.getEntry(
                    ARCHIVE_KEY_ALIAS,
                    null
            );

            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }

            throw new Exception("Private chat archive key is invalid.");
        }

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                KEYSTORE_PROVIDER
        );

        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                ARCHIVE_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT
                        | KeyProperties.PURPOSE_DECRYPT
        )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        KeyProperties.ENCRYPTION_PADDING_NONE
                )
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();

        generator.init(spec);
        return generator.generateKey();
    }

    private String sha256(String value) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));

        StringBuilder output = new StringBuilder();

        for (byte item : hash) {
            output.append(
                    String.format(Locale.US, "%02x", item & 0xff)
            );
        }

        return output.toString();
    }

    private boolean isSafeFileName(String fileName) {
        return fileName != null
                && !fileName.trim().isEmpty()
                && fileName.matches("[A-Za-z0-9._-]+")
                && !fileName.contains("..");
    }

    private static void replaceFile(
            File temporary,
            File destination
    ) throws Exception {
        File previous = new File(
                destination.getParentFile(),
                destination.getName() + ".previous"
        );

        if (previous.exists()) {
            previous.delete();
        }

        boolean hadPrevious = destination.exists();

        if (hadPrevious && !destination.renameTo(previous)) {
            throw new Exception(
                    "Could not preserve the previous archive."
            );
        }

        if (!temporary.renameTo(destination)) {
            if (hadPrevious) {
                previous.renameTo(destination);
            }

            throw new Exception(
                    "Could not save encrypted chat archive."
            );
        }

        if (previous.exists()) {
            previous.delete();
        }
    }

    private JSObject driveFileToJson(
            DriveBackupClient.BackupFile file
    ) {
        JSObject item = new JSObject();
        item.put("id", file.id);
        item.put("name", file.name);
        item.put("mimeType", file.mimeType);
        item.put("modifiedTime", file.modifiedTime);
        item.put("createdTime", file.createdTime);
        item.put("size", file.size);
        return item;
    }

    private static final class TimeUnitDays {
        static long toMillis(int days) {
            return days * 24L * 60L * 60L * 1000L;
        }
    }

    @Override
    protected void handleOnDestroy() {
        super.handleOnDestroy();

        if (executor != null) {
            executor.shutdown();
        }

        if (driveClient != null) {
            driveClient.shutdown();
        }
    }
}
