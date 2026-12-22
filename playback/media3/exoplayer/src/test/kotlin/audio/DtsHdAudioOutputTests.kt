package org.jellyfin.playback.media3.exoplayer.audio

import androidx.media3.exoplayer.audio.AudioOutput
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.nio.ByteBuffer

class DtsHdAudioOutputTests : FunSpec({
	/** A DTS core of 100 bytes with 512 samples. */
	fun frame(): ByteBuffer = ByteBuffer.allocateDirect(100).apply {
		putInt(0x7FFE8001)
		putInt(0xFC3C0630.toInt())
		position(0)
	}

	/** An output that takes at most [space] bytes for each write. */
	fun output(space: Int, written: MutableList<Int> = mutableListOf()) = mockk<AudioOutput>(relaxed = true) {
		every { write(any(), any(), any()) } answers {
			val buffer = firstArg<ByteBuffer>()
			val size = minOf(space, buffer.remaining())
			buffer.position(buffer.position() + size)
			written += size
			!buffer.hasRemaining()
		}
	}

	test("The input is only consumed when all packed audio is written") {
		val written = mutableListOf<Int>()
		val output = DtsHdAudioOutput(output(20_000, written), 48_000, 192_000)
		val buffer = frame()

		output.write(buffer, 1, 0) shouldBe false
		buffer.remaining() shouldBe 100
		output.write(buffer, 1, 0) shouldBe true
		buffer.remaining() shouldBe 0
		written shouldBe listOf(20_000, 12_768)
	}

	test("The rest of a frame is dropped after a flush") {
		val written = mutableListOf<Int>()
		val output = DtsHdAudioOutput(output(20_000, written), 48_000, 192_000)

		output.write(frame(), 1, 0) shouldBe false
		output.flush()
		output.write(frame(), 1, 0) shouldBe false
		written shouldBe listOf(20_000, 20_000)
	}

	test("Audio without a core is an error") {
		val output = DtsHdAudioOutput(output(20_000), 48_000, 192_000)
		shouldThrow<AudioOutput.WriteException> { output.write(ByteBuffer.allocateDirect(100), 1, 0) }.isRecoverable shouldBe false
	}

	test("The volume can only be muted") {
		val upstream = output(20_000)
		val output = DtsHdAudioOutput(upstream, 48_000, 192_000)

		output.setVolume(0.3f)
		verify { upstream.setVolume(1f) }
		output.setVolume(0f)
		verify { upstream.setVolume(0f) }
	}

	test("The buffer size is in bytes of encoded audio") {
		val upstream = output(20_000)
		// Half a second
		every { upstream.bufferSizeInFrames } returns 96_000
		val output = DtsHdAudioOutput(upstream, 48_000, 192_000)

		output.sampleRate shouldBe 48_000
		// Half a second at the highest bitrate of DTS-HD, 18 Mbps
		output.bufferSizeInFrames shouldBe 1_125_000
	}
})
