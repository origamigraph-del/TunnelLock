package app.tunnellock.core.amnezia

import java.nio.ByteBuffer
import java.util.Base64

/**
 * The AmneziaVPN app shows a key as a series of QR codes, one after the other. Each is
 * Base64 of: 1984 (two bytes), how many there are, which one this is, the length of the
 * piece (four bytes) and the piece itself. Together the pieces are what `vpn://` holds.
 */
class AmneziaQr {
    private val pieces = sortedMapOf<Int, ByteArray>()
    private var count = 0

    sealed interface Result {
        /** An ordinary code: use its text as it is. */
        data object NotPart : Result

        data class Incomplete(val scanned: Int, val total: Int) : Result

        data class Complete(val key: String) : Result
    }

    fun add(text: String): Result {
        val bytes = runCatching { Base64.getUrlDecoder().decode(text.trim().trimEnd('=')) }.getOrNull() ?: return Result.NotPart
        if (bytes.size <= HEADER) return Result.NotPart
        val buffer = ByteBuffer.wrap(bytes)
        if (buffer.short.toInt() != MAGIC) return Result.NotPart
        val total = buffer.get().toInt() and 0xff
        val index = buffer.get().toInt() and 0xff
        if (buffer.int != buffer.remaining() || index >= total) return Result.NotPart
        val piece = ByteArray(buffer.remaining()).also { buffer.get(it) }
        // A code of another key: start over with that one.
        if (total != count || pieces[index]?.contentEquals(piece) == false) pieces.clear()
        count = total
        pieces[index] = piece
        if (pieces.size < total) return Result.Incomplete(pieces.size, total)
        val key = pieces.values.fold(ByteArray(0)) { all, next -> all + next }
        pieces.clear()
        return Result.Complete("vpn://" + Base64.getUrlEncoder().withoutPadding().encodeToString(key))
    }

    fun reset() {
        pieces.clear()
        count = 0
    }

    private companion object {
        const val MAGIC = 1984
        const val HEADER = 8
    }
}
