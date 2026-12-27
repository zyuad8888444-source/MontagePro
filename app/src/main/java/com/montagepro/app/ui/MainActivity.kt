package com.montagepro.app.ui

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.montagepro.app.R
import com.montagepro.app.databinding.ActivityMainBinding
import com.montagepro.app.engine.AspectRatioOption
import com.montagepro.app.engine.ClipItem
import com.montagepro.app.engine.ExportCallbacks
import com.montagepro.app.engine.ExportQuality
import com.montagepro.app.engine.ProjectSettings
import com.montagepro.app.engine.VideoEffectsFactory
import com.montagepro.app.engine.VideoEngine
import com.montagepro.app.engine.VideoFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ClipsAdapter
    private val clips = mutableListOf<ClipItem>()
    private val settings = ProjectSettings()
    private var selectedIndex: Int = -1
    private var player: ExoPlayer? = null
    private var engine: VideoEngine? = null
    private var suppressEditorCallbacks = false

    private val pickVideos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        handlePickedUris(uris)
    }

    private val requestPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val ok = granted.values.any { it }
        if (ok) launchPicker() else toast(getString(R.string.permission_needed))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        engine = VideoEngine(this)
        setupRecycler()
        setupPlayer()
        setupChips()
        setupEditor()
        setupActions()
        refreshUi()
    }

    private fun setupRecycler() {
        adapter = ClipsAdapter(
            onSelect = { index -> selectClip(index) },
            onDelete = { index -> deleteClip(index) },
            onMoveUp = { index -> moveClip(index, -1) },
            onMoveDown = { index -> moveClip(index, 1) }
        )
        binding.clipsRecycler.layoutManager = LinearLayoutManager(this)
        binding.clipsRecycler.adapter = adapter
    }

    private fun setupPlayer() {
        player = ExoPlayer.Builder(this).build().also { p ->
            p.setVideoEffects(emptyList())
            p.addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    updatePlayPauseButton(playWhenReady)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    updatePlayPauseButton(player?.playWhenReady == true && playbackState != Player.STATE_ENDED)
                }
            })
            binding.playerView.player = p
        }
    }

    private fun updatePlayPauseButton(playing: Boolean) {
        binding.btnPlayPause.setIconResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        binding.btnPlayPause.setText(if (playing) R.string.pause else R.string.play)
    }

    private fun setupActions() {
        binding.btnAdd.setOnClickListener { ensurePermissionAndPick() }
        binding.btnExport.setOnClickListener { startExport() }
        binding.btnPlayPause.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (currentClip() == null) {
                toast(getString(R.string.select_at_least_one))
                return@setOnClickListener
            }
            if (p.playWhenReady) {
                p.pause()
            } else {
                if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
                    playClip(currentClip()!!)
                } else {
                    p.playWhenReady = true
                }
            }
        }
    }

    private fun setupChips() {
        buildFilterChips()
        buildRatioChips()
        buildQualityChips()
        binding.inputOverlayText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                settings.overlayText = s?.toString().orEmpty()
                applyLiveEffects()
            }
        })
    }

    private fun buildFilterChips() {
        binding.filterChips.removeAllViews()
        VideoFilter.entries.forEach { filter ->
            val tv = makeChip(filter.label, isSelectedForFilter(filter))
            tv.setOnClickListener {
                val clip = currentClip() ?: return@setOnClickListener
                clip.filter = filter
                adapter.notifyItemChanged(selectedIndex)
                buildFilterChips()
                applyLiveEffects()
            }
            binding.filterChips.addView(tv)
        }
    }

    private fun buildRatioChips() {
        binding.ratioChips.removeAllViews()
        AspectRatioOption.entries.forEach { option ->
            val tv = makeChip(option.label, settings.aspectRatio == option)
            tv.setOnClickListener {
                settings.aspectRatio = option
                buildRatioChips()
                applyLiveEffects()
            }
            binding.ratioChips.addView(tv)
        }
    }

    private fun buildQualityChips() {
        binding.qualityChips.removeAllViews()
        ExportQuality.entries.forEach { q ->
            val tv = makeChip(q.label, settings.quality == q)
            tv.setOnClickListener {
                settings.quality = q
                buildQualityChips()
                applyLiveEffects()
            }
            binding.qualityChips.addView(tv)
        }
    }

    private fun makeChip(text: String, selected: Boolean): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setPadding(dp(14), dp(8), dp(14), dp(8))
        tv.setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xFFF5F6FA.toInt())
        tv.textSize = 12f
        tv.setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.marginEnd = dp(8)
        tv.layoutParams = lp
        return tv
    }

    private fun setupEditor() {
        binding.sliderStart.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || suppressEditorCallbacks) return@addOnChangeListener
            val clip = currentClip() ?: return@addOnChangeListener
            val start = value.toLong()
            clip.trimStartMs = start.coerceAtMost(clip.trimEndMs - 500).coerceAtLeast(0)
            if (clip.trimStartMs >= clip.trimEndMs) clip.trimStartMs = (clip.trimEndMs - 500).coerceAtLeast(0)
            updateTrimLabel(clip)
            adapter.notifyItemChanged(selectedIndex)
        }
        binding.sliderStart.addOnSliderTouchListener(object : com.google.android.material.slider.Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: com.google.android.material.slider.Slider) {}
            override fun onStopTrackingTouch(slider: com.google.android.material.slider.Slider) {
                currentClip()?.let { playClip(it) }
            }
        })
        binding.sliderEnd.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || suppressEditorCallbacks) return@addOnChangeListener
            val clip = currentClip() ?: return@addOnChangeListener
            val end = value.toLong()
            clip.trimEndMs = end.coerceAtLeast(clip.trimStartMs + 500).coerceAtMost(clip.durationMs)
            updateTrimLabel(clip)
            adapter.notifyItemChanged(selectedIndex)
        }
        binding.sliderEnd.addOnSliderTouchListener(object : com.google.android.material.slider.Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: com.google.android.material.slider.Slider) {}
            override fun onStopTrackingTouch(slider: com.google.android.material.slider.Slider) {
                currentClip()?.let { playClip(it) }
            }
        })
        binding.sliderSpeed.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || suppressEditorCallbacks) return@addOnChangeListener
            val clip = currentClip() ?: return@addOnChangeListener
            clip.speed = value
            binding.speedValue.text = String.format("%.2fx", value)
            adapter.notifyItemChanged(selectedIndex)
            applyLiveEffects()
        }
        binding.sliderVolume.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || suppressEditorCallbacks) return@addOnChangeListener
            val clip = currentClip() ?: return@addOnChangeListener
            clip.volume = value
            binding.volumeValue.text = "${(value * 100).toInt()}%"
            adapter.notifyItemChanged(selectedIndex)
            applyLiveEffects()
        }
    }

    private fun applyLiveEffects() {
        val p = player ?: return
        val clip = currentClip()
        p.setVideoEffects(VideoEffectsFactory.visualEffects(clip, settings))
        p.playbackParameters = PlaybackParameters(clip?.speed?.takeIf { it > 0f } ?: 1f)
        p.volume = clip?.volume ?: 1f
    }

    private fun ensurePermissionAndPick() {
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) launchPicker() else requestPermission.launch(missing.toTypedArray())
    }

    private fun launchPicker() {
        pickVideos.launch(arrayOf("video/*"))
    }

    private fun handlePickedUris(uris: List<Uri>) {
        lifecycleScope.launch {
            val newClips = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri -> buildClipFromUri(uri) }
            }
            if (newClips.isEmpty()) {
                toast(getString(R.string.no_video_selected))
                return@launch
            }
            val startIndex = clips.size
            clips.addAll(newClips)
            adapter.submit(clips)
            if (selectedIndex == -1 && clips.isNotEmpty()) {
                selectClip(startIndex)
            } else {
                refreshUi()
            }
            toast(getString(R.string.selected_count, newClips.size))
        }
    }

    private fun buildClipFromUri(uri: Uri): ClipItem? {
        return try {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            val name = queryName(uri) ?: "video_${System.currentTimeMillis()}.mp4"
            val duration = queryDuration(uri)
            ClipItem(
                uri = uri,
                name = name,
                durationMs = duration,
                trimStartMs = 0L,
                trimEndMs = duration
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun queryName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
            }
        }.getOrNull()
    }

    private fun queryDuration(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            d?.toLongOrNull()?.coerceAtLeast(1000L) ?: 1000L
        } catch (_: Exception) {
            1000L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun selectClip(index: Int) {
        if (index !in clips.indices) return
        selectedIndex = index
        adapter.selectedIndex = index
        bindEditor(clips[index])
        playClip(clips[index])
        refreshUi()
    }

    private fun deleteClip(index: Int) {
        if (index !in clips.indices) return
        clips.removeAt(index)
        if (clips.isEmpty()) {
            selectedIndex = -1
            player?.clearMediaItems()
        } else {
            val newIndex = index.coerceAtMost(clips.lastIndex)
            selectedIndex = newIndex
        }
        adapter.submit(clips)
        if (selectedIndex in clips.indices) {
            adapter.selectedIndex = selectedIndex
            bindEditor(clips[selectedIndex])
            playClip(clips[selectedIndex])
        }
        refreshUi()
    }

    private fun moveClip(index: Int, delta: Int) {
        val newIndex = index + delta
        if (index !in clips.indices || newIndex !in clips.indices) return
        val item = clips.removeAt(index)
        clips.add(newIndex, item)
        selectedIndex = newIndex
        adapter.submit(clips)
        adapter.selectedIndex = selectedIndex
        bindEditor(clips[selectedIndex])
        refreshUi()
    }

    private fun bindEditor(clip: ClipItem) {
        suppressEditorCallbacks = true
        binding.editorTitle.text = "إعدادات: ${clip.name}"
        binding.sliderStart.valueFrom = 0f
        binding.sliderStart.valueTo = clip.durationMs.toFloat().coerceAtLeast(1f)
        binding.sliderEnd.valueFrom = 0f
        binding.sliderEnd.valueTo = clip.durationMs.toFloat().coerceAtLeast(1f)

        val start = clip.trimStartMs.toFloat().coerceIn(0f, binding.sliderStart.valueTo)
        val end = clip.trimEndMs.toFloat().coerceIn(0f, binding.sliderEnd.valueTo)
        binding.sliderStart.value = start
        binding.sliderEnd.value = end.coerceAtLeast(start)
        binding.sliderSpeed.value = clip.speed.coerceIn(0.5f, 2.0f)
        binding.sliderVolume.value = clip.volume.coerceIn(0f, 1f)
        binding.speedValue.text = String.format("%.2fx", clip.speed)
        binding.volumeValue.text = "${(clip.volume * 100).toInt()}%"
        updateTrimLabel(clip)
        buildFilterChips()
        suppressEditorCallbacks = false
    }

    private fun updateTrimLabel(clip: ClipItem) {
        binding.trimValue.text = "من ${ClipsAdapter.formatMs(clip.trimStartMs)} إلى ${ClipsAdapter.formatMs(clip.trimEndMs)}"
    }

    private fun playClip(clip: ClipItem) {
        val p = player ?: return
        val mediaItem = MediaItem.Builder()
            .setUri(clip.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.trimStartMs)
                    .setEndPositionMs(clip.trimEndMs)
                    .build()
            )
            .build()
        applyLiveEffects()
        p.setMediaItem(mediaItem)
        p.prepare()
        p.playWhenReady = true
    }

    private fun currentClip(): ClipItem? = clips.getOrNull(selectedIndex)

    private fun refreshUi() {
        binding.emptyState.visibility = if (clips.isEmpty()) View.VISIBLE else View.GONE
        binding.emptyTimeline.visibility = if (clips.isEmpty()) View.VISIBLE else View.GONE
        binding.editorCard.visibility = if (selectedIndex in clips.indices) View.VISIBLE else View.GONE
        val total = clips.sumOf { it.effectiveDurationMs() }
        binding.projectMeta.text = if (clips.isEmpty()) {
            getString(R.string.no_clips)
        } else {
            "${clips.size} مقطع • المدة ${ClipsAdapter.formatMs(total)}"
        }
        applyLiveEffects()
    }

    private fun isSelectedForFilter(filter: VideoFilter): Boolean {
        return currentClip()?.filter == filter
    }

    private fun startExport() {
        if (clips.isEmpty()) {
            toast(getString(R.string.select_at_least_one))
            return
        }
        settings.overlayText = binding.inputOverlayText.text?.toString().orEmpty()

        val exportDir = File(cacheDir, "exports").apply { mkdirs() }
        val outFile = File(exportDir, "montage_${System.currentTimeMillis()}.mp4")

        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.exporting))
            .setMessage("0%")
            .setCancelable(false)
            .setNegativeButton(getString(R.string.cancel)) { d, _ ->
                engine?.cancel()
                d.dismiss()
            }
            .create()
        progressDialog.show()

        binding.btnExport.isEnabled = false

        engine?.export(
            clips = clips.toList(),
            settings = settings.copy(),
            outputFile = outFile,
            callbacks = ExportCallbacks(
                onProgress = { p ->
                    runOnUiThread {
                        progressDialog.setMessage("$p%")
                    }
                },
                onCompleted = { file ->
                    runOnUiThread {
                        binding.btnExport.isEnabled = true
                        if (progressDialog.isShowing) progressDialog.dismiss()
                        lifecycleScope.launch {
                            val savedUri = withContext(Dispatchers.IO) { saveToGallery(file) }
                            showExportResult(file, savedUri)
                        }
                    }
                },
                onError = { msg ->
                    runOnUiThread {
                        binding.btnExport.isEnabled = true
                        if (progressDialog.isShowing) progressDialog.dismiss()
                        MaterialAlertDialogBuilder(this)
                            .setTitle(getString(R.string.export_failed))
                            .setMessage(msg)
                            .setPositiveButton(getString(R.string.ok), null)
                            .show()
                    }
                }
            )
        )
    }

    private fun saveToGallery(file: File): Uri? {
        return try {
            val resolver = contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MontagePro")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(file).use { input -> input.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun showExportResult(file: File, savedUri: Uri?) {
        val msg = if (savedUri != null) {
            "تم حفظ الفيديو في المعرض (Movies/MontagePro)."
        } else {
            "تم التصدير: ${file.absolutePath}"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.export_done))
            .setMessage(msg)
            .setPositiveButton(getString(R.string.share)) { _, _ -> shareFile(file) }
            .setNegativeButton(getString(R.string.ok), null)
            .show()
    }

    private fun shareFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share)))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        engine?.cancel()
        player?.release()
        player = null
    }
}
