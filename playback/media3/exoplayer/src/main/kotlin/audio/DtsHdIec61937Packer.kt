@file:Suppress("MagicNumber")

package org.jellyfin.playback.media3.exoplayer.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

private const val SYNC_WORD_CORE = 0x7FFE8001
private const val SYNC_WORD_EXTENSION = 0x64582025
private const val MIN_CORE_SIZE = 96
private const val MIN_EXTENSION_HEADER_SIZE = 10
private const val SAMPLES_PER_BLOCK = 32

private const val BURST_HEADER_SIZE = 8
private const val BURST_SYNC_1: Short = 0xF872.toShort()
private const val BURST_SYNC_2: Short = 0x4E1F
private const val DATA_TYPE_DTS_HD = 0x11
/** The largest multiple of 16, minus the header, of which the length fits in 16 bits. */
private const val MAX_PAYLOAD_SIZE = 0xFFF8

/** The ratio between the sample rate of the output, that has 8 channels of 16 bits, and that of the audio. */
internal const val DTS_HD_OUTPUT_RATE_FACTOR = 4
internal const val DTS_HD_OUTPUT_FRAME_SIZE = 8 * 2

private val DTS_HD_START_CODE = byteArrayOf(0x01, 0, 0, 0, 0, 0, 0, 0, 0xFE.toByte(), 0xFE.toByte())

/** The start code and two bytes for the size. */
private const val DTS_HD_PREFIX_SIZE = 12

/**
 * Packs DTS-HD into bursts for HDMI, as specified in IEC 61937-5 (DTS type IV). The bursts are sent as a signal with 8 channels and 4 times
 * the sample rate, which is large enough for DTS-HD Master Audio and DTS:X.
 */
internal class DtsHdIec61937Packer {
	private var output = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)

	/**
	 * Pack all DTS-HD frames between the position and the limit of [input], which are not changed. The returned buffer is used again for
	 * the next call.
	 *
	 * @return null if the input doesn't start with a DTS frame.
	 */
	fun pack(input: ByteBuffer): ByteBuffer? {
		val data = input.duplicate().order(ByteOrder.BIG_ENDIAN)
		val frames = data.readFrames()
		if (frames.isEmpty()) return null

		val size = frames.sumOf { it.burstSize }
		if (output.capacity() < size) output = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
		output.clear()
		for (frame in frames) output.putBurst(data, frame)
		output.flip()
		return output
	}

	private class Frame(val start: Int, val coreSize: Int, val size: Int, samples: Int) {
		val burstSize = samples * DTS_HD_OUTPUT_RATE_FACTOR * DTS_HD_OUTPUT_FRAME_SIZE

		/** The repetition period of the burst, which is specified in frames of 2 channels: 512 is 0, 1024 is 1 and so on. */
		val subtype = when (burstSize / 4) {
			512 -> 0
			1024 -> 1
			2048 -> 2
			4096 -> 3
			8192 -> 4
			16384 -> 5
			else -> null
		}

		fun fits(size: Int) = DTS_HD_PREFIX_SIZE + size <= min(burstSize - BURST_HEADER_SIZE, MAX_PAYLOAD_SIZE)
	}

	/** Read the frames, up to the first data that isn't a complete frame. */
	private fun ByteBuffer.readFrames(): List<Frame> {
		val frames = mutableListOf<Frame>()
		var frame = readFrame(position())
		while (frame != null) {
			frames += frame
			frame = readFrame(frame.start + frame.size)
		}
		return frames
	}

	private fun ByteBuffer.readFrame(start: Int): Frame? {
		val samples = getCoreSamples(start) ?: return null
		val coreSize = getCoreSize(start)
		var end = start + coreSize
		if (coreSize < MIN_CORE_SIZE || end > limit()) return null

		// A frame can have more than one extension
		while (true) {
			val extensionSize = getExtensionSize(end) ?: break
			end += extensionSize
		}
		return Frame(start, coreSize, end - start, samples).takeIf { it.subtype != null && it.fits(coreSize) }
	}

	private fun ByteBuffer.getCoreSamples(start: Int): Int? {
		if (limit() - start < MIN_CORE_SIZE || getInt(start) != SYNC_WORD_CORE) return null
		return ((getShort(start + 4).toInt() shr 2 and 0x7F) + 1) * SAMPLES_PER_BLOCK
	}

	private fun ByteBuffer.getCoreSize(start: Int) = (getInt(start + 4) shr 4 and 0x3FFF) + 1

	private fun ByteBuffer.getExtensionSize(start: Int): Int? {
		if (limit() - start < MIN_EXTENSION_HEADER_SIZE || getInt(start) != SYNC_WORD_EXTENSION) return null
		// Skip the sync word and user defined bits, the header has a different size for large frames
		val header = getInt(start + 5)
		val isLarge = header shr 29 and 1 != 0
		val size = if (isLarge) (header and 0x1FFFF shl 3 or (get(start + 9).toInt() shr 5 and 0x7)) + 1
		else (header shr 5 and 0xFFFF) + 1
		return size.takeIf { it in MIN_EXTENSION_HEADER_SIZE..limit() - start }
	}

	private fun ByteBuffer.putBurst(data: ByteBuffer, frame: Frame) {
		val start = position()
		// The core always fits, so use only that when the frame is too large
		val size = if (frame.fits(frame.size)) frame.size else frame.coreSize
		val payloadSize = DTS_HD_PREFIX_SIZE + size

		putShort(BURST_SYNC_1)
		putShort(BURST_SYNC_2)
		putShort((DATA_TYPE_DTS_HD or (checkNotNull(frame.subtype) shl 8)).toShort())
		putShort(((payloadSize + 8 + 15 and 15.inv()) - 8).toShort())

		// The payload has big endian words
		order(ByteOrder.BIG_ENDIAN)
		val payload = position()
		put(DTS_HD_START_CODE)
		putShort(size.toShort())
		put(data.duplicate().apply { limit(frame.start + size).position(frame.start) })
		if (payloadSize % 2 != 0) put(0)
		order(ByteOrder.LITTLE_ENDIAN)
		for (i in payload until position() step 2) putShort(i, java.lang.Short.reverseBytes(getShort(i)))

		while (position() < start + frame.burstSize) putShort(0)
	}
}
