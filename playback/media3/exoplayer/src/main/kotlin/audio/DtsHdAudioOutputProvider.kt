package org.jellyfin.playback.media3.exoplayer.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.extractor.ExtractorUtil
import java.nio.ByteBuffer

/**
 * Models that support DTS-HD passthrough but send it over HDMI as a stereo signal with 48 kHz, which is too small. There is no sound.
 */
private val modelsWithSilentDtsHdPassthrough = listOf(
	"AFTKM", // Amazon Fire TV 4K (2nd Gen)
)

private const val SAMPLE_RATE_CD = 44_100
private const val SAMPLE_RATE_DVD = 48_000
private const val MIN_BUFFERS_PER_SECOND = 2
private const val MAX_BUFFERS_PER_SECOND = 4

/**
 * Audio output that packs DTS-HD for HDMI itself on devices that can't do it.
 */
@OptIn(UnstableApi::class)
internal class DtsHdAudioOutputProvider private constructor(
	private val packedFormat: PackedFormat,
	context: Context,
) : ForwardingAudioOutputProvider(
	AudioTrackAudioOutputProvider.Builder(context)
		.setAudioTrackBuilderModifier { builder, _ -> packedFormat.value?.let(builder::setAudioFormat) }
		.build()
) {
	/** The format of the audio track that is being created if it is for packed audio. */
	private class PackedFormat(var value: AudioFormat? = null)

	constructor(context: Context) : this(PackedFormat(), context)

	companion object {
		val isRequired get() = Build.MODEL in modelsWithSilentDtsHdPassthrough
	}

	override fun getAudioOutput(config: OutputConfig): AudioOutput {
		if (config.encoding != C.ENCODING_DTS_HD || config.isTunneling || config.isOffload) return super.getAudioOutput(config)

		// Audio with a higher sample rate has a core with 44.1 or 48 kHz
		val baseSampleRate = if (config.sampleRate % SAMPLE_RATE_CD == 0) SAMPLE_RATE_CD else SAMPLE_RATE_DVD
		val packedSampleRate = baseSampleRate * DTS_HD_OUTPUT_RATE_FACTOR
		// Media3 tries again with a smaller size when there is not enough memory. The size is for audio that isn't packed, so it can also be
		// too small when the bitrate is known.
		val bufferFrames = (config.bufferSize / DTS_HD_OUTPUT_FRAME_SIZE)
			.coerceIn(packedSampleRate / MAX_BUFFERS_PER_SECOND, packedSampleRate / MIN_BUFFERS_PER_SECOND)
		// Media3 can't use packed audio, but it has the same size and duration as PCM with this format
		val packedConfig = config.buildUpon()
			.setEncoding(C.ENCODING_PCM_16BIT)
			.setSampleRate(packedSampleRate)
			.setChannelMask(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND)
			.setBufferSize(bufferFrames * DTS_HD_OUTPUT_FRAME_SIZE)
			.setUsePlaybackParameters(false)
			.build()

		packedFormat.value = AudioFormat.Builder()
			.setEncoding(AudioFormat.ENCODING_IEC61937)
			.setSampleRate(packedSampleRate)
			.setChannelMask(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND)
			.build()
		try {
			return DtsHdAudioOutput(super.getAudioOutput(packedConfig), config.sampleRate, packedSampleRate)
		} finally {
			packedFormat.value = null
		}
	}
}

@OptIn(UnstableApi::class)
internal class DtsHdAudioOutput(
	output: AudioOutput,
	private val sampleRate: Int,
	private val packedSampleRate: Int,
) : ForwardingAudioOutput(output) {
	private val packer = DtsHdIec61937Packer()
	private var pending: ByteBuffer? = null

	override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
		// The same buffer is written again until all of it is handled. Only audio without a DTS core, such as DTS Express, can't be packed.
		val packed = pending ?: packer.pack(buffer) ?: throw AudioOutput.WriteException(AudioTrack.ERROR_BAD_VALUE, false)
		pending = packed
		if (!super.write(packed, encodedAccessUnitCount, presentationTimeUs)) return false

		pending = null
		buffer.position(buffer.limit())
		return true
	}

	override fun flush() {
		pending = null
		super.flush()
	}

	override fun setVolume(volume: Float) {
		// Packed audio isn't PCM: any other volume would change the data
		super.setVolume(if (volume == 0f) 0f else 1f)
	}

	override fun getSampleRate(): Int = sampleRate

	// For encoded audio Media3 expects the number of bytes, and divides it by the highest possible bitrate to get the duration
	override fun getBufferSizeInFrames(): Long =
		super.getBufferSizeInFrames() * ExtractorUtil.getMaximumEncodedRateBytesPerSecond(C.ENCODING_DTS_HD) / packedSampleRate
}
