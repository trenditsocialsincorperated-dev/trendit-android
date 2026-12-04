
package com.trendit.app.storage;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.SignInClient;
import com.google.android.gms.auth.api.identity.AuthorizationClient;

import com.google.android.gms.common.api.Scope;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DriveBackupClient {

    private static final String TAG = "TrenditDriveBackup";

    private static final String DRIVE_SCOPE =
            "https://www.googleapis.com/auth/drive.appdata";

    private static final String DRIVE_API =
            "https://www.googleapis.com/drive/v3/files";

    private static final String DRIVE_UPLOAD_API =
            "https://www.googleapis.com/upload/drive/v3/files";

    private static final String PREFS =
            "trendit_drive_backup";

    private static final String KEY_BACKUP_EMAIL =
            "backup_account_email";

    private static final String KEY_BACKUP_TOKEN =
            "backup_access_token";

    private static final String KEY_BACKUP_EXPIRY =
            "backup_token_expiry";

    private static final String KEY_FALLBACK_EMAIL =
            "trendit_google_registration_email";

    private static final String KEY_ACCOUNT_MODE =
            "backup_account_mode";

    private static final int MODE_DEDICATED = 1;
    private static final int MODE_FALLBACK = 2;

    private static final int CONNECTION_TIMEOUT = 30000;
    private static final int READ_TIMEOUT = 60000;

    private final Context context;
    private final SharedPreferences preferences;
    private final ExecutorService executor;

    private final AuthorizationClient authorizationClient;

    public DriveBackupClient(@NonNull Context context) {

        this.context = context.getApplicationContext();

        this.preferences = this.context.getSharedPreferences(
                PREFS,
                Context.MODE_PRIVATE
        );

        this.executor = Executors.newSingleThreadExecutor();

        this.authorizationClient =
                Identity.getAuthorizationClient(this.context);
    }

    public interface Callback<T> {
        void onSuccess(T result);
        void onError(Exception error);
    }

    public static final class BackupFile {

        public final String id;
        public final String name;
        public final String createdTime;
        public final long size;

        public BackupFile(
                String id,
                String name,
                String createdTime,
                long size
        ) {
            this.id = id;
            this.name = name;
            this.createdTime = createdTime;
            this.size = size;
        }
    }

    public static final class AccountInfo {

        public final String email;
        public final boolean dedicatedAccount;

        public AccountInfo(
                String email,
                boolean dedicatedAccount
        ) {
            this.email = email;
            this.dedicatedAccount = dedicatedAccount;
        }
    }

    /**
     * Save the Google account associated with Trendit registration.
     *
     * Call this after your existing Google authentication succeeds.
     * This method does not initiate another login.
     */
    public void setTrenditGoogleAccount(@NonNull String email) {

        preferences.edit()
                .putString(KEY_FALLBACK_EMAIL, email)
                .apply();
    }

    /**
     * Set a dedicated Google backup account.
     *
     * The account must first be authorized through requestDriveAccess().
     */
    public void setDedicatedBackupAccount(@NonNull String email) {

        preferences.edit()
                .putString(KEY_BACKUP_EMAIL, email)
                .putInt(KEY_ACCOUNT_MODE, MODE_DEDICATED)
                .remove(KEY_BACKUP_TOKEN)
                .remove(KEY_BACKUP_EXPIRY)
                .apply();
    }

    /**
     * Remove dedicated account selection.
     * Trendit will fall back to its registration Google account.
     */
    public void clearDedicatedBackupAccount() {

        preferences.edit()
                .remove(KEY_BACKUP_EMAIL)
                .remove(KEY_BACKUP_TOKEN)
                .remove(KEY_BACKUP_EXPIRY)
                .putInt(KEY_ACCOUNT_MODE, MODE_FALLBACK)
                .apply();
    }

    /**
     * Determine which Google account should be used.
     */
    @Nullable
    public AccountInfo getSelectedAccount() {

        int mode = preferences.getInt(
                KEY_ACCOUNT_MODE,
                MODE_FALLBACK
        );

        if (mode == MODE_DEDICATED) {

            String dedicated = preferences.getString(
                    KEY_BACKUP_EMAIL,
                    null
            );

            if (dedicated != null && !dedicated.trim().isEmpty()) {
                return new AccountInfo(dedicated, true);
            }
        }

        String fallback = preferences.getString(
                KEY_FALLBACK_EMAIL,
                null
        );

        if (fallback == null || fallback.trim().isEmpty()) {
            return null;
        }

        return new AccountInfo(fallback, false);
    }

    /**
     * Request Google Drive appDataFolder permission.
     *
     * Must be called from an Activity.
     */
    public void requestDriveAccess(
            @NonNull Activity activity,
            @NonNull Callback<String> callback
    ) {

        AuthorizationRequest request =
                AuthorizationRequest.builder()
                        .setRequestedScopes(
                                Collections.singletonList(
                                        new Scope(DRIVE_SCOPE)
                                )
                        )
                        .build();

        authorizationClient.authorize(request)
                .addOnSuccessListener(result -> {

                    if (result.hasResolution()) {

                        callback.onError(
                                new IllegalStateException(
                                        "Google Drive authorization requires user consent. "
                                                + "Resolve the authorization request in the Activity."
                                )
                        );

                        return;
                    }

                    String token = result.getAccessToken();

                    if (token == null || token.isEmpty()) {
                        callback.onError(
                                new IllegalStateException(
                                        "Google did not return a Drive access token."
                                )
                        );
                        return;
                    }

                    AccountInfo account = getSelectedAccount();

                    if (account == null) {
                        callback.onError(
                                new IllegalStateException(
                                        "No eligible Google backup account is configured."
                                )
                        );
                        return;
                    }

                    // Tokens are deliberately not persisted in preferences.
                    // The caller should use the returned token for the operation.
                    callback.onSuccess(token);
                })
                .addOnFailureListener(callback::onError);
    }

    /**
     * Upload an already-encrypted Trendit backup.
     *
     * Never pass a plaintext database or chat archive here.
     */
    public void uploadBackup(
            @NonNull String accessToken,
            @NonNull File encryptedBackup,
            @NonNull Callback<BackupFile> callback
    ) {

        executor.execute(() -> {

            try {

                if (!encryptedBackup.isFile()) {
                    throw new IllegalArgumentException(
                            "Encrypted backup file does not exist."
                    );
                }

                String filename =
                        "trendit-backup-" +
                                System.currentTimeMillis() +
                                ".tdrivebackup";

                JSONObject metadata = new JSONObject();

                metadata.put("name", filename);
                metadata.put(
                        "mimeType",
                        "application/octet-stream"
                );

                JSONArray parents = new JSONArray();
                parents.put("appDataFolder");

                metadata.put("parents", parents);

                String boundary =
                        "trendit_" + System.currentTimeMillis();

                HttpURLConnection connection =
                        (HttpURLConnection) new URL(
                                DRIVE_UPLOAD_API +
                                        "?uploadType=multipart&fields=id,name,createdTime,size"
                        ).openConnection();

                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setConnectTimeout(CONNECTION_TIMEOUT);
                connection.setReadTimeout(READ_TIMEOUT);

                connection.setRequestProperty(
                        "Authorization",
                        "Bearer " + accessToken
                );

                connection.setRequestProperty(
                        "Content-Type",
                        "multipart/related; boundary=" + boundary
                );

                try (OutputStream output =
                             new BufferedOutputStream(
                                     connection.getOutputStream()
                             )) {

                    write(output,
                            "--" + boundary + "\r\n" +
                                    "Content-Type: application/json; charset=UTF-8\r\n\r\n" +
                                    metadata.toString() +
                                    "\r\n");

                    write(output,
                            "--" + boundary + "\r\n" +
                                    "Content-Type: application/octet-stream\r\n\r\n");

                    try (InputStream input =
                                 new BufferedInputStream(
                                         new FileInputStream(encryptedBackup)
                                 )) {

                        byte[] buffer = new byte[65536];
                        int count;

                        while ((count = input.read(buffer)) != -1) {
                            output.write(buffer, 0, count);
                        }
                    }

                    write(output, "\r\n--" + boundary + "--\r\n");
                }

                int status = connection.getResponseCode();

                String response = readResponse(connection, status);

                connection.disconnect();

                if (status < 200 || status >= 300) {
                    throw new IOException(
                            "Google Drive upload failed: " +
                                    status + " " + response
                    );
                }

                JSONObject json = new JSONObject(response);

                BackupFile result = new BackupFile(
                        json.optString("id"),
                        json.optString("name"),
                        json.optString("createdTime"),
                        json.optLong("size")
                );

                callback.onSuccess(result);

            } catch (Exception e) {
                Log.e(TAG, "Backup upload failed", e);
                callback.onError(e);
            }
        });
    }

    /**
     * Retrieve Trendit backups from appDataFolder.
     */
    public void listBackups(
            @NonNull String accessToken,
            @NonNull Callback<List<BackupFile>> callback
    ) {

        executor.execute(() -> {

            try {

                String query = URLEncoder.encode(
                        "'appDataFolder' in parents and trashed = false",
                        "UTF-8"
                );

                String fields = URLEncoder.encode(
                        "files(id,name,createdTime,size)",
                        "UTF-8"
                );

                URL url = new URL(
                        DRIVE_API +
                                "?q=" + query +
                                "&spaces=appDataFolder" +
                                "&fields=" + fields +
                                "&orderBy=createdTime%20desc"
                );

                HttpURLConnection connection =
                        (HttpURLConnection) url.openConnection();

                connection.setRequestMethod("GET");
                connection.setConnectTimeout(CONNECTION_TIMEOUT);
                connection.setReadTimeout(READ_TIMEOUT);

                connection.setRequestProperty(
                        "Authorization",
                        "Bearer " + accessToken
                );

                int status = connection.getResponseCode();

                String response = readResponse(connection, status);

                connection.disconnect();

                if (status < 200 || status >= 300) {
                    throw new IOException(
                            "Unable to list backups: " + response
                    );
                }

                JSONObject json = new JSONObject(response);

                JSONArray files = json.optJSONArray("files");

                List<BackupFile> results = new ArrayList<>();

                if (files != null) {

                    for (int i = 0; i < files.length(); i++) {

                        JSONObject file = files.getJSONObject(i);

                        String name = file.optString("name");

                        if (!name.endsWith(".tdrivebackup")) {
                            continue;
                        }

                        results.add(
                                new BackupFile(
                                        file.optString("id"),
                                        name,
                                        file.optString("createdTime"),
                                        file.optLong("size")
                                )
                        );
                    }
                }

                callback.onSuccess(results);

            } catch (Exception e) {
                Log.e(TAG, "Backup listing failed", e);
                callback.onError(e);
            }
        });
    }

    /**
     * Download an encrypted backup.
     *
     * The caller must pass the downloaded file to BackupEngine
     * for password validation and authenticated decryption.
     */
    public void downloadBackup(
            @NonNull String accessToken,
            @NonNull String fileId,
            @NonNull File destination,
            @NonNull Callback<File> callback
    ) {

        executor.execute(() -> {

            File temporary = new File(
                    destination.getParentFile(),
                    destination.getName() + ".download"
            );

            try {

                URL url = new URL(
                        DRIVE_API + "/" +
                                URLEncoder.encode(fileId, "UTF-8") +
                                "?alt=media"
                );

                HttpURLConnection connection =
                        (HttpURLConnection) url.openConnection();

                connection.setRequestMethod("GET");
                connection.setConnectTimeout(CONNECTION_TIMEOUT);
                connection.setReadTimeout(READ_TIMEOUT);

                connection.setRequestProperty(
                        "Authorization",
                        "Bearer " + accessToken
                );

                int status = connection.getResponseCode();

                if (status < 200 || status >= 300) {
                    String error = readResponse(connection, status);
                    connection.disconnect();

                    throw new IOException(
                            "Backup download failed: " + error
                    );
                }

                File parent = temporary.getParentFile();

                if (parent == null ||
                        (!parent.exists() && !parent.mkdirs())) {
                    throw new IOException(
                            "Unable to create download directory."
                    );
                }

                try (
                        InputStream input = new BufferedInputStream(
                                connection.getInputStream()
                        );

                        OutputStream output = new BufferedOutputStream(
                                new FileOutputStream(temporary)
                        )
                ) {

                    byte[] buffer = new byte[65536];
                    int count;

                    while ((count = input.read(buffer)) != -1) {
                        output.write(buffer, 0, count);
                    }
                }

                connection.disconnect();

                if (destination.exists() && !destination.delete()) {
                    throw new IOException(
                            "Unable to replace existing downloaded backup."
                    );
                }

                if (!temporary.renameTo(destination)) {
                    throw new IOException(
                            "Unable to finalize downloaded backup."
                    );
                }

                callback.onSuccess(destination);

            } catch (Exception e) {

                temporary.delete();

                Log.e(TAG, "Backup download failed", e);

                callback.onError(e);
            }
        });
    }

    /**
     * Delete a cloud backup.
     */
    public void deleteBackup(
            @NonNull String accessToken,
            @NonNull String fileId,
            @NonNull Callback<Boolean> callback
    ) {

        executor.execute(() -> {

            try {

                URL url = new URL(
                        DRIVE_API + "/" +
                                URLEncoder.encode(fileId, "UTF-8")
                );

                HttpURLConnection connection =
                        (HttpURLConnection) url.openConnection();

                connection.setRequestMethod("DELETE");
                connection.setConnectTimeout(CONNECTION_TIMEOUT);
                connection.setReadTimeout(READ_TIMEOUT);

                connection.setRequestProperty(
                        "Authorization",
                        "Bearer " + accessToken
                );

                int status = connection.getResponseCode();

                String response = readResponse(connection, status);

                connection.disconnect();

                if (status < 200 || status >= 300) {
                    throw new IOException(
                            "Backup deletion failed: " + response
                    );
                }

                callback.onSuccess(true);

            } catch (Exception e) {
                Log.e(TAG, "Backup deletion failed", e);
                callback.onError(e);
            }
        });
    }

    /**
     * Remove the local account selection.
     *
     * This does not sign the user out of Trendit.
     */
    public void disconnectBackupAccount() {
        clearDedicatedBackupAccount();
    }

    private static void write(
            OutputStream output,
            String value
    ) throws IOException {

        output.write(
                value.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static String readResponse(
            HttpURLConnection connection,
            int status
    ) throws IOException {

        InputStream stream = status >= 400
                ? connection.getErrorStream()
                : connection.getInputStream();

        if (stream == null) {
            return "";
        }

        try (
                InputStream input = stream;
                ByteArrayOutputStream output =
                        new ByteArrayOutputStream()
        ) {

            byte[] buffer = new byte[8192];
            int count;

            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }

            return output.toString("UTF-8");
        }
    }

    public void shutdown() {
        executor.shutdown();
    }
}
