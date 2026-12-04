
package com.trendit.app.storage;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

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
import java.util.List;

public final class DriveBackupClient {

    private static final String TAG = "TrenditDrive";
    private static final String API =
        "https://www.googleapis.com/drive/v3/files";
    private static final String UPLOAD_API =
        "https://www.googleapis.com/upload/drive/v3/files";
    private static final int MAX_BACKUP_BYTES = 512 * 1024 * 1024;

    private DriveBackupClient() {}

    public static JSONObject upload(
        Context context,
        String accessToken,
        File backupFile
    ) throws Exception {

        if (accessToken == null || accessToken.trim().isEmpty()) {
            throw new IllegalArgumentException("Google authorization is missing.");
        }

        if (backupFile == null || !backupFile.isFile()) {
            throw new IllegalArgumentException("Backup file does not exist.");
        }

        if (backupFile.length() <= 0 || backupFile.length() > MAX_BACKUP_BYTES) {
            throw new IllegalArgumentException("Backup must be between 1 byte and 512 MB.");
        }

        String boundary = "trendit_" + System.currentTimeMillis();
        String fileName = "trendit_portable_" +
            System.currentTimeMillis() + ".tbackup";

        JSONObject metadata = new JSONObject();
        metadata.put("name", fileName);
        metadata.put("mimeType", "application/octet-stream");
        metadata.put("parents", new JSONArray().put("appDataFolder"));
        metadata.put("description", "Encrypted Trendit portable backup");

        ByteArrayOutputStream body = new ByteArrayOutputStream();

        body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8));
        body.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
        body.write(("\r\n--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Type: application/octet-stream\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8));

        FileInputStream input = new FileInputStream(backupFile);
        byte[] buffer = new byte[16 * 1024];
        int count;

        while ((count = input.read(buffer)) != -1) {
            body.write(buffer, 0, count);
        }
        input.close();

        body.write(("\r\n--" + boundary + "--\r\n")
            .getBytes(StandardCharsets.UTF_8));

        HttpURLConnection connection = null;

        try {
            URL url = new URL(
                UPLOAD_API + "?uploadType=multipart&fields=id,name,modifiedTime,size"
            );

            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(60000);
            connection.setDoOutput(true);
            connection.setRequestProperty(
                "Authorization", "Bearer " + accessToken
            );
            connection.setRequestProperty(
                "Content-Type", "multipart/related; boundary=" + boundary
            );
            connection.setRequestProperty(
                "Content-Length", String.valueOf(body.size())
            );

            OutputStream output = connection.getOutputStream();
            body.writeTo(output);
            output.flush();
            output.close();

            int responseCode = connection.getResponseCode();
            String response = readResponse(connection, responseCode);

            if (responseCode < 200 || responseCode >= 300) {
                throw new Exception("Google Drive upload failed (" +
                    responseCode + "): " + response);
            }

            JSONObject result = new JSONObject(response);

            if (!result.has("id")) {
                throw new Exception("Google Drive did not return a backup ID.");
            }

            pruneOldBackups(accessToken, 5);
            return result;

        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    public static JSONArray listBackups(String accessToken) throws Exception {
        String query = "name contains 'trendit_portable_' " +
            "and 'appDataFolder' in parents and trashed = false";

        String urlString = API +
            "?spaces=appDataFolder" +
            "&pageSize=100" +
            "&orderBy=modifiedTime%20desc" +
            "&fields=files(id,name,mimeType,modifiedTime,size)" +
            "&q=" + URLEncoder.encode(query, "UTF-8");

        HttpURLConnection connection = null;

        try {
            URL url = new URL(urlString);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty(
                "Authorization", "Bearer " + accessToken
            );

            int responseCode = connection.getResponseCode();
            String response = readResponse(connection, responseCode);

            if (responseCode < 200 || responseCode >= 300) {
                throw new Exception("Could not list Drive backups (" +
                    responseCode + "): " + response);
            }

            return new JSONObject(response).optJSONArray("files") == null
                ? new JSONArray()
                : new JSONObject(response).getJSONArray("files");

        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    public static File downloadLatest(
        Context context,
        String accessToken
    ) throws Exception {

        JSONArray backups = listBackups(accessToken);

        if (backups.length() == 0) {
            throw new Exception("No Trendit cloud backup was found.");
        }

        JSONObject latest = backups.getJSONObject(0);
        String id = latest.getString("id");
        String name = latest.optString("name", "trendit_cloud_restore.tbackup");

        if (!name.matches("[A-Za-z0-9._-]+")) {
            name = "trendit_cloud_restore.tbackup";
        }

        File directory = BackupEngine.getBackupDirectory(context);

        if (!directory.exists() && !directory.mkdirs()) {
            throw new Exception("Could not create the local backup directory.");
        }

        File destination = new File(directory, name);
        HttpURLConnection connection = null;

        try {
            URL url = new URL(
                API + "/" + URLEncoder.encode(id, "UTF-8") + "?alt=media"
            );

            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(60000);
            connection.setRequestProperty(
                "Authorization", "Bearer " + accessToken
            );

            int responseCode = connection.getResponseCode();

            if (responseCode < 200 || responseCode >= 300) {
                throw new Exception("Could not download Drive backup (" +
                    responseCode + ").");
            }

            long declaredLength = connection.getContentLengthLong();

            if (declaredLength > MAX_BACKUP_BYTES) {
                throw new Exception("Cloud backup exceeds the 512 MB limit.");
            }

            File temporary = new File(
                directory, destination.getName() + ".download"
            );

            InputStream input = connection.getInputStream();
            FileOutputStream output = new FileOutputStream(temporary);

            byte[] buffer = new byte[16 * 1024];
            int count;
            long total = 0;

            while ((count = input.read(buffer)) != -1) {
                total += count;

                if (total > MAX_BACKUP_BYTES) {
                    throw new Exception("Cloud backup exceeds the 512 MB limit.");
                }

                output.write(buffer, 0, count);
            }

            output.flush();
            output.getFD().sync();
            output.close();
            input.close();

            if (total <= 0 || (declaredLength >= 0 && total != declaredLength)) {
                temporary.delete();
                throw new Exception("Downloaded backup is incomplete.");
            }

            if (destination.exists() && !destination.delete()) {
                temporary.delete();
                throw new Exception("Could not replace the downloaded backup.");
            }

            if (!temporary.renameTo(destination)) {
                temporary.delete();
                throw new Exception("Could not save the downloaded backup.");
            }

            return destination;

        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    public static void pruneOldBackups(
        String accessToken,
        int keep
    ) {
        try {
            JSONArray backups = listBackups(accessToken);

            for (int i = Math.max(0, keep); i < backups.length(); i++) {
                JSONObject backup = backups.getJSONObject(i);
                deleteFile(accessToken, backup.getString("id"));
            }

        } catch (Exception error) {
            android.util.Log.w(
                "TrenditDrive",
                "Old cloud backup cleanup was skipped.",
                error
            );
        }
    }

    private static void deleteFile(
        String accessToken,
        String fileId
    ) throws Exception {

        HttpURLConnection connection = null;

        try {
            URL url = new URL(
                API + "/" + URLEncoder.encode(fileId, "UTF-8")
            );

            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("DELETE");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty(
                "Authorization", "Bearer " + accessToken
            );

            int responseCode = connection.getResponseCode();

            if (responseCode != 204 && responseCode != 200) {
                throw new Exception("Could not remove an old Drive backup.");
            }

        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readResponse(
        HttpURLConnection connection,
        int responseCode
    ) throws Exception {

        InputStream stream = responseCode >= 400
            ? connection.getErrorStream()
            : connection.getInputStream();

        if (stream == null) return "";

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;

        while ((count = stream.read(buffer)) != -1) {
            output.write(buffer, 0, count);
        }

        stream.close();
        return output.toString("UTF-8");
    }
}
