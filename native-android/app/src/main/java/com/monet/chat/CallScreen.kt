package com.monet.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

private fun mmss(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${r.toString().padStart(2, '0')}"
    else "$m:${r.toString().padStart(2, '0')}"
}

/** Full-screen call UI. Renders remote / local video through WebRTC SurfaceViewRenderers. */
@Composable
fun CallScreen(call: CallState, vm: AppViewModel) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val was = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = was }
    }
    BackHandler { /* a call is never dismissed by back; use the hang-up button */ }
    val local = vm.localVideoTrack
    val remote = vm.remoteVideoTrack
    val egl = vm.callEglContext
    val isVideo = call.kind == "video"
    val showRemote = isVideo && remote != null
    val showLocal = isVideo && local != null && !call.cameraOff
    val incoming = call.direction == "in" && call.phase == "ringing"
    val status = when (call.phase) {
        "calling" -> "正在呼叫…"
        "ringing" -> if (call.direction == "in") "邀请你${if (isVideo) "视频" else "语音"}通话" else "响铃中…"
        "connecting" -> "正在连接…"
        "active" -> mmss(call.duration)
        else -> ""
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        if (showRemote) {
            VideoRenderer(remote, egl, mirror = false, overlay = false, Modifier.fillMaxSize())
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.surface)
                    )
                )
            )
        }
        if (showLocal && egl != null) {
            VideoRenderer(
                local, egl, mirror = call.frontCamera, overlay = true,
                Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)
                    .padding(top = 72.dp, end = 16.dp)
                    .size(width = 104.dp, height = 140.dp)
                    .clip(RoundedCornerShape(16.dp))
            )
        }
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)
        ) {
            // Header
            Column(
                Modifier.align(Alignment.CenterHorizontally).padding(top = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    call.peerName,
                    style = MaterialTheme.typography.titleLarge,
                    color = if (showRemote) Color.White else MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                if (call.phase != "active" && call.phase != "ringing") {
                    CircularProgressIndicator(
                        Modifier.size(18.dp), strokeWidth = 2.dp,
                        color = if (showRemote) Color.White else MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    status,
                    style = if (call.phase == "active") MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyMedium,
                    color = if (showRemote) Color.White.copy(alpha = .85f) else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (call.phase == "active" && call.kind == "video" && !call.hasRemoteVideo) {
                    Spacer(Modifier.height(4.dp))
                    Text("等待对方视频…", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = .7f))
                }
            }
            Spacer(Modifier.weight(1f))
            if (incoming) {
                Avatar(call.peerName, 128.dp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 48.dp))
            }
            // Controls
            if (incoming) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 40.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    ControlButton(Icons.Rounded.CallEnd, "拒绝", Color(0xFFB3261E), 72.dp) { vm.rejectCall() }
                    ControlButton(Icons.Rounded.Call, "接听", Color(0xFF1E8E3E), 72.dp) { vm.acceptCall() }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ControlButton(
                        if (call.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic, if (call.muted) "取消静音" else "静音",
                        if (call.muted) MaterialTheme.colorScheme.primary else Color(0x33000000), 56.dp
                    ) { vm.toggleCallMute() }
                    if (isVideo) {
                        ControlButton(
                            if (call.cameraOff) Icons.Rounded.VideocamOff else Icons.Rounded.Videocam, if (call.cameraOff) "开启相机" else "关闭相机",
                            if (call.cameraOff) MaterialTheme.colorScheme.primary else Color(0x33000000), 56.dp
                        ) { vm.toggleCallCamera() }
                        if (call.phase == "active" && call.hasLocalVideo) {
                            ControlButton(Icons.Rounded.Cameraswitch, "切换", Color(0x33000000), 56.dp) { vm.switchCallCamera() }
                        }
                    }
                    ControlButton(
                        Icons.Rounded.VolumeUp, if (call.speaker) "关闭扬声器" else "扬声器",
                        if (call.speaker) MaterialTheme.colorScheme.primary else Color(0x33000000), 56.dp
                    ) { vm.toggleCallSpeaker() }
                    ControlButton(
                        Icons.Rounded.CallEnd, if (incoming) "拒绝" else if (call.phase == "active") "挂断" else "取消",
                        Color(0xFFB3261E), 64.dp
                    ) { if (incoming) vm.rejectCall() else vm.endCall() }
                }
            }
        }
    }
}

@Composable
private fun ControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    size: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(size),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = tint, contentColor = Color.White)
        ) { Icon(icon, label, Modifier.size(if (size > 64.dp) 32.dp else 24.dp)) }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun VideoRenderer(
    track: VideoTrack?,
    egl: EglBase.Context?,
    mirror: Boolean,
    overlay: Boolean,
    modifier: Modifier
) {
    if (egl == null) return
    val bound = remember(track) { object { var t: VideoTrack? = null } }
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                if (overlay) setZOrderMediaOverlay(true)
                init(egl, null)
                setMirror(mirror)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
            }
        },
        update = { renderer ->
            if (bound.t !== track) {
                bound.t?.removeSink(renderer)
                track?.addSink(renderer)
                bound.t = track
            }
        },
        onRelease = { renderer ->
            bound.t?.removeSink(renderer)
            renderer.release()
        },
        modifier = modifier
    )
}

