package org.jellyfin.playback.media3.exoplayer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider

/**
 * Number of 250 millisecond pieces in the buffer for DTS-HD passthrough. The default of Media3 is 4, which is 2.25 MB because it assumes
 * the highest possible bitrate. Android rounds that up to 4 MB and adds some bytes to manage it.
 *
 * After a seek the old and the new buffer exist at the same time. Two of them don't fit in the 8 MB that an app can use for audio on
 * devices like the Amazon Fire TV 4K. Media3 1.11 doesn't try a smaller buffer when that fails, so the playback stops with an error.
 *
 * This can be removed with Media3 1.12.0, see https://github.com/androidx/media/issues/3487.
 */
private const val DTS_HD_BUFFER_MULTIPLICATION_FACTOR = 2

/**
 * Renderers factory with an audio buffer that also fits in the memory of devices with little memory for audio.
 */
@OptIn(UnstableApi::class)
open class PlaybackRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
	override fun buildAudioSink(
		context: Context,
		enableFloatOutput: Boolean,
		enableAudioOutputPlaybackParams: Boolean,
	): AudioSink = DefaultAudioSink.Builder(context)
		.setEnableFloatOutput(enableFloatOutput)
		.setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
		.setAudioTrackBufferSizeProvider(
			DefaultAudioTrackBufferSizeProvider.Builder()
				.setDtshdBufferMultiplicationFactor(DTS_HD_BUFFER_MULTIPLICATION_FACTOR)
				.build()
		)
		.build()
}
