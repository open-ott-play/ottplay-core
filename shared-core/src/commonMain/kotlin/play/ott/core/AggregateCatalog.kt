package play.ott.core

/** Live channels and media share the aggregate browser but never the same identity. */
enum class CatalogItemKind { LIVE, MEDIA }

/**
 * Canonical item identity: [providerId] + [itemId] + [kind]. The host's stable
 * provider id travels with every reference so playback never depends on a global
 * active-provider selection.
 */
data class CatalogItemRef(
    val providerId: String,
    val itemId: String,
    val kind: CatalogItemKind = CatalogItemKind.LIVE,
) {
    init {
        require(providerId.isNotEmpty()) { "Provider id is required" }
        require(itemId.isNotEmpty()) { "Item id is required" }
    }
}

/** One provider row supplied by the host. [locator] is opaque provider-owned playback data. */
data class CatalogItem(
    val ref: CatalogItemRef,
    val title: String,
    val logo: String = "",
    val locator: String = "",
)

data class CatalogShelfPage(
    val categoryId: String,
    val label: String,
    val items: List<CatalogItem> = emptyList(),
)

/** One lazy page for one provider. [cursor] is opaque to the core. */
data class CatalogPage(
    val shelves: List<CatalogShelfPage> = emptyList(),
    val cursor: String = "",
    val hasMore: Boolean = false,
    val totalCount: Int? = null,
)

/** Bounds keep aggregate snapshots predictable on memory-constrained clients. */
data class CatalogLimits(
    val maxShelvesPerProvider: Int = 64,
    val maxItemsPerShelf: Int = 1000,
    val maxItemsPerProvider: Int = 5000,
    val maxAllItems: Int = 2000,
    val maxAlternates: Int = 8,
    val maxTitleLength: Int = 512,
    val maxTextLength: Int = 4096,
    val maxCursorLength: Int = 1024,
    val maxMessageLength: Int = 512,
)

enum class ProviderCatalogState { IDLE, LOADING, READY, EMPTY, ERROR, AUTH_REQUIRED, OFFLINE }

data class ProviderStatus(
    val providerId: String,
    val state: ProviderCatalogState = ProviderCatalogState.IDLE,
    val message: String = "",
    val itemCount: Int = 0,
    val shelfCount: Int = 0,
    val hasMore: Boolean = false,
    val nextCursor: String = "",
    val totalCount: Int? = null,
    val capped: Boolean = false,
    val revision: Long = 0L,
)

/** Order-preserving category inside one provider. Items are canonical references. */
data class CatalogShelf(
    val providerId: String,
    val categoryId: String,
    val label: String,
    val items: List<CatalogItemRef>,
)

/** An item in the aggregate view. [alternates] are equivalent items in other providers. */
data class AggregateItem(
    val ref: CatalogItemRef,
    val title: String,
    val categoryId: String = "",
    val logo: String = "",
    val locator: String = "",
    val alternates: List<CatalogItemRef> = emptyList(),
)

/** Owning provider and opaque locator for one aggregate item reference. */
data class CatalogResolution(
    val providerId: String,
    val itemId: String,
    val kind: CatalogItemKind,
    val title: String,
    val locator: String,
    val categoryId: String = "",
) {
    fun playbackTarget(): PlaybackTarget = PlaybackTarget(
        providerId, itemId,
        if (kind == CatalogItemKind.LIVE) PlaybackKind.LIVE else PlaybackKind.VOD,
    )
}

data class CatalogAppendResult(
    val providerId: String,
    val accepted: Int = 0,
    val duplicates: Int = 0,
    val rejected: Int = 0,
    val truncated: Boolean = false,
    val active: Boolean = true,
    val status: ProviderStatus,
)

/**
 * Multi-provider aggregate catalogue for folder/shelf browsing.
 *
 * Providers keep their configured order. Each provider owns ordered category shelves;
 * the optional [ALL_PROVIDER_ID] "All" shelf merges active providers in that order and
 * collapses the same canonical title across different providers into [AggregateItem.alternates].
 * Same-provider items with the same title remain distinct because they are different
 * canonical identities. Duplicate canonical refs within one provider are ignored.
 *
 * All operations are deterministic, pure in-memory domain logic; transport, storage,
 * scheduling, cancellation and UI stay with the host.
 */
class AggregateCatalog(folders: List<ProviderFolder>, private val limits: CatalogLimits = CatalogLimits()) {
    private data class ItemKey(val itemId: String, val kind: CatalogItemKind)
    private class MutableShelf(val categoryId: String, var label: String) {
        val items = mutableListOf<CatalogItemRef>()
    }
    private data class StoredItem(
        val ref: CatalogItemRef,
        val title: String,
        val canonicalTitle: String,
        val categoryId: String,
        val logo: String,
        val locator: String,
    )
    private class ProviderEntry(var folder: ProviderFolder) {
        val shelves = linkedMapOf<String, MutableShelf>()
        val items = linkedMapOf<ItemKey, StoredItem>()
        var status = ProviderStatus(folder.id)
        val active: Boolean get() = folder.enabled && folder.visible
    }

    private val providers = linkedMapOf<String, ProviderEntry>()

    init {
        require(limits.maxShelvesPerProvider > 0 && limits.maxItemsPerShelf > 0 &&
            limits.maxItemsPerProvider > 0 && limits.maxAllItems > 0 && limits.maxAlternates > 0 &&
            limits.maxTitleLength > 0 && limits.maxTextLength > 0 && limits.maxCursorLength > 0 &&
            limits.maxMessageLength > 0) { "Catalog limits must be positive" }
        for (folder in ProviderFolders.normalize(folders)) providers[folder.id] = ProviderEntry(folder)
    }

    private fun bound(value: String, maximum: Int): String = if (value.length <= maximum) value else value.substring(0, maximum)

    /** All configured folders, including hidden or disabled providers. */
    fun folders(): List<ProviderFolder> = providers.values.map { it.folder }

    /** Enabled and visible folders in their configured order. */
    fun activeProviders(): List<ProviderFolder> = providers.values.filter { it.active }.map { it.folder }

    fun provider(providerId: String): ProviderFolder? = providers[providerId]?.folder

    fun status(providerId: String): ProviderStatus? = providers[providerId]?.status

    /** Moves a configured provider to [toIndex] (clamped). Returns false for unknown ids. */
    fun moveProvider(providerId: String, toIndex: Int): Boolean {
        if (providerId !in providers) return false
        val entries = providers.values.toMutableList()
        val moved = entries.removeAt(entries.indexOfFirst { it.folder.id == providerId })
        entries.add(toIndex.coerceIn(0, entries.size), moved)
        providers.clear()
        for (entry in entries) providers[entry.folder.id] = entry
        return true
    }

    fun setEnabled(providerId: String, enabled: Boolean): Boolean = updateFolder(providerId) { it.copy(enabled = enabled) }

    fun setVisible(providerId: String, visible: Boolean): Boolean = updateFolder(providerId) { it.copy(visible = visible) }

    private fun updateFolder(providerId: String, change: (ProviderFolder) -> ProviderFolder): Boolean {
        val entry = providers[providerId] ?: return false
        val next = change(entry.folder)
        if (next == entry.folder) return true
        entry.folder = next
        entry.status = entry.status.copy(revision = entry.status.revision + 1)
        return true
    }

    /**
     * Marks a provider load as started. With [reset] old shelves and items are discarded
     * for a fresh catalogue; otherwise the next pages append to the current shelves.
     */
    fun beginLoad(providerId: String, reset: Boolean = false): Boolean {
        val entry = providers[providerId] ?: return false
        if (!entry.active) return false
        if (reset) {
            entry.shelves.clear()
            entry.items.clear()
        }
        entry.status = entry.status.copy(
            state = ProviderCatalogState.LOADING,
            message = "",
            itemCount = entry.items.size,
            shelfCount = entry.shelves.size,
            hasMore = false,
            nextCursor = "",
            totalCount = if (reset) null else entry.status.totalCount,
            capped = if (reset) false else entry.status.capped,
            revision = entry.status.revision + 1,
        )
        return true
    }

    /** Records a terminal failure while keeping any already appended items visible. */
    fun failLoad(providerId: String, state: ProviderCatalogState, message: String = ""): Boolean {
        if (state != ProviderCatalogState.ERROR && state != ProviderCatalogState.AUTH_REQUIRED &&
            state != ProviderCatalogState.OFFLINE) return false
        val entry = providers[providerId] ?: return false
        if (!entry.active) return false
        entry.status = entry.status.copy(
            state = state,
            message = bound(CoreText.trim(message), limits.maxMessageLength),
            itemCount = entry.items.size,
            shelfCount = entry.shelves.size,
            hasMore = false,
            nextCursor = "",
            revision = entry.status.revision + 1,
        )
        return true
    }

    /**
     * Appends one lazy page. Items keep first-seen order; duplicate canonical refs and
     * capacity overflow are not re-added. On a cap [CatalogAppendResult.truncated] is true
     * and unprocessed tail items are not counted. Inactive providers ignore pages.
     */
    fun append(providerId: String, page: CatalogPage): CatalogAppendResult {
        val entry = providers[providerId]
        if (entry == null) {
            val submitted = page.shelves.sumOf { it.items.size }
            return CatalogAppendResult(providerId, rejected = submitted, active = false, status = ProviderStatus(providerId))
        }
        if (!entry.active) {
            val submitted = page.shelves.sumOf { it.items.size }
            return CatalogAppendResult(providerId, rejected = submitted, active = false, status = entry.status)
        }
        var accepted = 0
        var duplicates = 0
        var rejected = 0
        var truncated = false
        var exhausted = false
        var stopped = false
        for (shelfPage in page.shelves) {
            if (stopped) break
            val categoryId = bound(shelfPage.categoryId.ifEmpty { "default" }, ProviderFolders.MAX_ID_LENGTH)
            val label = CoreText.trim(shelfPage.label).let { if (it.isEmpty()) categoryId else bound(it, ProviderFolders.MAX_LABEL_LENGTH) }
            val existingShelf = entry.shelves[categoryId]
            var shelf = existingShelf
            for (item in shelfPage.items) {
                if (item.ref.providerId != providerId || item.ref.itemId.length > limits.maxTextLength) {
                    rejected++
                    continue
                }
                if (entry.items.size >= limits.maxItemsPerProvider) {
                    truncated = true
                    exhausted = true
                    stopped = true
                    break
                }
                if (shelf != null && shelf.items.size >= limits.maxItemsPerShelf) {
                    truncated = true
                    break
                }
                if (shelf == null && entry.shelves.size >= limits.maxShelvesPerProvider) {
                    truncated = true
                    exhausted = true
                    break
                }
                val key = ItemKey(item.ref.itemId, item.ref.kind)
                if (entry.items.containsKey(key)) {
                    duplicates++
                    continue
                }
                if (shelf == null) {
                    shelf = MutableShelf(categoryId, label)
                    entry.shelves[categoryId] = shelf
                }
                val title = CoreText.trim(item.title).let { if (it.isEmpty()) item.ref.itemId else bound(it, limits.maxTitleLength) }
                val stored = StoredItem(
                    ref = item.ref,
                    title = title,
                    canonicalTitle = GuideNames.canonical(title).ifEmpty { item.ref.itemId.lowercase() },
                    categoryId = categoryId,
                    logo = bound(item.logo, limits.maxTextLength),
                    locator = bound(item.locator, limits.maxTextLength),
                )
                entry.items[key] = stored
                shelf.items += item.ref
                accepted++
            }
        }
        val itemCount = entry.items.size
        val cursor = bound(page.cursor, limits.maxCursorLength)
        val hasMore = page.hasMore && !exhausted && cursor.isNotEmpty()
        val total = page.totalCount?.takeIf { it >= 0 }?.let { maxOf(it, itemCount) }
        entry.status = entry.status.copy(
            state = if (itemCount == 0) ProviderCatalogState.EMPTY else ProviderCatalogState.READY,
            message = "",
            itemCount = itemCount,
            shelfCount = entry.shelves.size,
            hasMore = hasMore,
            nextCursor = if (hasMore) cursor else "",
            totalCount = total ?: entry.status.totalCount,
            capped = entry.status.capped || truncated,
            revision = entry.status.revision + 1,
        )
        return CatalogAppendResult(providerId, accepted, duplicates, rejected, truncated, true, entry.status)
    }

    /** Shelves of one active provider in first-seen category order. */
    fun shelves(providerId: String): List<CatalogShelf> {
        val entry = providers[providerId] ?: return emptyList()
        if (!entry.active) return emptyList()
        return entry.shelves.values.map { shelf ->
            CatalogShelf(providerId, shelf.categoryId, shelf.label, shelf.items.toList())
        }
    }

    /**
     * Merges active providers in folder order. Cross-provider duplicates of the same
     * [CatalogItemKind] and [GuideNames.canonical] title collapse into the first item;
     * later providers are recorded as bounded alternates. This shelf contains the
     * primary references of [items] in the same order.
     */
    fun allShelf(): CatalogShelf =
        CatalogShelf(ALL_PROVIDER_ID, ALL_CATEGORY_ID, ALL_LABEL, aggregateEntries().map { it.ref })


    /** Builds deduplicated aggregate entries over the active providers in priority order. */
    private fun aggregateEntries(
        maximum: Int = limits.maxAllItems,
        include: ((StoredItem) -> Boolean)? = null,
    ): List<AggregateItem> {
        val result = mutableListOf<AggregateItem>()
        val alternates = mutableMapOf<Int, MutableList<CatalogItemRef>>()
        val primaryByTitle = mutableMapOf<String, Int>()
        var considered = 0
        for (entry in providers.values) {
            if (!entry.active) continue
            for (shelf in entry.shelves.values) {
                for (ref in shelf.items) {
                    val stored = entry.items[ItemKey(ref.itemId, ref.kind)] ?: continue
                    if (include != null && !include(stored)) continue
                    if (considered >= maximum) return buildEntries(result, alternates)
                    considered++
                    val titleKey = ref.kind.name + "\u0000" + stored.canonicalTitle
                    val primary = primaryByTitle[titleKey]
                    if (primary != null && result[primary].ref.providerId != ref.providerId) {
                        val list = alternates.getOrPut(primary) { mutableListOf() }
                        if (list.size < limits.maxAlternates) list += ref
                        continue
                    }
                    if (primary != null) {
                        // Same provider, distinct canonical item with the same title.
                        result += AggregateItem(stored.ref, stored.title, stored.categoryId, stored.logo, stored.locator)
                        continue
                    }
                    primaryByTitle[titleKey] = result.size
                    result += AggregateItem(stored.ref, stored.title, stored.categoryId, stored.logo, stored.locator)
                }
            }
        }
        return buildEntries(result, alternates)
    }

    private fun buildEntries(items: List<AggregateItem>, alternates: Map<Int, List<CatalogItemRef>>): List<AggregateItem> {
        if (alternates.isEmpty()) return items
        return items.mapIndexed { index, item ->
            val list = alternates[index] ?: return@mapIndexed item
            item.copy(alternates = list.toList())
        }
    }

    fun items(): List<AggregateItem> = aggregateEntries()

    /** Aggregate entry for a canonical reference, including alternates collapsed into another item. */
    fun item(ref: CatalogItemRef): AggregateItem? {
        val entry = providers[ref.providerId] ?: return null
        if (!entry.active) return null
        val stored = entry.items[ItemKey(ref.itemId, ref.kind)] ?: return null
        return AggregateItem(stored.ref, stored.title, stored.categoryId, stored.logo, stored.locator)
    }

    /** Owning provider and locator for an aggregate item reference, without global active state. */
    fun resolve(ref: CatalogItemRef): CatalogResolution? {
        val entry = providers[ref.providerId] ?: return null
        if (!entry.active) return null
        val stored = entry.items[ItemKey(ref.itemId, ref.kind)] ?: return null
        return CatalogResolution(stored.ref.providerId, stored.ref.itemId, stored.ref.kind,
            stored.title, stored.locator, stored.categoryId)
    }

    fun resolve(item: AggregateItem): CatalogResolution? = resolve(item.ref)

    /** Global title search across active providers, deduplicated like [allShelf]. */
    fun search(query: String, kind: CatalogItemKind? = null, limit: Int = 50): List<AggregateItem> {
        val needle = GuideNames.normalized(query)
        if (needle.isEmpty() || limit <= 0) return emptyList()
        val maximum = minOf(limit, limits.maxAllItems)
        return aggregateEntries(maximum) { stored ->
            (kind == null || stored.ref.kind == kind) &&
                GuideNames.normalized(stored.title).contains(needle)
        }
    }

    companion object {
        const val ALL_PROVIDER_ID = "system:all"
        const val ALL_CATEGORY_ID = "all"
        const val ALL_LABEL = "All"
    }
}

/** Adapts an existing provider catalogue channel to the configured provider owner. */
fun CatalogChannel.asCatalogItem(providerId: String, logo: String = this.logo, locator: String = this.url): CatalogItem =
    CatalogItem(CatalogItemRef(providerId, itemId, CatalogItemKind.LIVE), name, logo, locator)
