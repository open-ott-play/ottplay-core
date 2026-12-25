package play.ott.core

/**
 * ECMAScript JSON spelling for data-only ProviderValue graphs, used to measure
 * contract byte ceilings. It is not a general serializer: objects must already
 * contain only portable wire values, and number spelling follows the existing
 * classic favorites encoder (integral values only).
 */
internal object WireJson {
    fun encode(value: ProviderValue): String = when (value.kind) {
        ProviderValueKind.NULL -> "null"
        ProviderValueKind.MISSING -> error("Missing is not a wire value")
        ProviderValueKind.TEXT -> buildString {
            append('"')
            value.scalar.forEach { c -> when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 32) append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
            } }
            append('"')
        }
        ProviderValueKind.NUMBER -> value.number().toLong().toString()
        ProviderValueKind.BOOLEAN -> value.scalar
        ProviderValueKind.ARRAY -> value.elements.joinToString(",", "[", "]", transform = ::encode)
        ProviderValueKind.OBJECT -> value.properties.entries.joinToString(",", "{", "}") { encode(ProviderValue.text(it.key)) + ":" + encode(it.value) }
    }

    /** UTF-8 byte count of the canonical wire spelling. */
    fun bytes(value: ProviderValue): Int = encode(value).encodeToByteArray().size
    fun utf8(value: String): Int = value.encodeToByteArray().size
}
