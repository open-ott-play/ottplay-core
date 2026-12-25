package play.ott.core

/**
 * Plex wire identity primitives shared by the favorites codec and folder
 * contracts. These validate shape only; verified-owner pairing, request
 * issuance, storage, revision checks and effects remain host ports.
 */
object PlexIdentity {
    private fun asciiIdChar(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9'

    /** Machine identifier, never an address, token, request or display name. */
    fun serverIdValid(value: String): Boolean =
        value.isNotEmpty() && value.length <= 256 && asciiIdChar(value[0]) &&
            value.all { asciiIdChar(it) || it == '.' || it == '_' || it == '-' }

    /** Decimal rating key with the same `^[1-9][0-9]{0,19}$` bound as queue ids. */
    fun ratingKeyValid(value: String): Boolean = PlexIds.valid(value)

    /** `/library/metadata/<ratingKey>` path spelling used by favorites locators. */
    fun metadataPath(ratingKey: String): String? =
        if (PlexIds.valid(ratingKey)) "/library/metadata/" + ratingKey else null

    /** Exact `/library/metadata/<id>` request path → rating key, or null. */
    fun metadataRatingKey(path: String): String? {
        val prefix = "/library/metadata/"
        if (!path.startsWith(prefix)) return null
        val key = path.substring(prefix.length)
        return key.takeIf(::valid)
    }

    private fun valid(value: String) = PlexIds.valid(value)

    /**
     * plex_folders root grammar:
     * `/library/sections/<id>/all(?type=(1|3|4|10))?`,
     * `/library/sections/<id>/folder(?parent=<digits>{1,20})?`, or
     * `/library/metadata/<id>/children`.
     */
    fun folderPathValid(path: String): Boolean {
        val sections = "/library/sections/"
        val metadata = "/library/metadata/"
        if (path.startsWith(sections)) {
            val rest = path.substring(sections.length)
            val slash = rest.indexOf('/')
            if (slash <= 0) return false
            val id = rest.substring(0, slash)
            if (!PlexIds.valid(id)) return false
            return when (val tail = rest.substring(slash + 1)) {
                "all" -> true
                "folder" -> true
                else -> when {
                    tail.startsWith("all?") -> tail.removePrefix("all?").let { it.startsWith("type=") && it.removePrefix("type=") in setOf("1", "3", "4", "10") }
                    tail.startsWith("folder?") -> tail.removePrefix("folder?").let { it.startsWith("parent=") && it.removePrefix("parent=").let { p -> p.isNotEmpty() && p.length <= 20 && p.all { c -> c in '0'..'9' } } }
                    else -> false
                }
            }
        }
        if (path.startsWith(metadata)) {
            val rest = path.substring(metadata.length)
            val slash = rest.indexOf('/')
            if (slash <= 0) return false
            return PlexIds.valid(rest.substring(0, slash)) && rest.substring(slash + 1) == "children"
        }
        return false
    }

    /** Folder title bound: 4096 UTF-8 bytes and at most 1024 UTF-16 code units. */
    fun folderTitleValid(value: String): Boolean =
        WireJson.utf8(value) <= 4096 && value.length <= 1024 && WireChecks.textClean(value)
}
