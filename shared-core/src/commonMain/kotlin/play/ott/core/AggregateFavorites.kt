package play.ott.core

/**
 * One provider-aware global favorite with live availability. [state] mirrors the
 * owning provider and aggregate catalogue; [available] is true only when the
 * item currently resolves to a playback target.
 */
data class AggregateFavoriteEntry(
    val ref: CatalogItemRef,
    val title: String,
    val state: String,
    val available: Boolean,
    val playbackTarget: PlaybackTarget?,
)

/**
 * Global favorites over every active provider in [catalog].
 *
 * Identity is the canonical [CatalogItemRef] (providerId + itemId + kind), never the
 * title and never a global active-provider selection. Titles are bounded snapshots
 * refreshed from the catalog while the item resolves. Playback targets come from
 * [AggregateCatalog.resolve], so choosing a favorite never switches the global
 * active source; hosts retain policy, parental and decoder checks.
 */
class AggregateFavorites(
    private val catalog: AggregateCatalog,
    limit: Int = DEFAULT_LIMIT,
) {
    private data class Stored(val ref: CatalogItemRef, val title: String)

    private val stored = linkedMapOf<CatalogItemRef, Stored>()

    init {
        require(limit in 1..MAX_LIMIT) { "Favorites limit must be positive and at most MAX_LIMIT" }
    }

    val maxEntries: Int = limit

    private fun bound(value: String): String =
        if (value.length <= MAX_TITLE_LENGTH) value else value.substring(0, MAX_TITLE_LENGTH)

    private fun providerState(ref: CatalogItemRef): String {
        val provider = catalog.provider(ref.providerId) ?: return MISSING
        if (!provider.enabled || !provider.visible) return UNAVAILABLE
        val status = catalog.status(ref.providerId)
        when (status?.state) {
            ProviderCatalogState.AUTH_REQUIRED -> return AUTH_REQUIRED
            ProviderCatalogState.OFFLINE -> return OFFLINE
            ProviderCatalogState.ERROR -> return ERROR
            else -> Unit
        }
        if (catalog.resolve(ref) != null) return READY
        return when (status?.state) {
            ProviderCatalogState.LOADING, ProviderCatalogState.IDLE, null -> LOADING
            else -> MISSING
        }
    }

    private fun entry(row: Stored): AggregateFavoriteEntry {
        val state = providerState(row.ref)
        val resolution = if (state == READY) catalog.resolve(row.ref) else null
        val title = resolution?.title?.let(::bound) ?: row.title
        return AggregateFavoriteEntry(
            ref = row.ref,
            title = title,
            state = state,
            available = state == READY,
            playbackTarget = resolution?.playbackTarget(),
        )
    }

    /** Favorites in insertion order with current availability and titles. */
    fun entries(): List<AggregateFavoriteEntry> = stored.values.map(::entry)

    fun size(): Int = stored.size

    fun limit(): Int = maxEntries

    fun contains(ref: CatalogItemRef): Boolean = stored.containsKey(ref)

    /** Stores an available canonical reference. False when stored, unresolved or full. */
    fun add(ref: CatalogItemRef): Boolean {
        if (stored.containsKey(ref) || stored.size >= maxEntries) return false
        if (providerState(ref) != READY) return false
        val resolution = catalog.resolve(ref) ?: return false
        stored[ref] = Stored(ref, bound(resolution.title))
        return true
    }

    fun remove(ref: CatalogItemRef): Boolean = stored.remove(ref) != null

    /** Removes a stored favorite (false) or adds an available one (true). */
    fun toggle(ref: CatalogItemRef): Boolean {
        if (stored.containsKey(ref)) {
            stored.remove(ref)
            return false
        }
        return add(ref)
    }

    /** Removes every entry and returns the number removed. */
    fun clear(): Int {
        val count = stored.size
        stored.clear()
        return count
    }

    /** Drops favorites whose provider is unknown, hidden, disabled or missing the item. */
    fun prune(): Int {
        val remove = stored.values.filter {
            val state = providerState(it.ref)
            state == MISSING || state == UNAVAILABLE
        }.map { it.ref }
        for (ref in remove) stored.remove(ref)
        return remove.size
    }

    /** Playback target for a stored, currently available favorite. */
    fun playbackTarget(ref: CatalogItemRef): PlaybackTarget? {
        if (!stored.containsKey(ref) || providerState(ref) != READY) return null
        return catalog.resolve(ref)?.playbackTarget()
    }

    companion object {
        const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 1000
        const val MAX_TITLE_LENGTH = 512
        const val READY = "ready"
        const val LOADING = "loading"
        const val AUTH_REQUIRED = "auth-required"
        const val OFFLINE = "offline"
        const val ERROR = "error"
        const val UNAVAILABLE = "unavailable"
        const val MISSING = "missing"
    }
}
