package com.threep.compressor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

data class BrowserItem(
    val file: File,
    val isDirectory: Boolean,
    val isCompressed3P: Boolean,
    val origExt: String,
    val origSize: Long,
    val compSize: Long
)

class FileBrowserAdapter(
    private val onFolderClick: (File) -> Unit,
    private val onSelectionChanged: () -> Unit,
    private val onCompressedMediaTap: (File) -> Unit
) : RecyclerView.Adapter<FileBrowserAdapter.VH>() {

    private val items = mutableListOf<BrowserItem>()
    val selectedPaths = linkedSetOf<String>()
    private val thumbExecutor = Executors.newFixedThreadPool(2)
    private val thumbCache = mutableMapOf<String, Bitmap>()

    fun submitList(newItems: List<BrowserItem>) {
        items.clear()
        items.addAll(newItems)
        selectedPaths.clear()
        notifyDataSetChanged()
        onSelectionChanged()
    }

    fun getSelectedItems(): List<BrowserItem> =
        items.filter { !it.isDirectory && selectedPaths.contains(it.file.absolutePath) }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_file_row, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val ctx = holder.itemView.context

        holder.tvBadgeP.visibility = if (item.isCompressed3P) View.VISIBLE else View.GONE
        holder.ivThumb.setImageBitmap(null)

        if (item.isDirectory) {
            holder.tvName.text = item.file.name
            holder.tvSub.text = "Folder"
            holder.tvSub.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            holder.cbSelect.visibility = View.GONE
            holder.ivThumb.setImageResource(R.drawable.ic_folder)
            holder.itemView.setOnClickListener { onFolderClick(item.file) }
            return
        }

        holder.cbSelect.visibility = View.VISIBLE
        val displayName = if (item.isCompressed3P) item.file.name.removeSuffix(".3p") else item.file.name
        holder.tvName.text = displayName

        if (item.isCompressed3P) {
            val savedText = if (item.origSize > item.compSize) {
                "Compressed • ${Native3P.formatBytes(item.compSize)} (Original: ${Native3P.formatBytes(item.origSize)})"
            } else {
                "Compressed • ${Native3P.formatBytes(item.compSize)}"
            }
            holder.tvSub.text = savedText
            holder.tvSub.setTextColor(ContextCompat.getColor(ctx, R.color.text_green))
        } else {
            holder.tvSub.text = Native3P.formatBytes(item.file.length())
            holder.tvSub.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        }

        // Default icon by original extension
        val ext = item.origExt.lowercase()
        val fallbackIcon = when {
            ext in listOf(".jpg", ".jpeg", ".png", ".bmp", ".webp") -> R.drawable.ic_photo
            ext in listOf(".mp4", ".mkv", ".avi", ".mov", ".webm") -> R.drawable.ic_video
            ext in listOf(".wav", ".mp3", ".m4a", ".aac", ".ogg", ".flac") -> R.drawable.ic_audio
            else -> R.drawable.ic_doc
        }
        holder.ivThumb.setImageResource(fallbackIcon)
        holder.ivThumb.tag = item.file.absolutePath

        // Load real thumbnail asynchronously (including zero-extraction thumbnail for .3p photos!)
        val cached = thumbCache[item.file.absolutePath]
        if (cached != null) {
            holder.ivThumb.setImageBitmap(cached)
        } else if (ext in listOf(".jpg", ".jpeg", ".png", ".bmp", ".webp", ".mp4", ".mkv")) {
            val pathKey = item.file.absolutePath
            thumbExecutor.execute {
                val bmp = loadThumbnail(item)
                if (bmp != null) {
                    thumbCache[pathKey] = bmp
                    holder.ivThumb.post {
                        if (holder.ivThumb.tag == pathKey) {
                            holder.ivThumb.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }

        holder.cbSelect.setOnCheckedChangeListener(null)
        holder.cbSelect.isChecked = selectedPaths.contains(item.file.absolutePath)
        holder.cbSelect.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) selectedPaths.add(item.file.absolutePath)
            else selectedPaths.remove(item.file.absolutePath)
            onSelectionChanged()
        }

        holder.itemView.setOnClickListener {
            if (item.isCompressed3P && LibraryStore.classifyMediaType(item.origExt) != null && selectedPaths.isEmpty()) {
                onCompressedMediaTap(item.file)
            } else {
                holder.cbSelect.isChecked = !holder.cbSelect.isChecked
            }
        }
    }

    private fun loadThumbnail(item: BrowserItem): Bitmap? {
        return try {
            val ext = item.origExt.lowercase()
            if (!item.isCompressed3P) {
                if (ext in listOf(".jpg", ".jpeg", ".png", ".bmp", ".webp")) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                    BitmapFactory.decodeFile(item.file.absolutePath, opts)
                } else {
                    @Suppress("DEPRECATION")
                    ThumbnailUtils.createVideoThumbnail(
                        item.file.absolutePath,
                        MediaStore.Images.Thumbnails.MINI_KIND
                    )
                }
            } else if (ext in listOf(".jpg", ".jpeg", ".png", ".bmp", ".webp") && item.origSize <= 12 * 1024 * 1024L) {
                // Zero-extraction RAM decode for .3p image thumbnail
                val h = Native3P.openStream(item.file.absolutePath)
                if (h == 0L) return null
                try {
                    val baos = ByteArrayOutputStream(item.origSize.toInt())
                    val buf = ByteArray(65536)
                    var pos = 0L
                    while (pos < item.origSize) {
                        val got = Native3P.readStream(h, pos, buf, 0, minOf(buf.size.toLong(), item.origSize - pos).toInt())
                        if (got <= 0) break
                        baos.write(buf, 0, got)
                        pos += got
                    }
                    val raw = baos.toByteArray()
                    val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                    BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                } finally {
                    Native3P.closeStream(h)
                }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val ivThumb: ImageView = v.findViewById(R.id.ivThumb)
        val tvBadgeP: TextView = v.findViewById(R.id.tvBadgeP)
        val tvName: TextView = v.findViewById(R.id.tvName)
        val tvSub: TextView = v.findViewById(R.id.tvSub)
        val cbSelect: CheckBox = v.findViewById(R.id.cbSelect)
    }
}
