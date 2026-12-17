package com.trendit.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.trendit.app.ui.theme.*

class IncomingCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callId = intent.getStringExtra("callId").orEmpty()
        val callerName = intent.getStringExtra("callerName") ?: "Trendit user"
        val callType = intent.getStringExtra("callType") ?: "audio"
        setContent {
            TrenditTheme {
                IncomingCallScreen(callerName, callType,
                    onDecline = {
                        if (callId.isNotBlank()) FirebaseFirestore.getInstance().collection("calls").document(callId)
                            .update("status", "declined", "endedAt", FieldValue.serverTimestamp())
                        finish()
                    },
                    onAnswer = {
                        if (callId.isNotBlank()) FirebaseFirestore.getInstance().collection("calls").document(callId)
                            .update("status", "accepted", "acceptedAt", FieldValue.serverTimestamp())
                        // Native Agora RTC join is the next integration step.
                        finish()
                    }
                )
            }
        }
    }
}

@Composable
private fun IncomingCallScreen(callerName: String, callType: String, onDecline: () -> Unit, onAnswer: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Color(0xFF171717)) {
        Column(Modifier.fillMaxSize().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
            Spacer(Modifier.height(24.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(116.dp).background(TrenditCoral, CircleShape), contentAlignment = Alignment.Center) {
                    Text(callerName.trim().take(1).uppercase(), color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(28.dp))
                Text(callerName, color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("Incoming " + (if (callType == "video") "video" else "audio") + " call", color = Color.LightGray, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                Text("Trendit", color = TrenditMuted, fontSize = 13.sp)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 32.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FilledIconButton(onClick = onDecline, modifier = Modifier.size(68.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFFE53935))) { Text("✕", color = Color.White, fontSize = 26.sp) }
                    Spacer(Modifier.height(10.dp)); Text("Decline", color = Color.White)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FilledIconButton(onClick = onAnswer, modifier = Modifier.size(68.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF20B15A))) { Text("✓", color = Color.White, fontSize = 26.sp) }
                    Spacer(Modifier.height(10.dp)); Text("Answer", color = Color.White)
                }
            }
        }
    }
}
