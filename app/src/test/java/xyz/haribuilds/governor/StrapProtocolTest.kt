package xyz.haribuilds.governor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrapProtocolTest {
    @Test fun hrUint8WithRr() {
        // flags: uint8 bpm, contact supported+detected, RR present; 142 bpm; RR 0x0200 = 512/1024 s
        val s = StrapProtocol.parseHr(byteArrayOf(0x16, 142.toByte(), 0x00, 0x02))!!
        assertEquals(142, s.bpm)
        assertEquals(listOf(500), s.rrMs)
        assertEquals(true, s.contact)
    }

    @Test fun hrUint16() {
        val s = StrapProtocol.parseHr(byteArrayOf(0x01, 0x2C, 0x01))!!
        assertEquals(300, s.bpm)
        assertEquals(null, s.contact)
    }

    @Test fun registerLayout() {
        val r = StrapProtocol.register()
        assertEquals(13, r.size)
        assertEquals(0, r[0].toInt())              // management handle
        assertEquals(0, r[1].toInt())              // REGISTER_REQ
        assertEquals(1, r[10].toInt())             // service GFDI, u16 LE low byte
        assertEquals(0, r[11].toInt())
    }

    @Test fun parseRegisterResponse() {
        val clientLe = StrapProtocol.register().copyOfRange(2, 10)
        val resp = byteArrayOf(0, 1) + clientLe + byteArrayOf(1, 0, 0, 3, 0)
        val m = StrapProtocol.parseMl(resp)
        assertTrue(m is StrapProtocol.MlMessage.RegisterResp)
        m as StrapProtocol.MlMessage.RegisterResp
        assertEquals(StrapProtocol.CLIENT_ID, m.clientId)
        assertEquals(1, m.service); assertEquals(0, m.status); assertEquals(3, m.handle)
    }

    @Test fun dataOnHandle() {
        val m = StrapProtocol.parseMl(byteArrayOf(3, 0x00, 0x05, 0x10))
        assertTrue(m is StrapProtocol.MlMessage.Data)
        assertEquals(3, (m as StrapProtocol.MlMessage.Data).handle)
        assertEquals(3, m.payload.size)
    }
}
