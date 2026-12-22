package org.jellyfin.playback.media3.exoplayer.video

/**
 * How to play Dolby Vision profile 7. Few devices have a decoder for it.
 */
enum class DolbyVisionProfile7Support {
	/**
	 * The device can play it.
	 */
	NATIVE,

	/**
	 * Convert it to profile 8, which has the same base layer and metadata but no enhancement layer.
	 */
	CONVERT_TO_PROFILE_8,

	/**
	 * Only play the base layer, which is a normal HEVC HDR10 video.
	 */
	BASE_LAYER,
}
