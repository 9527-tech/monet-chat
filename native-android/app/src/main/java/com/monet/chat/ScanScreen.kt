package com.monet.chat

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.DecodeHintType
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory

/** Regex of an invite code as produced by the server: D-XXXX-XXXX or G-XXXX-XXXX. */
private val INVITE_RE = Regex("[DG]-[A-Z0-9]{4,6}-[A-Z0-9]{4,6}")

/**
 * Extract an invite code from arbitrary scanned text (a bare code or a join link).
 * Returns null when the text does not contain a code.
 */
fun inviteCodeFrom(text: String?): String? = INVITE_RE.find(text.orEmpty().uppercase())?.value

/**
 * Full-screen Material 3 QR scanner built on the embedded ZXing BarcodeView.
 * Camera + decoding run inside the view; everything on top (scrim, cut-out, hints,
 * torch, close) is Compose so it follows the dynamic Monet palette.
 */
@Composable
fun ScanScreen(onCode: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { granted = true; denied = false } else denied = true
    }
    LaunchedEffect(Unit) { if (!granted && !denied) permission.launch(Manifest.permission.CAMERA) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            Scanner(Modifier.fillMaxSize(), onCode, onClose)
        } else {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Text(
                    if (denied) "需要相机权限才能扫码\n也可以返回并手动输入邀请码" else "正在请求相机权限…",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(20.dp))
                if (denied) TextButton(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("重新授权") }
                TextButton(onClick = onClose) { Text("返回", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun Scanner(modifier: Modifier, onCode: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = remember { BarcodeView(context).apply { decoderFactory = decoderFactory() } }
    var delivered by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    val currentOnCode by rememberUpdatedState(onCode)

    DisposableEffect(view) {
        var lastMismatch = 0L
        val cb = object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult) {
                Log.d("MonetScan", "decoded: ${result.text} (${result.barcodeFormat})")
                val code = inviteCodeFrom(result.text)
                if (code == null) {
                    if (System.currentTimeMillis() - lastMismatch > 2500) {
                        lastMismatch = System.currentTimeMillis()
                        view.post { Toast.makeText(context, "这不是 Monet Chat 邀请二维码", Toast.LENGTH_SHORT).show() }
                    }
                    return
                }
                if (!delivered) { delivered = true; view.pause(); currentOnCode(code) }
            }
            override fun possibleResultPoints(resultPoints: List<ResultPoint>) {}
        }
        view.decodeContinuous(cb)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (!delivered) runCatching { view.resume() }
                Lifecycle.Event.ON_PAUSE -> view.pause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !delivered) runCatching { view.resume() }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { view.pause() }
            runCatching { view.stopDecoding() }
        }
    }

    Box(modifier) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        ScannerChrome(
            torch = torch,
            onTorch = { torch = !torch; runCatching { view.setTorch(torch) } },
            onClose = onClose
        )
    }
}

private fun decoderFactory() = DefaultDecoderFactory(
    listOf(BarcodeFormat.QR_CODE),
    mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)),
    null,
    0
)

@Composable
private fun ScannerChrome(torch: Boolean, onTorch: () -> Unit, onClose: () -> Unit) {
    val frame = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxSize()) {
        // Scrim with a rounded cut-out + primary-coloured frame.
        Canvas(Modifier.fillMaxSize()) {
            val side = minOf(size.width, size.height) * 0.68f
            val r = 28.dp.toPx()
            val left = (size.width - side) / 2f
            val top = (size.height - side) / 2f - size.height * 0.06f
            val inner = Path().apply { addRoundRect(RoundRect(Rect(Offset(left, top), Size(side, side)), CornerRadius(r))) }
            val outer = Path().apply { addRect(Rect(Offset.Zero, size)) }
            val path = Path.combine(PathOperation.Difference, outer, inner)
            drawPath(path, Color.Black.copy(alpha = 0.62f))
            drawRoundRect(frame, Offset(left, top), Size(side, side), CornerRadius(r), style = Stroke(3.dp.toPx()))
        }
        // Top bar
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = Color.White) }
            Column {
                Text("扫码加入对话", style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text("扫描邀请二维码", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = .72f))
            }
        }
        // Bottom controls
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(color = Color.Black.copy(alpha = .55f), shape = RoundedCornerShape(50)) {
                Text(
                    "将二维码放入框内，识别后自动加入",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.width(240.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FilledCircle(onClick = onTorch) {
                        Icon(
                            if (torch) Icons.Rounded.FlashlightOff else Icons.Rounded.FlashlightOn,
                            if (torch) "关闭手电筒" else "打开手电筒",
                            tint = Color.White
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("手电筒", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = .85f))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FilledCircle(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "手动输入", tint = Color.White) }
                    Spacer(Modifier.height(6.dp))
                    Text("手动输入", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = .85f))
                }
            }
        }
    }
}

@Composable
private fun FilledCircle(onClick: () -> Unit, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Black.copy(alpha = .55f),
        modifier = Modifier.size(56.dp)
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}
