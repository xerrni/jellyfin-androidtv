package org.jellyfin.playback.media3.exoplayer.video

import androidx.media3.common.util.Util
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer

private const val COEFFICIENT_BITS = 23

private fun u(value: Long, bits: Int) = (bits - 1 downTo 0).joinToString("") { (value shr it and 1).toString() }
private fun ue(value: Long) = (value + 1).toString(2).let { "0".repeat(it.length - 1) + it }
private fun coefficient(integer: Long, fraction: Long = 0) = ue(integer) + u(fraction, COEFFICIENT_BITS)
private fun String.aligned() = padEnd(Util.ceilDivide(length, Byte.SIZE_BITS) * Byte.SIZE_BITS, '0')
private fun String.toBytes() = aligned().chunked(Byte.SIZE_BITS).map { it.toInt(2).toByte() }.toByteArray()

private fun createHeader(enhancementLayer: Boolean, previousMapping: Boolean = false) =
	u(25, 8) + u(2, 6) + u(18, 11) + u(1, 4) + u(0, 4) + "1" + "0" + u(0, 2) + ue(23) + u(1, 2) + "0" +
		ue(2) + ue(2) + ue(4) + "0" + "000" + (if (enhancementLayer) "10" else "01") + "1" + (if (previousMapping) "1" + ue(0) else "0")

private val mappingIds = ue(0).repeat(3)
private val curves = (ue(1) + u(0, 10) + u(512, 10) + u(1023, 10)) + (ue(0) + u(0, 10) + u(1023, 10)).repeat(2)
private val parameters =
	(ue(0) + ue(1) + coefficient(0, 1) + coefficient(1, 2) + coefficient(2, 3)) + (ue(0) + ue(0) + "0" + coefficient(0, 4) + coefficient(1)) +
		(ue(1) + u(0, 2) + coefficient(5, 6).repeat(8)) +
		(ue(1) + u(2, 2) + coefficient(7, 8).repeat(22))
private val identityMapping = (ue(0) + u(0, 10) + u(1023, 10)).repeat(3) + ue(0).repeat(2) +
	(ue(0) + ue(0) + "0" + coefficient(0) + coefficient(1)).repeat(3)
private val enhancementLayerMethod = "000" + u(0, 10) + u(1023, 10)
private val fullEnhancementLayer = (u(512, 10) + coefficient(0, 1048576) + coefficient(0, 2048) + coefficient(0)).repeat(3)
private val minimalEnhancementLayer = (u(0, 10) + coefficient(1) + coefficient(0) + coefficient(0)).repeat(3)

private val signal = u(65535, 16) + u(0, 16) + u(0, 16) + u(0, 32) + u(12, 5)
private val source = u(0, 2) + u(1, 2) + u(7, 12) + u(3079, 12) + u(42, 10)
private val profile81Color = listOf(9574, 0, 13802, 9574, -1540, -5348, 9574, 17610, 0).joinToString("") { u(it.toLong(), 16) } +
	listOf(16777216L, 134217728L, 134217728L).joinToString("") { u(it, 32) } +
	listOf(7222, 8771, 390, 2654, 12430, 1300, 0, 422, 15962).joinToString("") { u(it.toLong(), 16) }

/** The color metadata with two extension blocks, which start at a whole byte. */
private fun String.withColorMetadata(color: String, colorSpace: Long) =
	(this + ue(0) + ue(0) + ue(1) + color + signal + u(colorSpace, 2) + source + ue(2)).aligned() +
		(ue(5) + u(1, 8) + u(0x123456789A, 40)) + (ue(1) + u(2, 8) + u(0xBC, 8))

private fun createRpu(bits: String): ByteArray {
	val payload = bits.toBytes()
	val rpu = payload + u(Util.crc32(payload, 1, payload.size, -1).toLong(), 32).toBytes() + 0x80.toByte()
	val escaped = mutableListOf<Byte>()
	for (byte in rpu) {
		if (escaped.takeLast(2) == listOf<Byte>(0, 0) && byte in 0..3) escaped += 3
		escaped += byte
	}
	return byteArrayOf(0x7C, 1) + escaped
}

private fun createProfile7Rpu(enhancementLayer: String) = createRpu(
	(createHeader(true) + mappingIds + curves + enhancementLayerMethod + ue(0) + ue(0) + parameters + enhancementLayer)
		.withColorMetadata(u(1, 384), 1)
)

class DolbyVisionEnhancementLayerRemoverTests : FunSpec({
	val startCode = byteArrayOf(0, 0, 1)
	val baseLayer = startCode + byteArrayOf(0x02, 1, 10, 11, 12)
	val enhancementLayer = startCode + byteArrayOf(0x7E, 1, 0x02, 1, 20, 21)
	val profile7Rpu = createProfile7Rpu(fullEnhancementLayer)
	val profile81Rpu = createRpu((createHeader(false) + mappingIds + identityMapping).withColorMetadata(profile81Color, 0))

	fun process(convertMetadata: Boolean, sample: ByteArray, space: Int = 10): ByteArray {
		// The sample doesn't have to start at the beginning of the buffer
		val buffer = ByteBuffer.allocateDirect(4 + sample.size + space).apply {
			position(4)
			put(sample)
			limit(position())
			position(4)
		}
		DolbyVisionEnhancementLayerRemover(convertMetadata).process(buffer)
		buffer.position() shouldBe 4
		return ByteArray(buffer.remaining()).also(buffer::get)
	}

	test("Metadata for a full enhancement layer doesn't keep the curves") {
		convertDolbyVisionRpuToProfile81(profile7Rpu) shouldBe profile81Rpu
	}

	test("Metadata for a minimal enhancement layer keeps the curves") {
		convertDolbyVisionRpuToProfile81(createProfile7Rpu(minimalEnhancementLayer)) shouldBe createRpu(
			(createHeader(false) + mappingIds + curves + ue(0) + ue(0) + parameters).withColorMetadata(profile81Color, 0)
		)
	}

	test("Metadata without parameters for the enhancement layer keeps the curves") {
		val mapping = mappingIds + curves + ue(0) + ue(0) + parameters
		convertDolbyVisionRpuToProfile81(createRpu((createHeader(false) + mapping).withColorMetadata(u(1, 384), 1))) shouldBe
			createRpu((createHeader(false) + mapping).withColorMetadata(profile81Color, 0))
	}

	test("Metadata that uses the previous mapping is converted") {
		convertDolbyVisionRpuToProfile81(createRpu(createHeader(true, previousMapping = true).withColorMetadata(u(1, 384), 1))) shouldBe
			createRpu(createHeader(false, previousMapping = true).withColorMetadata(profile81Color, 0))
	}

	test("Short metadata is converted") {
		// No color metadata and the previous mapping
		val header = createHeader(true).dropLast(2)
		val withoutColor = "0" + "1" + ue(0)
		convertDolbyVisionRpuToProfile81(createRpu(header + withoutColor)) shouldBe
			createRpu(createHeader(false).dropLast(2) + withoutColor)
	}

	test("Zero bytes after the metadata are ignored") {
		convertDolbyVisionRpuToProfile81(profile7Rpu + byteArrayOf(0, 0)) shouldBe profile81Rpu
	}

	test("Invalid metadata is not converted") {
		convertDolbyVisionRpuToProfile81(byteArrayOf()) shouldBe null
		convertDolbyVisionRpuToProfile81(byteArrayOf(0x7C, 1)) shouldBe null
		convertDolbyVisionRpuToProfile81(ByteArray(100)) shouldBe null
		convertDolbyVisionRpuToProfile81(profile7Rpu.copyOf(profile7Rpu.size / 2)) shouldBe null
		convertDolbyVisionRpuToProfile81(profile7Rpu.clone().also { it[60] = (it[60] + 1).toByte() }) shouldBe null
		// More than one partition
		val curvesHeader = createHeader(true) + mappingIds + curves + enhancementLayerMethod
		convertDolbyVisionRpuToProfile81(
			createRpu((curvesHeader + ue(1) + ue(0) + parameters + fullEnhancementLayer).withColorMetadata(u(1, 384), 1))
		) shouldBe null
		// A number that doesn't fit in an integer
		val largeOrder = (ue(0) + ue(0xFFFFFFFE)).repeat(4)
		convertDolbyVisionRpuToProfile81(
			createRpu((curvesHeader + ue(0) + ue(0) + largeOrder + fullEnhancementLayer).withColorMetadata(u(1, 384), 1))
		) shouldBe null
		// The metadata ends too early
		convertDolbyVisionRpuToProfile81(createRpu(curvesHeader)) shouldBe null
	}

	test("The enhancement layer is removed and the metadata is converted") {
		process(true, baseLayer + baseLayer + enhancementLayer + startCode + profile7Rpu) shouldBe
			baseLayer + baseLayer + startCode + profile81Rpu
		process(true, baseLayer + startCode + profile7Rpu + enhancementLayer + baseLayer) shouldBe
			baseLayer + startCode + profile81Rpu + baseLayer
	}

	test("Metadata can become larger") {
		// All bits of the replaced color conversion are one, so only the result needs bytes that prevent start codes
		val rpu = createRpu(createHeader(true, previousMapping = true).withColorMetadata("1".repeat(384), 1))
		val converted = createRpu(createHeader(false, previousMapping = true).withColorMetadata(profile81Color, 0))
		(converted.size > rpu.size) shouldBe true

		process(true, baseLayer + startCode + rpu + enhancementLayer + baseLayer) shouldBe
			baseLayer + startCode + converted + baseLayer
		// Removed when there is no space in the buffer
		process(true, startCode + rpu + baseLayer, space = 0) shouldBe baseLayer
	}

	test("The enhancement layer and the metadata are removed from a sample with long start codes") {
		val zero = byteArrayOf(0)
		process(false, zero + baseLayer + zero + enhancementLayer + zero + startCode + profile7Rpu) shouldBe zero + baseLayer + zero
	}

	test("The enhancement layer and the metadata are removed") {
		process(false, baseLayer + enhancementLayer + startCode + profile7Rpu) shouldBe baseLayer
	}

	test("Invalid metadata is removed") {
		process(true, baseLayer + startCode + profile7Rpu.copyOf(profile7Rpu.size - 1)) shouldBe baseLayer
	}

	test("Samples without enhancement layer are unchanged") {
		listOf(
			byteArrayOf(),
			byteArrayOf(0, 0),
			startCode,
			byteArrayOf(1, 2, 3, 4),
			byteArrayOf(0) + baseLayer + byteArrayOf(0) + baseLayer,
		).forEach { sample -> process(true, sample) shouldBe sample }
	}
})
