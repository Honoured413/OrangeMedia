package com.orangemedia

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Encrypted vault in app-private storage (filesDir/vault).
 *  - each file: random 256-bit key, 64 KB chunks, AES-256-GCM per chunk (authenticated, seekable)
 *  - file keys + metadata index are wrapped with an Android Keystore AES-GCM key
 *  - files are stored as opaque <id>.bin so MediaStore / gallery apps never see them
 */
class VaultStore(private val ctx: Context) {
    private val dir = File(ctx.filesDir, "vault").apply { mkdirs() }
    private val indexFile = File(dir, "index.enc")

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    private val _folders = MutableStateFlow<List<String>>(emptyList())
    private val _unlocked = MutableStateFlow(false)
    val entries: StateFlow<List<VaultEntry>> = _entries.asStateFlow()
    val folders: StateFlow<List<String>> = _folders.asStateFlow()
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    private val keyCache = ConcurrentHashMap<String, ByteArray>()
    private val thumbCache = LruCache<String, Bitmap>(64)

    init { try { File(dir, ".nomedia").createNewFile() } catch (_: IOException) {} }

    // ---------- lock / unlock ----------
    @Synchronized
    fun unlock() {
        if (indexFile.exists()) {
            val json = JSONObject(String(VaultCrypto.openSmall(indexFile.readBytes()), Charsets.UTF_8))
            val ea = json.optJSONArray("entries") ?: JSONArray()
            val fa = json.optJSONArray("folders") ?: JSONArray()
            _entries.value = (0 until ea.length()).map { VaultEntry.fromJson(ea.getJSONObject(it)) }
            _folders.value = (0 until fa.length()).map { fa.getString(it) }
        } else {
            _entries.value = emptyList()
            _folders.value = emptyList()
        }
        _unlocked.value = true
    }

    @Synchronized
    fun lock() {
        _unlocked.value = false
        _entries.value = emptyList()
        _folders.value = emptyList()
        keyCache.values.forEach { it.fill(0) }
        keyCache.clear()
        thumbCache.evictAll()
    }

    fun entry(id: String): VaultEntry? = if (_unlocked.value) _entries.value.firstOrNull { it.id == id } else null
    fun dataFile(id: String) = File(dir, "$id.bin")
    fun encryptedSizeOnDisk(id: String): Long = dataFile(id).length()

    fun fileKey(e: VaultEntry): ByteArray {
        check(_unlocked.value) { "Vault is locked" }
        return keyCache.getOrPut(e.id) { VaultCrypto.openSmall(Base64.decode(e.wrappedKey, Base64.NO_WRAP)) }
    }

    private fun persist(entries: List<VaultEntry>, folders: List<String>) {
        val o = JSONObject().put("v", 1)
            .put("folders", JSONArray(folders))
            .put("entries", JSONArray().also { a -> entries.forEach { a.put(it.toJson()) } })
        val blob = VaultCrypto.sealSmall(o.toString().toByteArray(Charsets.UTF_8))
        val tmp = File(dir, "index.tmp")
        tmp.writeBytes(blob)
        Files.move(tmp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    // ---------- thumbnails (decrypted in memory only) ----------
    fun thumbnail(e: VaultEntry): Bitmap? {
        if (!e.hasThumb || !_unlocked.value) return null
        thumbCache.get(e.id)?.let { return it }
        val f = File(dir, "${e.id}.thumb")
        if (!f.exists()) return null
        val b = try {
            val raw = VaultCrypto.openSmall(f.readBytes())
            BitmapFactory.decodeByteArray(raw, 0, raw.size)
        } catch (_: Exception) { null }
        if (b != null) thumbCache.put(e.id, b)
        return b
    }

    // ---------- import ----------
    suspend fun importUri(uri: Uri, folder: String): VaultEntry = withContext(Dispatchers.IO) {
        check(_unlocked.value) { "Vault is locked" }
        val cr = ctx.contentResolver
        var name = "media"
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        val mime = cr.getType(uri) ?: ""
        if (!name.contains('.')) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { name = "$name.$it" }
        }

        var duration = 0L; var w = 0; var h = 0; var isVideo = false
        var thumbBytes0: ByteArray? = null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, uri)
            val hasVideo = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val hasAudio = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (!hasVideo && !hasAudio) throw IOException("Not a playable audio/video file")
            isVideo = hasVideo
            duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (isVideo) {
                w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            }
            thumbBytes0 = try { ThumbUtil.jpeg(ThumbUtil.fromRetriever(mmr, isVideo)) } catch (_: Exception) { null }
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            throw IOException("Cannot read media: ${e.message}")
        } finally {
            mmr.release()
        }
        val thumbBytes: ByteArray? = thumbBytes0
        val isVideoFinal = isVideo
        val (vc, ac) = MediaInfo.codecs(ctx, uri)

        val id = UUID.randomUUID().toString().replace("-", "")
        val key = VaultCrypto.randomBytes(32)
        val prefix = VaultCrypto.randomBytes(4)
        val tmp = File(dir, "$id.tmp")
        val dst = dataFile(id)
        val thumbFile = File(dir, "$id.thumb")
        try {
            var total = 0L
            val ins = cr.openInputStream(uri) ?: throw IOException("Cannot open source file")
            ins.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(VaultCrypto.CHUNK)
                    var idx = 0L
                    while (true) {
                        val n = readFully(input, buf)
                        if (n <= 0) break
                        out.write(VaultCrypto.encryptChunk(key, VaultCrypto.nonce(prefix, idx), buf, n))
                        idx++
                        total += n
                        if (n < buf.size) break
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            if (total == 0L) throw IOException("File is empty")
            if (!tmp.renameTo(dst)) throw IOException("Could not finalize encrypted file")
            if (thumbBytes != null) thumbFile.writeBytes(VaultCrypto.sealSmall(thumbBytes))
            val entry = VaultEntry(
                id = id, name = name, mime = mime, isVideo = isVideoFinal, size = total, durationMs = duration,
                width = w, height = h, videoCodec = vc, audioCodec = ac, addedMs = System.currentTimeMillis(),
                folder = folder, wrappedKey = Base64.encodeToString(VaultCrypto.sealSmall(key), Base64.NO_WRAP),
                noncePrefix = Base64.encodeToString(prefix, Base64.NO_WRAP), hasThumb = thumbBytes != null,
            )
            commitAdd(entry)
            entry
        } catch (e: Exception) {
            tmp.delete(); dst.delete(); thumbFile.delete()
            throw e
        } finally {
            key.fill(0)
        }
    }

    @Synchronized
    private fun commitAdd(e: VaultEntry) {
        check(_unlocked.value) { "Vault was locked during import" }
        val list = _entries.value + e
        persist(list, _folders.value)
        _entries.value = list
    }

    // ---------- export (explicit, user-confirmed, SAF folder) ----------
    private fun decryptTo(e: VaultEntry, out: OutputStream) {
        val key = fileKey(e)
        val prefix = Base64.decode(e.noncePrefix, Base64.NO_WRAP)
        RandomAccessFile(dataFile(e.id), "r").use { raf ->
            var idx = 0L
            var remaining = e.size
            while (remaining > 0) {
                val plain = minOf(VaultCrypto.CHUNK.toLong(), remaining).toInt()
                val enc = ByteArray(plain + VaultCrypto.TAG)
                raf.seek(idx * (VaultCrypto.CHUNK + VaultCrypto.TAG))
                raf.readFully(enc)
                out.write(VaultCrypto.decryptChunk(key, VaultCrypto.nonce(prefix, idx), enc))
                idx++
                remaining -= plain
            }
        }
    }

    suspend fun exportTo(tree: Uri, ids: List<String>, onProgress: (Int) -> Unit): BatchReport = withContext(Dispatchers.IO) {
        val cr = ctx.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var ok = 0
        val failed = mutableListOf<String>()
        val list = _entries.value.filter { it.id in ids }
        list.forEachIndexed { i, e ->
            onProgress(i)
            var doc: Uri? = null
            try {
                doc = DocumentsContract.createDocument(cr, parent, e.mime.ifEmpty { "application/octet-stream" }, e.name)
                    ?: throw IOException("Cannot create file")
                (cr.openOutputStream(doc, "w") ?: throw IOException("Cannot open destination")).use { decryptTo(e, it) }
                ok++
            } catch (ex: Exception) {
                failed += "${e.name}: ${ex.message}"
                doc?.let { d -> try { DocumentsContract.deleteDocument(cr, d) } catch (_: Exception) {} }
            }
        }
        BatchReport(ok, failed)
    }

    // ---------- delete / rename / folders ----------
    @Synchronized
    fun delete(ids: Set<String>): BatchReport {
        check(_unlocked.value) { "Vault is locked" }
        val failed = mutableListOf<String>()
        val removed = mutableSetOf<String>()
        for (e in _entries.value.filter { it.id in ids }) {
            val d = dataFile(e.id)
            val dataOk = !d.exists() || d.delete()
            val t = File(dir, "${e.id}.thumb")
            if (t.exists()) t.delete()
            if (dataOk) removed += e.id else failed += e.name
            keyCache.remove(e.id)?.fill(0)
        }
        val newList = _entries.value.filterNot { it.id in removed }
        try { persist(newList, _folders.value) } catch (ex: Exception) { failed += "Index update failed: ${ex.message}" }
        _entries.value = newList
        return BatchReport(removed.size, failed)
    }

    @Synchronized
    fun rename(id: String, newBase: String) {
        check(_unlocked.value) { "Vault is locked" }
        val clean = sanitizeBaseName(newBase) ?: throw IllegalArgumentException("Invalid file name")
        val e = _entries.value.firstOrNull { it.id == id } ?: throw IllegalArgumentException("File not found")
        val ext = e.name.substringAfterLast('.', "")
        val newName = if (ext.isEmpty()) clean else "$clean.$ext"
        val list = _entries.value.map { if (it.id == id) it.copy(name = newName) else it }
        persist(list, _folders.value)
        _entries.value = list
    }

    @Synchronized
    fun createFolder(name: String) {
        check(_unlocked.value) { "Vault is locked" }
        val clean = sanitizeBaseName(name) ?: throw IllegalArgumentException("Invalid folder name")
        if (_folders.value.any { it.equals(clean, true) }) throw IllegalArgumentException("Folder already exists")
        val f = _folders.value + clean
        persist(_entries.value, f)
        _folders.value = f
    }

    @Synchronized
    fun move(ids: Set<String>, folder: String) {
        check(_unlocked.value) { "Vault is locked" }
        val list = _entries.value.map { if (it.id in ids) it.copy(folder = folder) else it }
        persist(list, _folders.value)
        _entries.value = list
    }
}
