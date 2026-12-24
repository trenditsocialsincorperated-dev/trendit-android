package com.trendit.app.push;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Small authenticated REST client used by the native call service while the WebView is asleep. */
public final class CallBackendClient {
    private static final String TAG = "TrenditCallBackend";
    private static final String PROJECT_ID = "trend-it-c7ea4";
    private static final String FIREBASE_API_KEY = "AIzaSyDn2cYKArmlHgfva7QFOtpOFppemZVdpjk";
    private static final String BASE_URL = "https://trendit-android.trenditsocialsincorperated.workers.dev";

    private CallBackendClient() {}

    public static final class Session {
        public final String idToken;
        public final String uid;
        public final String refreshToken;
        Session(String idToken, String uid, String refreshToken) {
            this.idToken = idToken; this.uid = uid; this.refreshToken = refreshToken;
        }
    }

    public static final class CallData {
        public final String id;
        public final String callerUid;
        public final String calleeUid;
        public final String channel;
        public final String type;
        public final String status;
        public final String updateTime;
        public final long createdAtMillis;
        CallData(String id, String callerUid, String calleeUid, String channel, String type,
                 String status, String updateTime, long createdAtMillis) {
            this.id = id; this.callerUid = callerUid; this.calleeUid = calleeUid;
            this.channel = channel; this.type = type; this.status = status;
            this.updateTime = updateTime; this.createdAtMillis = createdAtMillis;
        }
    }

    public static final class AgoraCredentials {
        public final String appId;
        public final String token;
        AgoraCredentials(String appId, String token) { this.appId = appId; this.token = token; }
    }

    public static Session refreshSession(String refreshToken) throws Exception {
        String body = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refreshToken, "UTF-8");
        JSONObject json = requestJson(
                "https://securetoken.googleapis.com/v1/token?key=" + FIREBASE_API_KEY,
                "POST", null, body, "application/x-www-form-urlencoded");
        String idToken = json.optString("id_token", "");
        String uid = json.optString("user_id", "");
        String rotatedRefreshToken = json.optString("refresh_token", refreshToken);
        if (idToken.isEmpty() || uid.isEmpty() || rotatedRefreshToken.isEmpty()) {
            throw new Exception("Firebase did not refresh the native call session.");
        }
        return new Session(idToken, uid, rotatedRefreshToken);
    }

    public static CallData getCall(String idToken, String callId) throws Exception {
        String path = URLEncoder.encode(callId, "UTF-8").replace("+", "%20");
        String url = "https://firestore.googleapis.com/v1/projects/" + PROJECT_ID
                + "/databases/(default)/documents/calls/" + path;
        JSONObject document = requestJson(url, "GET", idToken, null, null);
        JSONObject fields = document.optJSONObject("fields");
        if (fields == null) throw new Exception("Call details are missing.");
        return new CallData(
                callId,
                stringField(fields, "callerUid"),
                stringField(fields, "calleeUid"),
                stringField(fields, "channel"),
                stringField(fields, "type"),
                stringField(fields, "status"),
                document.optString("updateTime", ""),
                timestampField(fields, "createdAt"));
    }

    public static void setCallStatus(String idToken, String callId, String status,
                                     String expectedUpdateTime) throws Exception {
        String documentName = "projects/" + PROJECT_ID + "/databases/(default)/documents/calls/" + callId;
        JSONObject fields = new JSONObject();
        fields.put("status", new JSONObject().put("stringValue", status));
        JSONArray fieldPaths = new JSONArray();
        fieldPaths.put("status");

        if ("accepted".equals(status)) {
            fields.put("acceptedAt", new JSONObject().put("timestampValue", nowIso()));
            fieldPaths.put("acceptedAt");
        } else {
            fields.put("endedAt", new JSONObject().put("timestampValue", nowIso()));
            fieldPaths.put("endedAt");
        }

        JSONObject update = new JSONObject();
        update.put("name", documentName);
        update.put("fields", fields);

        JSONObject write = new JSONObject();
        write.put("update", update);
        write.put("updateMask", new JSONObject().put("fieldPaths", fieldPaths));
        if (expectedUpdateTime == null || expectedUpdateTime.isEmpty()) {
            throw new Exception("The call changed before the action could be applied.");
        }
        // Prevent a late Answer tap from reviving a call that the caller already cancelled.
        write.put("currentDocument", new JSONObject().put("updateTime", expectedUpdateTime));

        JSONObject request = new JSONObject();
        request.put("writes", new JSONArray().put(write));

        requestJson(
                "https://firestore.googleapis.com/v1/projects/" + PROJECT_ID
                        + "/databases/(default)/documents:commit",
                "POST", idToken, request.toString(), "application/json");
    }

    public static AgoraCredentials getAgoraCredentials(String channel, int uid) throws Exception {
        JSONObject body = new JSONObject();
        body.put("channelName", channel);
        body.put("uid", uid);
        JSONObject json = requestJson(BASE_URL + "/api/agora-token", "POST", null, body.toString(), "application/json");
        String appId = json.optString("appId", "");
        String token = json.optString("token", "");
        if (appId.isEmpty() || token.isEmpty() || !json.optBoolean("certificateConfigured", false)) {
            throw new Exception("The Agora token service did not return valid native call credentials.");
        }
        if (!channel.equals(json.optString("channel")) || uid != json.optInt("uid", -1)) {
            throw new Exception("The Agora token service returned credentials for a different call.");
        }
        return new AgoraCredentials(appId, token);
    }

    public static void sendCallStatusPush(String idToken, String recipientUid, String callId, String action) {
        try {
            JSONObject body = new JSONObject();
            body.put("recipientUid", recipientUid);
            body.put("type", "call");
            body.put("text", "Call status update");
            body.put("callId", callId);
            body.put("callAction", action);
            requestJson(BASE_URL + "/api/social-push", "POST", idToken, body.toString(), "application/json");
        } catch (Exception error) {
            Log.w(TAG, "Could not send native call status push.", error);
        }
    }

    public static int agoraUidForFirebaseUid(String firebaseUid) {
        long hash = 2166136261L;
        for (int i = 0; i < firebaseUid.length(); i++) {
            hash ^= firebaseUid.charAt(i);
            hash = (hash * 16777619L) & 0xffffffffL;
        }
        return (int) ((hash % 2147483646L) + 1L);
    }

    private static String stringField(JSONObject fields, String name) {
        JSONObject field = fields.optJSONObject(name);
        return field == null ? "" : field.optString("stringValue", "");
    }

    private static long timestampField(JSONObject fields, String name) {
        JSONObject field = fields.optJSONObject(name);
        String value = field == null ? "" : field.optString("timestampValue", "");
        if (value.length() < 19) return 0L;
        try {
            SimpleDateFormat parser = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            parser.setTimeZone(TimeZone.getTimeZone("UTC"));
            return parser.parse(value.substring(0, 19)).getTime();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static String nowIso() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }

    private static JSONObject requestJson(String url, String method, String idToken,
                                          String body, String contentType) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod(method);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(15000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            if (idToken != null && !idToken.isEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer " + idToken);
            }
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", contentType == null ? "application/json" : contentType);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                    output.flush();
                } finally {
                    java.util.Arrays.fill(bytes, (byte) 0);
                }
            }

            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String response = readFully(stream);
            if (status < 200 || status >= 300) {
                Log.w(TAG, method + " " + url + " returned HTTP " + status + ": " + response);
                throw new Exception("Call service request failed (HTTP " + status + ").");
            }
            return response.isEmpty() ? new JSONObject() : new JSONObject(response);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readFully(InputStream stream) throws Exception {
        if (stream == null) return "";
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString("UTF-8");
        }
    }
}
