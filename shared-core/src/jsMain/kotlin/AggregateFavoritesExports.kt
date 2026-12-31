@file:OptIn(ExperimentalJsExport::class)

import play.ott.core.AggregateFavorites as FavoritesCore
import play.ott.core.AggregateFavoriteEntry
import play.ott.core.PlaybackKind
import play.ott.core.PlaybackTarget

private fun favoritesLimit(value: dynamic): Int {
    if (value == null) return FavoritesCore.DEFAULT_LIMIT
    require(jsTypeOf(value) == "number") { "Favorites limit must be a number" }
    val number = value.unsafeCast<Double>()
    require(number.isFinite() && kotlin.math.floor(number) == number && number >= 1 && number <= FavoritesCore.MAX_LIMIT) {
        "Favorites limit must be an integer between 1 and 1000"
    }
    return number.toInt()
}

private fun favoriteTargetValue(target: PlaybackTarget?): dynamic {
    if (target == null) return null
    val row: dynamic = js("({})")
    row.sourceId = target.sourceId
    row.channelId = target.channelId
    row.kind = if (target.kind == PlaybackKind.LIVE) "live" else "vod"
    return row
}

private fun favoriteEntryValue(entry: AggregateFavoriteEntry): dynamic {
    val row: dynamic = js("({})")
    row.providerId = entry.ref.providerId
    row.itemId = entry.ref.itemId
    row.kind = kindWire(entry.ref.kind)
    row.title = entry.title
    row.state = entry.state
    row.available = entry.available
    row.playbackTarget = favoriteTargetValue(entry.playbackTarget)
    return row
}

/** Provider-aware global favorites ABI; all rules live in commonMain. */
@JsExport
class AggregateFavorites(catalog: AggregateCatalog, limit: dynamic = null) {
    private val core = FavoritesCore(catalog.core, favoritesLimit(limit))
    fun entries(): Array<dynamic> = core.entries().map(::favoriteEntryValue).toTypedArray()
    fun size(): Int = core.size()
    fun limit(): Int = core.limit()
    fun contains(ref: dynamic): Boolean = core.contains(aggRef(ref))
    fun add(ref: dynamic): Boolean = core.add(aggRef(ref))
    fun remove(ref: dynamic): Boolean = core.remove(aggRef(ref))
    fun toggle(ref: dynamic): Boolean = core.toggle(aggRef(ref))
    fun clear(): Int = core.clear()
    fun prune(): Int = core.prune()
    fun playbackTarget(ref: dynamic): dynamic = favoriteTargetValue(core.playbackTarget(aggRef(ref)))
}
