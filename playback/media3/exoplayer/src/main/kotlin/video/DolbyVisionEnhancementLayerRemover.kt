package org.jellyfin.playback.media3.exoplayer.video

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import java.nio.ByteBuffer

private const val START_CODE_SIZE = 3
private const val NAL_TYPE_MASK = 0x3F
private const val NAL_TYPE_RPU = 62
private const val NAL_TYPE_ENHANCEMENT_LAYER = 63

/**
 * Removes the enhancement layer of Dolby Vision profile 7 from HEVC samples.
 *
 * @param convertMetadata Convert the Dolby Vision metadata to profile 8.1 instead of removing it. Some decoders switch to Dolby Vision
 * when they find the metadata, even if they were created for HEVC, and show a black picture when it is for profile 7.
 */
@OptIn(UnstableApi::class)
internal class DolbyVisionEnhancementLayerRemover(private val convertMetadata: Boolean) {
	private val prefixFlags = BooleanArray(START_CODE_SIZE)
	private var sample = ByteArray(0)

	/**
	 * Change the sample between the position and the limit of [data], which can become smaller.
	 */
	fun process(data: ByteBuffer) {
		val position = data.position()
		val size = data.remaining()
		if (sample.size < size) sample = ByteArray(size)
		data.get(sample, 0, size)

		var start = findStartCode(0, size)
		data.limit(data.capacity())
		data.position(position)
		data.put(sample, 0, start)
		while (start < size) {
			val header = start + START_CODE_SIZE
			val end = findStartCode(header, size)

			when (sample.getNalType(header, end)) {
				NAL_TYPE_ENHANCEMENT_LAYER -> Unit
				NAL_TYPE_RPU -> if (convertMetadata) data.putConvertedMetadata(start, end, size)
				else -> data.put(sample, start, end - start)
			}
			start = end
		}
		data.limit(data.position())
		data.position(position)
	}

	private fun ByteBuffer.putConvertedMetadata(start: Int, end: Int, size: Int) {
		val header = start + START_CODE_SIZE
		val metadata = convertDolbyVisionRpuToProfile81(sample.copyOfRange(header, end)) ?: return
		// It can be a few bytes larger, the rest of the sample must still fit
		if (START_CODE_SIZE + metadata.size + size - end > remaining()) return

		put(sample, start, START_CODE_SIZE)
		put(metadata)
	}

	private fun findStartCode(start: Int, end: Int): Int {
		NalUnitUtil.clearPrefixFlags(prefixFlags)
		return NalUnitUtil.findNalUnit(sample, start, end, prefixFlags)
	}

	private fun ByteArray.getNalType(header: Int, end: Int): Int? =
		if (header < end) this[header].toInt() shr 1 and NAL_TYPE_MASK else null
}
