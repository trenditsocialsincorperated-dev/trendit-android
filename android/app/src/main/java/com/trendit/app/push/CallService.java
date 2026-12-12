package com.trendit.app.push;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.IBinder;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.trendit.app.R;

import io.agora.rtc2.ChannelMediaOptions;
import io.agora.rtc2.Constants;
import io.agora.rtc2.IRtcEngineEventHandler;
import io.agora.rtc2.RtcEngine;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class CallService extends Service {
    public static final String ACTION_ANSWER = "com.trendit.app.NATIVE_CALL_ANSWER";
    public static final String ACTION_OUTGOING = "com.trendit.app.NATIVE_CALL_OUTGOING";
    public static final String ACTION_REMOTE_ACCEPTED = "com.trendit.app.NATIVE_CALL_REMOTE_ACCEPTED";
    public static final String ACTION_DECLINE = "com.trendit.app.NATIVE_CALL_DECLINE";
    public static final String ACTION_END = "com.trendit.app.NATIVE_CALL_END";
    public static final String ACTION_TOGGLE_MIC = "com.trendit.app.NATIVE_CALL_TOGGLE_MIC";
    public static final String ACTION_TOGGLE_CAMERA = "com.trendit.app.NATIVE_CALL_TOGGLE_CAMERA";
    public static final String ACTION_STATE = "com.trendit.app.NATIVE_CALL_STATE";

    private static final String TAG = "TrenditCallService";
    private static final String CHANNEL_ID = "trendit_active_calls";
    private static final int NOTIFICATION_ID = 7410;

    private static volatile RtcEngine activeEngine;
    private static volatile int activeLocalUid;
    private static volatile String activeCallType = "audio";

    private ExecutorService executor;
    private Handler callTimeoutHandler;
    private Runnable callTimeoutRunnable;
    private static volatile String activeCallId = "";
    private String activeIdToken = "";
    private String callerUid = "";
    private String callerName = "Trendit call";
    private volatile boolean isOutgoing;
    private volatile boolean callAccepted;
    private volatile boolean serviceStopping;
    private boolean muted;
    private boolean cameraEnabled = true;

    public static void stopForRemoteEnd(Context context, String callId) {
        // Ignore stale terminal pushes for a different call.
        if (activeCallId != null && !activeCallId.isEmpty()
                && callId != null && !callId.isEmpty() && !activeCallId.equals(callId)) return;
        // The remote side has already committed the terminal call state.
        // Notify the separate call screen, then stop without starting a new microphone FGS.
        Intent state = new Intent(ACTION_STATE);
        state.setPackage(context.getPackageName());
        state.putExtra("callId", callId == null ? "" : callId);
        state.putExtra("status", "ended");
        state.putExtra("message", "Call ended");
        context.sendBroadcast(state);
        context.stopService(new Intent(context, CallService.class));
    }

    public static void notifyRemoteAccepted(Context context, String callId) {
        Intent intent = new Intent(context, CallService.class);
        intent.setAction(ACTION_REMOTE_ACCEPTED);
        intent.putExtra("callId", callId == null ? "" : callId);
        context.startService(intent);
    }

    public static RtcEngine getActiveEngine() { return activeEngine; }
    public static int getActiveLocalUid() { return activeLocalUid; }
    public static String getActiveCallType() { return activeCallType; }

    public static void toggleMicrophone(Context context) {
        Intent intent = new Intent(context, CallService.class);
        intent.setAction(ACTION_TOGGLE_MIC);
        context.startService(intent);
    }

    public static void toggleCamera(Context context) {
        Intent intent = new Intent(context, CallService.class);
        intent.setAction(ACTION_TOGGLE_CAMERA);
        context.startService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        executor = Executors.newSingleThreadExecutor();
        callTimeoutHandler = new Handler(Looper.getMainLooper());
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        String requestedCallId = intent.getStringExtra("callId");
        if (requestedCallId == null) requestedCallId = "";
        String requestedCallerName = intent.getStringExtra("callerName");
        if (requestedCallerName != null && !requestedCallerName.trim().isEmpty()) callerName = requestedCallerName;

        if (ACTION_TOGGLE_MIC.equals(action)) {
            muted = !muted;
            RtcEngine engine = activeEngine;
            if (engine != null) engine.muteLocalAudioStream(muted);
            broadcastState("connected", muted ? "Microphone muted" : "Microphone on");
            updateOngoingNotification(muted ? "Call active · Microphone muted" : "Call active");
            return START_STICKY;
        }

        if (ACTION_TOGGLE_CAMERA.equals(action)) {
            cameraEnabled = !cameraEnabled;
            RtcEngine engine = activeEngine;
            if (engine != null) engine.muteLocalVideoStream(!cameraEnabled);
            broadcastState("connected", cameraEnabled ? "Camera on" : "Camera off");
            return START_STICKY;
        }

        if (ACTION_REMOTE_ACCEPTED.equals(action)) {
            if (!activeCallId.isEmpty()) {
                if (requestedCallId.isEmpty() || activeCallId.equals(requestedCallId)) {
                    callAccepted = true;
                    clearOutgoingTimeout();
                    broadcastState("connected", "Connected");
                    updateOngoingNotification("Call active");
                }
                return START_STICKY;
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        if (ACTION_OUTGOING.equals(action)) {
            if (!activeCallId.isEmpty() && !requestedCallId.isEmpty()
                    && !activeCallId.equals(requestedCallId)) return START_STICKY;
            serviceStopping = false;
            activeCallId = requestedCallId;
            isOutgoing = true;
            callAccepted = false;
            String requestedType = intent.getStringExtra("callType");
            activeCallType = "video".equalsIgnoreCase(requestedType) ? "video" : "audio";
            startAsForeground("Calling…", true);
            scheduleOutgoingTimeout(activeCallId);
            executor.execute(() -> startOutgoingCall(activeCallId));
            return START_STICKY;
        }

        if (ACTION_END.equals(action)) {
            serviceStopping = true;
            if (!activeCallId.isEmpty() && !requestedCallId.isEmpty()
                    && !activeCallId.equals(requestedCallId)) return START_NOT_STICKY;
            if (activeCallId.isEmpty()) activeCallId = requestedCallId;
            startAsForeground("Ending call…", false);
            cleanupEngine();
            final String callId = activeCallId;
            executor.execute(() -> endCall(callId, "ended"));
            return START_NOT_STICKY;
        }

        if (ACTION_DECLINE.equals(action)) {
            if (!activeCallId.isEmpty() && !requestedCallId.isEmpty()
                    && !activeCallId.equals(requestedCallId)) return START_STICKY;
            serviceStopping = true;
            activeCallId = requestedCallId;
            startAsForeground("Declining call…", false);
            cleanupEngine();
            executor.execute(() -> endCall(activeCallId, "declined"));
            return START_NOT_STICKY;
        }

        if (ACTION_ANSWER.equals(action)) {
            if (!activeCallId.isEmpty() && !requestedCallId.isEmpty()
                    && !activeCallId.equals(requestedCallId)) return START_STICKY;
            serviceStopping = false;
            activeCallId = requestedCallId;
            isOutgoing = false;
            callAccepted = false;
            startAsForeground("Connecting call…", true);
            executor.execute(() -> answerCall(activeCallId));
            return START_STICKY;
        }

        return START_NOT_STICKY;
    }

    private void answerCall(String callId) {
        IncomingCallService.stop(getApplicationContext(), callId);
        try {
            String refreshToken = CallAuthStore.read(getApplicationContext());
            if (refreshToken == null || refreshToken.isEmpty()) {
                throw new Exception("Open Trendit and sign in once before answering calls.");
            }

            CallBackendClient.Session session = CallBackendClient.refreshSession(refreshToken);
            CallAuthStore.save(getApplicationContext(), session.refreshToken);
            CallBackendClient.CallData call = CallBackendClient.getCall(session.idToken, callId);
            if (!session.uid.equals(call.calleeUid)) throw new Exception("This call belongs to a different account.");
            if (!"calling".equals(call.status) && !"ringing".equals(call.status)) {
                throw new Exception("This call is no longer available.");
            }
            if (call.channel.isEmpty() || call.callerUid.isEmpty()) {
                throw new Exception("The incoming call details are incomplete.");
            }

            boolean video = "video".equalsIgnoreCase(call.type);
            requireCallPermissions(video);
            int uid = CallBackendClient.agoraUidForFirebaseUid(session.uid);
            CallBackendClient.AgoraCredentials credentials =
                    CallBackendClient.getAgoraCredentials(call.channel, uid);

            // Apply acceptance only if the call document is still the version we inspected.
            CallBackendClient.CallData latest = CallBackendClient.getCall(session.idToken, callId);
            if (serviceStopping || !session.uid.equals(latest.calleeUid)
                    || (!"calling".equals(latest.status) && !"ringing".equals(latest.status))) {
                throw new Exception("The caller cancelled or the call was answered elsewhere.");
            }
            CallBackendClient.setCallStatus(session.idToken, callId, "accepted", latest.updateTime);
            CallBackendClient.sendCallStatusPush(session.idToken, call.callerUid, callId, "accepted");

            isOutgoing = false;
            callAccepted = true;
            joinAgoraChannel(call, session, credentials, false);
            broadcastState("connecting", video ? "Connecting video…" : "Connecting audio…");
        } catch (Exception error) {
            Log.e(TAG, "Could not answer native call " + callId, error);
            if (!serviceStopping) markCallFailed(callId, false);
            IncomingCallService.stop(getApplicationContext(), callId);
            broadcastState("error", error.getMessage() == null ? "Could not answer the call." : error.getMessage());
            cleanupEngine();
            stopForeground(true);
            stopSelf();
        }
    }

    private void startOutgoingCall(String callId) {
        try {
            String refreshToken = CallAuthStore.read(getApplicationContext());
            if (refreshToken == null || refreshToken.isEmpty()) {
                throw new Exception("Open Trendit and sign in once before placing calls.");
            }
            CallBackendClient.Session session = CallBackendClient.refreshSession(refreshToken);
            CallAuthStore.save(getApplicationContext(), session.refreshToken);
            CallBackendClient.CallData call = CallBackendClient.getCall(session.idToken, callId);
            if (!session.uid.equals(call.callerUid)) throw new Exception("This call belongs to a different account.");
            if (!"calling".equals(call.status) && !"ringing".equals(call.status)
                    && !"accepted".equals(call.status)) {
                throw new Exception("This call is no longer available.");
            }
            if (call.channel.isEmpty() || call.calleeUid.isEmpty()) {
                throw new Exception("The outgoing call details are incomplete.");
            }

            boolean video = "video".equalsIgnoreCase(call.type);
            requireCallPermissions(video);
            int uid = CallBackendClient.agoraUidForFirebaseUid(session.uid);
            CallBackendClient.AgoraCredentials credentials =
                    CallBackendClient.getAgoraCredentials(call.channel, uid);

            isOutgoing = true;
            callAccepted = "accepted".equals(call.status);
            joinAgoraChannel(call, session, credentials, true);

            CallBackendClient.CallData latest = CallBackendClient.getCall(session.idToken, callId);
            if ("accepted".equals(latest.status)) {
                callAccepted = true;
                clearOutgoingTimeout();
                broadcastState("connected", "Connected");
                updateOngoingNotification("Call active");
            } else if ("ended".equals(latest.status) || "declined".equals(latest.status)
                    || "unavailable".equals(latest.status)) {
                throw new Exception("The other person is no longer available.");
            } else {
                broadcastState("calling", "Calling…");
                updateOngoingNotification("Calling…");
            }
        } catch (Exception error) {
            Log.e(TAG, "Could not start native outgoing call " + callId, error);
            if (!serviceStopping) markCallFailed(callId, true);
            broadcastState("error", error.getMessage() == null ? "Could not start the call." : error.getMessage());
            cleanupEngine();
            stopForeground(true);
            stopSelf();
        }
    }

    private void requireCallPermissions(boolean video) throws Exception {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            throw new Exception("Microphone permission is required for calls.");
        }
        if (video && ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            throw new Exception("Camera permission is required for video calls.");
        }
    }

    private void joinAgoraChannel(CallBackendClient.CallData call,
                                  CallBackendClient.Session session,
                                  CallBackendClient.AgoraCredentials credentials,
                                  boolean outgoing) throws Exception {
        if (serviceStopping) throw new Exception("The call has already ended.");
        boolean video = "video".equalsIgnoreCase(call.type);
        int uid = CallBackendClient.agoraUidForFirebaseUid(session.uid);
        activeIdToken = session.idToken;
        callerUid = call.callerUid;
        activeCallType = video ? "video" : "audio";
        activeLocalUid = uid;
        startAsForeground(outgoing ? "Calling…" : "Connecting call…", true);

        IRtcEngineEventHandler handler = new IRtcEngineEventHandler() {
            @Override
            public void onJoinChannelSuccess(String channel, int joinedUid, int elapsed) {
                boolean waiting = isOutgoing && !callAccepted;
                broadcastState(waiting ? "calling" : "connected", waiting ? "Calling…" : "Connected");
                updateOngoingNotification(waiting ? "Calling…" : "Call active");
            }

            @Override
            public void onUserJoined(int remoteUid, int elapsed) {
                Intent state = new Intent(ACTION_STATE);
                state.setPackage(getPackageName());
                state.putExtra("callId", activeCallId);
                state.putExtra("status", "remote-joined");
                state.putExtra("remoteUid", remoteUid);
                sendBroadcast(state);
            }

            @Override
            public void onUserOffline(int remoteUid, int reason) {
                broadcastState("remote-left", "The other person left the call.");
            }

            @Override
            public void onError(int err) {
                broadcastState("error", "Agora call error " + err);
                Log.e(TAG, "Agora engine error: " + err);
            }
        };

        activeEngine = RtcEngine.create(getApplicationContext(), credentials.appId, handler);
        if (serviceStopping) {
            cleanupEngine();
            throw new Exception("The call has already ended.");
        }
        activeEngine.setChannelProfile(Constants.CHANNEL_PROFILE_COMMUNICATION);
        activeEngine.enableAudio();
        if (video) activeEngine.enableVideo();
        activeEngine.setEnableSpeakerphone(video);

        ChannelMediaOptions options = new ChannelMediaOptions();
        options.clientRoleType = Constants.CLIENT_ROLE_BROADCASTER;
        options.channelProfile = Constants.CHANNEL_PROFILE_COMMUNICATION;
        options.publishMicrophoneTrack = true;
        options.publishCameraTrack = video;
        options.autoSubscribeAudio = true;
        options.autoSubscribeVideo = true;

        int joinResult = activeEngine.joinChannel(credentials.token, call.channel, uid, options);
        if (joinResult != 0) throw new Exception("Agora could not join the call (code " + joinResult + ").");
    }

    private void scheduleOutgoingTimeout(String callId) {
        clearOutgoingTimeout();
        callTimeoutRunnable = () -> {
            if (isOutgoing && !callAccepted && callId.equals(activeCallId)) {
                executor.execute(() -> timeoutOutgoingCall(callId));
            }
        };
        callTimeoutHandler.postDelayed(callTimeoutRunnable, 45000L);
    }

    private void clearOutgoingTimeout() {
        if (callTimeoutHandler != null && callTimeoutRunnable != null) {
            callTimeoutHandler.removeCallbacks(callTimeoutRunnable);
        }
        callTimeoutRunnable = null;
    }

    private void timeoutOutgoingCall(String callId) {
        try {
            String refreshToken = CallAuthStore.read(getApplicationContext());
            if (refreshToken == null || refreshToken.isEmpty()) throw new Exception("Call session expired.");
            CallBackendClient.Session session = CallBackendClient.refreshSession(refreshToken);
            CallAuthStore.save(getApplicationContext(), session.refreshToken);
            CallBackendClient.CallData call = CallBackendClient.getCall(session.idToken, callId);
            if (!session.uid.equals(call.callerUid)) throw new Exception("Call owner changed.");
            if ("accepted".equals(call.status)) {
                callAccepted = true;
                clearOutgoingTimeout();
                broadcastState("connected", "Connected");
                updateOngoingNotification("Call active");
                return;
            }
            if ("calling".equals(call.status) || "ringing".equals(call.status)) {
                CallBackendClient.setCallStatus(session.idToken, callId, "unavailable", call.updateTime);
                CallBackendClient.sendCallStatusPush(session.idToken, call.calleeUid, callId, "unavailable");
                broadcastState("unavailable", "No answer");
            } else {
                broadcastState(call.status, "Call " + call.status);
            }
        } catch (Exception error) {
            Log.w(TAG, "Native outgoing call timeout check failed.", error);
            broadcastState("error", "Could not confirm whether the call was answered.");
        } finally {
            if (!callAccepted) {
                cleanupEngine();
                stopForeground(true);
                stopSelf();
            }
        }
    }

    private void markCallFailed(String callId, boolean outgoing) {
        try {
            String refreshToken = CallAuthStore.read(getApplicationContext());
            if (refreshToken == null || refreshToken.isEmpty()) return;
            CallBackendClient.Session session = CallBackendClient.refreshSession(refreshToken);
            CallAuthStore.save(getApplicationContext(), session.refreshToken);
            CallBackendClient.CallData call = CallBackendClient.getCall(session.idToken, callId);
            String recipientUid;
            if (outgoing && session.uid.equals(call.callerUid)) {
                recipientUid = call.calleeUid;
            } else if (!outgoing && session.uid.equals(call.calleeUid)) {
                recipientUid = call.callerUid;
            } else {
                return;
            }

            String nextStatus;
            if ("accepted".equals(call.status)) nextStatus = "ended";
            else if ("calling".equals(call.status) || "ringing".equals(call.status)) {
                nextStatus = outgoing ? "unavailable" : "declined";
            } else {
                return;
            }
            CallBackendClient.setCallStatus(session.idToken, callId, nextStatus, call.updateTime);
            CallBackendClient.sendCallStatusPush(session.idToken, recipientUid, callId, nextStatus);
        } catch (Exception error) {
            Log.w(TAG, "Could not close a failed native call cleanly.", error);
        }
    }

    private void endCall(String callId, String status) {
        try {
            String refreshToken = CallAuthStore.read(getApplicationContext());
            if (refreshToken != null && !refreshToken.isEmpty() && callId != null && !callId.isEmpty()) {
                CallBackendClient.Session session = CallBackendClient.refreshSession(refreshToken);
                CallAuthStore.save(getApplicationContext(), session.refreshToken);
                CallBackendClient.CallData call = CallBackendClient.getCall(session.idToken, callId);
                if ((session.uid.equals(call.calleeUid) || session.uid.equals(call.callerUid))
                        && ("calling".equals(call.status) || "ringing".equals(call.status)
                        || "accepted".equals(call.status))) {
                    String recipientUid = session.uid.equals(call.callerUid) ? call.calleeUid : call.callerUid;
                    CallBackendClient.setCallStatus(session.idToken, callId, status, call.updateTime);
                    CallBackendClient.sendCallStatusPush(session.idToken, recipientUid, callId, status);
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "Native call status update failed.", error);
        } finally {
            cleanupEngine();
            IncomingCallService.stop(getApplicationContext(), callId);
            broadcastState(status, "Call " + status);
            stopForeground(true);
            stopSelf();
        }
    }

    private void cleanupEngine() {
        clearOutgoingTimeout();
        RtcEngine engine = activeEngine;
        activeEngine = null;
        activeLocalUid = 0;
        activeCallType = "audio";
        isOutgoing = false;
        callAccepted = false;
        if (engine != null) {
            try { engine.leaveChannel(); } catch (Exception ignored) {}
            try { RtcEngine.destroy(); } catch (Exception ignored) {}
        }
        activeIdToken = "";
        callerUid = "";
        muted = false;
        cameraEnabled = true;
    }

    private void startAsForeground(String text, boolean needsMicrophone) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 34) {
            int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL;
            if (needsMicrophone) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                if ("video".equals(activeCallType)) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            }
            startForeground(NOTIFICATION_ID, notification, types);
        } else if (Build.VERSION.SDK_INT >= 30) {
            int types = needsMicrophone
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            if (needsMicrophone && "video".equals(activeCallType)) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            }
            startForeground(NOTIFICATION_ID, notification, types);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, 0);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void updateOngoingNotification(String text) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification(text));
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, CallActivity.class);
        open.putExtra("callId", activeCallId);
        open.putExtra("callerName", callerName);
        open.putExtra("callType", activeCallType);
        open.putExtra("callDirection", isOutgoing ? "outgoing" : "incoming");
        PendingIntent content = PendingIntent.getActivity(this, 7411, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent end = new Intent(this, CallService.class);
        end.setAction(ACTION_END);
        end.putExtra("callId", activeCallId);
        PendingIntent endPending = PendingIntent.getService(this, 7412, end,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(callerName)
                .setContentText(text)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setContentIntent(content)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "End", endPending)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "Active calls", NotificationManager.IMPORTANCE_HIGH);
                channel.setDescription("Ongoing Trendit calls");
                channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                manager.createNotificationChannel(channel);
            }
        }
    }

    private void broadcastState(String status, String message) {
        Intent intent = new Intent(ACTION_STATE);
        intent.setPackage(getPackageName());
        intent.putExtra("callId", activeCallId);
        intent.putExtra("status", status);
        intent.putExtra("message", message);
        sendBroadcast(intent);
    }

    @Override
    public void onDestroy() {
        serviceStopping = true;
        cleanupEngine();
        clearOutgoingTimeout();
        if (executor != null) executor.shutdown();
        activeCallId = "";
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
