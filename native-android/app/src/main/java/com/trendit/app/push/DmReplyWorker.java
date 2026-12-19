package com.trendit.app.push;

import android.app.Notification;
import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import com.google.firebase.auth.FirebaseAuth;
import com.google.android.gms.tasks.Tasks;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Exchanges the locally protected Firebase refresh token and posts a verified reply. */
public final class DmReplyWorker extends Worker {
    static final String KEY_RECIPIENT_UID = "recipientUid";
    static final String KEY_TEXT = "replyText";
    static final String KEY_MESSAGE_ID = "clientMessageId";
    static final String KEY_NOTIFICATION_ID = "notificationId";
    private static final String FIREBASE_API_KEY = "AIzaSyDV14Wa8eMGDGcMhbGsVqja4XR7MxGAZas";
    private static final String BACKEND_URL = "https://trendit-android.trenditsocialsincorperated.workers.dev/api/dm-notification-reply";

    public DmReplyWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull @Override public Result doWork() {
        final String recipient = getInputData().getString(KEY_RECIPIENT_UID);
        final String text = getInputData().getString(KEY_TEXT);
        final String messageId = getInputData().getString(KEY_MESSAGE_ID);
        final int notificationId = getInputData().getInt(KEY_NOTIFICATION_ID, 0);
        if (recipient == null || text == null || text.trim().isEmpty() || messageId == null) return Result.failure();
        try {
            com.google.firebase.auth.FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) {
                updateNotification(notificationId, "Open Trendit and sign in to send this reply.");
                return Result.failure();
            }
            String idToken = Tasks.await(user.getIdToken(false)).getToken();
            if (idToken == null || idToken.isEmpty()) return Result.retry();
            JSONObject payload = new JSONObject();
            payload.put("recipientUid", recipient);
            payload.put("text", text);
            payload.put("clientMessageId", messageId);
            HttpURLConnection connection = (HttpURLConnection) new URL(BACKEND_URL).openConnection();
            try {
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(20000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setRequestProperty("Authorization", "Bearer " + idToken);
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
                int status = connection.getResponseCode();
                String response = readBody(status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream());
                if (status >= 200 && status < 300) {
                    updateNotification(notificationId, "Reply sent");
                    Log.i("TrenditDmReply", "Background reply delivered; status=" + status);
                    return Result.success();
                }
                Log.w("TrenditDmReply", "Reply endpoint returned HTTP " + status + ": " + response);
                if (status == 401) {
                    updateNotification(notificationId, "Session expired. Open Trendit and sign in again.");
                    return Result.failure();
                }
                if (status >= 400 && status < 500) {
                    updateNotification(notificationId, "Couldn't send reply. Open Trendit to try again.");
                    return Result.failure();
                }
                return Result.retry();
            } finally { connection.disconnect(); }
        } catch (Exception error) {
            Log.w("TrenditDmReply", "Background reply attempt failed; WorkManager will retry.", error);
            return Result.retry();
        }
    }

    private static String exchangeRefreshToken(String refreshToken) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(
            "https://securetoken.googleapis.com/v1/token?key=" + FIREBASE_API_KEY).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            String form = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refreshToken, "UTF-8");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(form.getBytes(StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            String body = readBody(status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream());
            if (status < 200 || status >= 300) throw new IllegalStateException("Firebase token exchange HTTP " + status);
            String token = new JSONObject(body).optString("id_token", "");
            if (token.isEmpty()) throw new IllegalStateException("Firebase returned no ID token.");
            return token;
        } finally { connection.disconnect(); }
    }

    private static String readBody(InputStream stream) throws Exception {
        if (stream == null) return "";
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) result.append(line);
        }
        return result.toString();
    }

    private void updateNotification(int notificationId, String message) {
        if (notificationId <= 0) return;
        Notification notification = new NotificationCompat.Builder(getApplicationContext(), TrenditNotification.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Trendit")
            .setContentText(message)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build();
        try { NotificationManagerCompat.from(getApplicationContext()).notify(notificationId, notification); }
        catch (SecurityException error) { Log.w("TrenditDmReply", "Could not update reply notification.", error); }
    }
}
