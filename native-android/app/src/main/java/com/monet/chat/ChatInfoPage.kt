package com.monet.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Session info / profile card, mirroring the Web 1.4.3 info panel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatInfoPage(
    chat: Chat,
    s: AppUiState,
    vm: AppViewModel,
    onClose: () -> Unit,
    onCall: (String) -> Unit,
    onSearch: () -> Unit
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameText by remember(chat.name) { mutableStateOf(chat.name) }
    val peer = s.infoPeer
    val mediaCount = s.messages.count { it.type == "image" || it.type == "file" || it.type == "voice" }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        TopAppBar(
            title = { Text("会话信息") },
            navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Rounded.ArrowBack, "返回") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
        )
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)
        ) {
            Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(chat.name, 88.dp, online = chat.online)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        chat.name,
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (chat.type == "group") "群聊 · 端到端加密"
                        else peer?.bio?.takeIf { it.isNotBlank() } ?: "P2P 直连 · 端到端加密",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp, start = 12.dp, end = 12.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            if (chat.type == "group") "群聊 · ${chat.members.size} 人 · ${chat.room.orEmpty()}"
                            else if (chat.online) "在线" else "离线 · 上线后自动送达",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            if (chat.type != "group" && s.safety.isNotEmpty()) {
                InfoSection("安全号码") {
                    Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
                        s.safety.chunked(4).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                row.forEach {
                                    Text(it, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "与对方当面比对这串数字，即可确认没有中间人。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (chat.type != "group" && chat.peerId != null) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { onCall("audio") }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Call, null, Modifier.size(18.dp))
                        Text("  语音通话")
                    }
                    OutlinedButton(onClick = { onCall("video") }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Videocam, null, Modifier.size(18.dp))
                        Text("  视频通话")
                    }
                }
            }

            if (chat.type == "group" && chat.members.isNotEmpty()) {
                InfoSection("群成员") {
                    chat.members.forEach { member ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(member.name, 32.dp)
                            Text(
                                member.name,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 10.dp)
                            )
                        }
                    }
                }
            }

            InfoSection("会话设置") {
                SettingSwitchRow(Icons.Rounded.NotificationsOff, "静音通知", chat.muted) { vm.toggleChatMute(chat) }
                SettingSwitchRow(Icons.Rounded.PushPin, "置顶会话", chat.pinned) { vm.toggleChatPin(chat) }
                SettingLinkRow(Icons.Rounded.Search, "搜索消息", onClick = { onSearch() })
                SettingLinkRow(Icons.Rounded.Image, "共享媒体", value = "$mediaCount 项")
                SettingLinkRow(Icons.Rounded.Lock, "加密状态", value = "端到端 · 已开启")
            }

            InfoSection("数据") {
                if (chat.type == "group") {
                    SettingLinkRow(Icons.Rounded.Edit, "修改群名称") { renameOpen = true }
                    SettingLinkRow(Icons.Rounded.Logout, "退出群聊", danger = true) { confirmLeave = true }
                } else {
                    SettingLinkRow(Icons.Rounded.ChatBubbleOutline, "清空聊天记录") { confirmClear = true }
                    SettingLinkRow(Icons.Rounded.Delete, "删除会话", danger = true) { confirmDelete = true }
                }
            }
            Spacer(Modifier.height(36.dp))
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空聊天记录？") },
            text = { Text("只删除这台设备上的消息，对方仍保留自己的记录。") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; vm.clearChatMessages(chat) }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } }
        )
    }
    if (renameOpen) {
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text("修改群名称") },
            text = {
                OutlinedTextField(renameText, { renameText = it }, singleLine = true, label = { Text("群名称") })
            },
            confirmButton = {
                TextButton(onClick = { renameOpen = false; vm.renameGroup(chat, renameText) }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameOpen = false }) { Text("取消") } }
        )
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("退出群聊？") },
            text = { Text("退出后将不再接收这个群的消息，需要重新加入才能恢复。") },
            confirmButton = {
                TextButton(onClick = { confirmLeave = false; vm.leaveGroup(chat) }) {
                    Text("退出", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("取消") } }
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除会话？") },
            text = { Text("这台设备上的聊天将一并删除，此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deleteChat(chat) }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun InfoSection(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp, bottom = 6.dp)
    )
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) { content() }
    }
}

@Composable
private fun SettingLinkRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String? = null,
    danger: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon, null, Modifier.size(20.dp),
            tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).padding(start = 12.dp)
        )
        if (value != null) {
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingSwitchRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    checked: Boolean,
    onChange: () -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            label, style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f).padding(start = 12.dp)
        )
        Switch(checked = checked, onCheckedChange = { onChange() })
    }
}
