package com.threep.compressor

import android.media.MediaDataSource
import java.io.IOException

/**
 * Zero-Extraction Android MediaDataSource:
 * Feeds decoded bytes straight from compressed .3p segments in RAM to Android MediaPlayer.
 * Writes 0 temporary bytes to disk.
 */
class ThreePMediaDataSource(
    archivePath: String,
    private val totalOrigSize: Long
) : MediaDataSource() {

    private var handle: Long = Native3P.openStream(archivePath)
    private val lock = Any()
    var bytesServedInRam: Long = 0L
        private set

    init {
        if (handle == 0L) {
            throw IOException("Unable to open .3p zero-extraction stream: $archivePath")
        }
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        synchronized(lock) {
            if (handle == 0L || position >= totalOrigSize) return -1
            if (size <= 0) return 0
            val toRead = minOf(size.toLong(), totalOrigSize - position).toInt()
            val got = Native3P.readStream(handle, position, buffer, offset, toRead)
            if (got <= 0) return -1
            bytesServedInRam += got
            return got
        }
    }

    override fun getSize(): Long = totalOrigSize

    override fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                Native3P.closeStream(handle)
                handle = 0L
            }
        }
    }
}
