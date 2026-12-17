package com.trendit.app.ui

import android.content.Intent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalContext
import com.trendit.app.DirectMessageActivity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import com.trendit.app.ui.theme.TrenditCoral
import com.trendit.app.ui.theme.TrenditInk
import com.trendit.app.ui.theme.TrenditMuted

private enum class MainTab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Default.Home),
    Messages("Chats", Icons.Default.ChatBubbleOutline),
    Calls("Calls", Icons.Default.PhoneInTalk),
    Profile("Profile", Icons.Default.PersonOutline)
}

@Composable
fun TrenditApp() {
    val auth = remember { FirebaseAuth.getInstance() }
    var user by remember { mutableStateOf(auth.currentUser) }
    var loading by remember { mutableStateOf(true) }

    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            user = firebaseAuth.currentUser
            firebaseAuth.currentUser?.uid?.let { uid ->
                FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                    if (token.isNotBlank()) {
                        FirebaseFirestore.getInstance().collection("users").document(uid)
                            .set(mapOf("fcmToken" to token), com.google.firebase.firestore.SetOptions.merge())
                    }
                }
            }
            loading = false
        }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = TrenditCoral)
            }
            user == null -> SignInScreen(
                onSignIn = { email, password, onResult ->
                    auth.signInWithEmailAndPassword(email.trim(), password)
                        .addOnCompleteListener { task ->
                            onResult(if (task.isSuccessful) null else task.exception?.localizedMessage ?: "Sign-in failed.")
                        }
                }
            )
            else -> MainShell(user = user!!, onSignOut = { auth.signOut() })
        }
    }
}

@Composable
private fun SignInScreen(
    onSignIn: (String, String, (String?) -> Unit) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background)
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(58.dp).background(TrenditCoral, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text("T", color = androidx.compose.ui.graphics.Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.size(28.dp))
        Text("Welcome to Trendit", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TrenditInk)
        Spacer(Modifier.size(8.dp))
        Text("Your people. Your moments. All in one place.", color = TrenditMuted, fontSize = 15.sp)
        Spacer(Modifier.size(30.dp))
        OutlinedTextField(
            value = email, onValueChange = { email = it; error = null },
            modifier = Modifier.fillMaxWidth(), label = { Text("Email address") },
            singleLine = true, shape = RoundedCornerShape(16.dp)
        )
        Spacer(Modifier.size(12.dp))
        OutlinedTextField(
            value = password, onValueChange = { password = it; error = null },
            modifier = Modifier.fillMaxWidth(), label = { Text("Password") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            shape = RoundedCornerShape(16.dp)
        )
        if (error != null) {
            Spacer(Modifier.size(10.dp))
            Text(error!!, color = TrenditCoral, fontSize = 13.sp)
        }
        Spacer(Modifier.size(22.dp))
        Button(
            onClick = {
                if (email.isBlank() || password.isBlank()) {
                    error = "Enter your email and password."
                } else {
                    busy = true
                    onSignIn(email, password) { message -> busy = false; error = message }
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = TrenditCoral)
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = androidx.compose.ui.graphics.Color.White, strokeWidth = 2.dp)
            else Text("Sign in", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        Spacer(Modifier.size(18.dp))
        Text("Native Android experience • Built with Kotlin", color = TrenditMuted, fontSize = 12.sp)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun MainShell(user: FirebaseUser, onSignOut: () -> Unit) {
    var selected by remember { mutableStateOf(MainTab.Home) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("trendit", fontSize = 25.sp, fontWeight = FontWeight.Black, color = TrenditInk)
                },
                actions = {
                    TextButton(onClick = onSignOut) { Text("Sign out", color = TrenditCoral) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.material3.MaterialTheme.colorScheme.background)
            )
        },
        bottomBar = {
            Row(
                modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
                    .background(androidx.compose.ui.graphics.Color.White).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                MainTab.entries.forEach { tab ->
                    TextButton(onClick = { selected = tab }) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(tab.icon, contentDescription = tab.label, tint = if (selected == tab) TrenditCoral else TrenditMuted)
                            Text(tab.label, fontSize = 11.sp, color = if (selected == tab) TrenditCoral else TrenditMuted)
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).background(androidx.compose.material3.MaterialTheme.colorScheme.background)
                .padding(20.dp)
        ) {
            when (selected) {
                MainTab.Home -> {
                    Text("Your feed starts here.", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TrenditInk)
                    Spacer(Modifier.size(8.dp))
                    Text("The native Trendit foundation is ready. We'll bring your feed and social features online in the next modules.", color = TrenditMuted, lineHeight = 22.sp)
                    Spacer(Modifier.size(24.dp))
                    FeatureCard("Native performance", "Compose UI with Android lifecycle-aware state.")
                    FeatureCard("Your existing account", user.email ?: user.uid)
                    FeatureCard("Next up", "Live feed, messaging, notifications and calls.")
                }
                MainTab.Messages -> {
                    val context = LocalContext.current
                    NativeMessagesInbox { threadId, otherUid, name ->
                        context.startActivity(Intent(context, DirectMessageActivity::class.java).apply {
                            putExtra("threadId", threadId)
                            putExtra("senderUid", otherUid)
                            putExtra("senderName", name)
                        })
                    }
                }
                MainTab.Calls -> EmptyFeature("Calls", "Voice and video calling will be connected to Agora.")
                MainTab.Profile -> EmptyFeature("Your profile", user.displayName ?: user.email ?: "Trendit member")
            }
        }
    }
}

@Composable
private fun FeatureCard(title: String, subtitle: String) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(20.dp),
        color = androidx.compose.ui.graphics.Color.White,
        tonalElevation = 1.dp
    ) {
        Column(Modifier.padding(18.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = TrenditInk, fontSize = 16.sp)
            Spacer(Modifier.size(5.dp))
            Text(subtitle, color = TrenditMuted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun EmptyFeature(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(top = 28.dp)) {
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = TrenditInk)
        Spacer(Modifier.size(8.dp))
        Text(subtitle, color = TrenditMuted)
    }
}
