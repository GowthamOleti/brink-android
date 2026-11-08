package club.cred.brink

import java.io.Reader

/** Streaming decoder for the old flat {recordName: escapedRecordString} recovery format. */
internal class LegacyRecoveryStrings(private val source: Reader) {
    private var next = source.read()
    private fun advance(): Int { val value = next; next = source.read(); return value }
    private fun whitespace() { while (next >= 0 && next.toChar().isWhitespace()) advance() }
    private fun expect(value: Char) { whitespace(); require(advance() == value.code) { "Invalid recovery snapshot" } }
    fun copy(record: (String, ((String) -> Unit) -> Unit) -> Unit) {
        expect('{'); whitespace()
        if (next != '}'.code) while (true) {
            val name = StringBuilder()
            string { chunk -> require(name.length + chunk.length <= 16_384) { "Recovery record name is too long" }; name.append(chunk) }
            expect(':')
            record(name.toString()) { sink -> string(sink) }
            whitespace()
            if (next != ','.code) break
            advance()
        }
        expect('}'); whitespace(); require(next == -1) { "Unexpected recovery snapshot content" }
    }
    private fun string(sink: (String) -> Unit) {
        expect('"')
        val chunk = StringBuilder(100_002)
        while (true) {
            val value = advance()
            require(value >= 0) { "Interrupted recovery string" }
            if (value == '"'.code) break
            val decoded = if (value == '\\'.code) when (val escaped = advance()) {
                '"'.code, '\\'.code, '/'.code -> escaped.toChar()
                'b'.code -> '\b'
                'f'.code -> '\u000c'
                'n'.code -> '\n'
                'r'.code -> '\r'
                't'.code -> '\t'
                'u'.code -> {
                    var code = 0
                    repeat(4) { val digit = Character.digit(advance().toChar(), 16); require(digit >= 0) { "Invalid recovery Unicode escape" }; code = code * 16 + digit }
                    code.toChar()
                }
                else -> error("Invalid recovery escape")
            } else {
                require(value >= 0x20) { "Unescaped recovery control character" }
                value.toChar()
            }
            chunk.append(decoded)
            if (chunk.length >= 100_000 && !chunk.last().isHighSurrogate()) { sink(chunk.toString()); chunk.setLength(0) }
        }
        if (chunk.isNotEmpty()) sink(chunk.toString())
    }
}
