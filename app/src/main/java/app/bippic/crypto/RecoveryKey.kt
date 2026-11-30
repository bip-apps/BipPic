package app.bippic.crypto

/**
 * The recovery key shown to the person once, to write down: 32 random bytes as 13 groups of
 * 4 symbols in Crockford base32 (digits and letters without I, L, O, U), e.g. "K7QM-ZP3R-...".
 * When typed back, O is read as 0 and I/L as 1, so common slips still work.
 */
object RecoveryKey {
    private const val SYMBOLS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"   // 32 unique symbols

    fun format(key: ByteArray): String {
        require(key.size == 32)
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in key) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                sb.append(SYMBOLS[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) sb.append(SYMBOLS[(buffer shl (5 - bits)) and 31])
        return sb.chunked(4).joinToString("-")   // 52 symbols -> 13 groups
    }

    /** Null if a symbol is wrong or the length is not right. */
    fun parse(text: String): ByteArray? {
        val clean = text.uppercase().filter { it.isLetterOrDigit() }
            .replace('O', '0').replace('I', '1').replace('L', '1')
        if (clean.length != 52) return null
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in clean) {
            val v = SYMBOLS.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xFF)
                bits -= 8
            }
        }
        val bytes = out.toByteArray()
        return if (bytes.size >= 32) bytes.copyOf(32) else null
    }

    /** Groups the person must type back (1-based), to check the key was really written down. */
    fun checkPositions(): List<Int> = (1..13).shuffled().take(3).sorted()
}
