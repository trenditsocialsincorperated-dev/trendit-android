package com.trendit.app.push;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import androidx.core.app.NotificationCompat;
import com.trendit.app.R;

public class IncomingCallService extends Service {
    public static final String ACTION_START = "com.trendit.app.CALL_ALERT_START";
    public static final String ACTION_STOP = "com.trendit.app.CALL_ALERT_STOP";
    private static final String CHANNEL = "trendit_incoming_calls";
    private static final int NOTIFICATION_ID = 7401;
    private Ringtone ringtone;
    private static volatile String activeCallId = "";
    private String activeCallType = "audio";

    public static void stop(Context context) { stop(context, null); }

    public static void stop(Context context, String callId) {
        String currentCallId = activeCallId;
        if (currentCallId == null || currentCallId.isEmpty()) return;
        if (callId != null && !callId.isEmpty() && !currentCallId.equals(callId)) return;
        context.stopService(new Intent(context, IncomingCallService.class));
    }

    @Override public void onCreate() { super.onCreate(); createChannel(); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Never resurrect a call alert when Android recreates this service without
        // its original intent. A ringing service must only start from a fresh FCM invite.
        if (intent == null) {
            stopAlert();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(intent.getAction())) {
            String requestedCallId = intent.getStringExtra("callId");
            if (requestedCallId == null || requestedCallId.isEmpty() || requestedCallId.equals(activeCallId)) stopAlert();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction())) {
            stopAlert();
            return START_NOT_STICKY;
        }
        String caller = intent.getStringExtra("callerName");
        String callId = intent.getStringExtra("callId");
        String callType = intent.getStringExtra("callType");
        if (callId == null) callId = "";
        activeCallType = "video".equalsIgnoreCase(callType) ? "video" : "audio";
        if (!activeCallId.isEmpty() && !activeCallId.equals(callId)) stopRingtone();
        activeCallId = callId;
        Intent open = new Intent(this, CallActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        open.putExtra("callId", callId);
        open.putExtra("callerName", caller == null ? "Trendit user" : caller);
        open.putExtra("callType", activeCallType);
        open.setAction("com.trendit.app.CALL_SCREEN_OPEN");
        PendingIntent fullScreen = PendingIntent.getActivity(this, 7402 + Math.abs(callId.hashCode() % 10000),
            open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher).setContentTitle("Incoming Trendit call")
            .setContentText((caller == null ? "Someone" : caller) + " is calling you")
            .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setOngoing(true)
            .setFullScreenIntent(fullScreen, true).setContentIntent(fullScreen)
            .addAction(android.R.drawable.ic_menu_call, "Answer", callActionIntent(callId, caller, "answer", 7403))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Decline", callActionIntent(callId, caller, "decline", 7404))
            .setAutoCancel(false).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(NOTIFICATION_ID, notification);
        startRingtone();
        return START_NOT_STICKY;
    }

    private PendingIntent callActionIntent(String callId, String callerName, String action, int requestCode) {
        Intent intent = new Intent(this, CallActivity.class);
        intent.setAction("com.trendit.app.CALL_NOTIFICATION_ACTION." + action);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra("callId", callId);
        intent.putExtra("callerName", callerName == null ? "Trendit user" : callerName);
        intent.putExtra("callType", activeCallType);
        intent.putExtra("callAction", action);
        int uniqueRequestCode = requestCode + Math.abs(callId.hashCode() % 10000);
        return PendingIntent.getActivity(this, uniqueRequestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Incoming calls", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Incoming Trendit audio and video calls");
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            channel.setSound(null, null);
            manager.createNotificationChannel(channel);
        }
    }

    private void startRingtone() {
        stopRingtone();
        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            ringtone = RingtoneManager.getRingtone(this, uri);
            if (ringtone != null) {
                if (Build.VERSION.SDK_INT >= 28) ringtone.setLooping(true);
                ringtone.play();
            }
        } catch (Exception ignored) {
            ringtone = null;
        }
    }

    private void stopRingtone() {
        Ringtone current = ringtone;
        ringtone = null;
        if (current != null) {
            try {
                if (current.isPlaying()) current.stop();
            } catch (Exception ignored) { }
        }
    }

    private void stopAlert() {
        stopRingtone();
        activeCallId = "";
        activeCallType = "audio";
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        stopRingtone();
        activeCallId = "";
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
