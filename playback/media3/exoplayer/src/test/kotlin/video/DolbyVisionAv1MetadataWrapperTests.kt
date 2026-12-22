package org.jellyfin.playback.media3.exoplayer.video

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer

class DolbyVisionAv1MetadataWrapperTests : FunSpec({
	fun hex(value: String) = value.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

	/** Bits of the container around the metadata, the same as in files written by dovi_tool and ffmpeg. */
	fun container(sizeBits: String, rpu: ByteArray): ByteArray {
		val bits = "00" + "110" + "11111" + "00110" + "1" + "00001" + "0" + "0000" + "1" + sizeBits +
			rpu.joinToString("") { it.toUByte().toString(2).padStart(8, '0') } + "00000" + "01" + "00" + "00000000"
		return bits.padEnd((bits.length + 7) / 8 * 8, '1').chunked(8).map { it.toInt(2).toByte() }.toByteArray()
	}

	fun obu(header: Int, payload: ByteArray): ByteArray {
		val size = if (payload.size < 128) byteArrayOf(payload.size.toByte())
		else byteArrayOf((payload.size and 0x7F or 0x80).toByte(), (payload.size shr 7).toByte())
		return byteArrayOf(header.toByte()) + size + payload
	}

	fun process(sample: ByteArray, space: Int = 100): ByteArray {
		// The sample doesn't have to start at the beginning of the buffer
		val buffer = ByteBuffer.allocateDirect(4 + sample.size + space)
		buffer.position(4)
		buffer.put(sample)
		buffer.limit(buffer.position())
		buffer.position(4)
		DolbyVisionAv1MetadataWrapper().process(buffer)
		buffer.position() shouldBe 4
		return ByteArray(buffer.remaining()).also(buffer::get)
	}

	val dolbyVision = hex("04 B5 003B 00000800")
	val trailingBits = hex("80")
	val temporalDelimiter = hex("12 00")
	val hdr10Plus = obu(0x2A, hex("04 B5 003C 0001 04 01 80"))
	val frame = obu(0x32, ByteArray(300) { it.toByte() })
	val rpu = hex("08 09 08 40 61 00 00 01 80")
	val unwrapped = obu(0x2A, dolbyVision + hex("19") + rpu + trailingBits)
	val wrapped = obu(0x2A, dolbyVision + container("00001001" + "0", rpu) + trailingBits)

	test("The container starts with the bytes that decoders look for") {
		process(unwrapped).copyOfRange(10, 13) shouldBe hex("37 CD 08")
	}

	test("Metadata without container is wrapped") {
		process(temporalDelimiter + hdr10Plus + unwrapped + frame) shouldBe temporalDelimiter + hdr10Plus + wrapped + frame
	}

	test("Metadata with more than 255 bytes is wrapped") {
		val large = ByteArray(0x234) { 1 } + hex("80")
		process(temporalDelimiter + obu(0x2A, dolbyVision + hex("19") + large + trailingBits) + frame) shouldBe
			temporalDelimiter + obu(0x2A, dolbyVision + container("00000001" + "1" + "00110101" + "0", large) + trailingBits) + frame
	}

	test("Metadata of all frames in the sample is wrapped") {
		process(temporalDelimiter + unwrapped + frame + unwrapped + frame) shouldBe temporalDelimiter + wrapped + frame + wrapped + frame
	}

	test("The extension of the OBU is kept") {
		fun extended(obu: ByteArray) = hex("2E 28") + obu.copyOfRange(1, obu.size)
		process(temporalDelimiter + extended(unwrapped) + frame) shouldBe temporalDelimiter + extended(wrapped) + frame
	}

	test("A size with more bytes than required is supported") {
		val payload = dolbyVision + hex("19") + rpu + trailingBits
		val padded = hex("2A") + (payload.size or 0x80).toByte() + hex("80 80 80 80 80 00") + payload
		process(temporalDelimiter + padded + frame) shouldBe temporalDelimiter + wrapped + frame
	}

	test("Zeros after the metadata are removed") {
		val sample = temporalDelimiter + obu(0x2A, dolbyVision + hex("19") + rpu + hex("00 00 80 00")) + frame
		process(sample) shouldBe temporalDelimiter + wrapped + frame
	}

	test("Metadata around the limits of the size fields is wrapped") {
		fun metadata(size: Int) = ByteArray(size - 1) { 1 } + hex("80")
		mapOf(110 to "01101110" + "0", 255 to "11111111" + "0", 256 to "00000000" + "1" + "00000000" + "0").forEach { (size, bits) ->
			process(obu(0x2A, dolbyVision + hex("19") + metadata(size) + trailingBits)) shouldBe
				obu(0x2A, dolbyVision + container(bits, metadata(size)) + trailingBits)
		}
	}

	test("Other samples are unchanged") {
		listOf(
			byteArrayOf(),
			temporalDelimiter,
			temporalDelimiter + frame,
			temporalDelimiter + hdr10Plus + frame,
			temporalDelimiter + wrapped + frame,
			// No size
			hex("10") + unwrapped,
			// Size is larger than the sample
			unwrapped.copyOf(unwrapped.size - 1),
			hex("2A FF FF FF FF FF"),
			hex("2A FF FF FF FF FF FF FF 7F 00"),
			hex("2E 00"),
			// The metadata doesn't have the last byte
			temporalDelimiter + obu(0x2A, dolbyVision + hex("19 08 09 01 80")) + frame,
			temporalDelimiter + obu(0x2A, dolbyVision + hex("19")) + frame,
		).forEach { sample -> process(sample) shouldBe sample }
	}

	test("The sample is unchanged when the buffer is too small") {
		val sample = temporalDelimiter + unwrapped + frame
		process(sample, space = 0) shouldBe sample
		process(sample, space = wrapped.size - unwrapped.size) shouldBe temporalDelimiter + wrapped + frame
	}
})
