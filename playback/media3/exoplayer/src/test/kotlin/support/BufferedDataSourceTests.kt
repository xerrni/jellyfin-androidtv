package org.jellyfin.playback.media3.exoplayer.support

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlin.math.min

class BufferedDataSourceTests : FunSpec({
	class FakeDataSource(private val data: ByteArray, private val maxRead: Int = Int.MAX_VALUE) : DataSource {
		val reads = mutableListOf<Int>()
		var position = 0
		var failAt = Int.MAX_VALUE

		override fun addTransferListener(transferListener: TransferListener) = Unit
		override fun open(dataSpec: DataSpec): Long {
			position = 0
			return data.size.toLong()
		}

		override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
			reads += length
			if (position >= failAt) throw IOException("Connection lost")
			if (position == data.size) return C.RESULT_END_OF_INPUT
			val size = min(min(length, maxRead), data.size - position)
			data.copyInto(buffer, offset, position, position + size)
			position += size
			return size
		}

		override fun getUri(): Uri? = null
		override fun close() = Unit
	}

	fun DataSource.readAll(size: Int): ByteArray {
		var result = ByteArray(0)
		val target = ByteArray(size + 1)
		while (true) {
			val read = read(target, 1, size)
			if (read == C.RESULT_END_OF_INPUT) return result
			result += target.copyOfRange(1, 1 + read)
		}
	}

	val data = ByteArray(150_000) { (it * 31 / 7).toByte() }
	val spec = mockk<DataSpec>()

	test("Small reads return the same data with few reads from the upstream") {
		val upstream = FakeDataSource(data)
		val source = BufferedDataSource(upstream)
		source.open(spec) shouldBe data.size.toLong()
		source.readAll(100) shouldBe data
		// Three times data and the end of the input
		upstream.reads.size shouldBe 4
	}

	test("Data is complete when the upstream returns less than requested") {
		val source = BufferedDataSource(FakeDataSource(data, maxRead = 1000))
		source.open(spec)
		source.readAll(3000) shouldBe data
	}

	test("Large reads don't use the buffer") {
		val upstream = FakeDataSource(data)
		val source = BufferedDataSource(upstream)
		source.open(spec)
		source.readAll(100_000) shouldBe data
		upstream.reads.first() shouldBe 100_000
	}

	test("A large read after a small read starts with the data in the buffer") {
		val source = BufferedDataSource(FakeDataSource(data))
		val target = ByteArray(data.size)
		source.open(spec)
		var position = source.read(target, 0, 10)
		while (position < data.size) position += source.read(target, position, data.size - position)
		target shouldBe data
		source.read(target, 0, 1) shouldBe C.RESULT_END_OF_INPUT
	}

	test("Other functions use the upstream") {
		val upstream = mockk<DataSource>(relaxed = true)
		val headers = mapOf("Content-Type" to listOf("video/x-matroska"))
		every { upstream.responseHeaders } returns headers
		val source = BufferedDataSource.Factory { upstream }.createDataSource()
		val listener = mockk<TransferListener>()
		source.addTransferListener(listener)
		source.responseHeaders shouldBe headers
		source.uri shouldBe upstream.uri
		source.close()
		verify { upstream.addTransferListener(listener) }
		verify { upstream.close() }
	}

	test("Data of the previous position isn't used after opening again") {
		val source = BufferedDataSource(FakeDataSource(data))
		val target = ByteArray(8)
		source.open(spec)
		source.read(target, 0, 8) shouldBe 8
		source.read(target, 0, 8) shouldBe 8
		source.close()
		source.open(spec)
		source.read(target, 0, 8) shouldBe 8
		target shouldBe data.copyOf(8)
	}

	test("Data that was already read is returned before an error") {
		val upstream = FakeDataSource(data).apply { failAt = 1 }
		val source = BufferedDataSource(upstream)
		val target = ByteArray(40_000)
		source.open(spec)
		source.read(target, 0, 40_000) shouldBe 40_000
		source.read(target, 0, 40_000) shouldBe 65_536 - 40_000
		runCatching { source.read(target, 0, 40_000) }.exceptionOrNull()?.message shouldBe "Connection lost"
		// The error doesn't leave old data behind
		runCatching { source.read(target, 0, 40_000) }.exceptionOrNull()?.message shouldBe "Connection lost"
	}

	test("Empty read") {
		val source = BufferedDataSource(FakeDataSource(data))
		source.open(spec)
		source.read(ByteArray(0), 0, 0) shouldBe 0
	}
})
