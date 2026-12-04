package xyz.haribuilds.governor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Pure (Android-free) helpers for the HRM 600 link, so they can be unit tested.
 *
 * Multi-Link layout follows Gadgetbridge's Garmin CommunicatorV2 and OpenRD.
 * UNVERIFIED against a real HRM 600 until the Day 0/1 captures (PRD section 3).
 */
object StrapProtocol {
    val HR_SERVICE: UUID = uuid16(0x180D)
    val HR_MEASUREMENT: UUID = uuid16(0x2A37)
    val CCCD: UUID = uuid16(0x2902)

    val ML_SERVICE: UUID = mlUuid(0x2800)
    /** Channel 0 notify (strap -> phone). */
    val ML_RX0: UUID = mlUuid(0x2810)
    /** Channel 0 write (phone -> strap). */
    val ML_TX0: UUID = mlUuid(0x2820)

    /** 64-bit client id for Multi-Link registration. OpenRD's working phone-side client uses 2. */
    const val CLIENT_ID: Long = 2

    const val SERVICE_GFDI: Int = 1
    const val SERVICE_REALTIME_HR: Int = 6

    // Multi-Link management request types (handle 0).
    const val ML_REGISTER_REQ = 0
    const val ML_REGISTER_RESP = 1
    const val ML_CLOSE_ALL_REQ = 5
    const val ML_CLOSE_ALL_RESP = 6

    fun mlUuid(short: Int): UUID =
        UUID.fromString("6a4e%04x-667b-11e3-949a-0800200c9a66".format(short))

    private fun uuid16(short: Int): UUID =
        UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(short))

    /** [handle=0][CLOSE_ALL_REQ][client id u64 LE][0 u16]. Clears stale registrations. */
    fun closeAll(): ByteArray = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        .put(0).put(ML_CLOSE_ALL_REQ.toByte()).putLong(CLIENT_ID).putShort(0).array()

    /** [handle=0][REGISTER_REQ][client id u64 LE][service u16 LE][reliable u8]. */
    fun register(service: Int = SERVICE_GFDI): ByteArray = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        .put(0).put(ML_REGISTER_REQ.toByte()).putLong(CLIENT_ID).putShort(service.toShort()).put(0).array()

    sealed interface MlMessage {
        data class CloseAllResp(val clientId: Long) : MlMessage
        data class RegisterResp(val clientId: Long, val service: Int, val status: Int, val handle: Int) : MlMessage
        data class Data(val handle: Int, val payload: ByteArray) : MlMessage
        data class Unknown(val raw: ByteArray) : MlMessage
    }

    fun parseMl(raw: ByteArray): MlMessage {
        if (raw.isEmpty()) return MlMessage.Unknown(raw)
        val handle = raw[0].toInt() and 0xFF
        if (handle != 0) return MlMessage.Data(handle, raw.copyOfRange(1, raw.size))
        if (raw.size < 10) return MlMessage.Unknown(raw)
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        b.get()
        val type = b.get().toInt() and 0xFF
        val client = b.long
        return when {
            type == ML_CLOSE_ALL_RESP -> MlMessage.CloseAllResp(client)
            type == ML_REGISTER_RESP && raw.size >= 14 -> {
                val service = b.short.toInt() and 0xFFFF
                val status = b.get().toInt() and 0xFF
                val h = b.get().toInt() and 0xFF
                MlMessage.RegisterResp(client, service, status, h)
            }
            else -> MlMessage.Unknown(raw)
        }
    }

    /** Standard BLE Heart Rate Measurement (0x2A37): bpm plus RR intervals in ms. */
    data class HrSample(val bpm: Int, val rrMs: List<Int>, val contact: Boolean?)

    fun parseHr(v: ByteArray): HrSample? {
        if (v.size < 2) return null
        val flags = v[0].toInt()
        var i = 1
        val bpm: Int
        if (flags and 0x01 != 0) {
            if (v.size < 3) return null
            bpm = (v[1].toInt() and 0xFF) or ((v[2].toInt() and 0xFF) shl 8); i = 3
        } else {
            bpm = v[1].toInt() and 0xFF; i = 2
        }
        val contact = if (flags and 0x04 != 0) (flags and 0x02 != 0) else null
        if (flags and 0x08 != 0) i += 2 // energy expended
        val rr = mutableListOf<Int>()
        if (flags and 0x10 != 0) {
            while (i + 1 < v.size) {
                val raw = (v[i].toInt() and 0xFF) or ((v[i + 1].toInt() and 0xFF) shl 8)
                rr += raw * 1000 / 1024
                i += 2
            }
        }
        return HrSample(bpm, rr, contact)
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
}
