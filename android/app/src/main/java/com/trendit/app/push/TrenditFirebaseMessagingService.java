package com.trendit.app.push;

import android.content.Intent;
import android.os.Build;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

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

            final String caller = message.getData().get("senderName");
            final String callId = message.getData().get("callId");
            final String body = message.getData().get("body");
            final String callType = body != null && body.toLowerCase(java.util.Locale.ROOT).contains("(video)")
                    ? "video" : "audio";

            // FCM can be delivered after the caller has cancelled or after the
            // unanswered-call timeout. Confirm the live Firestore record before
            // allowing the native foreground service to play a ringtone.
            new Thread(() -> {
                try {
                    String refreshToken = CallAuthStore.read(getApplicationContext());
                    if (refreshToken == null || refreshToken.isEmpty() || callId == null || callId.isEmpty()) {
                        android.util.Log.w("TrenditPushDiag", "Ignoring call invite without a valid native session/callId.");
                        return;
                    }
                    CallBackendClient.Session session = CallBackendClient.refreshSession(refreshToken);
                    CallAuthStore.save(getApplicationContext(), session.refreshToken);
                    CallBackendClient.CallData call = CallBackendClient.getCall(session.idToken, callId);
                    if (!session.uid.equals(call.calleeUid)) {
                        android.util.Log.w("TrenditPushDiag", "Ignoring call invite for a different account.");
                        return;
                    }
                    long ageMs = System.currentTimeMillis() - call.createdAtMillis;
                    boolean fresh = call.createdAtMillis > 0 && ageMs >= -120000L && ageMs <= 45000L;
                    boolean pending = "calling".equals(call.status) || "ringing".equals(call.status);
                    if (!pending || !fresh) {
                        android.util.Log.i("TrenditPushDiag", "Ignoring stale/non-ringing call invite; status="
                                + call.status + ", ageMs=" + ageMs);
                        if (pending && call.createdAtMillis > 0 && ageMs > 45000L) {
                            CallBackendClient.setCallStatus(session.idToken, callId, "unavailable", call.updateTime);
                            CallBackendClient.sendCallStatusPush(session.idToken, call.callerUid, callId, "unavailable");
                        }
                        return;
                    }

                    Intent intent = new Intent(this, IncomingCallService.class);
                    intent.setAction(IncomingCallService.ACTION_START);
                    intent.putExtra("callerName", caller == null ? "Trendit user" : caller);
                    intent.putExtra("callId", callId);
                    intent.putExtra("callType", callType);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent);
                    else startService(intent);
                } catch (Exception error) {
                    android.util.Log.w("TrenditPushDiag", "Could not validate incoming call push; suppressing ringtone.", error);
                }
            }, "TrenditCallInviteValidation").start();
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
    }
}
