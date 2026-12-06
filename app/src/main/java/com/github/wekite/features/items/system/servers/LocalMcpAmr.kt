package com.github.wekite.features.items.system.servers

import java.io.InputStream

/** Validates AMR-NB storage framing; does not decode or claim audio quality. */
internal object LocalMcpAmr {
    private val magic = "#!AMR\n".toByteArray(Charsets.US_ASCII)
    // Payload lengths in bytes, excluding the one-byte frame header.
    private val payloadSizes = intArrayOf(12, 13, 15, 17, 19, 20, 26, 31, 5)
    fun durationMs(input: InputStream): Int {
        for (byte in magic) require(input.read() == (byte.toInt() and 0xff)) { "invalid AMR-NB header" }
        var frames = 0
        while (true) {
            val header = input.read()
            if (header == -1) break
            require(header and 0x83 == 0) { "invalid AMR frame header" }
            val type = (header shr 3) and 15
            val size = when (type) {
                in 0..8 -> payloadSizes[type]
                15 -> 0
                else -> error("reserved AMR frame type")
            }
            repeat(size) { require(input.read() != -1) { "truncated AMR frame" } }
            frames++
            require(frames <= 3000) { "voice exceeds 60 seconds" }
        }
        require(frames > 0) { "empty AMR voice" }
        return frames * 20
    }
}
