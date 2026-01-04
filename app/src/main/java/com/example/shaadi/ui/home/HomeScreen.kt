package com.example.shaadi.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Divider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import retrofit2.HttpException
import com.example.shaadi.BuildConfig
import com.example.shaadi.data.model.Profile
import com.example.shaadi.data.profile.ProfilesRepository
import com.example.shaadi.data.auth.CredentialStore
import com.example.shaadi.network.SupabaseRestApiClient
import com.example.shaadi.network.InterestsService
import com.example.shaadi.network.InterestDto
import com.example.shaadi.network.SupabaseApiClient
import com.example.shaadi.network.SupabaseAuthService
import com.example.shaadi.network.MessagesService
import com.example.shaadi.network.SupabaseRealtimeManager
import com.example.shaadi.util.JwtUtils
import com.example.shaadi.data.unread.UnreadStore
import kotlinx.coroutines.launch
import com.example.shaadi.ui.theme.Gradients
import com.example.shaadi.ui.components.GradientButton
import com.example.shaadi.ui.theme.ShaadiGold
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(navController: NavController) {
    val profiles = remember { mutableStateListOf<Profile>() }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val repo = remember { ProfilesRepository.getInstance(navController.context) }
    val store = remember { CredentialStore(navController.context.applicationContext) }
    val currentTab = remember { mutableStateOf(0) } // 0: Profiles, 1: Received, 2: Chats
    val received = remember { mutableStateListOf<InterestDto>() }
    val chats = remember { mutableStateListOf<InterestDto>() } // accepted interests act as conversations
    // Track the resolved current user id so we can correctly compute peer ids in the Chats list
    val myUserIdState = remember { mutableStateOf<String?>(null) }
    // Cache for last message previews per conversation
    val lastMessageByConvo = remember { mutableStateMapOf<String, String>() }
    val lastMessageTimeByConvo = remember { mutableStateMapOf<String, String>() }
    val unreadStore = remember { UnreadStore(navController.context.applicationContext) }
    val realtimeManager = remember { SupabaseRealtimeManager(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY) }
    var realtimeHandle by remember { mutableStateOf<SupabaseRealtimeManager.Handle?>(null) }

    suspend fun loadChats() {
        val token = store.getToken() ?: return
        // Resolve user id robustly
        var uid: String? = null
        runCatching {
            val authRetrofit = SupabaseApiClient.authedRetrofit(token)
            val authService = authRetrofit.create(SupabaseAuthService::class.java)
            authService.getUser().id
        }.onSuccess { id -> uid = id }
        if (uid.isNullOrBlank()) {
            uid = JwtUtils.getUserIdFromToken(token)
        }
        if (uid.isNullOrBlank()) {
            snackbarHostState.showSnackbar("Unable to identify user for chats")
            return
        }
        myUserIdState.value = uid
        store.saveUserId(uid)
        // Cache for later actions
        store.saveUserId(uid)
        val retrofit = SupabaseRestApiClient.authedRetrofit(token)
        val svc = retrofit.create(InterestsService::class.java)
        val msgSvc = retrofit.create(MessagesService::class.java)
        val resp = runCatching {
            // Order by created_at asc so the first item in a pair becomes canonical
            svc.listMyInterestsResponse(
                select = "*",
                orFilter = "(sender_id.eq.$uid,receiver_id.eq.$uid)",
                order = "created_at.asc",
                status = "eq.accepted"
            )
        }
        resp.onSuccess { r ->
            if (r.isSuccessful) {
                val list = r.body().orEmpty()
                // Dedupe: collapse multiple accepted interests for the same pair into one canonical thread
                val deduped = list
                    .groupBy { d ->
                        val a = minOf(d.senderId, d.receiverId)
                        val b = maxOf(d.senderId, d.receiverId)
                        "$a|$b"
                    }
                    .values
                    .map { group ->
                        group.minByOrNull { it.createdAt ?: it.updatedAt ?: "" } ?: group.first()
                    }
                chats.clear(); chats.addAll(deduped)
                // Preload last message preview and timestamp for each conversation
                deduped.forEach { convo ->
                    val convoId = convo.id
                    if (!convoId.isNullOrBlank()) {
                        scope.launch {
                            runCatching {
                                msgSvc.getMessages(
                                    conversationIdEq = "eq.$convoId",
                                    order = "created_at.desc",
                                    limit = "1"
                                )
                            }.onSuccess { msgs ->
                                val top = msgs.firstOrNull()
                                val preview = top?.content
                                val lastAt = top?.createdAt
                                if (preview != null) {
                                    lastMessageByConvo[convoId] = preview
                                }
                                if (!lastAt.isNullOrBlank()) {
                                    lastMessageTimeByConvo[convoId] = lastAt
                                }
                            }
                        }
                    }
                }
                if (list.isEmpty()) {
                    snackbarHostState.showSnackbar("No chats yet")
                }
            } else {
                val err = try { r.errorBody()?.string() } catch (_: Exception) { null }
                snackbarHostState.showSnackbar("Load chats failed: http=${r.code()} ${err ?: ""}")
            }
        }.onFailure {
            snackbarHostState.showSnackbar(it.message ?: "Failed to load chats")
        }
    }

    // If navigating back from ChatScreen, switch to Chats tab
    val targetTabFlow = navController.currentBackStackEntry?.savedStateHandle?.getStateFlow("targetTab", -1)
    val targetTab by (targetTabFlow?.collectAsState() ?: remember { mutableStateOf(-1) })
    LaunchedEffect(targetTab) {
        if (targetTab == 2) {
            currentTab.value = 2
            // Ensure chats list is populated when returning via back
            scope.launch { loadChats() }
            navController.currentBackStackEntry?.savedStateHandle?.set("targetTab", -1)
        }
    }

    LaunchedEffect(Unit) {
        val result = repo.fetchProfiles(limit = 100)
        if (result.isSuccess) {
            profiles.clear()
            // Hide current user's own profile from the list
            val uid = store.getToken()?.let { JwtUtils.getUserIdFromToken(it) }
            val list = result.getOrDefault(emptyList())
            profiles.addAll(if (uid.isNullOrBlank()) list else list.filter { it.id != uid })
        } else {
            scope.launch {
                snackbarHostState.showSnackbar(
                    message = result.exceptionOrNull()?.message ?: "Failed to load profiles",
                    withDismissAction = true
                )
            }
        }
    }

    // Global realtime: update last message preview/time for chats in real time
    androidx.compose.runtime.DisposableEffect(store.getToken()) {
        val token = store.getToken()
        var unsub: (() -> Unit)? = null
        if (!token.isNullOrBlank()) {
            // Resolve my user id once for filtering
            var uid = JwtUtils.getUserIdFromToken(token)
            if (uid.isNullOrBlank()) {
                // best-effort fallback; non-blocking for UI
                scope.launch {
                    runCatching {
                        val authRetrofit = SupabaseApiClient.authedRetrofit(token)
                        val authService = authRetrofit.create(SupabaseAuthService::class.java)
                        authService.getUser().id
                    }.onSuccess { id -> myUserIdState.value = id }
                }
            } else {
                myUserIdState.value = uid
            }
            realtimeHandle = realtimeManager.subscribeToAllMessages(
                userJwt = token,
                onMessage = { msg ->
                    val me = myUserIdState.value
                    // Only process conversations that involve me
                    if (me == null) return@subscribeToAllMessages
                    if (msg.senderId != me && msg.receiverId != me) return@subscribeToAllMessages
                    val convoId = msg.conversationId
                    if (convoId.isNotBlank()) {
                        if (msg.content.isNotBlank()) lastMessageByConvo[convoId] = msg.content
                        msg.createdAt?.let { lastMessageTimeByConvo[convoId] = it }
                    }
                },
                onError = { /* ignore and keep UI responsive */ }
            )
            unsub = {
                realtimeHandle?.webSocket?.close(1000, "dispose")
                realtimeHandle = null
            }
        }
        onDispose { unsub?.invoke() }
    }

    Scaffold(
        topBar = {
            androidx.compose.foundation.layout.Column {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.background(brush = Gradients.PrimaryHorizontal)
                ) {
                TopAppBar(
                    title = { Text("Blynd Chat") },
                    actions = {
                        androidx.compose.material3.TextButton(
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                            onClick = {
                            store.clearToken()
                            store.clearPendingImageUri()
                            navController.navigate("login") {
                                popUpTo("home") { inclusive = true }
                            }
                        }) { Text("Logout") }
                        androidx.compose.material3.TextButton(
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                            onClick = {
                            navController.navigate("settings")
                        }) { Text("Settings") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        titleContentColor = Color.White,
                        actionIconContentColor = Color.White
                    )
                )
                }
                Divider(color = ShaadiGold, thickness = 1.dp)
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            Column {
                // Thin, wide gold indicator for selected tab at the top of the footer
                Row(modifier = Modifier.background(Color.Transparent)) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .weight(1f)
                                .height(6.dp)
                            .background(if (currentTab.value == 0) ShaadiGold else Color.Transparent)
                    )
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .weight(1f)
                                .height(6.dp)
                            .background(if (currentTab.value == 1) ShaadiGold else Color.Transparent)
                    )
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .weight(1f)
                                .height(6.dp)
                            .background(if (currentTab.value == 2) ShaadiGold else Color.Transparent)
                    )
                }
                NavigationBar(
                    modifier = Modifier
                        .background(Color(0xFF2B2B2B))
                        .height(48.dp),
                        containerColor = Color(0xFF2B2B2B),
                        tonalElevation = 0.dp
                ) {
                // Profiles tab
                NavigationBarItem(
                    selected = currentTab.value == 0,
                    onClick = { currentTab.value = 0 },
                        label = { Text("Profiles") },
                        icon = {},
                        colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = Color.White,
                            unselectedIconColor = Color.White,
                            unselectedTextColor = Color.White,
                            indicatorColor = Color.Transparent
                        )
                )
                // Received tab
                NavigationBarItem(
                    selected = currentTab.value == 1,
                    onClick = {
                        currentTab.value = 1
                        // Load received interests
                        val token = store.getToken()
                        if (token != null) {
                            scope.launch {
                                var uid: String? = null
                                runCatching {
                                    val authRetrofit = SupabaseApiClient.authedRetrofit(token)
                                    val authService = authRetrofit.create(SupabaseAuthService::class.java)
                                    authService.getUser().id
                                }.onSuccess { id -> uid = id }
                                if (uid.isNullOrBlank()) {
                                    uid = JwtUtils.getUserIdFromToken(token)
                                }
                                if (uid.isNullOrBlank()) {
                                    snackbarHostState.showSnackbar("Unable to identify user for interests")
                                } else {
                                    myUserIdState.value = uid
                                    store.saveUserId(uid)
                                    val retrofit = SupabaseRestApiClient.authedRetrofit(token)
                                    val svc = retrofit.create(InterestsService::class.java)
                                    val resp = runCatching {
                                        svc.listMyInterestsResponse(
                                            select = "*",
                                            orFilter = null,
                                            order = "updated_at.desc",
                                            receiverId = "eq.$uid",
                                            status = "eq.pending"
                                        )
                                    }
                                    resp.onSuccess { r ->
                                        if (r.isSuccessful) {
                                            val list = r.body().orEmpty()
                                            received.clear(); received.addAll(list)
                                            if (list.isEmpty()) {
                                                snackbarHostState.showSnackbar("No pending requests")
                                            }
                                        } else {
                                            val err = try { r.errorBody()?.string() } catch (_: Exception) { null }
                                            snackbarHostState.showSnackbar("Load interests failed: http=${r.code()} ${err ?: ""}")
                                        }
                                    }.onFailure {
                                        snackbarHostState.showSnackbar(it.message ?: "Failed to load interests")
                                    }
                                }
                            }
                        }
                    },
                        label = { Text("Received") },
                        icon = {},
                        colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = Color.White,
                            unselectedIconColor = Color.White,
                            unselectedTextColor = Color.White,
                            indicatorColor = Color.Transparent
                        )
                )
                // Chats tab with unread indicator dot
                NavigationBarItem(
                    selected = currentTab.value == 2,
                    onClick = {
                        currentTab.value = 2
                        scope.launch { loadChats() }
                    },
                        label = { Text("Chats") },
                        icon = {
                        // Show a small blue dot if any conversation is unread
                        val anyUnread = chats.any { it.id?.let { id ->
                            val lastAt = lastMessageTimeByConvo[id]
                            !lastAt.isNullOrBlank() && unreadStore.isUnread(id, lastAt)
                        } == true }
                        if (anyUnread) {
                            androidx.compose.foundation.layout.Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(color = Color(0xFF1E88E5), shape = CircleShape)
                            )
                        }
                        },
                        colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = Color.White,
                            unselectedIconColor = Color.White,
                            unselectedTextColor = Color.White,
                            indicatorColor = Color.Transparent
                        )
                )
                }
            }
        }
    ) { paddingValues ->
        when (currentTab.value) {
            0 -> {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.padding(paddingValues)
                ) {
                    items(profiles, key = { it.id }) { profile ->
                        ProfileCard(
                            profile = profile,
                            onConnectClick = { navController.navigate("profile/${profile.id}") },
                            onSkipClick = {
                                val index = profiles.indexOf(profile)
                                if (index != -1) {
                                    profiles.removeAt(index)
                                    scope.launch {
                                        val result = snackbarHostState.showSnackbar(
                                            message = "Rejected ${profile.name}",
                                            actionLabel = "Undo",
                                            withDismissAction = true,
                                            duration = SnackbarDuration.Short
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            profiles.add(index.coerceAtMost(profiles.size), profile)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.clickable { navController.navigate("profile/${profile.id}") }
                        )
                    }
                }
            }
            1 -> {
                LazyColumn(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp), modifier = Modifier.padding(paddingValues)) {
                    items(received, key = { it.id ?: kotlin.random.Random.nextInt().toString() }) { interest ->
                        Text(text = "From: ${interest.senderId}")
                        androidx.compose.material3.Button(onClick = {
                            val token = store.getToken() ?: return@Button
                            scope.launch {
                                runCatching {
                                    val retrofit = SupabaseRestApiClient.authedRetrofit(token)
                                    val svc = retrofit.create(InterestsService::class.java)
                                    svc.updateInterest(idEq = "eq.${interest.id}", body = mapOf("status" to "accepted"))
                                }.onSuccess {
                                    snackbarHostState.showSnackbar("Accepted")
                                    received.remove(interest)
                                    chats.add(interest.copy(status = "accepted"))
                                }.onFailure {
                                    snackbarHostState.showSnackbar(it.message ?: "Failed to accept")
                                }
                            }
                        }) { Text("Accept") }
                        Spacer(modifier = Modifier.padding(bottom = 12.dp))
                    }
                }
            }
            2 -> {
                LazyColumn(contentPadding = PaddingValues(0.dp), modifier = Modifier.padding(paddingValues)) {
                    itemsIndexed(chats, key = { _, it -> it.id ?: "${it.senderId}|${it.receiverId}" }) { index, convo ->
                        val me = myUserIdState.value ?: JwtUtils.getUserIdFromToken(store.getToken() ?: "")
                        val peer: String = if (!me.isNullOrBlank() && convo.senderId == me) convo.receiverId else convo.senderId
                        val convoId = convo.id
                        Row(
                            modifier = Modifier
                                .clickable(enabled = !convoId.isNullOrBlank() && peer.isNotBlank()) {
                                    if (convoId.isNullOrBlank() || peer.isBlank()) {
                                        scope.launch { snackbarHostState.showSnackbar("Missing chat info") }
                                    } else {
                                        navController.navigate("chat/${convoId}/${peer}")
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = peer, fontWeight = FontWeight.Bold)
                                val preview = if (!convoId.isNullOrBlank()) lastMessageByConvo[convoId] else null
                                Text(text = preview ?: "", color = Color.DarkGray)
                            }
                            val lastAt = if (!convoId.isNullOrBlank()) lastMessageTimeByConvo[convoId] else null
                            val showUnread = if (!convoId.isNullOrBlank() && !lastAt.isNullOrBlank()) {
                                unreadStore.isUnread(convoId, lastAt)
                            } else false
                            if (showUnread) {
                                androidx.compose.foundation.layout.Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(color = Color(0xFF1E88E5), shape = CircleShape)
                                )
                            }
                        }
                        if (index < chats.size - 1) {
                            Divider(thickness = 1.dp, color = Color(0xFFDDDDDD))
                        }
                    }
                }
            }
        }
    }
}
