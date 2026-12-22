package org.jellyfin.playback.media3.exoplayer.video

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Renderers factory that plays all HDR formats without help from the server.
 */
@OptIn(UnstableApi::class)
class HdrRenderersFactory(
	context: Context,
	private val dolbyVisionProfile7Support: DolbyVisionProfile7Support,
) : DefaultRenderersFactory(context) {
	override fun buildVideoRenderers(
		context: Context,
		extensionRendererMode: Int,
		mediaCodecSelector: MediaCodecSelector,
		enableDecoderFallback: Boolean,
		eventHandler: Handler,
		eventListener: VideoRendererEventListener,
		allowedVideoJoiningTimeMs: Long,
		out: ArrayList<Renderer>,
	) {
		super.buildVideoRenderers(
			context,
			extensionRendererMode,
			mediaCodecSelector,
			enableDecoderFallback,
			eventHandler,
			eventListener,
			allowedVideoJoiningTimeMs,
			out,
		)

		val builder = MediaCodecVideoRenderer.Builder(context)
			.setCodecAdapterFactory(codecAdapterFactory)
			.setMediaCodecSelector(mediaCodecSelector)
			.setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
			.setEnableDecoderFallback(enableDecoderFallback)
			.setEventHandler(eventHandler)
			.setEventListener(eventListener)
			.setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)

		val index = out.indexOfFirst { it::class == MediaCodecVideoRenderer::class }
		out[index] = HdrVideoRenderer(builder, dolbyVisionProfile7Support)
	}
}
