package app.tunnellock.core

import app.tunnellock.core.socks.SocksDatagram
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SocksDatagramTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `an address, a name and the way back`() {
        val query = bytes(0, 0, 0, 1, 1, 1, 1, 1, 0, 53, 9, 8, 7)
        // The buffer is larger than the datagram.
        val v4 = SocksDatagram.parse(query + ByteArray(20), query.size)!!
        assertEquals("1.1.1.1", v4.host)
        assertEquals(53, v4.port)
        assertArrayEquals(bytes(9, 8, 7), v4.payload)
        assertArrayEquals(bytes(0, 0, 0, 1, 1, 1, 1, 1, 0, 53, 5), v4.answer(bytes(5)))

        val named = bytes(0, 0, 0, 3, 2, 'a'.code, 'b'.code, 0x1F, 0x90)
        val name = SocksDatagram.parse(named, named.size)!!
        assertEquals("ab", name.host)
        assertEquals(8080, name.port)
        assertEquals(0, name.payload.size)

        val v6 = bytes(0, 0, 0, 4) + ByteArray(15) + bytes(1, 0, 53, 1)
        assertEquals(53, SocksDatagram.parse(v6, v6.size)!!.port)
    }

    @Test
    fun `broken ones and fragments are refused`() {
        val good = bytes(0, 0, 0, 1, 1, 1, 1, 1, 0, 53)
        for (length in 0 until good.size) assertNull(SocksDatagram.parse(good, length))
        assertNull(SocksDatagram.parse(good.copyOf().also { it[2] = 1 }, good.size))
        assertNull(SocksDatagram.parse(good.copyOf().also { it[3] = 2 }, good.size))
        assertNull(SocksDatagram.parse(bytes(0, 0, 0, 3, 0, 0, 53), 7))
    }
}
