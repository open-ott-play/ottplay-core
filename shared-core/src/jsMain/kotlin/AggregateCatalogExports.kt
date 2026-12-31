@file:OptIn(ExperimentalJsExport::class)

import play.ott.core.AggregateCatalog as CatalogCore
import play.ott.core.AggregateItem
import play.ott.core.CatalogItem
import play.ott.core.CatalogItemKind
import play.ott.core.CatalogItemRef
import play.ott.core.CatalogLimits
import play.ott.core.CatalogPage
import play.ott.core.CatalogResolution
import play.ott.core.CatalogShelf
import play.ott.core.CatalogShelfPage
import play.ott.core.ProviderCatalogState
import play.ott.core.ProviderFolder
import play.ott.core.ProviderStatus

internal fun aggString(value: dynamic, field: String): String {
    require(jsTypeOf(value) == "string") { "Catalog field '$field' must be a string" }
    return value.unsafeCast<String>()
}
internal fun aggOptionalString(value: dynamic, fallback: String): String =
    if (value == null) fallback else aggString(value, "value")
internal fun aggBool(value: dynamic, fallback: Boolean): Boolean {
    if (value == null) return fallback
    require(jsTypeOf(value) == "boolean") { "Catalog flag must be a boolean" }
    return value.unsafeCast<Boolean>()
}
internal fun aggInt(value: dynamic, fallback: Int): Int {
    if (value == null) return fallback
    require(jsTypeOf(value) == "number") { "Catalog limit must be a number" }
    val number = value.unsafeCast<Double>()
    require(number.isFinite() && kotlin.math.floor(number) == number && number >= Int.MIN_VALUE && number <= Int.MAX_VALUE) {
        "Catalog limit must be an integer"
    }
    return number.toInt()
}
internal fun aggKind(value: dynamic): CatalogItemKind = when {
    value == null -> CatalogItemKind.LIVE
    jsTypeOf(value) == "string" && value == "live" -> CatalogItemKind.LIVE
    jsTypeOf(value) == "string" && value == "media" -> CatalogItemKind.MEDIA
    else -> error("Unknown catalog item kind")
}
internal fun kindWire(kind: CatalogItemKind) = if (kind == CatalogItemKind.LIVE) "live" else "media"
private fun stateWire(state: ProviderCatalogState): String = when (state) {
    ProviderCatalogState.AUTH_REQUIRED -> "auth-required"
    else -> state.name.lowercase()
}
internal fun aggFolder(value: dynamic): ProviderFolder {
    require(value != null && jsTypeOf(value) == "object") { "Provider folder must be an object" }
    val id = aggString(value.id, "id")
    return ProviderFolder(id, aggOptionalString(value.label, id), aggBool(value.visible, true),
        aggBool(value.enabled, true), aggOptionalString(value.kind, ""))
}
internal fun aggLimits(value: dynamic): CatalogLimits {
    if (value == null) return CatalogLimits()
    require(jsTypeOf(value) == "object") { "Catalog limits must be an object" }
    val defaults = CatalogLimits()
    return CatalogLimits(
        aggInt(value.maxShelvesPerProvider, defaults.maxShelvesPerProvider),
        aggInt(value.maxItemsPerShelf, defaults.maxItemsPerShelf),
        aggInt(value.maxItemsPerProvider, defaults.maxItemsPerProvider),
        aggInt(value.maxAllItems, defaults.maxAllItems),
        aggInt(value.maxAlternates, defaults.maxAlternates),
        aggInt(value.maxTitleLength, defaults.maxTitleLength),
        aggInt(value.maxTextLength, defaults.maxTextLength),
        aggInt(value.maxCursorLength, defaults.maxCursorLength),
        aggInt(value.maxMessageLength, defaults.maxMessageLength),
    )
}
internal fun aggRef(value: dynamic): CatalogItemRef {
    require(value != null && jsTypeOf(value) == "object") { "Catalog item reference must be an object" }
    return CatalogItemRef(aggString(value.providerId, "providerId"), aggString(value.itemId, "itemId"), aggKind(value.kind))
}
internal fun aggItem(value: dynamic): CatalogItem {
    require(value != null && jsTypeOf(value) == "object") { "Catalog item must be an object" }
    return CatalogItem(aggRef(value.ref), aggOptionalString(value.title, ""), aggOptionalString(value.logo, ""),
        aggOptionalString(value.locator, ""))
}
internal fun aggShelfPage(value: dynamic): CatalogShelfPage {
    require(value != null && jsTypeOf(value) == "object") { "Catalog shelf must be an object" }
    val categoryId = aggOptionalString(value.categoryId, "")
    val label = aggOptionalString(value.label, categoryId)
    val items: dynamic = value.items
    val list = if (items == null) emptyList() else {
        require(jsTypeOf(items) == "object" && js("Array.isArray(items)").unsafeCast<Boolean>()) { "Catalog shelf items must be an array" }
        (0 until items.length.unsafeCast<Int>()).map { aggItem(items[it]) }
    }
    return CatalogShelfPage(categoryId, label, list)
}
internal fun aggPage(value: dynamic): CatalogPage {
    require(value != null && jsTypeOf(value) == "object") { "Catalog page must be an object" }
    val shelves: dynamic = value.shelves
    val list = if (shelves == null) emptyList() else {
        require(jsTypeOf(shelves) == "object" && js("Array.isArray(shelves)").unsafeCast<Boolean>()) { "Catalog shelves must be an array" }
        (0 until shelves.length.unsafeCast<Int>()).map { aggShelfPage(shelves[it]) }
    }
    val total: dynamic = value.totalCount
    val totalCount = if (total == null) null else aggInt(total, 0)
    return CatalogPage(list, aggOptionalString(value.cursor, ""), aggBool(value.hasMore, false), totalCount)
}
internal fun aggRefValue(ref: CatalogItemRef): dynamic {
    val row: dynamic = js("({})")
    row.providerId = ref.providerId; row.itemId = ref.itemId; row.kind = kindWire(ref.kind)
    return row
}
internal fun aggFolderValue(folder: ProviderFolder): dynamic {
    val row: dynamic = js("({})")
    row.id = folder.id; row.label = folder.label; row.visible = folder.visible
    row.enabled = folder.enabled; row.kind = folder.kind
    return row
}
internal fun aggStatusValue(status: ProviderStatus): dynamic {
    val row: dynamic = js("({})")
    row.providerId = status.providerId; row.state = stateWire(status.state); row.message = status.message
    row.itemCount = status.itemCount; row.shelfCount = status.shelfCount; row.hasMore = status.hasMore
    row.nextCursor = status.nextCursor; row.capped = status.capped; row.revision = status.revision
    if (status.totalCount != null) row.totalCount = status.totalCount
    return row
}
internal fun aggItemValue(item: AggregateItem): dynamic {
    val row: dynamic = js("({})")
    row.providerId = item.ref.providerId; row.itemId = item.ref.itemId; row.kind = kindWire(item.ref.kind)
    row.title = item.title; row.categoryId = item.categoryId; row.logo = item.logo; row.locator = item.locator
    row.alternates = item.alternates.map(::aggRefValue).toTypedArray()
    return row
}
internal fun aggShelfValue(shelf: CatalogShelf): dynamic {
    val row: dynamic = js("({})")
    row.providerId = shelf.providerId; row.categoryId = shelf.categoryId; row.label = shelf.label
    row.items = shelf.items.map(::aggRefValue).toTypedArray()
    return row
}
internal fun aggResolutionValue(resolution: CatalogResolution): dynamic {
    val row: dynamic = js("({})")
    row.providerId = resolution.providerId; row.itemId = resolution.itemId; row.kind = kindWire(resolution.kind)
    row.title = resolution.title; row.locator = resolution.locator; row.categoryId = resolution.categoryId
    val target: dynamic = js("({})")
    target.sourceId = resolution.providerId; target.channelId = resolution.itemId
    target.kind = if (resolution.kind == CatalogItemKind.LIVE) "live" else "vod"
    row.playbackTarget = target
    return row
}

/** Multi-provider aggregate catalogue ABI conversion; all rules live in commonMain. */
@JsExport
class AggregateCatalog(folders: Array<dynamic>, limits: dynamic = null) {
    internal val core = CatalogCore(folders.map(::aggFolder), aggLimits(limits))
    fun folders(): Array<dynamic> = core.folders().map(::aggFolderValue).toTypedArray()
    fun activeProviders(): Array<dynamic> = core.activeProviders().map(::aggFolderValue).toTypedArray()
    fun provider(providerId: String): dynamic = core.provider(providerId)?.let(::aggFolderValue)
    fun status(providerId: String): dynamic = core.status(providerId)?.let(::aggStatusValue)
    fun moveProvider(providerId: String, toIndex: Int): Boolean = core.moveProvider(providerId, toIndex)
    fun setEnabled(providerId: String, enabled: Boolean): Boolean = core.setEnabled(providerId, enabled)
    fun setVisible(providerId: String, visible: Boolean): Boolean = core.setVisible(providerId, visible)
    fun beginLoad(providerId: String, reset: Boolean = false): Boolean = core.beginLoad(providerId, reset)
    fun failLoad(providerId: String, state: String, message: String = ""): Boolean = core.failLoad(providerId,
        when (state) {
            "error" -> ProviderCatalogState.ERROR
            "auth-required" -> ProviderCatalogState.AUTH_REQUIRED
            "offline" -> ProviderCatalogState.OFFLINE
            else -> error("Unknown provider failure state")
        }, message)
    fun append(providerId: String, page: dynamic): dynamic {
        val result = core.append(providerId, aggPage(page))
        val row: dynamic = js("({})")
        row.providerId = result.providerId; row.accepted = result.accepted; row.duplicates = result.duplicates
        row.rejected = result.rejected; row.truncated = result.truncated; row.active = result.active
        row.status = aggStatusValue(result.status)
        return row
    }
    fun shelves(providerId: String): Array<dynamic> = core.shelves(providerId).map(::aggShelfValue).toTypedArray()
    fun allShelf(): dynamic = aggShelfValue(core.allShelf())
    fun items(): Array<dynamic> = core.items().map(::aggItemValue).toTypedArray()
    fun item(ref: dynamic): dynamic = core.item(aggRef(ref))?.let(::aggItemValue)
    fun resolve(ref: dynamic): dynamic = core.resolve(aggRef(ref))?.let(::aggResolutionValue)
    fun search(query: String, kind: dynamic = null, limit: Int = 50): Array<dynamic> =
        core.search(query, if (kind == null) null else aggKind(kind), limit).map(::aggItemValue).toTypedArray()
}
