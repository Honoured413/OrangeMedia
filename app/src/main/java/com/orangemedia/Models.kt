package com.orangemedia

import android.content.IntentSender
import android.net.Uri
import org.json.JSONObject

/** UI-level item used by the shared browser for both library and vault. */
data class UiItem(
    val key: String,
    val name: String,
    val size: Long,
    val durationMs: Long,
    val addedMs: Long,
    val isVideo: Boolean,
    val folder: String = "",
) {
    val ext: String get() = name.substringAfterLast('.', "").uppercase().ifEmpty { "FILE" }
}

data class LibItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val durationMs: Long,
    val addedMs: Long,
    val modifiedMs: Long,
    val isVideo: Boolean,
    val mime: String,
    val path: String,
    val width: Int,
    val height: Int,
)

data class VaultEntry(
    val id: String,
    val name: String,
    val mime: String,
    val isVideo: Boolean,
    val size: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val videoCodec: String,
    val audioCodec: String,
    val addedMs: Long,
    val folder: String,
    val wrappedKey: String,
    val noncePrefix: String,
    val hasThumb: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("mime", mime).put("isVideo", isVideo)
        .put("size", size).put("dur", durationMs).put("w", width).put("h", height)
        .put("vc", videoCodec).put("ac", audioCodec).put("added", addedMs)
        .put("folder", folder).put("wk", wrappedKey).put("np", noncePrefix).put("thumb", hasThumb)

    companion object {
        fun fromJson(o: JSONObject) = VaultEntry(
            id = o.getString("id"), name = o.getString("name"), mime = o.optString("mime"),
            isVideo = o.getBoolean("isVideo"), size = o.getLong("size"), durationMs = o.optLong("dur"),
            width = o.optInt("w"), height = o.optInt("h"), videoCodec = o.optString("vc"),
            audioCodec = o.optString("ac"), addedMs = o.optLong("added"), folder = o.optString("folder"),
            wrappedKey = o.getString("wk"), noncePrefix = o.getString("np"), hasThumb = o.optBoolean("thumb"),
        )
    }
}

sealed interface Outcome {
    data class Done(val message: String) : Outcome
    data class Error(val message: String) : Outcome
    /** Android needs the user to confirm via a system dialog; run [next] after RESULT_OK. */
    data class NeedsUser(val sender: IntentSender, val next: () -> Outcome) : Outcome
}

sealed interface PlaySource {
    val title: String
    data class Device(val uri: Uri, override val title: String, val isVideo: Boolean) : PlaySource
    data class Vault(val id: String, override val title: String, val isVideo: Boolean) : PlaySource
}

data class BatchReport(val ok: Int, val failed: List<String>)
