package com.threep.compressor

data class Meta3P(
    val origSize: Long,
    val compSize: Long,
    val origExt: String,
    val mode: Int
)

object Native3P {
    init {
        System.loadLibrary("3p_core")
    }

    external fun compressFile(inPath: String, outPath: String, threads: Int = 0): LongArray
    external fun decompressFile(archivePath: String, outPath: String): Int
    external fun verifyRoundtrip(archivePath: String, origPath: String?): Boolean
    external fun peekMetadata(archivePath: String): String?
    external fun openStream(archivePath: String): Long
    external fun readStream(handle: Long, offset: Long, buffer: ByteArray, bufOffset: Int, size: Int): Int
    external fun closeStream(handle: Long)

    fun getMetadata(archivePath: String): Meta3P? {
        val raw = peekMetadata(archivePath) ?: return null
        val parts = raw.split("|")
        if (parts.size < 4) return null
        return Meta3P(
            origSize = parts[0].toLongOrNull() ?: 0L,
            compSize = parts[1].toLongOrNull() ?: 0L,
            origExt = parts[2].lowercase(),
            mode = parts[3].toIntOrNull() ?: 0
        )
    }

    fun formatBytes(bytes: Long): String {
        val b = if (bytes < 0) 0L else bytes
        return when {
            b >= 1_073_741_824L -> "%.2f GB".format(b / 1_073_741_824.0)
            b >= 1_048_576L -> "%.1f MB".format(b / 1_048_576.0)
            b >= 1024L -> "%.1f KB".format(b / 1024.0)
            else -> "$b B"
        }
    }
}
