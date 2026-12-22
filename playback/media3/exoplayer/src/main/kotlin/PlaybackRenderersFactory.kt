package org.jellyfin.playback.media3.exoplayer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import org.jellyfin.playback.media3.exoplayer.audio.DtsHdAudioOutputProvider

/**
 * Renderers factory with sound for DTS-HD on devices that don't send it correctly over HDMI.
 */
@OptIn(UnstableApi::class)
open class PlaybackRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
	override fun buildAudioSink(
		context: Context,
		enableFloatOutput: Boolean,
		enableAudioOutputPlaybackParams: Boolean,
	): AudioSink? {
		if (!DtsHdAudioOutputProvider.isRequired) return super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)

		return DefaultAudioSink.Builder(context)
			.setEnableFloatOutput(enableFloatOutput)
			.setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
			.setAudioOutputProvider(DtsHdAudioOutputProvider(context))
			.build()
	}
}
