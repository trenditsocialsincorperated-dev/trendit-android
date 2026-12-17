package com.trendit.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.trendit.app.ui.theme.*

private data class InboxThread(val id: String, val otherUid: String, val name: String, val preview: String, val updatedAt: Long)

@Composable
fun NativeMessagesInbox(onOpenThread: (threadId: String, otherUid: String, name: String) -> Unit) {
    val user = FirebaseAuth.getInstance().currentUser
    val db = remember { FirebaseFirestore.getInstance() }
    var threads by remember { mutableStateOf<List<InboxThread>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    DisposableEffect(user?.uid) {
        var registration: ListenerRegistration? = null
        if (user != null) {
            registration = db.collection("dmThreads").whereArrayContains("participants", user.uid)
                .addSnapshotListener { snapshot, error ->
                    if (error != null || snapshot == null) {
                        loading = false
                        return@addSnapshotListener
                    }
                    if (snapshot.isEmpty) {
                        threads = emptyList()
                        loading = false
                        return@addSnapshotListener
                    }
                    val loaded = mutableListOf<InboxThread>()
                    var remaining = snapshot.documents.size
                    snapshot.documents.forEach { doc ->
                        val participants = doc.get("participants") as? List<*> ?: emptyList<Any>()
                        val otherUid = participants.filterIsInstance<String>().firstOrNull { it != user.uid }
                        if (otherUid == null) {
                            remaining--
                            if (remaining == 0) { threads = loaded.sortedByDescending { it.updatedAt }; loading = false }
                        } else {
                            db.collection("users").document(otherUid).get().addOnSuccessListener { profile ->
                                loaded.add(
                                    InboxThread(
                                        id = doc.id,
                                        otherUid = otherUid,
                                        name = profile.getString("displayName") ?: profile.getString("handle") ?: "Trendit user",
                                        preview = doc.getString("lastMessage") ?: "Tap to open conversation",
                                        updatedAt = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
                                    )
                                )
                                remaining--
                                if (remaining == 0) {
                                    threads = loaded.sortedByDescending { it.updatedAt }
                                    loading = false
                                }
                            }.addOnFailureListener {
                                remaining--
                                if (remaining == 0) {
                                    threads = loaded.sortedByDescending { it.updatedAt }
                                    loading = false
                                }
                            }
                        }
                    }
                }
        } else loading = false
        onDispose { registration?.remove() }
    }

    Column(Modifier.fillMaxSize()) {
        Text("Private messages", fontSize = 25.sp, fontWeight = FontWeight.Bold, color = TrenditInk)
        Spacer(Modifier.height(6.dp))
        Text("Your conversations, ready when you are.", color = TrenditMuted, fontSize = 13.sp)
        Spacer(Modifier.height(18.dp))
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = TrenditCoral) }
            threads.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No conversations yet", fontWeight = FontWeight.SemiBold, color = TrenditInk)
                    Spacer(Modifier.height(6.dp))
                    Text("When someone messages you, they'll show up here.", color = TrenditMuted, fontSize = 13.sp)
                }
            }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(threads, key = { it.id }) { thread ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenThread(thread.id, thread.otherUid, thread.name) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(Modifier.size(48.dp), shape = CircleShape, color = TrenditCoral) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(thread.name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(thread.name, color = TrenditInk, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(3.dp))
                            Text(thread.preview, color = TrenditMuted, fontSize = 13.sp, maxLines = 1)
                        }
                    }
                    HorizontalDivider(color = Color(0xFFEFE7E2))
                }
            }
        }
    }
}
