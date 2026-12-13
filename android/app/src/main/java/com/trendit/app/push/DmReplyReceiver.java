package com.trendit.app.push;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import androidx.core.app.RemoteInput;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import java.util.UUID;

/** Receives notification replies without launching the Capacitor Activity. */
public final class DmReplyReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        Bundle results = RemoteInput.getResultsFromIntent(intent);
        CharSequence input = results == null ? null : results.getCharSequence(TrenditNotification.REMOTE_INPUT_KEY);
        String reply = input == null ? "" : input.toString().trim();
        String recipientUid = intent.getStringExtra("trendit_reply_recipient_uid");
        int notificationId = intent.getIntExtra("trendit_reply_notification_id", 0);
        if (reply.isEmpty() || recipientUid == null || recipientUid.trim().isEmpty()) {
            Log.w("TrenditDmReply", "Reply action missing text or recipient.");
            return;
        }
        String clientMessageId = UUID.randomUUID().toString().replace("-", "");
        Data inputData = new Data.Builder()
            .putString(DmReplyWorker.KEY_RECIPIENT_UID, recipientUid)
            .putString(DmReplyWorker.KEY_TEXT, reply.substring(0, Math.min(reply.length(), 4000)))
            .putString(DmReplyWorker.KEY_MESSAGE_ID, clientMessageId)
            .putInt(DmReplyWorker.KEY_NOTIFICATION_ID, notificationId)
            .build();
        Constraints constraints = new Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(DmReplyWorker.class)
            .setConstraints(constraints)
            .setInputData(inputData)
            .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 15, java.util.concurrent.TimeUnit.SECONDS)
            .build();
        WorkManager.getInstance(context).enqueueUniqueWork(
            "trendit-dm-reply-" + clientMessageId, ExistingWorkPolicy.KEEP, request);
        Log.i("TrenditDmReply", "Queued background reply; notificationId=" + notificationId);
    }
}
