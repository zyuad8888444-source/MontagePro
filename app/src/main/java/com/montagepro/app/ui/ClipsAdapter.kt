package com.montagepro.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.montagepro.app.databinding.ItemClipBinding
import com.montagepro.app.engine.ClipItem
import java.util.concurrent.TimeUnit

class ClipsAdapter(
    private val onSelect: (Int) -> Unit,
    private val onDelete: (Int) -> Unit,
    private val onMoveUp: (Int) -> Unit,
    private val onMoveDown: (Int) -> Unit
) : RecyclerView.Adapter<ClipsAdapter.VH>() {

    private val items = mutableListOf<ClipItem>()
    var selectedIndex: Int = -1
        set(value) {
            val old = field
            field = value
            if (old in items.indices) notifyItemChanged(old)
            if (value in items.indices) notifyItemChanged(value)
        }

    fun submit(list: List<ClipItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun getItems(): List<ClipItem> = items.toList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemClipBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], position == selectedIndex)
    }

    inner class VH(private val b: ItemClipBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: ClipItem, selected: Boolean) {
            b.clipName.text = item.name
            b.clipMeta.text = formatMs(item.durationMs)
            val trim = "${formatMs(item.trimStartMs)} - ${formatMs(item.trimEndMs)}"
            b.clipDetails.text = "قص: $trim | سرعة: ${item.speed}x | صوت: ${(item.volume * 100).toInt()}% | فلتر: ${item.filter.label}"
            b.root.strokeWidth = if (selected) 4 else 1
            b.root.strokeColor = if (selected) 0xFF7C5CFF.toInt() else 0xFF2A3140.toInt()

            b.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onSelect(pos)
            }
            b.btnDelete.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onDelete(pos)
            }
            b.btnUp.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onMoveUp(pos)
            }
            b.btnDown.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onMoveDown(pos)
            }
        }
    }

    companion object {
        fun formatMs(ms: Long): String {
            val totalSec = TimeUnit.MILLISECONDS.toSeconds(ms.coerceAtLeast(0))
            val m = totalSec / 60
            val s = totalSec % 60
            return String.format("%02d:%02d", m, s)
        }
    }
}
