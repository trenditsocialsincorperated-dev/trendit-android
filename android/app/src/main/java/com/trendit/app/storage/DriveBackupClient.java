
package com.trendit.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DriveBackupClient {

    private static final String TAG = "TrenditDriveBackup";

    private static final String API_BASE =
            "https://www.googleapis.com/drive/v3/files";

    private static final String UPLOAD_BASE =
            "https://www.googleapis.com/upload/drive/v3/files";

    private static final String APP_DATA_FOLDER = "appDataFolder";

    private static final String PREFS = "trendit_drive_account";
    private static final String PREF_TRENDIT_ACCOUNT = "trendit_google_account";
    private static final String PREF_BACKUP_ACCOUNT = "dedicated_backup_account";
    private static final String PREF_USE_TRENDIT_ACCOUNT = "use_trendit_account";

    private static final int CONNECT_TIMEOUT = 30000;
    private static final int READ_TIMEOUT = 60000;

    private static final int BUFFER_SIZE = 64 * 1024;

    private final Context context;
    private final ExecutorService executor;

    public interface Callback<T> {
        void onSuccess(T result);
        void onError(Exception error);
    }

    public static final class AccountInfo {
        public final String email;
        public final boolean dedicatedAccount;

        public AccountInfo(String email, boolean dedicatedAccount) {
            this.email = email;
            this.dedicatedAccount = dedicatedAccount;
        }
    }

    public static final class BackupFile {
        public final String id;
        public final String name;
        public final String mimeType;
        public final String modifiedTime;
        public final String createdTime;
        public final long size;

        public BackupFile(
                String id,
                String name,
                String mimeType,
                String modifiedTime,
                String createdTime,
                long size
        ) {
            this.id = id;
            this.name = name;
            this.mimeType = mimeType;
            this.modifiedTime = modifiedTime;
            this.createdTime = createdTime;
            this.size = size;
        }

        static BackupFile fromJson(JSONObject json) {
            return new BackupFile(
                    json.optString("id", ""),
                    json.optString("name", ""),
                    json.optString("mimeType", ""),
                    json.optString("modifiedTime", ""),
                    json.optString("createdTime", ""),
                    json.optLong("size", 0L)
            );
        }
    }

    public DriveBackupClient(Context context) {
        this.context = context.getApplicationContext();
        this.executor = Executors.newSingleThreadExecutor();
    }

    private SharedPreferences preferences() {
        return context.getSharedPreferences(
                PREFS,
                Context.MODE_PRIVATE
        );
    }

    public void setTrenditGoogleAccount(String email) {
        preferences().edit()
                .putString(PREF_TRENDIT_ACCOUNT, email)
                .putBoolean(PREF_USE_TRENDIT_ACCOUNT, true)
                .apply();
    }

    public void setDedicatedBackupAccount(String email) {
        preferences().edit()
                .putString(PREF_BACKUP_ACCOUNT, email)
                .putBoolean(PREF_USE_TRENDIT_ACCOUNT, false)
                .apply();
    }

    public void setBackupAccount(String email) {
        setDedicatedBackupAccount(email);
    }

    public void useTrenditGoogleAccount() {
        preferences().edit()
                .putBoolean(PREF_USE_TRENDIT_ACCOUNT, true)
                .apply();
    }

    public AccountInfo getSelectedAccount() {
        SharedPreferences prefs = preferences();

        boolean useTrendit = prefs.getBoolean(
                PREF_USE_TRENDIT_ACCOUNT,
                true
        );

        String email = useTrendit
                ? prefs.getString(PREF_TRENDIT_ACCOUNT, "")
                : prefs.getString(PREF_BACKUP_ACCOUNT, "");

        return new AccountInfo(
                email == null ? "" : email,
                !useTrendit
        );
    }

    public String getBackupAccount() {
        AccountInfo account = getSelectedAccount();
        return account.email;
    }

    public boolean isUsingTrenditGoogleAccount() {
        return preferences().getBoolean(
                PREF_USE_TRENDIT_ACCOUNT,
                true
        );
    }

    public void clearDedicatedBackupAccount() {
        preferences().edit()
                .remove(PREF_BACKUP_ACCOUNT)
                .putBoolean(PREF_USE_TRENDIT_ACCOUNT, true)
                .apply();
    }

    public void disconnectBackupAccount() {
        preferences().edit()
                .remove(PREF_BACKUP_ACCOUNT)
                .remove(PREF_TRENDIT_ACCOUNT)
                .putBoolean(PREF_USE_TRENDIT_ACCOUNT, true)
                .apply();
    }

    public void uploadBackup(
            String accessToken,
            File backup,
            String remoteName,
            Callback<BackupFile> callback
    ) {
        execute(callback, () -> {
            if (backup == null || !backup.isFile()) {
                throw new Exception("The local backup file does not exist.");
            }

            if (remoteName == null || remoteName.trim().isEmpty()) {
                throw new Exception("A backup file name is required.");
            }

            String boundary = "TrenditBoundary-" + UUID.randomUUID();

            JSONObject metadata = new JSONObject();
            metadata.put("name", remoteName);
            metadata.put(
                    "parents",
                    new JSONArray().put(APP_DATA_FOLDER)
            );

            HttpURLConnection connection = openConnection(
                    UPLOAD_BASE + "?uploadType=multipart&fields=id,name,mimeType,modifiedTime,createdTime,size",
                    accessToken,
                    "POST"
            );

            connection.setDoOutput(true);
            connection.setRequestProperty(
                    "Content-Type",
                    "multipart/related; boundary=" + boundary
            );

            try (OutputStream output = new BufferedOutputStream(
                    connection.getOutputStream())) {

                writeText(output, "--" + boundary + "\r\n");
                writeText(output, "Content-Type: application/json; charset=UTF-8\r\n\r\n");
                writeText(output, metadata.toString() + "\r\n");

                writeText(output, "--" + boundary + "\r\n");
                writeText(output, "Content-Type: application/octet-stream\r\n\r\n");

                try (InputStream input = new BufferedInputStream(
                        new FileInputStream(backup))) {

                    byte[] buffer = new byte[BUFFER_SIZE];
                    int read;

                    while ((read = input.read(buffer)) != -1) {
                        output.write(buffer, 0, read);
                    }
                }

                writeText(output, "\r\n--" + boundary + "--\r\n");
                output.flush();
            }

            JSONObject response = readJsonResponse(connection);
            connection.disconnect();

            return BackupFile.fromJson(response);
        }, callback);
    }

    public void listBackups(
            String accessToken,
            Callback<List<BackupFile>> callback
    ) {
        execute(callback, () -> {
            String query = "'appDataFolder' in parents and trashed=false";

            String url = API_BASE
                    + "?spaces=appDataFolder"
                    + "&q=" + encode(query)
                    + "&pageSize=1000"
                    + "&orderBy=createdTime%20desc"
                    + "&fields=files(id,name,mimeType,modifiedTime,createdTime,size)";

            HttpURLConnection connection = openConnection(
                    url,
                    accessToken,
                    "GET"
            );

            JSONObject response = readJsonResponse(connection);
            connection.disconnect();

            JSONArray files = response.optJSONArray("files");
            List<BackupFile> result = new ArrayList<>();

            if (files != null) {
                for (int i = 0; i < files.length(); i++) {
                    JSONObject item = files.optJSONObject(i);

                    if (item != null) {
                        result.add(BackupFile.fromJson(item));
                    }
                }
            }

            return result;
        }, callback);
    }

    public void downloadBackup(
            String accessToken,
            String fileId,
            File destination,
            Callback<File> callback
    ) {
        execute(callback, () -> {
            if (fileId == null || fileId.trim().isEmpty()) {
                throw new Exception("Google Drive backup ID is missing.");
            }

            if (destination == null) {
                throw new Exception("Download destination is missing.");
            }

            File parent = destination.getParentFile();

            if (parent == null || (!parent.exists() && !parent.mkdirs())) {
                throw new Exception("Could not create download directory.");
            }

            File temporary = new File(
                    parent,
                    destination.getName() + ".download"
            );

            HttpURLConnection connection = openConnection(
                    API_BASE + "/" + encodePath(fileId) + "?alt=media",
                    accessToken,
                    "GET"
            );

            try (InputStream input = new BufferedInputStream(
                         connection.getInputStream());
                 FileOutputStream output = new FileOutputStream(temporary)) {

                byte[] buffer = new byte[BUFFER_SIZE];
                int read;

                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }

                output.flush();
                output.getFD().sync();

            } catch (Exception error) {
                temporary.delete();
                connection.disconnect();
                throw error;
            }

            connection.disconnect();

            if (destination.exists() && !destination.delete()) {
                temporary.delete();
                throw new Exception("Could not replace existing downloaded backup.");
            }

            if (!temporary.renameTo(destination)) {
                temporary.delete();
                throw new Exception("Could not finalize downloaded backup.");
            }

            return destination;
        }, callback);
    }

    public void deleteBackup(
            String accessToken,
            String fileId,
            Callback<Boolean> callback
    ) {
        execute(callback, () -> {
            if (fileId == null || fileId.trim().isEmpty()) {
                throw new Exception("Google Drive backup ID is missing.");
            }

            HttpURLConnection connection = openConnection(
                    API_BASE + "/" + encodePath(fileId),
                    accessToken,
                    "DELETE"
            );

            int status = connection.getResponseCode();

            if (status < 200 || status >= 300) {
                throw readHttpError(connection, status);
            }

            connection.disconnect();
            return true;
        }, callback);
    }

    private HttpURLConnection openConnection(
            String url,
            String accessToken,
            String method
    ) throws Exception {

        if (accessToken == null || accessToken.trim().isEmpty()) {
            throw new Exception(
                    "Google Drive authorization is missing. Please reconnect your account."
            );
        }

        HttpURLConnection connection = (HttpURLConnection)
                new URL(url).openConnection();

        connection.setRequestMethod(method);
        connection.setConnectTimeout(CONNECT_TIMEOUT);
        connection.setReadTimeout(READ_TIMEOUT);
        connection.setRequestProperty(
                "Authorization",
                "Bearer " + accessToken
        );
        connection.setRequestProperty(
                "Accept",
                "application/json"
        );

        return connection;
    }

    private JSONObject readJsonResponse(
            HttpURLConnection connection
    ) throws Exception {

        int status = connection.getResponseCode();

        if (status < 200 || status >= 300) {
            throw readHttpError(connection, status);
        }

        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {

            byte[] buffer = new byte[8192];
            int read;

            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }

            return new JSONObject(
                    new String(
                            output.toByteArray(),
                            StandardCharsets.UTF_8
                    )
            );
        }
    }

    private Exception readHttpError(
            HttpURLConnection connection,
            int status
    ) {
        String message = "Google Drive request failed (HTTP " + status + ").";

        try {
            InputStream errorStream = connection.getErrorStream();

            if (errorStream != null) {
                try (InputStream input = errorStream;
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {

                    byte[] buffer = new byte[4096];
                    int read;

                    while ((read = input.read(buffer)) != -1) {
                        output.write(buffer, 0, read);
                    }

                    JSONObject error = new JSONObject(
                            new String(
                                    output.toByteArray(),
                                    StandardCharsets.UTF_8
                            )
                    );

                    JSONObject details = error.optJSONObject("error");

                    if (details != null) {
                        message = details.optString("message", message);
                    }
                }
            }
        } catch (Exception ignored) {
            Log.w(TAG, "Could not read Google Drive error response.");
        } finally {
            connection.disconnect();
        }

        return new Exception(message);
    }

    private void execute(
            Callback<?> callback,
            Operation<?> operation,
            Callback callbackTarget
    ) {
        if (executor.isShutdown()) {
            callbackTarget.onError(
                    new Exception("Google Drive client has been closed.")
            );
            return;
        }

        executor.execute(() -> {
            try {
                Object result = operation.run();
                callbackTarget.onSuccess(result);
            } catch (Exception error) {
                Log.e(TAG, "Google Drive operation failed.", error);
                callbackTarget.onError(error);
            }
        });
    }

    private interface Operation<T> {
        T run() throws Exception;
    }

    private static void writeText(
            OutputStream output,
            String value
    ) throws Exception {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String value) throws Exception {
        return java.net.URLEncoder.encode(value, "UTF-8");
    }

    private static String encodePath(String value) throws Exception {
        return java.net.URLEncoder.encode(value, "UTF-8")
                .replace("+", "%20");
    }

    public void shutdown() {
        executor.shutdown();
    }
}
