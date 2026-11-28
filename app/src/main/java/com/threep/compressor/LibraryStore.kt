package com.threep.compressor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class MediaFingerprint(
    val path: String,
    val displayName: String,
    val origExt: String,
    val origSize: Long,
    val compSize: Long,
    val mediaType: String // "VIDEO", "AUDIO", "PHOTO"
)

class LibraryStore(private val context: Context) {

    private val prefs = context.getSharedPreferences("3p_prefs", Context.MODE_PRIVATE)
    private val indexFile = File(context.filesDir, "3p_library_index.json")

    fun getTotalBytesSaved(): Long = prefs.getLong("total_bytes_saved", 0L)

    fun addBytesSaved(delta: Long): Long {
        val safeDelta = if (delta > 0L) delta else 0L
        val updated = getTotalBytesSaved() + safeDelta
        prefs.edit().putLong("total_bytes_saved", updated).apply()
        return updated
    }

    fun getTotalCompressedCount(): Int = prefs.getInt("total_comp_count", 0)

    fun incrementCompressedCount() {
        prefs.edit().putInt("total_comp_count", getTotalCompressedCount() + 1).apply()
    }

    fun loadFingerprints(): MutableList<MediaFingerprint> {
        val list = mutableListOf<MediaFingerprint>()
        if (!indexFile.exists()) return list
        try {
            val arr = JSONArray(indexFile.readText())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val p = obj.getString("path")
                if (File(p).exists()) {
                    list.add(
                        MediaFingerprint(
                            path = p,
                            displayName = obj.getString("displayName"),
                            origExt = obj.getString("origExt"),
                            origSize = obj.getLong("origSize"),
                            compSize = obj.getLong("compSize"),
                            mediaType = obj.getString("mediaType")
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun saveFingerprints(items: List<MediaFingerprint>) {
        val arr = JSONArray()
        for (it in items) {
            val obj = JSONObject()
            obj.put("path", it.path)
            obj.put("displayName", it.displayName)
            obj.put("origExt", it.origExt)
            obj.put("origSize", it.origSize)
            obj.put("compSize", it.compSize)
            obj.put("mediaType", it.mediaType)
            arr.put(obj)
        }
        indexFile.writeText(arr.toString())
    }

    fun registerFile(archiveFile: File) {
        val meta = Native3P.getMetadata(archiveFile.absolutePath) ?: return
        val mType = classifyMediaType(meta.origExt) ?: return
        val items = loadFingerprints()
        items.removeAll { it.path == archiveFile.absolutePath }
        val cleanName = archiveFile.name.removeSuffix(".3p")
        items.add(
            0,
            MediaFingerprint(
                path = archiveFile.absolutePath,
                displayName = cleanName,
                origExt = meta.origExt,
                origSize = meta.origSize,
                compSize = archiveFile.length(),
                mediaType = mType
            )
        )
        saveFingerprints(items)
    }

    fun removePath(path: String) {
        val items = loadFingerprints()
        if (items.removeAll { it.path == path }) {
            saveFingerprints(items)
        }
    }

    fun scanFolderFor3P(root: File): Int {
        if (!root.exists() || !root.isDirectory) return 0
        val existing = loadFingerprints().associateBy { it.path }.toMutableMap()
        var found = 0
        root.walkTopDown().maxDepth(4).forEach { f ->
            if (f.isFile && f.name.lowercase().endsWith(".3p")) {
                val meta = Native3P.getMetadata(f.absolutePath)
                if (meta != null) {
                    val mType = classifyMediaType(meta.origExt)
                    if (mType != null) {
                        existing[f.absolutePath] = MediaFingerprint(
                            path = f.absolutePath,
                            displayName = f.name.removeSuffix(".3p"),
                            origExt = meta.origExt,
                            origSize = meta.origSize,
                            compSize = f.length(),
                            mediaType = mType
                        )
                        found++
                    }
                }
            }
        }
        saveFingerprints(existing.values.toList())
        return found
    }

    companion object {
        fun classifyMediaType(ext: String): String? = when (ext.lowercase()) {
            ".mp4", ".mkv", ".avi", ".mov", ".webm", ".3gp" -> "VIDEO"
            ".wav", ".mp3", ".m4a", ".aac", ".ogg", ".flac" -> "AUDIO"
            ".jpg", ".jpeg", ".png", ".bmp", ".webp" -> "PHOTO"
            else -> null
        }
    }
}
