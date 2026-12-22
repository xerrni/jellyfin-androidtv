@file:Suppress("MagicNumber")

package org.jellyfin.playback.media3.exoplayer.video

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

private const val OBU_TYPE_METADATA = 5
private const val OBU_TRAILING_BITS = 0x80
private const val RPU_TRAILER = 0x80
private const val MAX_RPU_SIZE = 0xFFFF

/**
 * Start of a metadata OBU with Dolby Vision metadata: the metadata type (ITU-T T.35), country code, provider code and provider
 * oriented code.
 */
private val DOLBY_VISION_HEADER = byteArrayOf(0x04, 0xB5.toByte(), 0x00, 0x3B, 0x00, 0x00, 0x08, 0x00)

/**
 * The first byte of the metadata (RPU) in HEVC. It isn't used in AV1.
 */
private const val RPU_PREFIX: Byte = 0x19

/**
 * Corrects the Dolby Vision metadata (RPU) in AV1 samples.
 *
 * The metadata must be in an EMDF container, but some encoders wrote it in the same way as for HEVC. Decoders don't recognize that and
 * play the video as HDR10.
 */
internal class DolbyVisionAv1MetadataWrapper {
	/**
	 * Change the sample between the position and the limit of [data], which can become larger. The sample is unchanged if it already
	 * has correct metadata, no metadata or when the result doesn't fit in the buffer. It can have metadata for more than one frame.
	 */
	fun process(data: ByteBuffer) {
		val sample = data.duplicate()
		while (sample.remaining() >= 2) {
			val start = sample.position()
			val header = sample.get().toInt()
			val hasExtension = header and 0x04 != 0
			val hasSize = header and 0x02 != 0
			if (!hasSize) return
			val extension = if (hasExtension) sample.get() else null
			val size = sample.readLeb128()
			if (size !in 0..sample.remaining()) return

			val end = sample.position() + size
			val isMetadata = header shr 3 and 0x0F == OBU_TYPE_METADATA
			val rpu = if (isMetadata) ByteArray(size).also(sample::get).getUnwrappedRpu() else null
			sample.position(end)

			if (rpu != null) {
				val replacement = createMetadataObu(rpu, extension)
				if (!data.replace(start, end, replacement)) return
				sample.limit(data.limit())
				sample.position(start + replacement.size)
			}
		}
	}

	private fun ByteBuffer.replace(start: Int, end: Int, replacement: ByteArray): Boolean {
		val sampleStart = position()
		val newLimit = limit() - (end - start) + replacement.size
		if (newLimit > capacity()) return false

		val rest = ByteArray(limit() - end)
		position(end)
		get(rest)
		limit(newLimit)
		position(start)
		put(replacement)
		put(rest)
		position(sampleStart)
		return true
	}

	private fun ByteBuffer.readLeb128(): Int {
		var value = 0L
		for (shift in 0..49 step 7) {
			if (!hasRemaining()) return -1
			val byte = get().toInt()
			value = value or (byte.toLong() and 0x7F shl shift)
			if (byte and 0x80 == 0) return if (value <= Int.MAX_VALUE) value.toInt() else -1
		}
		return -1
	}

	/**
	 * Get the metadata without prefix if it isn't in a container.
	 */
	private fun ByteArray.getUnwrappedRpu(): ByteArray? {
		val start = DOLBY_VISION_HEADER.size
		if (size <= start || this[start] != RPU_PREFIX) return null
		if (!DOLBY_VISION_HEADER.indices.all { this[it] == DOLBY_VISION_HEADER[it] }) return null

		// The payload ends with the last byte of the metadata and the trailing bits of the OBU
		val obuEnd = indexOfLast { it != 0.toByte() }
		val rpuEnd = (obuEnd - 1 downTo start).firstOrNull { this[it] != 0.toByte() } ?: return null
		if (this[obuEnd] != OBU_TRAILING_BITS.toByte() || this[rpuEnd] != RPU_TRAILER.toByte()) return null

		return copyOfRange(start + 1, rpuEnd + 1).takeIf { it.size <= MAX_RPU_SIZE }
	}

	private fun createMetadataObu(rpu: ByteArray, extension: Byte?): ByteArray {
		val container = BitWriter(rpu.size + 16).apply {
			write(0, 2) // emdf_version
			write(6, 3) // key_id
			write(31, 5) // emdf_payload_id
			write(0b001101_000010, 12) // emdf_payload_id_ext, 225
			write(0, 4) // smploffste, duratione, groupide, codecdatae
			write(1, 1) // discard_unknown_payload
			if (rpu.size > 0xFF) write(((rpu.size shr 8) - 1 shl 1 or 1).toLong(), 9) // emdf_payload_size, high byte
			write((rpu.size and 0xFF shl 1).toLong(), 9) // emdf_payload_size, low byte
			rpu.forEach { write(it.toLong(), 8) }
			write(0, 5) // emdf_payload_id, end of the container
			write(1, 2) // protection_length_primary
			write(0, 2) // protection_length_secondary
			write(0, 8) // protection_bits_primary
			align(true)
		}.toByteArray()

		val payload = DOLBY_VISION_HEADER + container + OBU_TRAILING_BITS.toByte()
		return ByteArrayOutputStream(payload.size + 5).apply {
			write(OBU_TYPE_METADATA shl 3 or (if (extension != null) 0x04 else 0) or 0x02)
			if (extension != null) write(extension.toInt())
			var size = payload.size
			while (size > 0x7F) {
				write(size and 0x7F or 0x80)
				size = size shr 7
			}
			write(size)
			write(payload)
		}.toByteArray()
	}
}
