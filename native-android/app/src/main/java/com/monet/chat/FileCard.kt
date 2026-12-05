package com.monet.chat

import org.json.JSONObject
import java.io.File

/**
 * File/voice message metadata stored in Message.text as compact JSON:
 * {"n":name,"s":size,"m":mime,"k":kind,"p":localPath,"e":error}
 * Older rows written as "<path>|<name>" are still understood.
 */
data class FileCard(
    val name: String,
    val size: Long = 0,
    val mime: String = "application/octet-stream",
    val kind: String = "file",
    val path: String? = null,
    val error: String? = null,
    val duration: Int = 0
) {
    fun encode(): String = JSONObject().apply {
        put("n", name)
        put("s", size)
        put("m", mime)
        put("k", kind)
        if (path != null) put("p", path)
        if (error != null) put("e", error)
        if (duration > 0) put("d", duration)
    }.toString()

    fun encode(path: String): String = copy(path = path, error = null).encode()
}

fun formatDuration(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    val m = s / 60
    val r = s % 60
    return if (m > 0) "$m:${r.toString().padStart(2, '0')}" else "$r″"
}

fun Message.fileCard(): FileCard? {
    if (type != "file" && type != "voice" && type != "image") return null
    val t = text.trim()
    if (t.isEmpty()) return null
    if (t.startsWith("{")) {
        runCatching {
            val o = JSONObject(t)
            return FileCard(
                name = o.optString("n", "file"),
                size = o.optLong("s"),
                mime = o.optString("m", "application/octet-stream"),
                kind = o.optString("k", "file"),
                path = o.optString("p", "").ifEmpty { null },
                error = o.optString("e", "").ifEmpty { null },
                duration = o.optInt("d")
            )
        }
    }
    val path = t.substringBefore('|')
    val name = t.substringAfter('|', File(path).name)
    return FileCard(name = name.ifBlank { "file" }, path = path.ifBlank { null })
}

fun formatBytes(size: Long): String = when {
    size < 1024 -> "$size B"
    size < 1024 * 1024 -> "%.1f KB".format(size / 1024.0)
    size < 1024L * 1024 * 1024 -> "%.1f MB".format(size / 1024.0 / 1024)
    else -> "%.2f GB".format(size / 1024.0 / 1024 / 1024)
}

/** Local-only call history record: {"kind","duration","status","direction"} in Message.text. */
data class CallCard(
    val kind: String = "audio",
    val duration: Int = 0,
    val status: String = "completed",
    val direction: String = "out"
) {
    val label: String
        get() = when (status) {
            "missed" -> "未接听"
            "declined" -> "已拒绝"
            "failed" -> "连接失败"
            "no-answer" -> "无应答"
            "busy" -> "占线"
            else -> if (duration > 0) formatDuration(duration) else "已结束"
        }
    fun encode(): String = JSONObject().apply {
        put("kind", kind); put("duration", duration); put("status", status); put("direction", direction)
    }.toString()
}

fun Message.callCard(): CallCard? {
    if (type != "call") return null
    if (text.isBlank()) return CallCard()
    return runCatching {
        val o = JSONObject(text)
        CallCard(o.optString("kind", "audio"), o.optInt("duration"), o.optString("status", "completed"), o.optString("direction", "out"))
    }.getOrNull()
}

fun fileExt(name: String): String = name.substringAfterLast('.', "").uppercase().take(6)
