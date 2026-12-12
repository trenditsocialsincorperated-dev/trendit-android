package com.trendit.app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import androidx.core.app.RemoteInput;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.google.firebase.messaging.FirebaseMessaging;
import com.trendit.app.push.IncomingCallService;
import com.trendit.app.push.CallAuthStore;
import com.trendit.app.push.CallActivity;
import com.trendit.app.push.CallService;

@CapacitorPlugin(name = "NativePush", permissions = {
    @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
})
public class NativePushPlugin extends Plugin {
    private static final String EXTRA_NOTIFICATION_DATA = "trendit_notification_data";

    @PluginMethod
    public void checkPermissions(PluginCall call) {
        boolean enabled = androidx.core.app.NotificationManagerCompat
            .from(getContext())
            .areNotificationsEnabled();

        JSObject result = new JSObject();
        result.put("receive", enabled ? "granted" : "denied");
        call.resolve(result);
    }

    @PluginMethod
    public void register(PluginCall call) {
        if (
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionForAlias("notifications", call, "notificationPermissionResult");
            return;
        }
        returnToken(call);
    }

    @com.getcapacitor.annotation.PermissionCallback
    private void notificationPermissionResult(PluginCall call) {
        if (
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
        ) {
            call.reject("Notification permission was not granted on Android.");
            return;
        }
        returnToken(call);
    }

    private void returnToken(PluginCall call) {
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            if (!task.isSuccessful() || task.getResult() == null) {
                call.reject("Could not retrieve Firebase registration token", task.getException());
                return;
            }

            JSObject result = new JSObject();
            result.put("token", task.getResult());
            call.resolve(result);
        });
    }

    /**
     * Process the launch Intent once the Capacitor bridge is ready. This is
     * essential for RemoteInput replies when Android creates a fresh Activity
     * because Trendit was not running.
     */
    @Override
    public void load() {
        super.load();
        dispatchNotificationIntent(getActivity() == null ? null : getActivity().getIntent());
    }

    /** Process subsequent notification actions while the Activity is alive. */
    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        dispatchNotificationIntent(intent);
    }

    private void dispatchNotificationIntent(Intent intent) {
        if (intent == null) return;

        String payloadJson = intent.getStringExtra(EXTRA_NOTIFICATION_DATA);
        String action = intent.getStringExtra("trendit_action");
        boolean hasCustomPayload = payloadJson != null && !payloadJson.trim().isEmpty();

        try {
            JSObject payload;
            if (hasCustomPayload) {
                payload = new JSObject(payloadJson);
            } else {
                payload = new JSObject();
                String[] keys = {
                    "type", "recipientUid", "senderUid", "senderName",
                    "postId", "callId", "callAction", "title", "body", "platform"
                };
                boolean hasType = false;
                for (String key : keys) {
                    if (intent.hasExtra(key)) {
                        Object value = intent.getExtras() == null ? null : intent.getExtras().get(key);
                        if (value != null) payload.put(key, String.valueOf(value));
                        if ("type".equals(key) && value != null) hasType = true;
                        intent.removeExtra(key);
                    }
                }
                if (!hasType) return;
            }

            if (action != null && !action.trim().isEmpty()) {
                payload.put("action", action);
                if ("reply".equals(action)) {
                    android.os.Bundle remoteResults = RemoteInput.getResultsFromIntent(intent);
                    if (remoteResults != null) {
                        CharSequence reply = remoteResults.getCharSequence("trendit_reply_text");
                        if (reply != null) payload.put("replyText", reply.toString());
                    }
                }
            }

            notifyListeners("notificationAction", payload, true);
        } catch (org.json.JSONException error) {
            android.util.Log.e("TrenditNativePush", "Invalid notification action payload", error);
        } finally {
            intent.removeExtra(EXTRA_NOTIFICATION_DATA);
            intent.removeExtra("trendit_action");
        }
    }

    @PluginMethod
    public void storeCallSession(PluginCall call) {
        String refreshToken = call.getString("refreshToken");
        try {
            CallAuthStore.save(getContext(), refreshToken);
            JSObject result = new JSObject();
            result.put("stored", true);
            call.resolve(result);
        } catch (Exception error) {
            android.util.Log.e("TrenditNativePush", "Could not store native call session", error);
            call.reject("Could not securely prepare background calling.", error);
        }
    }

    @PluginMethod
    public void clearCallSession(PluginCall call) {
        CallAuthStore.clear(getContext());
        call.resolve();
    }

    @PluginMethod
    public void startNativeOutgoingCall(PluginCall call) {
        String callId = call.getString("callId");
        String callerName = call.getString("callerName");
        String callType = call.getString("callType");
        if (callerName == null || callerName.trim().isEmpty()) callerName = "Trendit call";
        if (callType == null || callType.trim().isEmpty()) callType = "audio";
        if (callId == null || callId.trim().isEmpty()) {
            call.reject("A call ID is required.");
            return;
        }

        Intent activity = new Intent(getContext(), CallActivity.class);
        activity.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        activity.putExtra("callId", callId);
        activity.putExtra("callerName", callerName);
        activity.putExtra("callType", callType);
        activity.putExtra("callDirection", "outgoing");
        activity.setAction("com.trendit.app.CALL_SCREEN_OUTGOING");
        getContext().startActivity(activity);
        call.resolve();
    }

    @PluginMethod
    public void stopNativeCall(PluginCall call) {
        CallService.stopForRemoteEnd(getContext(), call.getString("callId"));
        call.resolve();
    }

    @PluginMethod
    public void startIncomingCallAlert(PluginCall call) {
        Intent intent = new Intent(getContext(), IncomingCallService.class);
        intent.setAction(IncomingCallService.ACTION_START);
        String callerName = call.getString("callerName");
        intent.putExtra("callerName", callerName == null ? "Trendit user" : callerName);
        String callId = call.getString("callId");
        intent.putExtra("callId", callId == null ? "" : callId);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getContext().startForegroundService(intent);
        } else {
            getContext().startService(intent);
        }
        call.resolve();
    }

    @PluginMethod
    public void stopIncomingCallAlert(PluginCall call) {
        IncomingCallService.stop(getContext(), call.getString("callId"));
        call.resolve();
    }
}
