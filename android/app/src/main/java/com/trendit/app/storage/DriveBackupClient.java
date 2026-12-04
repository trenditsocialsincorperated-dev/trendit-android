package com.trendit.app.storage;

import android.content.Context;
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
    private static final String API_BASE = "https://www.googleapis.com/drive/v3/files";
    private static final String UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3/files";
    private static final String APP_DATA_FOLDER = "appDataFolder";
    private static final String PREFS = "trendit_drive_account";
    private static final String PREF_ACCOUNT = "connected_account";
    private static final int CONNECT_TIMEOUT = 30000;
    private static final int READ_TIMEOUT = 60000;
    private static final int BUFFER_SIZE = 64 * 1024;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public interface Callback<T> {
        void onSuccess(T result);
        void onError(Exception error);
    }

    public static final class BackupFile {
        public final String id;
        public final String name;
        public final String mimeType;
        public final String modifiedTime;
        public final String createdTime;
        public final long size;

        BackupFile(JSONObject json) {
            id = json.optString("id", "");
            name = json.optString("name", "");
            mimeType = json.optString("mimeType", "");
            modifiedTime = json.optString("modifiedTime", "");
            createdTime = json.optString("createdTime", "");
            size = json.optLong("size", 0L);
        }
    }

    private final Context context;

    public DriveBackupClient(Context context) {
        this.context = context.getApplicationContext();
    }

    public void setConnectedAccount(String email) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(PREF_ACCOUNT, email == null ? "" : email).apply();
    }

    public void disconnect() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(PREF_ACCOUNT).apply();
    }

    public void uploadBackup(String token, File backup, String remoteName,
                             Callback<BackupFile> callback) {
        execute(() -> {
            if (backup == null || !backup.isFile()) {
                throw new Exception("The local backup file does not exist.");
            }
            if (remoteName == null || remoteName.trim().isEmpty()) {
                throw new Exception("A backup file name is required.");
            }

            String boundary = "TrenditBoundary-" + UUID.randomUUID();
            JSONObject metadata = new JSONObject();
            metadata.put("name", remoteName);
            metadata.put("parents", new JSONArray().put(APP_DATA_FOLDER));

            HttpURLConnection connection = openConnection(
                    UPLOAD_BASE + "?uploadType=multipart&fields=id,name,mimeType,modifiedTime,createdTime,size",
                    token, "POST");
            try {
                connection.setDoOutput(true);
                connection.setChunkedStreamingMode(BUFFER_SIZE);
                connection.setRequestProperty("Content-Type",
                        "multipart/related; boundary=" + boundary);

                try (OutputStream output = new BufferedOutputStream(connection.getOutputStream());
                     InputStream input = new BufferedInputStream(new FileInputStream(backup))) {
                    writeText(output, "--" + boundary + "\r\n");
                    writeText(output, "Content-Type: application/json; charset=UTF-8\r\n\r\n");
                    writeText(output, metadata.toString() + "\r\n");
                    writeText(output, "--" + boundary + "\r\n");
                    writeText(output, "Content-Type: application/octet-stream\r\n\r\n");
                    copy(input, output);
                    writeText(output, "\r\n--" + boundary + "--\r\n");
                    output.flush();
                }

                return new BackupFile(readJsonResponse(connection));
            } finally {
                connection.disconnect();
            }
        }, callback);
    }

    public void listBackups(String token, Callback<List<BackupFile>> callback) {
        execute(() -> {
            String query = "'appDataFolder' in parents and trashed=false";
            String url = API_BASE + "?spaces=appDataFolder&q=" + encode(query)
                    + "&pageSize=1000&orderBy=createdTime%20desc"
                    + "&fields=files(id,name,mimeType,modifiedTime,createdTime,size)";
            HttpURLConnection connection = openConnection(url, token, "GET");
            try {
                JSONObject response = readJsonResponse(connection);
                JSONArray files = response.optJSONArray("files");
                List<BackupFile> result = new ArrayList<>();
                if (files != null) {
                    for (int i = 0; i < files.length(); i++) {
                        JSONObject item = files.optJSONObject(i);
                        if (item != null) result.add(new BackupFile(item));
                    }
                }
                return result;
            } finally {
                connection.disconnect();
            }
        }, callback);
    }

    public void downloadBackup(String token, String fileId, File destination,
                               Callback<File> callback) {
        execute(() -> {
            if (fileId == null || fileId.trim().isEmpty()) {
                throw new Exception("Google Drive backup ID is missing.");
            }
            if (destination == null) throw new Exception("Download destination is missing.");

            File parent = destination.getParentFile();
            if (parent == null) throw new Exception("Invalid download destination.");
            if (!parent.isDirectory() && !parent.mkdirs()) {
                throw new Exception("Could not create download directory.");
            }

            File temporary = new File(parent, destination.getName() + ".download");
            HttpURLConnection connection = openConnection(
                    API_BASE + "/" + encodePath(fileId) + "?alt=media", token, "GET");
            try {
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) throw readHttpError(connection, status);

                try (InputStream input = new BufferedInputStream(connection.getInputStream());
                     FileOutputStream output = new FileOutputStream(temporary)) {
                    copy(input, output);
                    output.flush();
                    output.getFD().sync();
                }
            } catch (Exception error) {
                temporary.delete();
                throw error;
            } finally {
                connection.disconnect();
            }

            replaceFile(temporary, destination);
            return destination;
        }, callback);
    }

    public void deleteBackup(String token, String fileId, Callback<Boolean> callback) {
        execute(() -> {
            if (fileId == null || fileId.trim().isEmpty()) {
                throw new Exception("Google Drive backup ID is missing.");
            }
            HttpURLConnection connection = openConnection(
                    API_BASE + "/" + encodePath(fileId), token, "DELETE");
            try {
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) throw readHttpError(connection, status);
                return true;
            } finally {
                connection.disconnect();
            }
        }, callback);
    }

    private HttpURLConnection openConnection(String url, String token, String method)
            throws Exception {
        if (token == null || token.trim().isEmpty()) {
            throw new Exception("Google Drive is not authorized. Connect Drive again.");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(CONNECT_TIMEOUT);
        connection.setReadTimeout(READ_TIMEOUT);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "application/json");
        return connection;
    }

    private JSONObject readJsonResponse(HttpURLConnection connection) throws Exception {
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) throw readHttpError(connection, status);
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            copy(input, output);
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private Exception readHttpError(HttpURLConnection connection, int status) {
        String message = "Google Drive request failed (HTTP " + status + ").";
        try {
            InputStream errorStream = connection.getErrorStream();
            if (errorStream != null) {
                try (InputStream input = errorStream;
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    copy(input, output);
                    JSONObject json = new JSONObject(
                            new String(output.toByteArray(), StandardCharsets.UTF_8));
                    JSONObject details = json.optJSONObject("error");
                    if (details != null) message = details.optString("message", message);
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "Could not parse Google Drive error response.", error);
        }
        return new Exception(message);
    }

    private <T> void execute(Operation<T> operation, Callback<T> callback) {
        if (executor.isShutdown()) {
            callback.onError(new Exception("Google Drive client has been closed."));
            return;
        }
        executor.execute(() -> {
            try {
                callback.onSuccess(operation.run());
            } catch (Exception error) {
                Log.e(TAG, "Google Drive operation failed.", error);
                callback.onError(error);
            }
        });
    }

    private interface Operation<T> {
        T run() throws Exception;
    }

    private static void copy(InputStream input, OutputStream output) throws Exception {
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
    }

    private static void writeText(OutputStream output, String value) throws Exception {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String value) throws Exception {
        return java.net.URLEncoder.encode(value, "UTF-8");
    }

    private static String encodePath(String value) throws Exception {
        return java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    }

    private static void replaceFile(File temporary, File destination) throws Exception {
        File previous = new File(destination.getParentFile(), destination.getName() + ".previous");
        if (previous.exists()) previous.delete();
        boolean hadPrevious = destination.exists();
        if (hadPrevious && !destination.renameTo(previous)) {
            throw new Exception("Could not preserve existing downloaded backup.");
        }
        if (!temporary.renameTo(destination)) {
            if (hadPrevious) previous.renameTo(destination);
            throw new Exception("Could not finalize downloaded backup.");
        }
        if (previous.exists()) previous.delete();
    }

    public void shutdown() {
        executor.shutdown();
    }
}
