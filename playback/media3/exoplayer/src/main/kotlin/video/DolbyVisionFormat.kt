package org.jellyfin.playback.media3.exoplayer.video

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

private const val AV1C_MIN_SIZE = 4
private const val AV1C_MARKER_AND_VERSION = 0x81
private const val AV1_DOLBY_VISION_PREFIX = "dav1.10."
private val HEVC_DOLBY_VISION_PREFIXES = listOf("dvhe.", "dvh1.")
private const val CODEC_PARTS = 3
private const val PROFILE_7 = "07"
private const val PROFILE_8 = "08"

private val Format.dolbyVisionCodec: String?
	get() = codecs?.takeIf { sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION }

/**
 * Whether the initialization data is an AV1 configuration record. HEVC and AVC use Annex B parameter sets, which start with a
 * zero byte.
 */
private val Format.hasAv1Configuration: Boolean
	get() = initializationData.firstOrNull()?.let { data ->
		data.size >= AV1C_MIN_SIZE && data[0].toUByte().toInt() == AV1C_MARKER_AND_VERSION
	} == true

/**
 * Whether this is a Dolby Vision video on top of HEVC.
 */
internal val Format.isHevcDolbyVision: Boolean
	get() = dolbyVisionCodec?.let { codec -> HEVC_DOLBY_VISION_PREFIXES.any(codec::startsWith) } == true && !hasAv1Configuration

/**
 * Whether this is a Dolby Vision video on top of AV1 that is corrected with [withPlayableDolbyVision]. The renderer removes the
 * initialization data of AV1, so it can't be used here.
 */
internal val Format.isAv1DolbyVision: Boolean
	get() = dolbyVisionCodec?.startsWith(AV1_DOLBY_VISION_PREFIX) == true

/**
 * Whether this is a Dolby Vision video with an HEVC base layer and an enhancement layer in the same track.
 */
internal val Format.isHevcDolbyVisionProfile7: Boolean
	get() = isHevcDolbyVision && dolbyVisionCodec?.split('.')?.getOrNull(1) == PROFILE_7

/**
 * Correct a Dolby Vision format so a decoder that can play it is selected.
 *
 * AV1 video can have a Dolby Vision configuration record with an HEVC profile, for which an HEVC decoder would be selected. The only
 * Dolby Vision profile for AV1 is 10.
 */
@OptIn(UnstableApi::class)
internal fun Format.withPlayableDolbyVision(profile7Support: DolbyVisionProfile7Support): Format {
	val codec = dolbyVisionCodec ?: return this
	val (prefix, _, level) = codec.split('.').takeIf { it.size == CODEC_PARTS } ?: return this

	return when {
		hasAv1Configuration && !codec.startsWith(AV1_DOLBY_VISION_PREFIX) -> buildUpon()
			.setCodecs(AV1_DOLBY_VISION_PREFIX + level)
			.build()

		isHevcDolbyVisionProfile7 -> when (profile7Support) {
			DolbyVisionProfile7Support.NATIVE -> this

			DolbyVisionProfile7Support.CONVERT_TO_PROFILE_8 -> buildUpon()
				.setCodecs("$prefix.$PROFILE_8.$level")
				.build()

			DolbyVisionProfile7Support.BASE_LAYER -> buildUpon()
				.setSampleMimeType(MimeTypes.VIDEO_H265)
				.setCodecs(null)
				.build()
		}

		else -> this
	}
}
