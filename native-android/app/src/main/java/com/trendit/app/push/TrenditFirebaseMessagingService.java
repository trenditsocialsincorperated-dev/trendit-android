package com.trendit.app.push;

import android.content.Intent;
import android.os.Build;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

public class TrenditFirebaseMessagingService extends FirebaseMessagingService {
    @Override
    public void onMessageReceived(RemoteMessage message) {
        String type = message.getData().get("type");
        android.util.Log.i("TrenditPushDiag",
                "FCM received; type=" + type
                + ", hasNotificationPayload=" + (message.getNotification() != null)
                + ", dataKeys=" + message.getData().keySet()
                + ", priority=" + message.getPriority()
                + ", originalPriority=" + message.getOriginalPriority());

        if ("call".equals(type)) {
            String callAction = message.getData().get("callAction");
            if (
                "ended".equals(callAction) ||
                "declined".equals(callAction) ||
                "accepted".equals(callAction) ||
                "unavailable".equals(callAction)
            ) {
                IncomingCallService.stop(this, message.getData().get("callId"));
                if ("accepted".equals(callAction)) {
                    CallService.notifyRemoteAccepted(this, message.getData().get("callId"));
                } else if ("ended".equals(callAction) || "declined".equals(callAction)
                        || "unavailable".equals(callAction)) {
                    CallService.stopForRemoteEnd(this, message.getData().get("callId"));
                }
                return;
            }

            String caller = message.getData().get("senderName");
            String callId = message.getData().get("callId");
            String body = message.getData().get("body");
            String callType = body != null && body.toLowerCase(java.util.Locale.ROOT).contains("(video)")
                    ? "video" : "audio";
            Intent intent = new Intent(this, IncomingCallService.class);
            intent.setAction(IncomingCallService.ACTION_START);
            intent.putExtra("callerName", caller == null ? "Trendit user" : caller);
            intent.putExtra("callId", callId == null ? "" : callId);
            intent.putExtra("callType", callType);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
            return;
        }

        // Keep the complete FCM data payload. The notification's tap action
        // needs type, senderUid and postId to open the correct Trendit screen.
        android.util.Log.i("TrenditPushDiag",
                "Routing non-call FCM to TrenditNotification.show; type=" + type);
        TrenditNotification.show(this, message.getData());
    }

    @Override
    public void onNewToken(String token) {
        super.onNewToken(token);
        String uid = FirebaseAuth.getInstance().getCurrentUser() == null ? null : FirebaseAuth.getInstance().getCurrentUser().getUid();
        if (uid != null && token != null && !token.isEmpty()) {
            FirebaseFirestore.getInstance().collection("users").document(uid)
                    .set(java.util.Collections.singletonMap("fcmToken", token), SetOptions.merge());
        }
    }
}
