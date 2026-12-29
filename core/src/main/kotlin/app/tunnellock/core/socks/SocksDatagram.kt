package app.tunnellock.core.socks

import java.net.InetAddress

/** A datagram as a SOCKS5 proxy carries it (RFC 1928, section 7): where it goes, and what it holds. */
class SocksDatagram private constructor(
    val host: String,
    val port: Int,
    /** The bytes before the payload; an answer from the same place starts with the same ones. */
    private val header: ByteArray,
    val payload: ByteArray,
) {
    fun answer(payload: ByteArray): ByteArray = header + payload

    companion object {
        /** Null if it is broken, or a fragment (which nobody has to support). */
        fun parse(bytes: ByteArray, length: Int): SocksDatagram? {
            if (length < 5 || bytes[2].toInt() != 0) return null
            val (at, size) = when (bytes[3].toInt()) {
                1 -> 4 to 4
                3 -> 5 to (bytes[4].toInt() and 0xFF)
                4 -> 4 to 16
                else -> return null
            }
            val end = at + size
            if (size == 0 || length < end + 2) return null
            val address = bytes.copyOfRange(at, end)
            val host = if (at == 5) String(address, Charsets.US_ASCII) else InetAddress.getByAddress(address).hostAddress
            val port = (bytes[end].toInt() and 0xFF shl 8) or (bytes[end + 1].toInt() and 0xFF)
            return SocksDatagram(host, port, bytes.copyOfRange(0, end + 2), bytes.copyOfRange(end + 2, length))
        }
    }
}
