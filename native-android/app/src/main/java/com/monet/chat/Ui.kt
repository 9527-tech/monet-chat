package com.monet.chat

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Reply
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import android.graphics.BitmapFactory
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.CallMade
import androidx.compose.material.icons.rounded.CallMissed
import androidx.compose.material.icons.rounded.CallReceived
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import androidx.hilt.navigation.compose.hiltViewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MonetApp(vm: AppViewModel = hiltViewModel(), initialRoom: String? = null) {
    val s = vm.state
    val wallpaper = wallpaperById(s.wallpaper)
    MonetTheme(darkMode = s.darkMode, seedHex = wallpaper.seed, styleId = s.themeStyle) {
        var autoJoined by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(initialRoom, s.ready, s.identity?.id) {
            if (!autoJoined && s.ready && s.identity != null && !initialRoom.isNullOrBlank()) {
                autoJoined = true
                vm.joinInvite(initialRoom)
            }
        }
        when {
            !s.ready -> LoadingScreen()
            s.identity == null -> OnboardingScreen(vm, s)
            else -> {
                Shell(vm, s)
                if (s.settingsOpen) SettingsOverlay(vm, s)
                if (s.invite != null || s.inviteBusy || s.inviteError != null) InviteOverlay(vm, s)
                if (s.joinOpen) JoinOverlay(vm, s)
                if (s.serverlessOpen) ServerlessOverlay(vm, s)
            }
        }
    }
}

@Composable
private fun LoadingScreen() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun OnboardingScreen(vm: AppViewModel, s: AppUiState) {
    var name by remember { mutableStateOf("") }
    var server by remember { mutableStateOf(s.serverUrl) }
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
    ) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 560.dp).align(Alignment.Center)
                .padding(horizontal = 28.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painterResource(R.drawable.ic_brand),
                contentDescription = null,
                modifier = Modifier.size(96.dp).clip(RoundedCornerShape(26.dp)),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.height(28.dp))
            Text("Monet Chat", style = MaterialTheme.typography.displaySmall)
            Text(
                "原生 Android 客户端 · Material 3\n颜色跟随系统壁纸",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
            Spacer(Modifier.height(32.dp))
            OutlinedTextField(
                value = name, onValueChange = { name = it },
                label = { Text("你的名字") }, singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = server, onValueChange = { server = it },
                label = { Text("信令服务器") }, singleLine = true,
                supportingText = { Text("默认使用你的永久公网地址，也可改为局域网地址") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { vm.createIdentity(name, "", server) },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(18.dp)
            ) {
                Text("创建身份")
            }
            Text(
                "密钥只保存在本机 · 不经过服务器",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 14.dp)
            )
        }
    }
}

@Composable
private fun Shell(vm: AppViewModel, s: AppUiState) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pageWidth = maxWidth
        val wide = pageWidth >= 840.dp
        val medium = pageWidth >= 600.dp
        val chat = s.chats.firstOrNull { it.id == s.activeId }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!medium && s.activeId == null) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        NavigationBarItem(
                            selected = s.activeId == null,
                            onClick = { vm.closeChat() },
                            icon = { Icon(Icons.Rounded.ChatBubble, null) },
                            label = { Text("消息") }
                        )
                        NavigationBarItem(
                            selected = s.settingsOpen,
                            onClick = { vm.openSettings() },
                            icon = { Icon(Icons.Rounded.Settings, null) },
                            label = { Text("设置") }
                        )
                    }
                }
            },
            floatingActionButton = {
                if (s.activeId == null) {
                    FloatingActionButton(
                        onClick = { vm.createInvite() },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = RoundedCornerShape(20.dp)
                    ) { Icon(Icons.Rounded.Add, "分享邀请码") }
                }
            }
        ) { padding ->
            Row(
                Modifier.fillMaxSize().padding(padding)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                if (wide) Rail(s, vm)
                if (wide || s.activeId == null) {
                    ChatListPane(
                        s, vm,
                        Modifier.width(if (wide) 340.dp else if (medium) 320.dp else pageWidth).fillMaxHeight()
                    )
                }
                if (wide || s.activeId != null) {
                    if (chat != null) ChatPane(s, chat, vm, Modifier.weight(1f).fillMaxHeight())
                    else EmptyPane(Modifier.weight(1f).fillMaxHeight(), vm)
                }
            }
        }
        s.call?.let { call -> CallScreen(call, vm) }
    }
}

@Composable
private fun Rail(s: AppUiState, vm: AppViewModel) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.width(88.dp).fillMaxHeight()) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Image(
                    painterResource(R.drawable.ic_brand), null,
                    modifier = Modifier.size(48.dp).padding(4.dp).clip(RoundedCornerShape(12.dp))
                )
            }
            Spacer(Modifier.height(22.dp))
            RailItem(Icons.Rounded.ChatBubble, "消息", s.activeId == null) { vm.closeChat() }
            Spacer(Modifier.weight(1f))
            RailItem(Icons.Rounded.Settings, "设置", s.settingsOpen) { vm.openSettings() }
        }
    }
}

@Composable
private fun RailItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val bg = if (active) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent
    Column(
        Modifier.width(72.dp).clip(RoundedCornerShape(18.dp)).background(bg)
            .clickable(onClick = onClick).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun ChatListPane(s: AppUiState, vm: AppViewModel, modifier: Modifier = Modifier) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") }
    LaunchedEffect(query) { vm.searchAll(query) }
    val chats = s.chats.filter { chat ->
        (if (s.friendsMode) chat.type == "dm" else true) &&
            (query.isBlank() || chat.name.contains(query, true) || chat.preview.contains(query, true)) &&
            (filter == "all" || (filter == "group" && chat.type == "group") || (filter == "unread" && chat.unread > 0))
    }
    val hits = if (query.isBlank() || s.friendsMode) emptyList() else s.searchHits
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("消息", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        if (s.friendsMode) "只有朋友，不会被群聊打扰" else "端到端加密 · ${s.networkStatus}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { vm.openJoin() }) { Icon(Icons.Rounded.QrCode2, "加入对话") }
                IconButton(onClick = { vm.openSettings() }) { Icon(Icons.Rounded.Settings, "设置") }
            }
            if (!s.minimal) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text("搜索会话、朋友") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    singleLine = true, shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                    SegmentedButton(
                        selected = !s.friendsMode,
                        onClick = { vm.setListMode(false) },
                        shape = SegmentedButtonDefaults.itemShape(0, 2)
                    ) { Text("会话") }
                    SegmentedButton(
                        selected = s.friendsMode,
                        onClick = { vm.setListMode(true) },
                        shape = SegmentedButtonDefaults.itemShape(1, 2)
                    ) { Text("朋友") }
                }
                if (!s.friendsMode) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("all" to "全部", "group" to "群聊", "unread" to "未读").forEach { (k, label) ->
                            FilterChip(selected = filter == k, onClick = { filter = k }, label = { Text(label) })
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (chats.isEmpty() && hits.isEmpty()) {
                Column(
                    Modifier.fillMaxSize().padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        if (s.friendsMode) Icons.Rounded.Person else Icons.Rounded.ChatBubble,
                        null, modifier = Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        if (s.friendsMode) "还没有朋友" else "还没有会话",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                    Text(
                        if (s.friendsMode) "分享邀请码，或扫码加入一个对话" else "创建邀请码或输入邀请码开始聊天",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                    if (hits.isNotEmpty()) {
                        item(key = "hits-header") {
                            Text(
                                "消息 · ${hits.size}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp)
                            )
                        }
                        items(hits, key = { "hit:${it.message.id}" }) { hit ->
                            SearchHitRow(hit) { vm.openSearchHit(hit) }
                        }
                        item(key = "hits-sep") { HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant) }
                    }
                    items(chats, key = { it.id }) { chat ->
                        ChatRow(chat, chat.id == s.activeId) { vm.openChat(chat.id) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchHitRow(hit: SearchHit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(hit.chatName, 40.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hit.chatName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatTime(hit.message.ts), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                hit.message.text.ifBlank { "[${hit.message.type}]" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ChatRow(chat: Chat, active: Boolean, onClick: () -> Unit) {
    val bg = if (active) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(22.dp)).background(bg)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(chat.name, 50.dp, online = chat.online)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatTime(chat.lastTs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.preview.ifBlank { "开始聊天" }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (chat.unread > 0) {
                    Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape, modifier = Modifier.padding(start = 8.dp)) {
                        Text("${chat.unread}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatPane(s: AppUiState, chat: Chat, vm: AppViewModel, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    var text by remember(chat.id) { mutableStateOf("") }
    var searching by remember(chat.id) { mutableStateOf(false) }
    var searchQuery by remember(chat.id) { mutableStateOf("") }
    LaunchedEffect(searchQuery, searching) {
        if (searching) vm.searchInChat(chat.id, searchQuery) else vm.searchInChat(chat.id, "")
    }
    LaunchedEffect(s.highlightId, s.messages.size) {
        val id = s.highlightId ?: return@LaunchedEffect
        val idx = s.messages.indexOfFirst { it.id == id }
        if (idx >= 0) listState.animateScrollToItem(idx)
    }
    BackHandler(enabled = searching || s.activeId != null || s.infoOpen) {
        when {
            s.infoOpen -> vm.closeInfo()
            searching -> searching = false
            else -> vm.closeChat()
        }
    }
    val context = LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.sendImage(uri)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.sendDocument(uri)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startRecording() else Toast.makeText(context, "需要麦克风权限才能录音", Toast.LENGTH_SHORT).show()
    }
    val onMic = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            if (s.recording) vm.stopRecording(cancel = false) else vm.startRecording()
        } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    var pendingCallKind by remember { mutableStateOf<String?>(null) }
    val callPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val kind = pendingCallKind ?: return@rememberLauncherForActivityResult
        pendingCallKind = null
        val audioOk = result[Manifest.permission.RECORD_AUDIO] == true
        val camOk = kind != "video" || result[Manifest.permission.CAMERA] == true
        when {
            !audioOk -> Toast.makeText(context, "需要麦克风权限才能通话", Toast.LENGTH_SHORT).show()
            !camOk -> vm.startCall(chat.peerId, "audio")
            else -> vm.startCall(chat.peerId, kind)
        }
    }
    val onCall = { kind: String ->
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (kind == "video") need += Manifest.permission.CAMERA
        val missing = need.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) vm.startCall(chat.peerId, kind)
        else { pendingCallKind = kind; callPermission.launch(missing.toTypedArray()) }
    }
    DisposableEffect(Unit) { onDispose { vm.releaseVoicePlayer() } }
    if (s.infoOpen) {
        ChatInfoPage(
            chat = chat,
            s = s,
            vm = vm,
            onClose = { vm.closeInfo() },
            onCall = onCall,
            onSearch = { vm.closeInfo(); searching = true }
        )
        return
    }
    val lastSig = s.messages.lastOrNull()?.let { "${it.id}:${it.reactions.size}:${it.pinned}:${it.text.length}:${it.edited}" }
    LaunchedEffect(s.messages.size, chat.id, lastSig) {
        if (s.messages.isNotEmpty()) listState.animateScrollToItem(s.messages.lastIndex)
    }
    LaunchedEffect(s.editing?.id) {
        if (s.editing != null) text = s.editing.text
    }
    Surface(color = MaterialTheme.colorScheme.surface, modifier = modifier) {
        val wallAlpha = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) 0.30f else 0.55f
        Column(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    wallpaperById(s.wallpaper).colors.map { Color(it).copy(alpha = wallAlpha) }
                )
            )
        ) {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(chat.name, 40.dp, chat.online)
                        Column(Modifier.padding(start = 10.dp)) {
                            Text(chat.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    s.typingName != null && s.activeId == chat.id -> "${s.typingName} 正在输入…"
                                    chat.type == "group" -> "群聊 · ${chat.members.size} 人 · 端到端加密"
                                    chat.online -> "在线"
                                    chat.type == "system" -> "本机"
                                    else -> "离线 · 上线后自动送达"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (s.typingName != null && s.activeId == chat.id) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (s.activeId != null) IconButton(onClick = { vm.closeChat() }) { Icon(Icons.Rounded.ArrowBack, "返回") }
                },
                actions = {
                    if (chat.type == "dm") {
                        IconButton(onClick = { onCall("audio") }) { Icon(Icons.Rounded.Call, "语音通话") }
                        IconButton(onClick = { onCall("video") }) { Icon(Icons.Rounded.Videocam, "视频通话") }
                    }
                    IconButton(onClick = {
                        searching = !searching
                        searchQuery = ""
                    }) { Icon(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, "搜索") }
                    IconButton(onClick = { vm.openInfo() }) { Icon(Icons.Rounded.Info, "信息") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val pinnedMsg = chat.pinnedMsgId?.let { id -> s.messages.firstOrNull { it.id == id } }
            if (pinnedMsg != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().clickable {
                        val idx = s.messages.indexOfFirst { it.id == pinnedMsg.id }
                        if (idx >= 0) vm.highlight(pinnedMsg.id)
                    }
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PushPin, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.padding(start = 10.dp).weight(1f)) {
                            Text("置顶消息", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(
                                pinnedMsg.text.take(60).ifBlank { "[消息]" },
                                style = MaterialTheme.typography.bodySmall, maxLines = 1
                            )
                        }
                        IconButton(onClick = { vm.pinMessage(pinnedMsg) }) {
                            Icon(Icons.Rounded.Close, "取消置顶", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (searching) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("搜索聊天记录") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(26.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
            if (searching) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp)) {
                    if (searchQuery.isBlank()) {
                        item { Text("输入关键词搜索本对话的消息", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                    } else if (s.chatHits.isEmpty()) {
                        item { Text("没有找到包含「$searchQuery」的消息", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                    } else {
                        items(s.chatHits, key = { "chat-hit:${it.id}" }) { hit ->
                            Column(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        searching = false
                                        vm.highlight(hit.id)
                                    }.padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    if (hit.fromMe) "我" else hit.sender.ifBlank { "对方" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(hit.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(formatTime(hit.ts), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(s.messages, key = { it.id }) { msg ->
                    val hl = msg.id == s.highlightId
                    Box(
                        Modifier.fillMaxWidth()
                            .then(
                                if (hl) Modifier.clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f))
                                else Modifier
                            )
                    ) {
                        if (msg.type == "system") SystemRow(msg) else MessageRow(msg, vm)
                    }
                }
            }
            }
            Composer(
                text = text,
                onText = { text = it; if (it.isNotEmpty()) vm.notifyTyping() },
                onSend = { vm.send(text); text = "" },
                onPick = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onPickFile = { filePicker.launch(arrayOf("*/*")) },
                onMic = onMic,
                recording = s.recording,
                recSeconds = s.recSeconds,
                onCancelRecord = { vm.stopRecording(cancel = true) },
                onStopRecord = { vm.stopRecording(cancel = false) },
                contextKind = when {
                    s.editing != null -> "edit"
                    s.replyTo != null -> "reply"
                    else -> null
                },
                contextTitle = when {
                    s.editing != null -> "正在编辑消息"
                    s.replyTo != null -> "回复 ${if (s.replyTo.fromMe) "我自己" else s.replyTo.sender.ifBlank { "对方" }}"
                    else -> ""
                },
                contextText = (s.editing ?: s.replyTo)?.let { m ->
                    if (m.deleted) "此消息已删除" else m.text.take(120)
                }.orEmpty(),
                onCancelContext = {
                    if (s.editing != null) text = s.editing.text
                    vm.cancelComposerContext()
                    text = ""
                }
            )
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MessageRow(msg: Message, vm: AppViewModel) {
    val mine = msg.fromMe
    val onBubble = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    val subtle = if (mine) MaterialTheme.colorScheme.onPrimary.copy(alpha = .72f) else MaterialTheme.colorScheme.onSurfaceVariant
    val isMedia = msg.type == "image"
    var menu by remember(msg.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom
    ) {
        if (!mine) Avatar(msg.sender.ifBlank { "对" }, 30.dp, modifier = Modifier.padding(end = 8.dp))
        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            Box {
                Surface(
                    color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = onBubble,
                    shape = RoundedCornerShape(
                        topStart = 18.dp, topEnd = 18.dp,
                        bottomStart = if (mine) 18.dp else 4.dp,
                        bottomEnd = if (mine) 4.dp else 18.dp
                    ),
                    modifier = Modifier.pointerInput(msg.id) {
                        detectTapGestures(onLongPress = { menu = true }, onTap = {
                            if (msg.pinned) vm.highlight(msg.id)
                        })
                    }
                ) {
                    Column(Modifier.padding(horizontal = if (isMedia) 4.dp else 14.dp, vertical = if (isMedia) 4.dp else 9.dp)) {
                        if (msg.replyToId != null) {
                            Surface(
                                color = onBubble.copy(alpha = .10f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.padding(bottom = 6.dp).fillMaxWidth()
                            ) {
                                Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                                    Text(
                                        msg.replyName ?: "回复",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (mine) onBubble else MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        msg.replyPreview.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = subtle,
                                        maxLines = 2
                                    )
                                }
                            }
                        }
                        when {
                            msg.deleted -> Text(
                                "此消息已删除", style = MaterialTheme.typography.bodyLarge,
                                color = subtle, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic
                            )
                            isMedia -> {
                                val path = remember(msg.text) { msg.fileCard()?.path }
                                val bmp = remember(path) { path?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() } }
                                if (bmp != null) {
                                    val ratio = bmp.height.toFloat() / bmp.width.toFloat().coerceAtLeast(1f)
                                    val w = 240.dp
                                    val h = (240f * ratio).coerceIn(120f, 320f).dp
                                    Box {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = "图片",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.width(w).height(h).clip(RoundedCornerShape(14.dp))
                                        )
                                        Surface(
                                            color = Color.Black.copy(alpha = .45f),
                                            shape = RoundedCornerShape(6.dp),
                                            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                                        ) {
                                            Text(
                                                formatTime(msg.ts), style = MaterialTheme.typography.labelSmall,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                } else {
                                    Column(Modifier.padding(10.dp)) {
                                        Text("图片", style = MaterialTheme.typography.bodyLarge)
                                        Text("等待图片数据…", style = MaterialTheme.typography.labelSmall, color = subtle)
                                    }
                                }
                            }
                            msg.type == "voice" -> VoiceBubble(msg, vm, subtle)
                            msg.type == "file" -> FileBubble(msg, vm, subtle)
                            msg.type == "call" -> CallRecordRow(msg, subtle)
                            else -> Text(msg.text, style = MaterialTheme.typography.bodyLarge)
                        }
                        if (!isMedia) {
                            Row(Modifier.align(Alignment.End).padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (msg.pinned) {
                                    Icon(
                                        Icons.Rounded.PushPin, "已置顶",
                                        modifier = Modifier.size(11.dp).padding(end = 3.dp), tint = subtle
                                    )
                                }
                                if (msg.edited && !msg.deleted) {
                                    Text("已编辑 · ", style = MaterialTheme.typography.labelSmall, color = subtle)
                                }
                                if (mine && msg.status == "queued") {
                                    Text("待发送", style = MaterialTheme.typography.labelSmall, color = subtle, modifier = Modifier.padding(end = 6.dp))
                                }
                                Text(formatTime(msg.ts), style = MaterialTheme.typography.labelSmall, color = subtle)
                            }
                        }
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("回复") },
                        leadingIcon = { Icon(Icons.Rounded.Reply, null) },
                        onClick = { menu = false; vm.startReply(msg) }
                    )
                    if (mine && msg.type == "text" && !msg.deleted) {
                        DropdownMenuItem(
                            text = { Text("编辑") },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                            onClick = { menu = false; vm.startEdit(msg) }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (msg.pinned) "取消置顶" else "置顶") },
                        leadingIcon = { Icon(Icons.Rounded.PushPin, null) },
                        onClick = { menu = false; vm.pinMessage(msg) }
                    )
                    if (mine && !msg.deleted) {
                        DropdownMenuItem(
                            text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; vm.deleteMessage(msg) }
                        )
                    }
                    HorizontalDivider()
                    Text(
                        "添加反应",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp)
                    )
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                        listOf("👍", "❤️", "😂", "😮", "😢", "🎉").forEach { emoji ->
                            Text(
                                emoji,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier
                                    .clickable { menu = false; vm.toggleReaction(msg, emoji) }
                                    .padding(6.dp)
                            )
                        }
                    }
                }
            }
            if (msg.reactions.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.padding(top = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    msg.reactions.forEach { (emoji, who) ->
                        val mineReacted = vm.state.identity?.id?.let { it in who } == true
                        Surface(
                            color = if (mineReacted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.clickable { vm.toggleReaction(msg, emoji) }
                        ) {
                            Text(
                                "$emoji ${who.size}",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileBubble(msg: Message, vm: AppViewModel, subtle: Color) {
    val card = remember(msg.text) { msg.fileCard() } ?: FileCard(if (msg.type == "voice") "语音" else "文件")
    val mine = msg.fromMe
    Column(Modifier.widthIn(max = 264.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (card.kind == "voice") Icons.Rounded.PlayCircle else Icons.Rounded.InsertDriveFile,
                contentDescription = null,
                modifier = Modifier.size(30.dp)
            )
            Column(Modifier.padding(start = 10.dp)) {
                Text(
                    card.name, style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                val detail = buildString {
                    if (card.kind == "voice" && card.duration > 0) append(formatDuration(card.duration)) else append(formatBytes(card.size))
                    val ext = fileExt(card.name)
                    if (ext.isNotBlank() && card.kind != "voice") append(" · ").append(ext)
                }
                Text(detail, style = MaterialTheme.typography.labelMedium, color = subtle)
            }
        }
        if (card.error != null) {
            Text(
                card.error!!, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        when {
            !mine && msg.status == "waiting" -> Button(
                onClick = { vm.acceptIncomingFile(msg) },
                modifier = Modifier.padding(top = 8.dp)
            ) { Text("接收") }
            !mine && msg.status == "downloading" -> Row(
                Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("正在接收…", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
            }
            mine && msg.status == "waiting" -> Text(
                "等待对方接收", style = MaterialTheme.typography.labelMedium, color = subtle,
                modifier = Modifier.padding(top = 6.dp)
            )
            mine && msg.status == "downloading" -> Row(
                Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text("正在发送…", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
            }
            card.path != null -> TextButton(
                onClick = { vm.openFile(msg) },
                modifier = Modifier.padding(top = 2.dp)
            ) { Text("打开") }
        }
    }
}

@Composable
private fun VoiceBubble(msg: Message, vm: AppViewModel, subtle: Color) {
    val card = remember(msg.text) { msg.fileCard() } ?: FileCard("语音")
    val playing = vm.state.playingId == msg.id
    Column(Modifier.widthIn(max = 264.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clickable(enabled = card.path != null) { vm.toggleVoice(msg) }
        ) {
            if (card.path != null) {
                Icon(
                    if (playing) Icons.Rounded.PauseCircle else Icons.Rounded.PlayCircle,
                    contentDescription = if (playing) "暂停" else "播放",
                    modifier = Modifier.size(36.dp)
                )
            } else {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            Text(
                formatDuration(card.duration), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 10.dp)
            )
        }
        if (card.path == null && card.error == null) {
            Text(
                if (msg.status == "downloading") "正在接收语音…" else "语音待接收",
                style = MaterialTheme.typography.labelMedium, color = subtle, modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (card.error != null) {
            Text(
                card.error!!, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun SystemRow(msg: Message) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
            Text(msg.text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun CallRecordRow(msg: Message, subtle: Color) {
    val card = msg.callCard() ?: CallCard()
    val icon = when {
        card.status == "missed" -> Icons.Rounded.CallMissed
        card.direction == "out" -> Icons.Rounded.CallMade
        else -> Icons.Rounded.CallReceived
    }
    val label = when {
        card.status == "missed" -> (if (msg.fromMe) "未接听" else "未接来电")
        card.status == "declined" -> "已拒绝"
        card.status == "failed" -> "连接失败"
        else -> card.label
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = subtle, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            (if (card.kind == "video") "视频通话" else "语音通话") + " · " + label,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun Composer(
    text: String,
    onText: (String) -> Unit,
    onSend: () -> Unit,
    onPick: () -> Unit,
    onPickFile: () -> Unit,
    onMic: () -> Unit,
    recording: Boolean,
    recSeconds: Int,
    onCancelRecord: () -> Unit,
    onStopRecord: () -> Unit,
    contextKind: String? = null,
    contextTitle: String = "",
    contextText: String = "",
    onCancelContext: () -> Unit = {}
) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
        Column {
            if (contextKind != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (contextKind == "edit") Icons.Rounded.Edit else Icons.Rounded.Reply,
                            null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(Modifier.padding(start = 10.dp).weight(1f)) {
                            Text(contextTitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text(
                                contextText, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = onCancelContext) {
                            Icon(Icons.Rounded.Close, "取消", modifier = Modifier.size(18.dp))
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (recording) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(12.dp).background(MaterialTheme.colorScheme.error, CircleShape))
                Text(
                    formatDuration(recSeconds), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 10.dp)
                )
                Text("正在录音 · 最长 10 分钟", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp).weight(1f))
                OutlinedButton(onClick = onCancelRecord) { Text("取消") }
                Button(onClick = onStopRecord, modifier = Modifier.padding(start = 8.dp)) {
                    Icon(Icons.Rounded.Send, null, modifier = Modifier.size(18.dp))
                    Text("发送", modifier = Modifier.padding(start = 6.dp))
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onPick) { Icon(Icons.Rounded.Add, "发送图片") }
                IconButton(onClick = onPickFile) { Icon(Icons.Rounded.InsertDriveFile, "发送文件") }
                OutlinedTextField(
                    value = text, onValueChange = onText,
                    placeholder = { Text("发消息…") },
                    shape = RoundedCornerShape(26.dp), maxLines = 4,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = if (text.isBlank()) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.primary,
                    shape = CircleShape, modifier = Modifier.padding(start = 8.dp).size(48.dp)
                        .clickable(enabled = text.isNotBlank(), onClick = onSend)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Send, "发送",
                            tint = if (text.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                IconButton(onClick = onMic) { Icon(Icons.Rounded.Mic, "录音") }
            }
            }
        }
    }
}

@Composable
private fun EmptyPane(modifier: Modifier = Modifier, vm: AppViewModel) {
    Box(modifier.background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 520.dp).padding(28.dp)) {
            Surface(shape = RoundedCornerShape(32.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(132.dp)) {
                Image(painterResource(R.drawable.ic_brand), null, modifier = Modifier.padding(16.dp).clip(RoundedCornerShape(24.dp)))
            }
            Text("分享一个码，就能聊天", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 24.dp))
            Text(
                "把邀请码发给朋友。无论隔多远，消息都会端到端加密后送到对方手里。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 10.dp)
            )
            Button(onClick = { vm.createInvite() }, modifier = Modifier.padding(top = 20.dp), shape = RoundedCornerShape(18.dp)) {
                Icon(Icons.Rounded.Share, null, modifier = Modifier.size(18.dp))
                Text("分享邀请码", modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SettingsOverlay(vm: AppViewModel, s: AppUiState) {
    var server by remember(s.serverUrl) { mutableStateOf(s.serverUrl) }
    var turnUrl by remember(s.turnUrl) { mutableStateOf(s.turnUrl) }
    var turnUser by remember(s.turnUser) { mutableStateOf(s.turnUser) }
    var turnPass by remember(s.turnPass) { mutableStateOf(s.turnPass) }
    BackHandler { vm.closeSettings() }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .32f)).clickable { vm.closeSettings() }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val pageW = maxWidth
            val side = pageW >= 600.dp
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = if (side) RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp) else RoundedCornerShape(0.dp),
                modifier = Modifier.fillMaxHeight().width(if (side) 560.dp else pageW).align(Alignment.CenterEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .clickable {}
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("设置", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.closeSettings() }) { Icon(Icons.Rounded.ArrowBack, "关闭") }
                    }
                    Column(
                        Modifier.weight(1f).padding(horizontal = 18.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        SettingsBlock("身份") {
                            Text(s.identity?.name.orEmpty(), style = MaterialTheme.typography.titleLarge)
                            Text("指纹 ${s.identity?.id.orEmpty()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Lock, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(" 端到端加密 · 私钥仅存本机", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        SettingsBlock("配色") {
                            Text("壁纸驱动", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "主题色由当前壁纸的种子色 + 配色风格生成，和 Web 端的取色方式一致。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SettingsBlock("外观") {
                            Text("配色风格", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "与 Web 1.4.3 的八种风格对应，色值随壁纸种子色生成。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                Modifier.fillMaxWidth().padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                THEME_STYLES.forEach { st ->
                                    FilterChip(
                                        selected = s.themeStyle == st.id,
                                        onClick = { vm.setThemeStyle(st.id) },
                                        label = { Text(st.label) }
                                    )
                                }
                            }
                            Text("深色模式", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 14.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色").forEach { (id, label) ->
                                    FilterChip(
                                        selected = s.darkMode == id,
                                        onClick = { vm.setDarkMode(id) },
                                        label = { Text(label) }
                                    )
                                }
                            }
                            Text("聊天壁纸", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 14.dp))
                            FlowRow(
                                Modifier.fillMaxWidth().padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                WALLPAPERS.forEach { wp ->
                                    val active = s.wallpaper == wp.id
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Box(
                                            Modifier.size(56.dp)
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(Brush.linearGradient(wp.colors.map { Color(it) }))
                                                .border(
                                                    width = if (active) 3.dp else 1.dp,
                                                    color = if (active) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.outlineVariant,
                                                    shape = RoundedCornerShape(16.dp)
                                                )
                                                .clickable { vm.setWallpaper(wp.id) }
                                        )
                                        Text(wp.name, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(top = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("极简界面", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "会话列表只保留会话与置顶，隐藏筛选和搜索入口。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(checked = s.minimal, onCheckedChange = { vm.setMinimal(it) })
                            }
                        }
                        SettingsBlock("信令服务器") {
                            OutlinedTextField(
                                value = server, onValueChange = { server = it },
                                singleLine = true, label = { Text("服务器地址") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(Modifier.padding(top = 8.dp)) {
                                Button(onClick = { vm.setServer(server); vm.closeSettings() }) { Text("保存") }
                            }
                        }
                        SettingsBlock("TURN 中继（可选）") {
                            Text(
                                "跨运营商/NAT 时填写自己的 TURN。留空则只使用 STUN，部分网络可能连不上。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedTextField(
                                value = turnUrl,
                                onValueChange = { turnUrl = it },
                                singleLine = true,
                                label = { Text("TURN 地址") },
                                placeholder = { Text("turn:your-host:3478?transport=udp") },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                            )
                            OutlinedTextField(
                                value = turnUser,
                                onValueChange = { turnUser = it },
                                singleLine = true,
                                label = { Text("用户名") },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                            )
                            OutlinedTextField(
                                value = turnPass,
                                onValueChange = { turnPass = it },
                                singleLine = true,
                                label = { Text("密码") },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                            )
                            Row(Modifier.padding(top = 8.dp)) {
                                Button(onClick = { vm.setTurn(turnUrl, turnUser, turnPass); vm.closeSettings() }) {
                                    Text("保存并重连")
                                }
                            }
                        }
                        SettingsBlock("通用") {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("后台保活", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "退出界面后继续接收消息；通知栏常驻，耗电略增。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(checked = s.keepAlive, onCheckedChange = { vm.setKeepAlive(it) })
                            }
                        }
                        SettingsBlock("关于") {
                            Text("Monet Chat 原生版", style = MaterialTheme.typography.titleMedium)
                            Text("2.0.0-native · Kotlin + Jetpack Compose", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("P2P 协议与 1.4.3 客户端互通", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsBlock(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) { content() }
        }
    }
}

@Composable
private fun InviteOverlay(vm: AppViewModel, s: AppUiState) {
    BackHandler { vm.closeInvite() }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .36f)).clickable { vm.closeInvite() }, contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.widthIn(max = 420.dp).padding(24.dp).clickable {}) {
            Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("分享邀请码", style = MaterialTheme.typography.headlineSmall)
                Text("只拿到码的人才能加入", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                when {
                    s.inviteBusy -> CircularProgressIndicator()
                    s.inviteError != null -> Text(s.inviteError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    s.invite != null -> {
                        val bmp = remember(s.invite.code) { qrBitmap(s.invite.link, 720) }
                        Surface(color = androidx.compose.ui.graphics.Color.White, shape = RoundedCornerShape(20.dp)) {
                            Image(bmp.asImageBitmap(), null, modifier = Modifier.padding(10.dp).size(230.dp))
                        }
                        Text(s.invite.code, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 14.dp))
                        Text(s.invite.link, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val cb = LocalClipboardManager.current
                        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { cb.setText(AnnotatedString(s.invite.code)) }) { Text("复制邀请码") }
                            Button(onClick = { cb.setText(AnnotatedString(s.invite.link)) }) { Text("复制链接") }
                        }
                    }
                }
                TextButton(onClick = { vm.closeInvite() }, modifier = Modifier.padding(top = 8.dp)) { Text("完成") }
                var groupName by remember { mutableStateOf("") }
                Spacer(Modifier.height(10.dp))
                Text(
                    "创建群聊（最多 12 人）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                OutlinedTextField(
                    groupName, { groupName = it }, singleLine = true,
                    label = { Text("群名称") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
                Button(
                    onClick = { vm.createGroup(groupName) },
                    enabled = !s.inviteBusy,
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Icon(Icons.Rounded.Group, null, modifier = Modifier.size(18.dp))
                    Text("  创建群聊")
                }
            }
        }
    }
}

@Composable
private fun JoinOverlay(vm: AppViewModel, s: AppUiState) {
    var code by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    val onScanned: (String) -> Unit = { found -> scanning = false; vm.joinInvite(found) }
    BackHandler { if (scanning) scanning = false else vm.closeJoin() }
    if (scanning) {
        ScanScreen(onCode = onScanned, onClose = { scanning = false })
        return
    }
    Box(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .36f))
            .clickable { vm.closeJoin() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 420.dp).padding(24.dp).clickable {}
        ) {
            Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("加入对话", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "输入朋友发来的邀请码，或直接用手机扫码",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(18.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.uppercase().take(11) },
                    label = { Text("邀请码") },
                    placeholder = { Text("D-XXXX-XXXX") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { scanning = true },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("扫码加入")
                }
                Spacer(Modifier.height(10.dp))
                if (s.joinBusy) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                } else {
                    Button(
                        onClick = { vm.joinInvite(code) },
                        enabled = code.length >= 10,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) { Text("加入") }
                }
                OutlinedButton(
                    onClick = { vm.openServerless() },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("无服务器模式（不用信令服务器）") }
                TextButton(onClick = { vm.closeJoin() }, modifier = Modifier.padding(top = 6.dp)) { Text("取消") }
            }
        }
    }
}

@Composable
private fun ServerlessOverlay(vm: AppViewModel, s: AppUiState) {
    var input by remember { mutableStateOf("") }
    val cb = androidx.compose.ui.platform.LocalClipboardManager.current
    BackHandler { vm.closeServerless() }
    Box(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .36f))
            .clickable { vm.closeServerless() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 420.dp).padding(24.dp).clickable {}
        ) {
            Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("无服务器模式", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "不用信令服务器：生成邀请码发给朋友，或粘贴朋友的邀请码生成应答码",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                if (s.serverlessBusy) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                    Spacer(Modifier.height(10.dp))
                }
                s.serverlessCode?.let { generated ->
                    OutlinedTextField(
                        value = generated,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("发给对方的码") },
                        maxLines = 4,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { cb.setText(AnnotatedString(generated)) },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) { Text("复制") }
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("粘贴邀请码 / 应答码") },
                    maxLines = 4,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { vm.serverlessOffer() },
                    enabled = !s.serverlessBusy,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("生成邀请码") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { vm.serverlessJoin(input) },
                    enabled = !s.serverlessBusy && input.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("用邀请码生成应答码") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { vm.serverlessAcceptAnswer(input) },
                    enabled = input.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("粘贴应答码并连接") }
                TextButton(onClick = { vm.closeServerless() }, modifier = Modifier.padding(top = 6.dp)) { Text("取消") }
            }
        }
    }
}

@Composable
fun Avatar(name: String, size: androidx.compose.ui.unit.Dp, online: Boolean = false, modifier: Modifier = Modifier) {
    Box(modifier) {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = CircleShape, modifier = Modifier.size(size)) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    name.take(1).ifBlank { "?" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
        if (online) {
            Box(Modifier.size(size * .26f).align(Alignment.BottomEnd).clip(CircleShape).background(androidx.compose.ui.graphics.Color(0xFF2E7D32)))
        }
    }
}

private fun formatTime(ts: Long): String {
    if (ts <= 0) return ""
    return SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ts))
}

private fun qrBitmap(text: String, size: Int): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    for (x in 0 until size) for (y in 0 until size) {
        bmp.setPixel(x, y, if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    }
    return bmp
}
