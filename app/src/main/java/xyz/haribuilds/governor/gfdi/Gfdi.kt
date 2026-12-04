package xyz.haribuilds.governor.gfdi

/**
 * Garmin GFDI envelope: [length u16 LE][type u16 LE][body][crc u16 LE].
 * length counts the whole message including itself and the CRC; the CRC covers
 * length, type and body. (OpenRD build_gfdi_message / parse_gfdi_message.)
 *
 * Compact frames set bit 15 of the type: 0x8000 | (seq << 8) | kind, and their
 * body is [counter u16 LE][protobuf]. Kinds: 0x39 request/notify, 0x3A response,
 * 0x32 session preamble.
 */
object Gfdi {
    const val RESPONSE = 5000
    const val DEVICE_INFORMATION = 5024
    const val PROTOBUF_REQUEST = 5043
    const val PROTOBUF_RESPONSE = 5044

    const val KIND_REQUEST = 0x39
    const val KIND_RESPONSE = 0x3A
    const val KIND_PREAMBLE = 0x32
    const val KIND_STATUS = 0x00

    /**
     * Seen from a retail HRM 600 (firmware as of 2026-12-04): requests/responses as kinds 0x2B/0x2C whose body is
     * [counter u16][data_offset u32][total_len u32][chunk_len u32][protobuf], the same chunk header
     * as 5043/5044. OpenRD's client special-cases 0x2B by skipping these 14 bytes.
     */
    const val KIND_REQUEST_CHUNKED = 0x2B
    const val KIND_RESPONSE_CHUNKED = 0x2C

    private val CRC_TABLE = intArrayOf(
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
    )

    /** Garmin's nibble-table CRC-16 (reflected poly 0xA001, init 0). */
    fun crc(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0
        for (i in from until to) {
            val b = data[i].toInt() and 0xFF
            crc = (((crc shr 4) and 0x0FFF) xor CRC_TABLE[crc and 0xF]) xor CRC_TABLE[b and 0xF]
            crc = (((crc shr 4) and 0x0FFF) xor CRC_TABLE[crc and 0xF]) xor CRC_TABLE[(b shr 4) and 0xF]
        }
        return crc
    }

    data class Message(val type: Int, val body: ByteArray) {
        val isCompact get() = type and 0x8000 != 0
        val kind get() = type and 0xFF
        val seq get() = (type shr 8) and 0x7F
        /** Compact frames only: the 2-byte counter that responses echo. */
        val counter get() = u16(body, 0)
        /** Compact frames only: protobuf after the counter (and after the chunk header for 0x2B/0x2C). */
        val payload: ByteArray get() {
            if (body.size < 2) return ByteArray(0)
            if ((kind == KIND_REQUEST_CHUNKED || kind == KIND_RESPONSE_CHUNKED) && body.size >= 14) {
                val total = u32(body, 6); val chunk = u32(body, 10)
                if (chunk == body.size - 14L && u32(body, 2) == 0L && total == chunk) return body.copyOfRange(14, body.size)
            }
            return body.copyOfRange(2, body.size)
        }

        /** Kind with chunked variants folded into plain request/response. */
        val logicalKind: Int get() = when (kind) {
            KIND_REQUEST_CHUNKED -> KIND_REQUEST
            KIND_RESPONSE_CHUNKED -> KIND_RESPONSE
            else -> kind
        }

        override fun toString() =
            if (isCompact) "compact kind=0x%02x seq=%d counter=0x%04x payload=%s".format(kind, seq, counter, hex(payload))
            else "gfdi type=$type body=${hex(body)}"
    }

    fun build(type: Int, body: ByteArray): ByteArray {
        val len = 2 + 2 + body.size + 2
        val out = ByteArray(len)
        put16(out, 0, len); put16(out, 2, type)
        System.arraycopy(body, 0, out, 4, body.size)
        put16(out, len - 2, crc(out, 0, len - 2))
        return out
    }

    fun compact(kind: Int, seq: Int, counter: Int, payload: ByteArray): ByteArray {
        val body = ByteArray(2 + payload.size)
        put16(body, 0, counter)
        System.arraycopy(payload, 0, body, 2, payload.size)
        return build(0x8000 or ((seq and 0x7F) shl 8) or (kind and 0xFF), body)
    }

    sealed interface Parsed {
        data class Ok(val msg: Message) : Parsed
        data class Bad(val reason: String) : Parsed
    }

    fun parse(m: ByteArray): Parsed {
        if (m.size < 6) return Parsed.Bad("short ${m.size}")
        val len = u16(m, 0)
        if (len != m.size) return Parsed.Bad("length field $len != ${m.size}")
        val want = u16(m, m.size - 2)
        val got = crc(m, 0, m.size - 2)
        if (want != got) return Parsed.Bad("crc 0x%04x != 0x%04x".format(got, want))
        return Parsed.Ok(Message(u16(m, 2), m.copyOfRange(4, m.size - 2)))
    }

    fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    fun u32(b: ByteArray, at: Int): Long = (0 until 4).fold(0L) { acc, k -> acc or ((b[at + k].toLong() and 0xFF) shl (8 * k)) }
    private fun put16(b: ByteArray, at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte() }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
    fun unhex(s: String): ByteArray {
        val c = s.filterNot { it.isWhitespace() }
        return ByteArray(c.length / 2) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
