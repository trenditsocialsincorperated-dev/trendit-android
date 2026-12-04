
package com.trendit.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Base64;

import com.facebook.react.bridge.ActivityEventListener;
import com.facebook.react.bridge.ReactApplicationContext;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.AuthorizationClient;
import com.google.android.gms.common.api.Scope;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DriveBackupClient implements ActivityEventListener {

    private static final String PREFS = "trendit_drive_backup";
    private static final String KEY_ACCOUNT = "backup_account";
    private static final String KEY_USE_MAIN = "use_main_account";

    private static final String DRIVE_SCOPE =
            "https://www.googleapis.com/auth/drive.appdata";

    private static final String DRIVE_API =
            "https://www.googleapis.com/drive/v3/files";

    private static final String DRIVE_UPLOAD_API =
            "https://www.googleapis.com/upload/drive/v3/files";

    private static final int REQUEST_AUTHORIZE = 7284;

    private final ReactApplicationContext reactContext;
    private final SharedPreferences preferences;
    private final ExecutorService executor;
    private final AuthorizationClient authorizationClient;

    private Callback<String> pendingAuthorization;
    private boolean authorizationInProgress;
    private volatile boolean closed;

    public interface Callback<T> {
        void onSuccess(T result);
        void onError(String message);
    }

    public static final class BackupFile {
        public final String id;
        public final String name;
        public final String mimeType;
        public final String modifiedTime;
        public final long size;

        public BackupFile(
                String id,
                String name,
                String mimeType,
                String modifiedTime,
                long size
        ) {
            this.id = id;
            this.name = name;
            this.mimeType = mimeType;
            this.modifiedTime = modifiedTime;
            this.size = size;
        }
    }

    public DriveBackupClient(ReactApplicationContext context) {
        this.reactContext = context;
        this.preferences = context.getSharedPreferences(
                PREFS,
                Context.MODE_PRIVATE
        );
        this.executor = Executors.newSingleThreadExecutor();
        this.authorizationClient =
                Identity.getAuthorizationClient(context);

        context.addActivityEventListener(this);
    }

    // Account preference methods. Google authorization still requires
    // the user to approve the account and requested Drive scope.

    public void setDedicatedBackupAccount(String email) {
        preferences.edit()
                .putString(KEY_ACCOUNT, email == null ? "" : email.trim())
                .putBoolean(KEY_USE_MAIN, false)
                .apply();
    }

    public void setBackupAccount(String email) {
        setDedicatedBackupAccount(email);
    }

    public void useTrenditGoogleAccount() {
        preferences.edit()
                .putBoolean(KEY_USE_MAIN, true)
                .apply();
    }

    public String getBackupAccount() {
        return preferences.getString(KEY_ACCOUNT, "");
    }

    public boolean isUsingTrenditGoogleAccount() {
        return preferences.getBoolean(KEY_USE_MAIN, true);
    }

    // Google Drive authorization.

    public synchronized void requestDriveAccess(
            Activity activity,
            Callback<String> callback
    ) {
        if (closed) {
            callback.onError("Drive client has been closed.");
            return;
        }

        if (activity == null || activity.isFinishing()) {
            callback.onError("A valid Android Activity is required.");
            return;
        }

        if (authorizationInProgress) {
            callback.onError("A Google authorization request is already running.");
            return;
        }

        authorizationInProgress = true;
        pendingAuthorization = callback;

        AuthorizationRequest request =
                AuthorizationRequest.builder()
                        .setRequestedScopes(
                                Collections.singletonList(new Scope(DRIVE_SCOPE))
                        )
                        .build();

        authorizationClient.authorize(request)
                .addOnSuccessListener(result -> {
                    if (result == null) {
                        finishAuthorizationError("Google returned an empty authorization result.");
                        return;
                    }

                    if (result.hasResolution()) {
                        launchAuthorizationResolution(activity, result);
                    } else {
                        String token = result.getAccessToken();

                        if (token == null || token.trim().isEmpty()) {
                            finishAuthorizationError("Google did not return a Drive access token.");
                        } else {
                            finishAuthorizationSuccess(token);
                        }
                    }
                })
                .addOnFailureListener(error ->
                        finishAuthorizationError(
                                error.getMessage() == null
                                        ? "Google Drive authorization failed."
                                        : error.getMessage()
                        )
                );
    }

    private void launchAuthorizationResolution(
            Activity activity,
            AuthorizationResult result
    ) {
        try {
            if (result.getPendingIntent() == null) {
                finishAuthorizationError("Google did not provide an authorization screen.");
                return;
            }

            activity.startIntentSenderForResult(
                    result.getPendingIntent().getIntentSender(),
                    REQUEST_AUTHORIZE,
                    null,
                    0,
                    0,
                    0
            );
        } catch (Exception error) {
            finishAuthorizationError(
                    error.getMessage() == null
                            ? "Could not open Google authorization."
                            : error.getMessage()
            );
        }
    }

    @Override
    public void onActivityResult(
            Activity activity,
            int requestCode,
            int resultCode,
            Intent data
    ) {
        if (requestCode != REQUEST_AUTHORIZE) return;

        if (resultCode != Activity.RESULT_OK || data == null) {
            finishAuthorizationError("Google Drive access was cancelled.");
            return;
        }

        try {
            AuthorizationResult result =
                    authorizationClient.getAuthorizationResultFromIntent(data);

            String token = result == null ? null : result.getAccessToken();

            if (token == null || token.trim().isEmpty()) {
                finishAuthorizationError("Google did not return a Drive access token.");
            } else {
                finishAuthorizationSuccess(token);
            }
        } catch (Exception error) {
            finishAuthorizationError(
                    error.getMessage() == null
                            ? "Could not complete Google authorization."
                            : error.getMessage()
            );
        }
    }

    @Override
    public void onNewIntent(Intent intent) {
        // Not used by the authorization flow.
    }

    private synchronized void finishAuthorizationSuccess(String token) {
        Callback<String> callback = pendingAuthorization;
        pendingAuthorization = null;
        authorizationInProgress = false;

        if (callback != null) {
            callback.onSuccess(token);
        }
    }

    private synchronized void finishAuthorizationError(String message) {
        Callback<String> callback = pendingAuthorization;
        pendingAuthorization = null;
        authorizationInProgress = false;

        if (callback != null) {
            callback.onError(message);
        }
    }

    // Upload an encrypted backup file into Drive's hidden app data folder.

    public void uploadBackup(
            String accessToken,
            File file,
            String remoteName,
            Callback<String> callback
    ) {
        if (!validToken(accessToken) || file == null || !file.isFile()) {
            callback.onError("Invalid token or backup file.");
            return;
        }

        executor.execute(() -> {
            try {
                String boundary = "TrenditBoundary" + System.currentTimeMillis();

                JSONObject metadata = new JSONObject();
                metadata.put("name", safeName(remoteName));
                metadata.put("mimeType", "application/octet-stream");
                metadata.put("parents", new JSONArray().put("appDataFolder"));

                URL url = new URL(
                        DRIVE_UPLOAD_API + "?uploadType=multipart&fields=id,name"
                );

                HttpURLConnection connection =
                        (HttpURLConnection) url.openConnection();

                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(60000);
                connection.setRequestProperty(
                        "Authorization",
                        "Bearer " + accessToken
                );
                connection.setRequestProperty(
                        "Content-Type",
                        "multipart/related; boundary=" + boundary
                );

                try (OutputStream output = connection.getOutputStream()) {
                    writeText(output, "--" + boundary + "\r\n");
                    writeText(output, "Content-Type: application/json; charset=UTF-8\r\n\r\n");
                    writeText(output, metadata.toString() + "\r\n");

                    writeText(output, "--" + boundary + "\r\n");
                    writeText(output, "Content-Type: application/octet-stream\r\n\r\n");

                    try (InputStream input = new FileInputStream(file)) {
                        copy(input, output);
                    }

                    writeText(output, "\r\n--" + boundary + "--");
                }

                String response = readResponse(connection);
                int status = connection.getResponseCode();
                connection.disconnect();

                if (status < 200 || status >= 300) {
                    throw new IOException("Drive upload failed (" + status + "): " + response);
                }

                JSONObject result = new JSONObject(response);
                callback.onSuccess(result.optString("id"));

            } catch (Exception error) {
                callback.onError(message(error, "Drive upload failed."));
            }
        });
    }

    // List backups stored in the appDataFolder.

    public void listBackups(
            String accessToken,
            Callback<List<BackupFile>> callback
    ) {
        if (!validToken(accessToken)) {
            callback.onError("Invalid Drive access token.");
            return;
        }

        executor.execute(() -> {
            try {
                List<BackupFile> backups = new ArrayList<>();
                String pageToken = null;

                do {
                    String query =
                            "spaces=appDataFolder"
                                    + "&pageSize=100"
                                    + "&orderBy=modifiedTime%20desc"
                                    + "&fields=nextPageToken,files(id,name,mimeType,modifiedTime,size)"
                                    + "&q=" + encode("trashed=false");

                    if (pageToken != null) {
                        query += "&pageToken=" + encode(pageToken);
                    }

                    HttpURLConnection connection = open(
                            DRIVE_API + "?" + query,
                            "GET",
                            accessToken
                    );

                    String response = readResponse(connection);
                    int status = connection.getResponseCode();
                    connection.disconnect();

                    if (status < 200 || status >= 300) {
                        throw new IOException("Drive listing failed (" + status + "): " + response);
                    }

                    JSONObject json = new JSONObject(response);
                    JSONArray files = json.optJSONArray("files");

                    if (files != null) {
                        for (int i = 0; i < files.length(); i++) {
                            JSONObject item = files.getJSONObject(i);

                            backups.add(new BackupFile(
                                    item.optString("id"),
                                    item.optString("name"),
                                    item.optString("mimeType"),
                                    item.optString("modifiedTime"),
                                    parseLong(item.optString("size"))
                            ));
                        }
                    }

                    pageToken = json.optString("nextPageToken", null);
                    if (pageToken != null && pageToken.isEmpty()) {
                        pageToken = null;
                    }

                } while (pageToken != null);

                callback.onSuccess(backups);

            } catch (Exception error) {
                callback.onError(message(error, "Could not list Drive backups."));
            }
        });
    }

    // Download a Drive backup to a temporary file, then replace the destination.

    public void downloadBackup(
            String accessToken,
            String fileId,
            File destination,
            Callback<File> callback
    ) {
        if (!validToken(accessToken) || fileId == null || fileId.trim().isEmpty()
                || destination == null) {
            callback.onError("Invalid download request.");
            return;
        }

        executor.execute(() -> {
            File temporary = null;

            try {
                File parent = destination.getAbsoluteFile().getParentFile();

                if (parent == null) {
                    throw new IOException("Invalid backup destination.");
                }

                if (!parent.exists() && !parent.mkdirs()) {
                    throw new IOException("Could not create backup directory.");
                }

                temporary = File.createTempFile(
                        "trendit-drive-",
                        ".tmp",
                        parent
                );

                HttpURLConnection connection = open(
                        DRIVE_API + "/" + encodePath(fileId) + "?alt=media",
                        "GET",
                        accessToken
                );

                int status = connection.getResponseCode();

                if (status < 200 || status >= 300) {
                    String response = readResponse(connection);
                    connection.disconnect();
                    throw new IOException("Drive download failed (" + status + "): " + response);
                }

                try (InputStream input = connection.getInputStream();
                     FileOutputStream output = new FileOutputStream(temporary)) {
                    copy(input, output);
                    output.getFD().sync();
                }

                connection.disconnect();

                if (destination.exists() && !destination.delete()) {
                    throw new IOException("Could not replace the existing backup.");
                }

                if (!temporary.renameTo(destination)) {
                    throw new IOException("Could not finalize the downloaded backup.");
                }

                callback.onSuccess(destination);

            } catch (Exception error) {
                if (temporary != null && temporary.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    temporary.delete();
                }

                callback.onError(message(error, "Drive download failed."));
            }
        });
    }

    // Delete a backup from Drive.

    public void deleteBackup(
            String accessToken,
            String fileId,
            Callback<Boolean> callback
    ) {
        if (!validToken(accessToken) || fileId == null || fileId.trim().isEmpty()) {
            callback.onError("Invalid delete request.");
            return;
        }

        executor.execute(() -> {
            try {
                HttpURLConnection connection = open(
                        DRIVE_API + "/" + encodePath(fileId),
                        "DELETE",
                        accessToken
                );

                int status = connection.getResponseCode();
                String response = readResponse(connection);
                connection.disconnect();

                if (status < 200 || status >= 300) {
                    throw new IOException("Drive delete failed (" + status + "): " + response);
                }

                callback.onSuccess(true);

            } catch (Exception error) {
                callback.onError(message(error, "Could not delete Drive backup."));
            }
        });
    }

    private HttpURLConnection open(
            String address,
            String method,
            String accessToken
    ) throws IOException {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(address).openConnection();

        connection.setRequestMethod(method);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(60000);
        connection.setRequestProperty(
                "Authorization",
                "Bearer " + accessToken
        );

        return connection;
    }

    private static void copy(InputStream input, OutputStream output)
            throws IOException {
        byte[] buffer = new byte[8192];
        int count;

        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
        }

        output.flush();
    }

    private static void writeText(OutputStream output, String value)
            throws IOException {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String readResponse(HttpURLConnection connection)
            throws IOException {
        InputStream stream;

        try {
            stream = connection.getResponseCode() >= 400
                    ? connection.getErrorStream()
                    : connection.getInputStream();
        } catch (Exception error) {
            stream = connection.getErrorStream();
        }

        if (stream == null) return "";

        try (InputStream input = stream;
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            copy(input, output);
            return output.toString("UTF-8");
        }
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static String encodePath(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    }

    private static String safeName(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "trendit-backup.tdrivebackup";
        }

        return value.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static boolean validToken(String token) {
        return token != null && !token.trim().isEmpty();
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static String message(Exception error, String fallback) {
        return error.getMessage() == null || error.getMessage().trim().isEmpty()
                ? fallback
                : error.getMessage();
    }

    public void shutdown() {
        closed = true;
        reactContext.removeActivityEventListener(this);

        finishAuthorizationError("Drive client has been closed.");

        executor.shutdownNow();
    }
}
