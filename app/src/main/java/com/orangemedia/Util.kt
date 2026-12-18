package com.orangemedia

import java.io.InputStream
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Exact byte math, formatted as B / KB / MB / GB (1024 based). */
fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.2f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "--:--"
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
    else String.format(Locale.US, "%d:%02d", m, sec)
}

fun formatDate(ms: Long): String =
    if (ms <= 0) "Unknown"
    else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

/** Returns a safe file/folder base name or null if invalid. */
fun sanitizeBaseName(s: String): String? {
    val t = s.trim().trimEnd('.')
    if (t.isEmpty() || t.length > 200 || t == "." || t == "..") return null
    if (t.any { it in "/\\:*?\"<>|" || it.isISOControl() }) return null
    return t
}

fun readFully(ins: InputStream, buf: ByteArray): Int {
    var off = 0
    while (off < buf.size) {
        val r = ins.read(buf, off, buf.size - off)
        if (r < 0) break
        off += r
    }
    return off
}

fun prettyCodec(mime: String): String = when (mime.lowercase()) {
    "" -> "Not available"
    "video/avc" -> "H.264 / AVC"
    "video/hevc" -> "H.265 / HEVC"
    "video/x-vnd.on2.vp9" -> "VP9"
    "video/x-vnd.on2.vp8" -> "VP8"
    "video/av01" -> "AV1"
    "video/mp4v-es" -> "MPEG-4 Visual"
    "audio/mp4a-latm" -> "AAC"
    "audio/mpeg" -> "MP3"
    "audio/opus" -> "Opus"
    "audio/vorbis" -> "Vorbis"
    "audio/flac" -> "FLAC"
    "audio/ac3" -> "AC-3"
    "audio/eac3" -> "E-AC-3"
    "audio/raw" -> "PCM / WAV"
    else -> mime
}
