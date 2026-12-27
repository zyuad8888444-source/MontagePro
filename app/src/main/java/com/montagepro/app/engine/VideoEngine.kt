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
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedChangingAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.SpeedChangeEffect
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
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ExportCallbacks(
    val onProgress: (Int) -> Unit,
    val onCompleted: (File) -> Unit,
    val onError: (String) -> Unit
)

object VideoEffectsFactory {

    fun visualEffects(clip: ClipItem?, settings: ProjectSettings): List<Effect> {
        val effects = mutableListOf<Effect>()
        if (clip != null) {
            effects.addAll(filterEffects(clip.filter))
        }
        presentationEffect(settings)?.let { effects.add(it) }
        overlayEffect(settings.overlayText)?.let { effects.add(it) }
        return effects
    }

    fun audioProcessors(clip: ClipItem): List<AudioProcessor> {
        val processors = mutableListOf<AudioProcessor>()
        if (clip.speed != 1.0f) {
            processors.add(SpeedChangingAudioProcessor(constantSpeedProvider(clip.speed)))
        }
        if (clip.volume > 0.01f && clip.volume != 1.0f) {
            processors.add(GainAudioProcessor(clip.volume))
        }
        return processors
    }

    fun speedVideoEffect(clip: ClipItem): Effect? {
        return if (clip.speed != 1.0f) SpeedChangeEffect(constantSpeedProvider(clip.speed)) else null
    }

    fun constantSpeedProvider(speed: Float): SpeedProvider {
        val safe = if (speed <= 0f) 1f else speed
        return object : SpeedProvider {
            override fun getSpeed(timeUs: Long): Float = safe
            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
        }
    }

    fun filterEffects(filter: VideoFilter): List<Effect> {
        return when (filter) {
            VideoFilter.NONE -> emptyList()
            VideoFilter.BW -> listOf(RgbFilter.createGrayscaleFilter())
            VideoFilter.BRIGHT -> listOf(Brightness(0.12f))
            VideoFilter.DARK -> listOf(Brightness(-0.12f))
            VideoFilter.CONTRAST -> listOf(Contrast(0.25f))
            VideoFilter.WARM -> listOf(Contrast(0.05f), Brightness(0.03f))
        }
    }

    fun presentationEffect(settings: ProjectSettings): Effect? {
        val ratio = settings.aspectRatio.ratio
        return if (ratio != null) {
            Presentation.createForAspectRatio(ratio, Presentation.LAYOUT_SCALE_TO_FIT)
        } else {
            Presentation.createForHeight(settings.quality.height)
        }
    }

    fun overlayEffect(text: String): OverlayEffect? {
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
        val overlaySettings = OverlaySettings.Builder()
            .setAlphaScale(1f)
            .build()
        val overlay: TextureOverlay = TextOverlay.createStaticTextOverlay(spannable, overlaySettings)
        return OverlayEffect(ImmutableList.of(overlay))
    }
}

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

        try {
            if (outputFile.exists()) outputFile.delete()
            outputFile.parentFile?.mkdirs()

            val editedItems = clips.map { buildEditedMediaItem(it, settings) }
            val sequence = EditedMediaItemSequence(editedItems)
            val composition = Composition.Builder(ImmutableList.of(sequence))
                .experimentalSetForceAudioTrack(true)
                .build()

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    stopProgressPolling()
                    transformer = null
                    callbacks.onProgress(100)
                    callbacks.onCompleted(outputFile)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    stopProgressPolling()
                    transformer = null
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
        } catch (e: Exception) {
            stopProgressPolling()
            transformer = null
            callbacks.onError(e.message ?: "تعذر بدء التصدير")
        }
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
                val state = runCatching { current.getProgress(holder) }
                    .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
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

        val audioProcessors = VideoEffectsFactory.audioProcessors(clip).toMutableList()
        val videoEffects = VideoEffectsFactory.visualEffects(clip, settings).toMutableList()
        if (clip.volume <= 0.01f) {
            audioProcessors.clear()
            clip.speed.takeIf { it != 1.0f }?.let {
                audioProcessors.add(SpeedChangingAudioProcessor(VideoEffectsFactory.constantSpeedProvider(it)))
            }
        }
        VideoEffectsFactory.speedVideoEffect(clip)?.let { videoEffects.add(0, it) }

        val effects = Effects(audioProcessors, videoEffects)

        return EditedMediaItem.Builder(mediaItem)
            .setEffects(effects)
            .setRemoveAudio(clip.volume <= 0.01f)
            .build()
    }
}

class GainAudioProcessor(private val gain: Float) : BaseAudioProcessor() {
    private var inputEncoding: Int = C.ENCODING_PCM_16BIT

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        inputEncoding = inputAudioFormat.encoding
        if (inputEncoding != C.ENCODING_PCM_16BIT && inputEncoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate,
            inputAudioFormat.channelCount,
            C.ENCODING_PCM_16BIT
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val pos = inputBuffer.position()
        val limit = inputBuffer.limit()
        val size = limit - pos
        if (size <= 0) return

        if (inputEncoding == C.ENCODING_PCM_FLOAT) {
            val count = size / 4
            val out = replaceOutputBuffer(count * 2)
            val src = inputBuffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val dst = out.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in 0 until count) {
                val v = (src.get(i) * gain * Short.MAX_VALUE).toInt()
                dst.put(i, v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
            out.limit(count * 2)
        } else {
            val count = size / 2
            val out = replaceOutputBuffer(count * 2)
            val src = inputBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val dst = out.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in 0 until count) {
                val v = (src.get(i) * gain).toInt()
                dst.put(i, v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
            out.limit(count * 2)
        }
        inputBuffer.position(limit)
    }
}
