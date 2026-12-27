package com.montagepro.app.engine

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Spannable
import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import java.io.File

data class ExportCallbacks(
    val onProgress: (Int) -> Unit,
    val onCompleted: (File) -> Unit,
    val onError: (String) -> Unit
)

class VideoEngine(private val context: Context) {

    private var transformer: Transformer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var progressRunnable: Runnable? = null

    fun export(
        clips: List<ClipItem>,
        settings: ProjectSettings,
        outputFile: File,
        callbacks: ExportCallbacks
    ) {
        if (clips.isEmpty()) {
            callbacks.onError("لا توجد مقاطع للتصدير")
            return
        }

        if (outputFile.exists()) outputFile.delete()
        outputFile.parentFile?.mkdirs()

        val editedItems = clips.map { clip -> buildEditedMediaItem(clip, settings) }
        val sequence = EditedMediaItemSequence(editedItems)
        val composition = Composition.Builder(ImmutableList.of(sequence)).build()

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                stopProgressPolling()
                callbacks.onProgress(100)
                callbacks.onCompleted(outputFile)
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                stopProgressPolling()
                callbacks.onError(exportException.message ?: exportException.errorCodeName)
            }
        }

        val videoEncoderSettings = VideoEncoderSettings.Builder()
            .setBitrate(settings.quality.bitrate)
            .build()
        val encoderFactory = DefaultEncoderFactory.Builder(context.applicationContext)
            .setRequestedVideoEncoderSettings(videoEncoderSettings)
            .build()

        val t = Transformer.Builder(context.applicationContext)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoderFactory)
            .addListener(listener)
            .build()

        transformer = t
        t.start(composition, outputFile.absolutePath)
        startProgressPolling(callbacks)
    }

    fun cancel() {
        stopProgressPolling()
        runCatching { transformer?.cancel() }
        transformer = null
    }

    private fun startProgressPolling(callbacks: ExportCallbacks) {
        val holder = ProgressHolder()
        val runnable = object : Runnable {
            override fun run() {
                val current = transformer ?: return
                val state = runCatching { current.getProgress(holder) }.getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    callbacks.onProgress(holder.progress.coerceIn(0, 99))
                }
                if (transformer != null) {
                    mainHandler.postDelayed(this, 500)
                }
            }
        }
        progressRunnable = runnable
        mainHandler.postDelayed(runnable, 500)
    }

    private fun stopProgressPolling() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    private fun buildEditedMediaItem(clip: ClipItem, settings: ProjectSettings): EditedMediaItem {
        val endMs = if (clip.trimEndMs > clip.trimStartMs) clip.trimEndMs else clip.durationMs
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(clip.trimStartMs.coerceAtLeast(0L))
            .setEndPositionMs(endMs.coerceAtLeast(clip.trimStartMs + 1))
            .build()

        val mediaItem = MediaItem.Builder()
            .setUri(clip.uri)
            .setClippingConfiguration(clipping)
            .build()

        val videoEffects = mutableListOf<Effect>()
        filterEffects(clip.filter).forEach { videoEffects.add(it) }
        presentationEffect(settings)?.let { videoEffects.add(it) }
        overlayEffect(settings.overlayText)?.let { videoEffects.add(it) }

        val effects = Effects(
            /* audioProcessors = */ emptyList(),
            /* videoEffects = */ videoEffects
        )

        val builder = EditedMediaItem.Builder(mediaItem)
            .setEffects(effects)
            .setRemoveAudio(clip.volume <= 0.01f)
            .setFlattenForSlowMotion(true)

        if (clip.speed != 1.0f) {
            builder.setSpeed(clip.speed)
        }
        if (clip.volume > 0.01f && clip.volume != 1.0f) {
            builder.setVolume(clip.volume)
        }

        return builder.build()
    }

    private fun filterEffects(filter: VideoFilter): List<Effect> {
        return when (filter) {
            VideoFilter.NONE -> emptyList()
            VideoFilter.BW -> listOf(RgbFilter.createGrayscaleFilter())
            VideoFilter.BRIGHT -> listOf(Brightness(0.12f))
            VideoFilter.DARK -> listOf(Brightness(-0.12f))
            VideoFilter.CONTRAST -> listOf(Contrast(0.25f))
            VideoFilter.WARM -> listOf(Contrast(0.05f), Brightness(0.03f))
        }
    }

    private fun presentationEffect(settings: ProjectSettings): Effect? {
        val ratio = settings.aspectRatio.ratio
        return if (ratio != null) {
            Presentation.createForAspectRatio(ratio, Presentation.LAYOUT_SCALE_TO_FIT)
        } else {
            Presentation.createForHeight(settings.quality.height)
        }
    }

    private fun overlayEffect(text: String): OverlayEffect? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val spannable = SpannableString(t)
        spannable.setSpan(
            ForegroundColorSpan(Color.WHITE),
            0,
            t.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        spannable.setSpan(
            AbsoluteSizeSpan(38, true),
            0,
            t.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        spannable.setSpan(
            StyleSpan(Typeface.BOLD),
            0,
            t.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        val overlaySettings = StaticOverlaySettings.Builder()
            .setAlphaScale(1f)
            .build()
        val overlay: TextureOverlay = TextOverlay.createStaticTextOverlay(spannable, overlaySettings)
        return OverlayEffect(ImmutableList.of(overlay))
    }
}
