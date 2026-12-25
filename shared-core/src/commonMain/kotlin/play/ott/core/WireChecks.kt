package play.ott.core

/**
 * Scalar wire checks shared by the plex_queue / plex_library / plex_folders /
 * local_media receipt validators. These mirror the control-server's
 * profileText/profileInteger/setting* primitives over decoded ProviderValue
 * graphs; duplicate-key and raw-UTF-8 detection stay with the host parser.
 */
internal fun Char.isAsciiAlphanumeric() = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'

internal object WireChecks {
    /** No unpaired UTF-16 surrogates; Go/Rust wire decoders never produce them. */
    fun surrogatesClean(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val c = value[i].code
            if (c in 0xd800..0xdbff) {
                if (i + 1 >= value.length || value[i + 1].code !in 0xdc00..0xdfff) return false
                i += 2
                continue
            }
            if (c in 0xdc00..0xdfff) return false
            i++
        }
        return true
    }

    /** Go profileText character fence: no C0, no DEL, no unpaired surrogates. */
    fun textClean(value: String): Boolean =
        value.none { it.code < 32 || it.code == 127 } && surrogatesClean(value)

    /** JSON string within a UTF-8 byte ceiling and the profileText fence. */
    fun profileText(value: ProviderValue, maxBytes: Int): Boolean =
        value.kind == ProviderValueKind.TEXT && WireJson.utf8(value.scalar) <= maxBytes && textClean(value.scalar)

    fun nonemptyText(value: ProviderValue, maxBytes: Int): Boolean =
        profileText(value, maxBytes) && CoreText.trim(value.scalar).isNotEmpty()

    /** JSON integer in range; floats, strings, null and exponents never qualify. */
    fun profileInteger(value: ProviderValue, min: Int, max: Int): Boolean {
        if (value.kind != ProviderValueKind.NUMBER) return false
        val s = value.scalar
        if (s.isEmpty() || !s.all { it in '0'..'9' }) return false
        val n = s.toLongOrNull() ?: return false
        return n >= min && n <= max
    }

    fun string(value: ProviderValue): String = if (value.kind == ProviderValueKind.TEXT) value.scalar else ""

    /** Required keys present (JSON null counts), no keys outside required+optional. */
    fun settingKeys(value: ProviderValue, required: Set<String>, optional: Set<String> = emptySet()): Boolean {
        if (!value.isObject) return false
        val keys = value.properties.keys
        if (keys.size < required.size || keys.size > required.size + optional.size) return false
        for (key in required) if (key !in keys) return false
        for (key in keys) if (key !in required && key !in optional) return false
        return true
    }

    private fun asciiTokenChar(c: Char) = c.isAsciiAlphanumeric() || c in "_.:-"

    /** `^[A-Za-z0-9_.:-]{1,128}$` — runtime/context/revision/cursor tokens. */
    fun tokenValid(value: String): Boolean =
        value.isNotEmpty() && value.length <= 128 && value.all(::asciiTokenChar)

    /** `^[a-z0-9][a-z0-9_./-]{0,31}$` without `..`, `//` or a trailing slash. */
    fun providerValid(value: String): Boolean =
        value.isNotEmpty() && value.length <= 32 &&
            (value[0] in 'a'..'z' || value[0] in '0'..'9') &&
            value.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.' || it == '/' || it == '-' } &&
            !value.contains("..") && !value.contains("//") && !value.endsWith("/")

    /** setting context object: exactly {token, provider, profile}. */
    fun settingContext(value: ProviderValue, expectedToken: String): Boolean {
        if (!settingKeys(value, setOf("token", "provider", "profile"))) return false
        if (!tokenValid(string(value["token"])) || (expectedToken.isNotEmpty() && string(value["token"]) != expectedToken))
            return false
        val provider = value["provider"]
        if (provider.kind != ProviderValueKind.NULL && !providerValid(string(provider))) return false
        val profile = value["profile"]
        return profile.kind == ProviderValueKind.NULL || profileInteger(profile, 1, 15)
    }

    /**
     * Approximation of validFavoritesTransferJSON over a decoded graph: bounded
     * depth, finite numbers and the profileText fence on every string including
     * object keys. Duplicate keys and raw-byte UTF-8 validity remain host-side.
     */
    fun transferJsonOk(value: ProviderValue, depth: Int = 0): Boolean {
        if (depth > 32) return false
        return when (value.kind) {
            ProviderValueKind.MISSING -> false
            ProviderValueKind.NUMBER -> value.number().let { !it.isNaN() && !it.isInfinite() }
            ProviderValueKind.TEXT -> textClean(value.scalar)
            ProviderValueKind.BOOLEAN, ProviderValueKind.NULL -> true
            ProviderValueKind.ARRAY -> value.elements.all { transferJsonOk(it, depth + 1) }
            ProviderValueKind.OBJECT -> value.properties.all { (key, entry) ->
                textClean(key) && transferJsonOk(entry, depth + 1)
            }
        }
    }
}
