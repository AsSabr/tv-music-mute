package com.tvmusicmute.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.tvmusicmute.app.R
import com.tvmusicmute.app.data.CaptureCompatibility
import com.tvmusicmute.app.data.MediaAppInfo
import com.tvmusicmute.app.databinding.ItemMediaAppBinding

class AppsAdapter(
    private val onToggleApp: (MediaAppInfo) -> Unit
) : RecyclerView.Adapter<AppsAdapter.AppViewHolder>() {

    private val items = mutableListOf<MediaAppInfo>()

    fun submitList(newItems: List<MediaAppInfo>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemMediaAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class AppViewHolder(
        private val binding: ItemMediaAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: MediaAppInfo) {
            val ctx = binding.root.context
            binding.tvAppName.text = if (item.isTvApp) "${item.label} (TV)" else item.label
            binding.tvPackage.text = item.packageName
            binding.ivIcon.setImageDrawable(item.icon)
            binding.cbEnabled.isChecked = item.isEnabledForMonitoring

            when (item.compatibility) {
                CaptureCompatibility.LIKELY_ALLOWED -> {
                    binding.tvCompat.text = ctx.getString(R.string.compat_allowed)
                    binding.tvCompat.setTextColor(ContextCompat.getColor(ctx, R.color.meter_speech))
                }
                CaptureCompatibility.MAY_BLOCK_DRM -> {
                    binding.tvCompat.text = ctx.getString(R.string.compat_drm)
                    binding.tvCompat.setTextColor(ContextCompat.getColor(ctx, R.color.accent_warning))
                }
                CaptureCompatibility.UNKNOWN -> {
                    binding.tvCompat.text = ctx.getString(R.string.compat_unknown)
                    binding.tvCompat.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }
            }

            binding.root.setOnClickListener {
                onToggleApp(item)
            }
        }
    }
}
