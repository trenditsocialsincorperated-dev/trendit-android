package com.trendit.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.trendit.app.ui.theme.*
import com.trendit.app.ui.theme.TrenditTheme

private data class NativeMessage(val id: String, val senderUid: String, val text: String)

class DirectMessageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val senderUid = intent.getStringExtra("senderUid").orEmpty()
        val suppliedThreadId = intent.getStringExtra("threadId").orEmpty()
        val currentUid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        val threadId = suppliedThreadId.ifBlank {
            listOf(currentUid, senderUid).filter { it.isNotBlank() }.sorted().joinToString("_")
        }
        setContent {
            TrenditTheme {
                NativeDirectMessageScreen(
                    senderUid = senderUid,
                    threadId = threadId,
                    senderName = intent.getStringExtra("senderName") ?: "Trendit user",
                    onBack = { finish() }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NativeDirectMessageScreen(senderUid: String, threadId: String, senderName: String, onBack: () -> Unit) {
    val auth = remember { FirebaseAuth.getInstance() }
    val db = remember { FirebaseFirestore.getInstance() }
    val me = auth.currentUser
    var messages by remember { mutableStateOf<List<NativeMessage>>(emptyList()) }
    var draft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }

    DisposableEffect(threadId, me?.uid) {
        var registration: ListenerRegistration? = null
        if (me != null && threadId.isNotBlank()) {
            registration = db.collection("dmThreads").document(threadId).collection("messages")
                .orderBy("createdAt")
                .addSnapshotListener { snapshot, e ->
                    if (e != null) error = e.localizedMessage ?: "Could not load messages."
                    else messages = snapshot?.documents?.map { doc ->
                        NativeMessage(doc.id, doc.getString("senderUid").orEmpty(), doc.getString("text").orEmpty())
                    }.orEmpty()
                }
        } else error = "Sign in to open this conversation."
        onDispose { registration?.remove() }
    }

    fun send() {
        val user = me ?: return
        val text = draft.trim()
        if (text.isEmpty() || senderUid.isBlank() || sending) return
        sending = true
        error = null
        val ref = db.collection("dmThreads").document(threadId)
        ref.set(
            mapOf("participants" to listOf(user.uid, senderUid), "lastMessage" to text, "updatedAt" to FieldValue.serverTimestamp()),
            com.google.firebase.firestore.SetOptions.merge()
        ).continueWithTask {
            ref.collection("messages").add(
                mapOf("senderUid" to user.uid, "recipientUid" to senderUid, "text" to text, "createdAt" to FieldValue.serverTimestamp())
            )
        }.addOnCompleteListener { task ->
            sending = false
            if (task.isSuccessful) draft = "" else error = task.exception?.localizedMessage ?: "Message could not be sent."
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Column { Text(senderName, color = TrenditInk, fontSize = 17.sp); Text("Private message", color = TrenditMuted, fontSize = 11.sp) } },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } }
            )
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().background(Color.White).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f), placeholder = { Text("Write a message…") }, shape = RoundedCornerShape(24.dp), maxLines = 4)
                Spacer(Modifier.width(8.dp))
                FilledIconButton(onClick = { send() }, enabled = draft.isNotBlank() && !sending, colors = IconButtonDefaults.filledIconButtonColors(containerColor = TrenditCoral)) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color.White)
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).background(Color(0xFFFFF8F4))) {
            error?.let { Text(it, color = TrenditCoral, modifier = Modifier.padding(12.dp)) }
            if (messages.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Start the conversation 👋", color = TrenditMuted) }
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                    items(messages, key = { it.id }) { message ->
                        val mine = message.senderUid == me?.uid
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                            Surface(color = if (mine) TrenditCoral else Color.White, shape = RoundedCornerShape(18.dp), shadowElevation = 1.dp, modifier = Modifier.widthIn(max = 300.dp)) {
                                Text(message.text, color = if (mine) Color.White else TrenditInk, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
