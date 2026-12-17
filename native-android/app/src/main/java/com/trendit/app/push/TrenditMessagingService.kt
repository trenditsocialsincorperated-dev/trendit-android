package com.trendit.app.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.trendit.app.DirectMessageActivity
import com.trendit.app.IncomingCallActivity

class TrenditMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        when (data["type"]) {
            "call" -> {
                if (data["callAction"] in listOf("ended", "declined", "accepted")) {
                    getSystemService(NotificationManager::class.java).cancel(CALL_NOTIFICATION_ID)
                } else showIncomingCall(data)
            }
            "dm", "message" -> showDirectMessage(data, message)
        }
    }

    private fun showIncomingCall(data: Map<String, String>) {
        createChannel(CALL_CHANNEL, "Incoming calls", NotificationManager.IMPORTANCE_HIGH)
        val caller = data["senderName"] ?: data["callerName"] ?: "Trendit user"
        val intent = Intent(this, IncomingCallActivity::class.java).apply {
            putExtra("callId", data["callId"].orEmpty())
            putExtra("callerName", caller)
            putExtra("callType", data["callType"] ?: "audio")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(this, CALL_NOTIFICATION_ID, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CALL_CHANNEL)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("Incoming Trendit call")
            .setContentText("$caller is calling you")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(pending, true)
            .setContentIntent(pending)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
        try { NotificationManagerCompat.from(this).notify(CALL_NOTIFICATION_ID, notification) } catch (_: SecurityException) { }
    }

    private fun showDirectMessage(data: Map<String, String>, message: RemoteMessage) {
        createChannel(DM_CHANNEL, "Private messages", NotificationManager.IMPORTANCE_HIGH)
        val senderUid = data["senderUid"].orEmpty()
        val threadId = data["threadId"] ?: data["conversationId"] ?: ""
        val senderName = data["senderName"] ?: message.notification?.title ?: "New message"
        val intent = Intent(this, DirectMessageActivity::class.java).apply {
            putExtra("senderUid", senderUid)
            putExtra("threadId", threadId)
            putExtra("senderName", senderName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val requestCode = (threadId.ifBlank { senderUid }).hashCode()
        val pending = PendingIntent.getActivity(this, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, DM_CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(senderName)
            .setContentText(data["body"] ?: data["text"] ?: message.notification?.body ?: "You received a message")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try { NotificationManagerCompat.from(this).notify(requestCode, notification) } catch (_: SecurityException) { }
    }

    private fun createChannel(id: String, name: String, importance: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(id) == null) manager.createNotificationChannel(NotificationChannel(id, name, importance))
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        FirebaseFirestore.getInstance().collection("users").document(uid)
            .set(mapOf("fcmToken" to token), SetOptions.merge())
    }

    companion object {
        private const val CALL_CHANNEL = "trendit_native_calls"
        private const val DM_CHANNEL = "trendit_native_dm"
        private const val CALL_NOTIFICATION_ID = 7401
    }
}
