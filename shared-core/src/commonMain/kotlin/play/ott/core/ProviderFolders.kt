package play.ott.core

/**
 * One configured provider section in the multi-provider browser. [id] is the stable
 * identity used by catalogue items and playback targets; [label] is presentation
 * only. Hidden or disabled providers stay configured but are not aggregated.
 */
data class ProviderFolder(
    val id: String,
    val label: String,
    val visible: Boolean = true,
    val enabled: Boolean = true,
    val kind: String = "",
)

/** Ordering and validation for the provider folders shown above shelves. */
object ProviderFolders {
    const val MAX_PROVIDERS = 64
    const val MAX_ID_LENGTH = 128
    const val MAX_LABEL_LENGTH = 128
    const val MAX_KIND_LENGTH = 32

    fun validId(id: String): Boolean = id.isNotEmpty() && id.length <= MAX_ID_LENGTH &&
        id.none { it.code < 0x20 || it.code == 0x7f }

    /** Drops invalid/duplicate ids, bounds strings and keeps the first occurrence. */
    fun normalize(folders: List<ProviderFolder>): List<ProviderFolder> {
        val seen = mutableSetOf<String>()
        val result = ArrayList<ProviderFolder>(minOf(folders.size, MAX_PROVIDERS))
        for (folder in folders) {
            if (!validId(folder.id) || !seen.add(folder.id)) continue
            val label = CoreText.trim(folder.label).let { if (it.isEmpty()) folder.id else it.take(MAX_LABEL_LENGTH) }
            val kind = CoreText.trim(folder.kind).take(MAX_KIND_LENGTH)
            result += ProviderFolder(folder.id, label, folder.visible, folder.enabled, kind)
            if (result.size == MAX_PROVIDERS) break
        }
        return result
    }

    /** Enabled and visible providers, in configured order. */
    fun active(folders: List<ProviderFolder>): List<ProviderFolder> =
        normalize(folders).filter { it.enabled && it.visible }

    /** Explicit order first; unlisted configured folders keep their relative order. */
    fun ordered(folders: List<ProviderFolder>, order: List<String>): List<ProviderFolder> {
        val normalized = normalize(folders)
        val byId = normalized.associateBy { it.id }
        val seen = mutableSetOf<String>()
        val result = ArrayList<ProviderFolder>(normalized.size)
        for (id in order) {
            val folder = byId[id] ?: continue
            if (seen.add(id)) result += folder
        }
        for (folder in normalized) if (seen.add(folder.id)) result += folder
        return result
    }
}
