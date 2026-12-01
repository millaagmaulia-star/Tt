package com.rsp.live.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.R

data class KaraokeTrackItem(
    val title: String,
    val artist: String,
    val videoId: String,
    val tag: String
)

class KaraokeCatalogAdapter(
    private val onTrackClick: (KaraokeTrackItem) -> Unit
) : RecyclerView.Adapter<KaraokeCatalogAdapter.TrackViewHolder>() {

    private val items = mutableListOf<KaraokeTrackItem>()
    private var activeVideoId: String = ""

    fun submitList(newItems: List<KaraokeTrackItem>, selectedId: String) {
        items.clear()
        items.addAll(newItems)
        activeVideoId = selectedId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TrackViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_karaoke_track, parent, false)
        return TrackViewHolder(view)
    }

    override fun onBindViewHolder(holder: TrackViewHolder, position: Int) {
        val item = items[position]
        holder.bind(item, item.videoId == activeVideoId, onTrackClick)
    }

    override fun getItemCount(): Int = items.size

    class TrackViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvTitle: TextView = itemView.findViewById(R.id.tvTrackTitle)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvTrackMeta)
        private val tvTag: TextView = itemView.findViewById(R.id.tvTrackTag)

        fun bind(
            item: KaraokeTrackItem,
            isSelected: Boolean,
            onClick: (KaraokeTrackItem) -> Unit
        ) {
            tvTitle.text = item.title
            tvMeta.text = "${item.artist} • ID: ${item.videoId}"
            tvTag.text = item.tag
            itemView.isSelected = isSelected
            tvTitle.setTextColor(
                if (isSelected) 0xFF4DD0E1.toInt() else 0xFFECEFF4.toInt()
            )
            itemView.setOnClickListener { onClick(item) }
        }
    }
}
