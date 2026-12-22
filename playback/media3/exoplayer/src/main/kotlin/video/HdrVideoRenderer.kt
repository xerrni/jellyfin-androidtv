package org.jellyfin.playback.media3.exoplayer.video

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.HevcSeiUtil
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer

/**
 * Video renderer that gives the decoder only the HDR metadata it can use, so the server doesn't need to remux the video.
 */
@OptIn(UnstableApi::class)
internal class HdrVideoRenderer(
	builder: Builder,
	private val dolbyVisionProfile7Support: DolbyVisionProfile7Support,
) : MediaCodecVideoRenderer(builder) {
	private val enhancementLayerRemover = DolbyVisionEnhancementLayerRemover(
		convertMetadata = dolbyVisionProfile7Support == DolbyVisionProfile7Support.CONVERT_TO_PROFILE_8,
	)
	private val av1MetadataWrapper = DolbyVisionAv1MetadataWrapper()
	private var removeEnhancementLayer = false

	private fun Format.playable(): Format = withPlayableDolbyVision(dolbyVisionProfile7Support)

	override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
		super.supportsFormat(mediaCodecSelector, format.playable())

	override fun getDecoderInfos(
		mediaCodecSelector: MediaCodecSelector,
		format: Format,
		requiresSecureDecoder: Boolean,
	): List<MediaCodecInfo> = super.getDecoderInfos(mediaCodecSelector, format.playable(), requiresSecureDecoder)

	override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
		removeEnhancementLayer = formatHolder.format?.isHevcDolbyVisionProfile7 == true &&
			dolbyVisionProfile7Support != DolbyVisionProfile7Support.NATIVE
		formatHolder.format = formatHolder.format?.playable()
		return super.onInputFormatChanged(formatHolder)
	}

	override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
		buffer.data?.takeUnless { it.isReadOnly || buffer.isEncrypted }?.let { data ->
			if (removeEnhancementLayer) enhancementLayerRemover.process(data)
			if (isHevcDolbyVisionDecoder) HevcSeiUtil.stripAllT35Metadata(data)
			if (isAv1DolbyVisionDecoder) av1MetadataWrapper.process(data)
		}

		super.onQueueInputBuffer(buffer)
	}

	/**
	 * The Dolby Vision decoder of some devices, like the Amazon Fire TV 4K, shows a broken picture when the video also has HDR10+
	 * metadata. Dolby Vision doesn't use it.
	 */
	private val isHevcDolbyVisionDecoder
		get() = codecInfo?.mimeType == MimeTypes.VIDEO_DOLBY_VISION && codecInputFormat?.isHevcDolbyVision == true

	private val isAv1DolbyVisionDecoder
		get() = codecInfo?.mimeType == MimeTypes.VIDEO_DOLBY_VISION && codecInputFormat?.isAv1DolbyVision == true
}
