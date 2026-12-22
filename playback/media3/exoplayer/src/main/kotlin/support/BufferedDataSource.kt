package org.jellyfin.playback.media3.exoplayer.support

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlin.math.min

private const val BUFFER_SIZE = 64 * 1024

/**
 * Data source that reads ahead when only a few bytes are requested.
 *
 * The Matroska extractor reads the index of a file in pieces of one to eight bytes, and each of them is a separate read from the network
 * stack. Files with a lot of subtitle tracks can have more than 100 000 index entries, which delays the start of the playback.
 */
@OptIn(UnstableApi::class)
class BufferedDataSource(
	private val upstream: DataSource,
) : DataSource {
	class Factory(
		private val upstreamFactory: DataSource.Factory,
	) : DataSource.Factory {
		override fun createDataSource(): DataSource = BufferedDataSource(upstreamFactory.createDataSource())
	}

	// Not every data source is opened, for example those of subtitles that are not selected
	private val buffer by lazy(LazyThreadSafetyMode.NONE) { ByteArray(BUFFER_SIZE) }
	private var position = 0
	private var limit = 0

	override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

	override fun open(dataSpec: DataSpec): Long {
		clear()
		return upstream.open(dataSpec)
	}

	override fun read(target: ByteArray, offset: Int, length: Int): Int {
		if (length == 0) return 0

		if (position == limit) {
			// Large reads don't need the buffer
			if (length >= BUFFER_SIZE) return upstream.read(target, offset, length)

			clear()
			val read = upstream.read(buffer, 0, BUFFER_SIZE)
			if (read == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
			limit = read
		}

		val size = min(length, limit - position)
		buffer.copyInto(target, offset, position, position + size)
		position += size
		return size
	}

	override fun getUri(): Uri? = upstream.uri

	override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

	override fun close() {
		clear()
		upstream.close()
	}

	private fun clear() {
		position = 0
		limit = 0
	}
}
