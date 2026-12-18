@file:OptIn(UnstableApi::class)

package com.orangemedia

import android.net.Uri
import android.util.Base64
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.RandomAccessFile
import java.security.GeneralSecurityException

/** Seekable, authenticated decrypting DataSource: plays straight from encrypted storage. */
class VaultDataSource(private val store: VaultStore) : BaseDataSource(false) {
    private var uri: Uri? = null
    private var entry: VaultEntry? = null
    private var raf: RandomAccessFile? = null
    private var key: ByteArray? = null
    private var prefix = ByteArray(4)
    private var pos = 0L
    private var remaining = 0L
    private var opened = false
    private var cacheIdx = -1L
    private var cache = ByteArray(0)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val id = dataSpec.uri.host ?: throw IOException("Bad vault uri")
        val e = store.entry(id) ?: throw IOException("Vault is locked or file is missing")
        entry = e
        key = try { store.fileKey(e) } catch (ex: Exception) { throw IOException("Cannot unwrap file key", ex) }
        prefix = Base64.decode(e.noncePrefix, Base64.NO_WRAP)
        if (dataSpec.position > e.size) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        raf = RandomAccessFile(store.dataFile(id), "r")
        pos = dataSpec.position
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) e.size - pos
        else minOf(dataSpec.length, e.size - pos)
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val e = entry ?: throw IOException("Not open")
        val idx = pos / VaultCrypto.CHUNK
        if (idx != cacheIdx) loadChunk(e, idx)
        val inChunk = (pos - idx * VaultCrypto.CHUNK).toInt()
        val n = minOf(length.toLong(), remaining, (cache.size - inChunk).toLong()).toInt()
        System.arraycopy(cache, inChunk, buffer, offset, n)
        pos += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    private fun loadChunk(e: VaultEntry, idx: Long) {
        val plainLen = minOf(VaultCrypto.CHUNK.toLong(), e.size - idx * VaultCrypto.CHUNK).toInt()
        val enc = ByteArray(plainLen + VaultCrypto.TAG)
        val r = raf ?: throw IOException("Not open")
        r.seek(idx * (VaultCrypto.CHUNK + VaultCrypto.TAG))
        r.readFully(enc)
        cache = try {
            VaultCrypto.decryptChunk(key ?: throw IOException("Locked"), VaultCrypto.nonce(prefix, idx), enc)
        } catch (ex: GeneralSecurityException) {
            throw IOException("Vault data failed authentication", ex)
        }
        cacheIdx = idx
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            raf?.close()
        } finally {
            raf = null
            key = null
            cache = ByteArray(0)
            cacheIdx = -1L
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
