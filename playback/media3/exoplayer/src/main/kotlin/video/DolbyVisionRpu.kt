@file:Suppress("MagicNumber")

package org.jellyfin.playback.media3.exoplayer.video

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.container.NalUnitUtil
import java.io.ByteArrayOutputStream

private const val NAL_HEADER_SIZE = 2
private const val RPU_PREFIX = 25
private const val RPU_TRAILER = 0x80
private const val RPU_TRAILER_SIZE = 5
private const val RPU_MIN_SIZE = 7
private const val EMULATION_PREVENTION_BYTE = 3
private const val CRC_INITIAL = -1
private const val COMPONENTS = 3
private const val MAX_PIECES = 8
private const val MMR_COEFFICIENTS = 7
private const val MMR_MAX_ORDER = 3
private const val MIN_EXTENSION_BITS = 16

/**
 * The color conversion of a profile 8.1 RPU: the YCbCr to RGB coefficients (16 bits), offsets (32 bits) and the RGB to LMS
 * coefficients (16 bits) of BT.2020.
 */
private val PROFILE_81_YCC_TO_RGB = intArrayOf(9574, 0, 13802, 9574, -1540, -5348, 9574, 17610, 0)
private val PROFILE_81_YCC_TO_RGB_OFFSETS = intArrayOf(16777216, 134217728, 134217728)
private val PROFILE_81_RGB_TO_LMS = intArrayOf(7222, 8771, 390, 2654, 12430, 1300, 0, 422, 15962)

/**
 * Convert the Dolby Vision metadata (RPU) NAL unit of a profile 7 video to profile 8.1, which has no enhancement layer.
 *
 * The names of the syntax elements are those of the ETSI GS CCM 001 specification. The conversion follows the "convert to 8.1" mode of
 * dovi_tool. Returns null when the metadata is invalid or uses a feature that Dolby Vision video doesn't use in practice.
 *
 * @param nalUnit The NAL unit with its header and without start code.
 */
@OptIn(UnstableApi::class)
internal fun convertDolbyVisionRpuToProfile81(nalUnit: ByteArray): ByteArray? {
	if (nalUnit.size < RPU_MIN_SIZE) return null

	val rpu = nalUnit.copyOfRange(NAL_HEADER_SIZE, nalUnit.size)
	var size = NalUnitUtil.unescapeStream(rpu, rpu.size)
	while (size > 0 && rpu[size - 1] == 0.toByte()) size--
	if (size < RPU_MIN_SIZE || rpu[0].toInt() != RPU_PREFIX || rpu[size - 1] != RPU_TRAILER.toByte()) return null

	val reader = BitReader(rpu)
	val end = size - RPU_TRAILER_SIZE
	reader.position = end * Byte.SIZE_BITS
	if (reader.read(Int.SIZE_BITS).toInt() != Util.crc32(rpu, 1, end, CRC_INITIAL)) return null
	reader.position = 0

	val writer = BitWriter(size)
	val converted = RpuConverter(reader, writer, end * Byte.SIZE_BITS).convert()
	if (!converted || reader.position > end * Byte.SIZE_BITS) return null

	writer.align()
	val payload = writer.toByteArray()
	writer.write(Util.crc32(payload, 1, payload.size, CRC_INITIAL).toLong(), Int.SIZE_BITS)
	writer.write(RPU_TRAILER.toLong(), Byte.SIZE_BITS)

	return nalUnit.copyOf(NAL_HEADER_SIZE) + writer.toByteArray().escaped()
}

/**
 * Add the bytes that prevent start codes inside a NAL unit.
 */
private fun ByteArray.escaped(): ByteArray {
	val result = ByteArrayOutputStream(size)
	var zeros = 0
	for (byte in this) {
		if (zeros == 2 && byte in 0..EMULATION_PREVENTION_BYTE) {
			result.write(EMULATION_PREVENTION_BYTE)
			zeros = 0
		}
		result.write(byte.toInt())
		zeros = if (byte == 0.toByte()) zeros + 1 else 0
	}
	return result.toByteArray()
}

/**
 * Copies the metadata from [reader] to [writer] without the parts for the enhancement layer.
 */
private class RpuConverter(
	private val reader: BitReader,
	private val writer: BitWriter,
	private val end: Int,
) {
	private var baseLayerBits = 0
	private var enhancementLayerBits = 0
	private var coefficientBits = 0
	private var compressedColorMetadata = false
	private var hasColorMetadata = false
	private var hasMapping = false
	private var hasResidual = false

	fun convert(): Boolean {
		if (!convertHeader()) return false
		if (hasMapping && !convertMapping()) return false
		if (hasColorMetadata) convertColorMetadata()

		return true
	}

	private fun copy(bits: Int) = reader.read(bits).also { writer.write(it, bits) }
	private fun copyUe() = reader.readUe().also(writer::writeUe)

	private fun convertHeader(): Boolean {
		copy(8) // rpu_nal_prefix
		val type = copy(6)
		val format = copy(11).toInt()
		copy(4 + 4) // vdr_rpu_profile, vdr_rpu_level
		val hasSequenceInfo = copy(1) == 1L
		copy(1) // chroma_resampling_explicit_filter_flag
		val hasFixedPointCoefficients = copy(2) == 0L
		if (type != 2L || format and 0x700 != 0) return false
		if (!hasSequenceInfo || !hasFixedPointCoefficients) return false

		coefficientBits = copyUe().toInt()
		copy(2 + 1) // vdr_rpu_normalized_idc, bl_video_full_range_flag
		baseLayerBits = copyUe().toInt() + 8
		enhancementLayerBits = (copyUe() and 0xFF).toInt() + 8 // The higher bits are ext_mapping_idc
		copyUe() // vdr_bit_depth_minus8
		copy(1) // spatial_resampling_filter_flag
		compressedColorMetadata = copy(3) == 1L
		reader.skip(1)
		writer.write(0, 1) // el_spatial_resampling_filter_flag
		hasResidual = reader.read(1) == 0L
		writer.write(1, 1) // disable_residual_flag
		hasColorMetadata = copy(1) == 1L
		hasMapping = copy(1) == 0L // use_prev_vdr_rpu_flag
		if (!hasMapping) copyUe() // prev_vdr_rpu_id

		return coefficientBits in 1..Int.SIZE_BITS && baseLayerBits in 8..16 && enhancementLayerBits in 8..16
	}

	private fun convertMapping(): Boolean {
		repeat(3) { copyUe() } // vdr_rpu_id, mapping_color_space, mapping_chroma_format_idc

		val curvesStart = reader.position
		val pieces = IntArray(COMPONENTS) {
			val pivots = reader.readUe().toInt() + 2
			if (pivots !in 2..MAX_PIECES + 1) return false
			reader.skip(pivots * baseLayerBits)
			pivots - 1
		}
		val curvesEnd = reader.position

		if (hasResidual) {
			if (reader.read(3) != 0L) return false // nlq_method_idc
			reader.skip(2 * baseLayerBits) // nlq_pred_pivot_value
		}
		if (reader.readUe() != 0L || reader.readUe() != 0L) return false // num_x_partitions_minus1, num_y_partitions_minus1

		val parametersStart = reader.position
		if (!pieces.all { count -> (0 until count).all { skipMappingParameters() } }) return false
		val parametersEnd = reader.position

		// The curves of a full enhancement layer need its residual, the picture is wrong when only the curves are applied
		if (!hasResidual || readMinimalEnhancementLayer()) {
			writer.copy(reader, curvesStart, curvesEnd)
			repeat(2) { writer.writeUe(0) } // num_x_partitions_minus1, num_y_partitions_minus1
			writer.copy(reader, parametersStart, parametersEnd)
		} else {
			writeIdentityMapping()
		}

		return true
	}

	private fun skipCoefficients(count: Int) = repeat(count) {
		reader.readUe()
		reader.skip(coefficientBits)
	}

	private fun skipMappingParameters(): Boolean {
		when (reader.readUe()) {
			// Polynomial
			0L -> {
				val order = reader.readUe().toInt() + 1
				val linearInterpolation = order == 1 && reader.read(1) == 1L
				if (order > 2 || linearInterpolation) return false
				skipCoefficients(order + 1)
			}

			// Multivariate multiple regression
			1L -> {
				val order = reader.read(2).toInt() + 1
				if (order > MMR_MAX_ORDER) return false
				skipCoefficients(1 + order * MMR_COEFFICIENTS)
			}

			else -> return false
		}
		return true
	}

	/**
	 * Read the parameters of the enhancement layer and return whether it is a minimal layer (MEL), which doesn't change the picture.
	 */
	private fun readMinimalEnhancementLayer(): Boolean {
		var minimal = true
		repeat(COMPONENTS) {
			val offset = reader.read(enhancementLayerBits)
			val maximum = reader.readUe() to reader.read(coefficientBits)
			val slope = reader.readUe() to reader.read(coefficientBits)
			val threshold = reader.readUe() to reader.read(coefficientBits)
			minimal = minimal && offset == 0L && maximum == 1L to 0L && slope == 0L to 0L && threshold == 0L to 0L
		}
		return minimal
	}

	private fun writeIdentityMapping() {
		repeat(COMPONENTS) {
			writer.writeUe(0) // num_pivots_minus2
			writer.write(0, baseLayerBits)
			writer.write((1L shl baseLayerBits) - 1, baseLayerBits)
		}
		repeat(2) { writer.writeUe(0) } // num_x_partitions_minus1, num_y_partitions_minus1
		repeat(COMPONENTS) {
			writer.writeUe(0) // mapping_idc
			writer.writeUe(0) // poly_order_minus1
			writer.write(0, 1) // linear_interp_flag
			writer.writeUe(0) // poly_coef_int, signed 0
			writer.write(0, coefficientBits)
			writer.writeUe(1) // poly_coef_int, signed 1
			writer.write(0, coefficientBits)
		}
	}

	private fun convertColorMetadata() {
		repeat(3) { copyUe() } // affected_dm_metadata_id, current_dm_metadata_id, scene_refresh_flag

		if (!compressedColorMetadata) {
			PROFILE_81_YCC_TO_RGB.forEach { writer.write(it.toLong(), 16) }
			PROFILE_81_YCC_TO_RGB_OFFSETS.forEach { writer.write(it.toLong(), 32) }
			PROFILE_81_RGB_TO_LMS.forEach { writer.write(it.toLong(), 16) }
			reader.skip(9 * 16 + 3 * 32 + 9 * 16)
			copy(3 * 16) // signal_eotf, signal_eotf_param0, signal_eotf_param1
			copy(32 + 5) // signal_eotf_param2, signal_bit_depth
			reader.skip(2)
			writer.write(0, 2) // signal_color_space
			copy(2 + 2 + 12 + 12 + 10) // signal_chroma_format, signal_full_range_flag, source_min_pq, source_max_pq, source_diagonal
		}

		convertExtensions()
	}

	/**
	 * Copy the two optional groups of extension blocks. The blocks start at a whole byte, so the rest of the metadata can be copied
	 * after the first one.
	 */
	private fun convertExtensions() {
		repeat(2) { group ->
			if (group > 0 && end - reader.position < MIN_EXTENSION_BITS) return
			val blocks = copyUe()
			if (blocks > 0) {
				reader.align()
				writer.align()
				writer.copy(reader, reader.position, end)
				return
			}
		}
	}
}

/**
 * Reads bits from [data]. All bits after the end are zero.
 */
internal class BitReader(private val data: ByteArray) {
	var position = 0

	fun read(bits: Int): Long {
		var value = 0L
		repeat(bits) {
			val byte = data.getOrElse(position / Byte.SIZE_BITS) { 0 }.toInt()
			value = value shl 1 or (byte shr (Byte.SIZE_BITS - 1 - position % Byte.SIZE_BITS) and 1).toLong()
			position++
		}
		return value
	}

	/**
	 * Read an Exp-Golomb code. Moves after the end when the number doesn't fit in an integer, no element needs that.
	 */
	fun readUe(): Long {
		var zeros = 0
		while (read(1) == 0L) {
			zeros++
			if (zeros == Int.SIZE_BITS - 1) {
				position = maxOf(position, data.size * Byte.SIZE_BITS + 1)
				return 0
			}
		}
		return (1L shl zeros) - 1 + read(zeros)
	}

	fun skip(bits: Int) {
		position += bits
	}

	fun align() {
		position = Util.ceilDivide(position, Byte.SIZE_BITS) * Byte.SIZE_BITS
	}
}

internal class BitWriter(capacity: Int) {
	private var data = ByteArray(capacity)
	private var position = 0

	fun write(value: Long, bits: Int) {
		for (bit in bits - 1 downTo 0) {
			if (position / Byte.SIZE_BITS == data.size) data = data.copyOf(data.size * 2)
			val mask = (value shr bit and 1).toInt() shl (Byte.SIZE_BITS - 1 - position % Byte.SIZE_BITS)
			data[position / Byte.SIZE_BITS] = (data[position / Byte.SIZE_BITS].toInt() or mask).toByte()
			position++
		}
	}

	fun writeUe(value: Long) {
		val length = Long.SIZE_BITS - (value + 1).countLeadingZeroBits()
		write(0, length - 1)
		write(value + 1, length)
	}

	fun copy(reader: BitReader, start: Int, end: Int) {
		val position = reader.position
		reader.position = start
		repeat(end - start) { write(reader.read(1), 1) }
		reader.position = maxOf(position, end)
	}

	fun align(value: Boolean = false) {
		while (position % Byte.SIZE_BITS != 0) write(if (value) 1 else 0, 1)
	}

	fun toByteArray() = data.copyOf(Util.ceilDivide(position, Byte.SIZE_BITS))
}
