package com.trendit.app.push;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.RemoteInput;
import com.trendit.app.MainActivity;
import com.trendit.app.DirectMessageActivity;
import java.util.Map;
import org.json.JSONObject;

public final class TrenditNotification {
    static final String CHANNEL = "trendit_general_v2";
    private static final String EXTRA_NOTIFICATION_DATA = "trendit_notification_data";
    private static final String ACTION_OPEN_NOTIFICATION = "com.trendit.app.OPEN_NOTIFICATION";
    private static final String ACTION_NOTIFICATION_ACTION = "com.trendit.app.NOTIFICATION_ACTION";
    private static final String EXTRA_ACTION = "trendit_action";
    private static final String EXTRA_REPLY = "trendit_reply";
    static final String REMOTE_INPUT_KEY = "trendit_reply_text";

    private TrenditNotification() {}

    static void show(Context context, Map<String, String> data) {
        ensureChannel(context);

        String title = data.get("title");
        String body = data.get("body");
        String type = data.get("type");
        android.util.Log.i("TrenditPushDiag",
                "Building notification; type=" + type
                + ", dataKeys=" + data.keySet()
                + ", isDm=" + "dm".equals(type));
        int notificationId = (int) (System.currentTimeMillis() & 0x7fffffff);

        boolean isDirectMessage = "dm".equals(type) || "message".equals(type);
        Intent openIntent = new Intent(context, isDirectMessage ? DirectMessageActivity.class : MainActivity.class);
        if (isDirectMessage) {
            openIntent.putExtra("senderUid", data.get("senderUid"));
            openIntent.putExtra("threadId", data.get("threadId") == null ? data.get("conversationId") : data.get("threadId"));
            openIntent.putExtra("senderName", data.get("senderName"));
        }
        openIntent.setAction(ACTION_OPEN_NOTIFICATION);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        openIntent.putExtra(EXTRA_NOTIFICATION_DATA, new JSONObject(data).toString());

        PendingIntent contentIntent = PendingIntent.getActivity(
            context, notificationId, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder notification = new NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title == null || title.isEmpty() ? "Trendit" : title)
            .setContentText(body == null || body.isEmpty() ? "You have a new notification" : body)
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory("dm".equals(type) ? NotificationCompat.CATEGORY_MESSAGE : NotificationCompat.CATEGORY_SOCIAL);

        if ("dm".equals(type)) {
            String sender = data.get("senderName");
            String message = body == null || body.isEmpty() ? "New message" : body;
            notification.setStyle(
                new NotificationCompat.MessagingStyle("You")
                    .addMessage(message, System.currentTimeMillis(),
                        sender == null || sender.isEmpty() ? "Trendit" : sender)
            );
            addReplyAction(context, notification, data, notificationId);
            android.util.Log.i("TrenditPushDiag",
                    "DM Reply action added to builder; notificationId=" + notificationId);
        } else if ("post".equals(type) && data.get("postId") != null && !data.get("postId").isEmpty()) {
            notification.addAction(
                android.R.drawable.btn_star_big_on,
                "Like",
                actionPendingIntent(context, data, "like", notificationId + 1)
            );
            notification.addAction(
                android.R.drawable.ic_menu_save,
                "Bookmark",
                actionPendingIntent(context, data, "bookmark", notificationId + 2)
            );
        }

        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification.build());
            android.util.Log.i("TrenditPushDiag",
                    "Notification posted successfully; notificationId=" + notificationId
                    + ", type=" + type);
        } catch (SecurityException error) {
            android.util.Log.w("TrenditPushDiag",
                    "Notification post blocked by permission; notificationId=" + notificationId, error);
        }
    }

    private static void addReplyAction(
        Context context,
        NotificationCompat.Builder notification,
        Map<String, String> data,
        int notificationId
    ) {
        String recipientUid = data.get("senderUid");
        if (recipientUid == null || recipientUid.trim().isEmpty()) {
            android.util.Log.w("TrenditPushDiag", "DM reply omitted: senderUid is missing.");
            return;
        }
        RemoteInput remoteInput = new RemoteInput.Builder(REMOTE_INPUT_KEY)
            .setLabel("Write a reply…")
            .build();

        Intent replyIntent = new Intent(context, DmReplyReceiver.class);
        replyIntent.setAction("com.trendit.app.SEND_DM_NOTIFICATION_REPLY");
        replyIntent.putExtra("trendit_reply_recipient_uid", recipientUid);
        replyIntent.putExtra("trendit_reply_notification_id", notificationId);

        PendingIntent replyPendingIntent = PendingIntent.getBroadcast(
            context, notificationId + 3, replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE
        );

        NotificationCompat.Action replyAction = new NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send, "Reply", replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build();

        notification.addAction(replyAction);
        android.util.Log.i("TrenditPushDiag",
            "Native background DM reply receiver configured; notificationId=" + notificationId);
    }

    private static PendingIntent actionPendingIntent(
        Context context,
        Map<String, String> data,
        String action,
        int requestCode
    ) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setAction(ACTION_NOTIFICATION_ACTION);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(EXTRA_NOTIFICATION_DATA, new JSONObject(data).toString());
        intent.putExtra(EXTRA_ACTION, action);
        return PendingIntent.getActivity(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }

    public static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null && manager.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, "Trendit notifications", NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("Likes, replies, follows, messages and new posts");
            manager.createNotificationChannel(channel);
        }
    }
}
