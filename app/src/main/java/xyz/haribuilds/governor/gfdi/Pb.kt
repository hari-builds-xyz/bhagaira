package xyz.haribuilds.governor.gfdi

import java.io.ByteArrayOutputStream

/** Just enough protobuf to read and write the Garmin Smart messages we use, without a codegen dependency. */
object Pb {
    data class Field(val tag: Int, val wire: Int, val varint: Long = 0, val bytes: ByteArray = ByteArray(0)) {
        /** fixed32 values are carried in [varint] as their raw 32 bits. */
        val fixed32Signed: Int get() = varint.toInt()
    }

    /** Parse one message level. Returns null on malformed input. */
    fun parse(b: ByteArray): List<Field>? {
        val out = mutableListOf<Field>()
        var i = 0
        try {
            while (i < b.size) {
                val (key, n) = readVarint(b, i); i += n
                val tag = (key ushr 3).toInt(); val wire = (key and 7).toInt()
                when (wire) {
                    0 -> { val (v, m) = readVarint(b, i); i += m; out += Field(tag, wire, varint = v) }
                    1 -> { var v = 0L; for (k in 0 until 8) v = v or ((b[i + k].toLong() and 0xFF) shl (8 * k)); i += 8; out += Field(tag, wire, varint = v) }
                    2 -> {
                        val (len, m) = readVarint(b, i); i += m
                        val l = len.toInt(); if (l < 0 || i + l > b.size) return null
                        out += Field(tag, wire, bytes = b.copyOfRange(i, i + l)); i += l
                    }
                    5 -> { var v = 0L; for (k in 0 until 4) v = v or ((b[i + k].toLong() and 0xFF) shl (8 * k)); i += 4; out += Field(tag, wire, varint = v) }
                    else -> return null
                }
            }
        } catch (e: IndexOutOfBoundsException) { return null }
        return out
    }

    private fun readVarint(b: ByteArray, at: Int): Pair<Long, Int> {
        var r = 0L; var shift = 0; var i = at
        while (true) {
            val x = b[i++].toInt() and 0xFF
            r = r or ((x and 0x7F).toLong() shl shift)
            if (x and 0x80 == 0) return r to (i - at)
            shift += 7
            if (shift > 63) throw IndexOutOfBoundsException("varint too long")
        }
    }

    class Writer {
        private val out = ByteArrayOutputStream()
        private fun raw(v: Long) { var x = v; while (true) { if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return }; out.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 } }
        fun varint(tag: Int, v: Long) = apply { raw((tag.toLong() shl 3) or 0); raw(v) }
        fun fixed32(tag: Int, v: Int) = apply { raw((tag.toLong() shl 3) or 5); for (k in 0 until 4) out.write((v shr (8 * k)) and 0xFF) }
        fun bytes(tag: Int, v: ByteArray) = apply { raw((tag.toLong() shl 3) or 2); raw(v.size.toLong()); out.write(v) }
        fun msg(tag: Int, w: Writer) = bytes(tag, w.build())
        fun build(): ByteArray = out.toByteArray()
    }
}
