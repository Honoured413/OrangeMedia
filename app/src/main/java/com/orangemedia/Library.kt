package com.orangemedia

import android.app.Application
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

object MediaInfo {
    /** Returns (videoCodecMime, audioCodecMime). */
    fun codecs(ctx: Context, uri: Uri): Pair<String, String> {
        val ex = MediaExtractor()
        var v = ""
        var a = ""
        try {
            ex.setDataSource(ctx, uri, null)
            for (i in 0 until ex.trackCount) {
                val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/") && v.isEmpty()) v = m
                if (m.startsWith("audio/") && a.isEmpty()) a = m
            }
        } catch (_: Exception) {
        } finally {
            ex.release()
        }
        return v to a
    }
}

object ThumbUtil {
    fun fromRetriever(r: MediaMetadataRetriever, video: Boolean): Bitmap? =
        if (video) (r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: r.getFrameAtTime(0))
        else r.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    fun scaled(b: Bitmap, max: Int = 320): Bitmap {
        val s = max.toFloat() / maxOf(b.width, b.height)
        if (s >= 1f) return b
        return Bitmap.createScaledBitmap(
            b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true
        )
    }

    fun jpeg(b: Bitmap?): ByteArray? {
        if (b == null) return null
        val bo = ByteArrayOutputStream()
        scaled(b).compress(Bitmap.CompressFormat.JPEG, 80, bo)
        return bo.toByteArray()
    }

    fun library(ctx: Context, item: LibItem): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(item.uri, Size(320, 320), null)
        } else {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, item.uri)
                fromRetriever(r, item.isVideo)?.let { scaled(it) }
            } finally {
                r.release()
            }
        }
    } catch (e: Exception) {
        null
    }
}

object LibraryRepo {
    @Suppress("DEPRECATION")
    fun load(ctx: Context, video: Boolean): List<LibItem> {
        val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val pathCol = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val durCol = if (video) MediaStore.Video.Media.DURATION else MediaStore.Audio.Media.DURATION
        val proj = mutableListOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE, pathCol, durCol,
        )
        if (video) { proj += MediaStore.MediaColumns.WIDTH; proj += MediaStore.MediaColumns.HEIGHT }
        val out = ArrayList<LibItem>()
        ctx.contentResolver.query(base, proj.toTypedArray(), null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iAdd = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val iMod = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val iPath = c.getColumnIndexOrThrow(pathCol)
            val iDur = c.getColumnIndexOrThrow(durCol)
            val iW = if (video) c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH) else -1
            val iH = if (video) c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT) else -1
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                out += LibItem(
                    id = id, uri = ContentUris.withAppendedId(base, id),
                    name = c.getString(iName) ?: "unknown", size = c.getLong(iSize),
                    durationMs = c.getLong(iDur), addedMs = c.getLong(iAdd) * 1000,
                    modifiedMs = c.getLong(iMod) * 1000, isVideo = video,
                    mime = c.getString(iMime) ?: "", path = c.getString(iPath) ?: "",
                    width = if (iW >= 0) c.getInt(iW) else 0, height = if (iH >= 0) c.getInt(iH) else 0,
                )
            }
        }
        return out
    }

    // ---------- Rename (scoped-storage aware) ----------
    fun rename(ctx: Context, item: LibItem, newBase: String): Outcome {
        val clean = sanitizeBaseName(newBase) ?: return Outcome.Error("Invalid file name")
        val ext = item.name.substringAfterLast('.', "")
        val newName = if (ext.isEmpty()) clean else "$clean.$ext"
        if (newName == item.name) return Outcome.Error("Name is unchanged")
        return doRename(ctx, item.uri, newName, false)
    }

    private fun doRename(ctx: Context, uri: Uri, newName: String, granted: Boolean): Outcome {
        return try {
            val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
            val n = ctx.contentResolver.update(uri, cv, null, null)
            if (n > 0) Outcome.Done("Renamed to $newName") else Outcome.Error("Rename failed")
        } catch (e: SecurityException) {
            if (granted) {
                Outcome.Error("Permission denied")
            } else if (Build.VERSION.SDK_INT >= 30) {
                Outcome.NeedsUser(MediaStore.createWriteRequest(ctx.contentResolver, listOf(uri)).intentSender) {
                    doRename(ctx, uri, newName, true)
                }
            } else if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                Outcome.NeedsUser(e.userAction.actionIntent.intentSender) { doRename(ctx, uri, newName, true) }
            } else {
                Outcome.Error("Permission denied")
            }
        } catch (e: Exception) {
            Outcome.Error(e.message ?: "Rename failed")
        }
    }

    // ---------- Delete (MediaStore delete request / recoverable security flow) ----------
    fun delete(ctx: Context, items: List<LibItem>): Outcome {
        if (items.isEmpty()) return Outcome.Error("Nothing selected")
        val uris = items.map { it.uri }
        return if (Build.VERSION.SDK_INT >= 30) {
            val sender = MediaStore.createDeleteRequest(ctx.contentResolver, uris).intentSender
            Outcome.NeedsUser(sender) { Outcome.Done("Deleted ${uris.size} file(s)") }
        } else {
            deleteLegacy(ctx, uris, 0, 0, false)
        }
    }

    private fun deleteLegacy(ctx: Context, uris: List<Uri>, deletedSoFar: Int, failedSoFar: Int, firstGranted: Boolean): Outcome {
        var deleted = deletedSoFar
        var failed = failedSoFar
        for ((idx, u) in uris.withIndex()) {
            try {
                if (ctx.contentResolver.delete(u, null, null) > 0) deleted++ else failed++
            } catch (e: SecurityException) {
                val rse = if (Build.VERSION.SDK_INT >= 29) e as? RecoverableSecurityException else null
                if (rse != null && !(idx == 0 && firstGranted)) {
                    val rest = uris.drop(idx)
                    val d = deleted
                    val f = failed
                    return Outcome.NeedsUser(rse.userAction.actionIntent.intentSender) {
                        deleteLegacy(ctx, rest, d, f, true)
                    }
                }
                failed++
            } catch (e: Exception) {
                failed++
            }
        }
        return Outcome.Done(if (failed == 0) "Deleted $deleted file(s)" else "Deleted $deleted, failed $failed")
    }
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val _videos = MutableStateFlow<List<LibItem>>(emptyList())
    private val _music = MutableStateFlow<List<LibItem>>(emptyList())
    private val _loading = MutableStateFlow(false)
    val videos: StateFlow<List<LibItem>> = _videos.asStateFlow()
    val music: StateFlow<List<LibItem>> = _music.asStateFlow()
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            _loading.value = true
            val ctx = getApplication<Application>()
            val v = withContext(Dispatchers.IO) { runCatching { LibraryRepo.load(ctx, true) }.getOrDefault(emptyList()) }
            val m = withContext(Dispatchers.IO) { runCatching { LibraryRepo.load(ctx, false) }.getOrDefault(emptyList()) }
            _videos.value = v
            _music.value = m
            _loading.value = false
        }
    }
}
