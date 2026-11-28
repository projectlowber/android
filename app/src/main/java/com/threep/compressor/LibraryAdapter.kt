package com.threep.compressor

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class LibraryAdapter(
    private val onPlayClick: (MediaFingerprint) -> Unit
) : RecyclerView.Adapter<LibraryAdapter.VH>() {

    private val items = mutableListOf<MediaFingerprint>()

    fun submitList(newItems: List<MediaFingerprint>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_library_row, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvName.text = item.displayName
        val pct = if (item.origSize > 0) (1.0 - item.compSize.toDouble() / item.origSize.toDouble()) * 100.0 else 0.0
        holder.tvMeta.text = "${item.mediaType} • ${Native3P.formatBytes(item.compSize)} (${"%.0f".format(maxOf(0.0, pct))}% saved)"
        holder.tvPath.text = item.path
        val iconRes = when (item.mediaType) {
            "VIDEO" -> R.drawable.ic_video
            "AUDIO" -> R.drawable.ic_audio
            else -> R.drawable.ic_photo
        }
        holder.ivIcon.setImageResource(iconRes)
        holder.itemView.setOnClickListener { onPlayClick(item) }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val ivIcon: ImageView = v.findViewById(R.id.ivLibIcon)
        val tvName: TextView = v.findViewById(R.id.tvLibName)
        val tvMeta: TextView = v.findViewById(R.id.tvLibMeta)
        val tvPath: TextView = v.findViewById(R.id.tvLibPath)
    }
}
