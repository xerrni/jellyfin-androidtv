package org.jellyfin.playback.media3.exoplayer.audio

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.nio.ByteBuffer

class DtsHdIec61937PackerTests : FunSpec({
	fun hex(value: String) = value.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

	fun bits(value: Int, count: Int) = value.toString(2).padStart(count, '0')

	fun frame(header: String, size: Int): ByteArray {
		val bytes = header.padEnd((header.length + 7) / 8 * 8, '0').chunked(8).map { it.toInt(2).toByte() }.toByteArray()
		return ByteArray(size) { bytes.getOrElse(it) { _ -> it.toByte() } }
	}

	fun core(size: Int, samples: Int = 512) =
		frame(bits(0x7FFE8001, 32) + "1" + "11111" + "0" + bits(samples / 32 - 1, 7) + bits(size - 1, 14), size)

	fun extension(size: Int, large: Boolean = false): ByteArray {
		val sizes = if (large) "1" + bits(20, 12) + bits(size - 1, 20) else "0" + bits(20, 8) + bits(size - 1, 16)
		return frame(bits(0x64582025, 32) + "00000000" + "00" + sizes, size)
	}

	fun pack(data: ByteArray): ByteArray? {
		// The data doesn't have to start at the beginning of the buffer
		val input = ByteBuffer.allocateDirect(data.size + 7)
		input.position(3)
		input.put(data)
		input.limit(input.position())
		input.position(3)
		val output = DtsHdIec61937Packer().pack(input)
		input.position() shouldBe 3
		input.remaining() shouldBe data.size
		return output?.let { ByteArray(it.remaining()).also(it::get) }
	}

	/** The start of a burst with the payload in the original byte order. */
	fun ByteArray.payload(size: Int, start: Int = 0) = ByteArray(size) { this[start + 8 + (it xor 1)] }

	val startCode = hex("01 00 00 00 00 00 00 00 FE FE")

	test("A frame with an extension is packed in one burst") {
		val data = core(2012) + extension(3000)
		val burst = checkNotNull(pack(data))
		// 512 samples at 4 times the rate with 8 channels of 2 bytes
		burst.size shouldBe 32768
		// 5012 + 12 bytes rounded up to 16 with the header included, minus 8
		burst.copyOf(8) shouldBe hex("72F8 1F4E 1104 A813")
		burst.payload(12 + data.size) shouldBe startCode + hex("1394") + data
		burst.drop(8 + 12 + data.size).all { it == 0.toByte() } shouldBe true
	}

	test("The repetition period follows the number of samples") {
		val burst = checkNotNull(pack(core(1006, samples = 256) + extension(500)))
		burst.size shouldBe 16384
		burst[4] shouldBe 0x11
		burst[5] shouldBe 3
	}

	test("Frames with an odd size are padded") {
		val data = core(1000) + extension(501)
		checkNotNull(pack(data)).payload(12 + data.size + 1) shouldBe startCode + hex("05DD") + data + 0
	}

	test("Large and multiple extensions belong to the same frame") {
		val data = core(1000) + extension(9000, large = true) + extension(600)
		val burst = checkNotNull(pack(data))
		burst.size shouldBe 32768
		burst.payload(12 + data.size) shouldBe startCode + hex("2968") + data
	}

	test("Extensions that are too small to be real are ignored") {
		pack(core(1000) + extension(12).also { it[6] = 0; it[7] = 0; it[8] = 0 }) shouldBe pack(core(1000))
	}

	test("Every frame gets a burst") {
		val first = core(1000) + extension(600)
		val second = core(1000) + extension(800)
		val bursts = checkNotNull(pack(first + second))
		bursts.size shouldBe 2 * 32768
		bursts.payload(12 + first.size) shouldBe startCode + hex("0640") + first
		bursts.payload(12 + second.size, start = 32768) shouldBe startCode + hex("0708") + second
	}

	test("Only the core is packed when the frame is too large") {
		val core = core(2012)
		val burst = checkNotNull(pack(core + extension(32000)))
		burst.size shouldBe 32768
		burst.payload(12 + core.size) shouldBe startCode + hex("07DC") + core
	}

	test("The output is used again without old data") {
		val packer = DtsHdIec61937Packer()
		packer.pack(ByteBuffer.wrap(core(1000) + extension(9000)))
		val small = core(1000) + extension(100)
		val output = checkNotNull(packer.pack(ByteBuffer.wrap(small)))
		ByteArray(output.remaining()).also(output::get) shouldBe pack(small)
	}

	test("Data after the last complete frame is ignored") {
		val frame = core(1000) + extension(600)
		pack(frame + ByteArray(20)) shouldBe pack(frame)
		pack(frame + core(1000).copyOf(900)) shouldBe pack(frame)
		pack(core(1000) + extension(600).copyOf(500)) shouldBe pack(core(1000))
	}

	test("Other data and incomplete frames are refused") {
		pack(ByteArray(100)) shouldBe null
		pack(ByteArray(0)) shouldBe null
		pack(core(1000).copyOf(900)) shouldBe null
		pack(core(1000, samples = 384)) shouldBe null
		// A core that is smaller than allowed, and one that is larger than its burst
		pack(core(1000).also { it[5] = 0x3C; it[6] = 0; it[7] = 0x70 }) shouldBe null
		pack(core(16384, samples = 256)) shouldBe null
		pack(core(1000)) shouldNotBe null
	}
})
