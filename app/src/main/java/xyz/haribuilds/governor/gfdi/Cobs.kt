package xyz.haribuilds.governor.gfdi

import java.io.ByteArrayOutputStream

/**
 * COBS framing as Garmin uses it on Multi-Link: every frame is wrapped in a
 * leading AND a trailing 0x00, and a code byte of 0xFF means a full 254-byte
 * block with no implicit zero after it. (OpenRD scripts/hrm600_client.py.)
 */
object Cobs {
    fun encode(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + data.size / 254 + 3)
        out.write(0)
        var start = 0
        while (true) {
            // Find the next zero (or the end), at most 254 bytes ahead.
            var end = start
            while (end < data.size && data[end] != 0.toByte() && end - start < 254) end++
            val len = end - start
            out.write(len + 1)
            out.write(data, start, len)
            if (len == 254) {
                // Full block, no implicit zero. Continue from `end`.
                start = end
                if (start == data.size) break
                continue
            }
            if (end >= data.size) break
            start = end + 1 // skip the zero this block stands for
            if (start == data.size) { out.write(1); break }
        }
        out.write(0)
        return out.toByteArray()
    }

    /** Decode one frame including its leading and trailing 0x00. Returns null if malformed. */
    fun decode(frame: ByteArray): ByteArray? {
        if (frame.size < 3 || frame[0] != 0.toByte() || frame[frame.size - 1] != 0.toByte()) return null
        val out = ByteArrayOutputStream(frame.size)
        var i = 1
        val end = frame.size - 1
        while (i < end) {
            val code = frame[i].toInt() and 0xFF
            if (code == 0) return null
            val blockEnd = i + code
            if (blockEnd > end) return null
            out.write(frame, i + 1, code - 1)
            i = blockEnd
            if (code != 0xFF && i < end) out.write(0)
        }
        return out.toByteArray()
    }

    /**
     * Rebuilds COBS frames from a byte stream that BLE notifications cut at
     * arbitrary points. Frames are delimited by 0x00; the delimiter closing one
     * frame is also the opener of the next.
     */
    class Reassembler {
        private val buf = ByteArrayOutputStream()
        private var open = false

        /** Feed bytes; returns the decoded payloads of every frame completed. */
        fun feed(bytes: ByteArray): List<ByteArray> {
            val done = mutableListOf<ByteArray>()
            for (b in bytes) {
                if (b == 0.toByte()) {
                    if (open && buf.size() > 0) {
                        val frame = ByteArray(buf.size() + 2)
                        System.arraycopy(buf.toByteArray(), 0, frame, 1, buf.size())
                        decode(frame)?.let { done += it }
                    }
                    buf.reset()
                    open = true // this zero opens the next frame
                } else if (open) {
                    buf.write(b.toInt())
                }
            }
            return done
        }

        fun reset() { buf.reset(); open = false }
    }
}
