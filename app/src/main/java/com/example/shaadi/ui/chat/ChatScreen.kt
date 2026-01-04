package com.example.shaadi.ui.chat

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Divider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.example.shaadi.BuildConfig
import com.example.shaadi.data.auth.CredentialStore
import com.example.shaadi.network.MessageDto
import com.example.shaadi.network.MessagesService
import com.example.shaadi.network.SupabaseApiClient
import com.example.shaadi.network.SupabaseAuthService
import com.example.shaadi.network.InterestsService
import com.example.shaadi.network.SupabaseRealtimeManager
import com.example.shaadi.network.SupabaseRestApiClient
import com.example.shaadi.util.JwtUtils
import com.example.shaadi.data.unread.UnreadStore
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.example.shaadi.ui.theme.ShaadiGold
import com.example.shaadi.ui.components.GradientButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(navController: NavController, conversationId: String?, peerId: String?) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val store = remember { CredentialStore(navController.context.applicationContext) }
    val messages = remember { mutableStateListOf<MessageDto>() }
    val input = remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val token = store.getToken()
    val myId = token?.let { JwtUtils.getUserIdFromToken(it) }
    // Track resolved current user id; JWT parsing can be null sometimes
    val myUserIdState = remember { mutableStateOf<String?>(myId) }
    val isRefreshing = remember { mutableStateOf(false) }
    val resolvedConversationId = remember { mutableStateOf(conversationId) }
    val realtimeManager = remember { SupabaseRealtimeManager(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY) }
    var realtimeHandle by remember { mutableStateOf<SupabaseRealtimeManager.Handle?>(null) }
    val unreadStore = remember { UnreadStore(navController.context.applicationContext) }

    fun refreshMessages() {
        val t = token
        val convo = resolvedConversationId.value
        if (t.isNullOrBlank() || convo.isNullOrBlank()) return
        isRefreshing.value = true
        scope.launch {
            runCatching {
                val retrofit = SupabaseRestApiClient.authedRetrofit(t)
                val svc = retrofit.create(MessagesService::class.java)
                svc.getMessages(conversationIdEq = "eq.$convo")
            }.onSuccess {
                messages.clear(); messages.addAll(it)
                if (messages.isNotEmpty()) {
                    // Scroll to bottom after refresh to show latest
                    scope.launch { listState.scrollToItem(messages.size - 1) }
                    val convoId = resolvedConversationId.value
                    val lastAt = messages.lastOrNull()?.createdAt
                    if (!convoId.isNullOrBlank() && !lastAt.isNullOrBlank()) {
                        unreadStore.setLastRead(convoId, lastAt)
                    }
                }
            }.onFailure {
                snackbarHostState.showSnackbar(it.message ?: "Failed to refresh messages")
            }
            isRefreshing.value = false
        }
    }

    LaunchedEffect(conversationId, token) {
        if (token.isNullOrBlank() || conversationId.isNullOrBlank()) {
            snackbarHostState.showSnackbar("Missing chat context")
            return@LaunchedEffect
        }
        // Resolve canonical conversation id for the pair to avoid duplicates
        val meInitial = myId
        val meResolved: String? = if (!meInitial.isNullOrBlank()) {
            meInitial
        } else {
            val fetched = runCatching {
                val authRetrofit = SupabaseApiClient.authedRetrofit(token)
                val authService = authRetrofit.create(SupabaseAuthService::class.java)
                authService.getUser().id
            }
            if (fetched.isSuccess && !fetched.getOrNull().isNullOrBlank()) {
                val id = fetched.getOrNull()
                myUserIdState.value = id
                id
            } else null
        }
        val other = peerId
        if (!meResolved.isNullOrBlank() && !other.isNullOrBlank()) {
            runCatching {
                val retrofit = SupabaseRestApiClient.authedRetrofit(token)
                val svc = retrofit.create(InterestsService::class.java)
                val meVal = requireNotNull(meResolved)
                val filter = "(and(sender_id.eq.$other,receiver_id.eq.$meVal),and(sender_id.eq.$meVal,receiver_id.eq.$other))"
                svc.listMyInterests(
                    select = "id,sender_id,receiver_id,created_at",
                    orFilter = filter,
                    order = "created_at.asc",
                    status = "accepted"
                )
            }.onSuccess { rows ->
                val canonical = rows.firstOrNull()?.id
                resolvedConversationId.value = if (!canonical.isNullOrBlank()) canonical else conversationId
            }.onFailure {
                resolvedConversationId.value = conversationId
            }
        } else {
            resolvedConversationId.value = conversationId
        }
        scope.launch {
            runCatching {
                val retrofit = SupabaseRestApiClient.authedRetrofit(token)
                val svc = retrofit.create(MessagesService::class.java)
                val convo = resolvedConversationId.value ?: conversationId
                Log.d("ChatScreen", "Initial load: convo=${convo} myId=${myUserIdState.value} peerId=${peerId}")
                svc.getMessages(conversationIdEq = "eq.$convo")
            }.onSuccess {
                messages.clear(); messages.addAll(it)
                if (messages.isNotEmpty()) {
                    // On opening the chat, jump to the bottom (latest message)
                    scope.launch { listState.scrollToItem(messages.size - 1) }
                    val convoId = resolvedConversationId.value ?: conversationId
                    val lastAt = messages.lastOrNull()?.createdAt
                    if (!convoId.isNullOrBlank() && !lastAt.isNullOrBlank()) {
                        unreadStore.setLastRead(convoId, lastAt)
                    }
                }
            }.onFailure {
                snackbarHostState.showSnackbar(it.message ?: "Failed to load messages")
            }
        }
    }

    androidx.compose.runtime.DisposableEffect(resolvedConversationId.value, token) {
        val convo = resolvedConversationId.value
        if (!token.isNullOrBlank() && !convo.isNullOrBlank()) {
            Log.d("ChatScreen", "Subscribing: convo=${convo} myId=${myUserIdState.value} peerId=${peerId}")
            realtimeHandle = realtimeManager.subscribeToMessages(
                userJwt = token,
                conversationId = convo,
                onMessage = { msg ->
                    // Avoid duplicates: only add if not present by id+content+createdAt
                    val exists = messages.any { (it.id ?: "") == (msg.id ?: "") && it.content == msg.content && (it.createdAt ?: "") == (msg.createdAt ?: "") }
                    if (!exists) messages.add(msg)
                    val created = msg.createdAt
                    if (!created.isNullOrBlank()) {
                        unreadStore.setLastRead(convo, created)
                    }
                },
                onError = { e ->
                    scope.launch { snackbarHostState.showSnackbar("Realtime error: ${e.message ?: "unknown"}") }
                }
            )
        }
        onDispose {
            realtimeHandle?.webSocket?.close(1000, "dispose")
            realtimeHandle = null
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Chat") },
                    navigationIcon = {
                        TextButton(onClick = {
                            navController.previousBackStackEntry?.savedStateHandle?.set("targetTab", 2)
                            navController.popBackStack()
                        }) { Text("<") }
                    }
                )
                Divider(color = ShaadiGold, thickness = 1.dp)
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = listState
            ) {
                items(messages, key = { it.id ?: it.createdAt ?: it.content }) { msg ->
                    val isMine = msg.senderId == myUserIdState.value
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val bubbleColor = if (isMine) Color(0xFFBDE3FF) else Color(0xFFEAEAEA)
                        val bubbleShape = RoundedCornerShape(16.dp)
                        Box(
                            modifier = Modifier
                                .widthIn(max = 280.dp)
                                .background(color = bubbleColor, shape = bubbleShape)
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Column(horizontalAlignment = if (isMine) Alignment.End else Alignment.Start) {
                                Text(text = msg.content, color = Color.Black)
                                val time = formatTime(msg.createdAt)
                                if (time.isNotEmpty()) {
                                    Text(text = time, color = Color.DarkGray, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                        }
                    }
                }
            }
            LaunchedEffect(messages.size) {
                if (messages.isNotEmpty()) {
                    runCatching { listState.animateScrollToItem(messages.lastIndex) }
                }
            }

            Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input.value,
                    onValueChange = { input.value = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Type a message") }
                )
                Spacer(modifier = Modifier.size(8.dp))
                GradientButton(
                    text = if (isRefreshing.value) "Refreshing..." else "Refresh",
                    onClick = { refreshMessages() }
                )
                Spacer(modifier = Modifier.size(8.dp))
                GradientButton(
                    text = "Send",
                    onClick = {
                        val text = input.value.trim()
                        if (text.isEmpty()) {
                            scope.launch { snackbarHostState.showSnackbar("Message is empty") }
                            return@GradientButton
                        }
                        val t = token
                        if (t.isNullOrBlank()) {
                            scope.launch { snackbarHostState.showSnackbar("Login required to send messages") }
                            return@GradientButton
                        }
                        scope.launch {
                            val meInitial = myUserIdState.value
                            val meFinal: String? = if (!meInitial.isNullOrBlank()) {
                                meInitial
                            } else {
                                val fetched = runCatching {
                                    val authRetrofit = SupabaseApiClient.authedRetrofit(t)
                                    val authService = authRetrofit.create(SupabaseAuthService::class.java)
                                    authService.getUser().id
                                }
                                if (fetched.isSuccess && !fetched.getOrNull().isNullOrBlank()) {
                                    val v = fetched.getOrNull()
                                    myUserIdState.value = v
                                    v
                                } else null
                            }
                            val other = peerId
                            val convo = resolvedConversationId.value ?: conversationId
                            if (meFinal.isNullOrBlank() || other.isNullOrBlank() || convo.isNullOrBlank()) {
                                snackbarHostState.showSnackbar("Unable to identify the user")
                                return@launch
                            }
                                val senderId: String = requireNotNull(meFinal)
                                val receiverId: String = requireNotNull(other)
                                val convoId: String = requireNotNull(convo)
                            runCatching {
                                val retrofit = SupabaseRestApiClient.authedRetrofit(t)
                                val svc = retrofit.create(MessagesService::class.java)
                                svc.sendMessage(
                                    MessageDto(
                                        id = null,
                                        conversationId = convoId,
                                        senderId = senderId,
                                        receiverId = receiverId,
                                        content = text,
                                        createdAt = null
                                    )
                                )
                            }.onSuccess { resp ->
                                if (resp.isSuccessful) {
                                    input.value = ""
                                    refreshMessages()
                                } else {
                                    val err = try { resp.errorBody()?.string() } catch (_: Exception) { null }
                                    snackbarHostState.showSnackbar("Send failed: http=${resp.code()} ${err ?: ""}")
                                }
                            }.onFailure {
                                snackbarHostState.showSnackbar(it.message ?: "Failed to send message")
                            }
                        }
                    }
                )
            }
        }
    }
}

private fun formatTime(createdAt: String?): String {
    if (createdAt.isNullOrBlank()) return ""
    // Expect ISO-8601 like 2025-12-22T02:50:58.422Z
    val tIndex = createdAt.indexOf('T')
    return if (tIndex != -1 && createdAt.length >= tIndex + 5 + 1) {
        createdAt.substring(tIndex + 1, tIndex + 6)
    } else ""
}
