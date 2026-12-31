package play.ott.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AggregateFavoritesTest {
    private fun folder(id: String, label: String = id.uppercase(), visible: Boolean = true, enabled: Boolean = true) =
        ProviderFolder(id, label, visible, enabled)

    private fun item(provider: String, id: String, title: String, kind: CatalogItemKind = CatalogItemKind.LIVE) =
        CatalogItem(CatalogItemRef(provider, id, kind), title, "", "$provider://$id")

    private fun page(vararg shelves: CatalogShelfPage) = CatalogPage(shelves.toList())
    private fun shelf(category: String, vararg items: CatalogItem) = CatalogShelfPage(category, category, items.toList())

    private fun catalog(vararg folders: ProviderFolder): AggregateCatalog = AggregateCatalog(folders.toList())

    @Test fun favoritesKeepCanonicalIdentityAndBoundedLimit() {
        val catalog = catalog(folder("m3u"), folder("plex"))
        catalog.append("m3u", page(shelf("news", item("m3u", "1", "News"), item("m3u", "1", "News", CatalogItemKind.MEDIA))))
        catalog.append("plex", page(shelf("movies", item("plex", "42", "News", CatalogItemKind.MEDIA))))
        val favorites = AggregateFavorites(catalog, 2)
        assertEquals(2, favorites.limit())
        assertEquals(0, favorites.size())
        val live = CatalogItemRef("m3u", "1", CatalogItemKind.LIVE)
        val media = CatalogItemRef("m3u", "1", CatalogItemKind.MEDIA)
        val plex = CatalogItemRef("plex", "42", CatalogItemKind.MEDIA)
        assertTrue(favorites.add(live))
        assertTrue(favorites.contains(live))
        assertFalse(favorites.contains(media))
        assertTrue(favorites.add(media))
        assertFalse(favorites.add(media), "duplicate canonical ref is ignored")
        assertFalse(favorites.add(plex), "limit is enforced")
        assertEquals(listOf(live, media), favorites.entries().map { it.ref })
        assertFalse(favorites.add(CatalogItemRef("m3u", "missing")), "only resolved items can be added")
        assertFalse(favorites.add(CatalogItemRef("unknown", "1")))
        assertFalse(favorites.toggle(plex), "full or unavailable toggle does not add")
        assertFalse(favorites.toggle(media))
        assertFalse(favorites.contains(media))
        assertTrue(favorites.add(plex))
        assertEquals(2, favorites.size())
        assertEquals(2, favorites.clear())
        assertEquals(0, favorites.size())
        assertFailsWith<IllegalArgumentException> { AggregateFavorites(catalog, 0) }
        assertFailsWith<IllegalArgumentException> { AggregateFavorites(catalog, AggregateFavorites.MAX_LIMIT + 1) }
    }

    @Test fun availabilityMirrorsProviderStateAndKeepsTitleSnapshot() {
        val catalog = catalog(folder("m3u"), folder("plex", visible = false), folder("xtream", enabled = false), folder("lg"))
        catalog.append("m3u", page(shelf("news", item("m3u", "1", "Original"))))
        catalog.append("lg", page(shelf("channels", item("lg", "7", "LG One"))))
        val favorites = AggregateFavorites(catalog)
        val ref = CatalogItemRef("m3u", "1")
        val lgRef = CatalogItemRef("lg", "7")
        assertTrue(favorites.add(ref))
        assertTrue(favorites.add(lgRef))

        assertTrue(catalog.failLoad("m3u", ProviderCatalogState.AUTH_REQUIRED, "sign in"))
        var entry = favorites.entries().first { it.ref == ref }
        assertEquals(AggregateFavorites.AUTH_REQUIRED, entry.state)
        assertFalse(entry.available)
        assertNull(entry.playbackTarget)
        assertEquals("Original", entry.title, "stored title survives while unavailable")
        assertNull(favorites.playbackTarget(ref))
        assertTrue(catalog.failLoad("m3u", ProviderCatalogState.OFFLINE))
        assertEquals(AggregateFavorites.OFFLINE, favorites.entries().first { it.ref == ref }.state)
        assertTrue(catalog.failLoad("m3u", ProviderCatalogState.ERROR))
        assertEquals(AggregateFavorites.ERROR, favorites.entries().first { it.ref == ref }.state)

        assertTrue(catalog.beginLoad("m3u", true))
        assertEquals(AggregateFavorites.LOADING, favorites.entries().first { it.ref == ref }.state)
        catalog.append("m3u", page(shelf("news", item("m3u", "1", "Renamed"))))
        entry = favorites.entries().first { it.ref == ref }
        assertEquals(AggregateFavorites.READY, entry.state)
        assertTrue(entry.available)
        assertEquals("Renamed", entry.title)
        assertNotNull(entry.playbackTarget)

        assertTrue(catalog.setVisible("lg", false))
        assertEquals(AggregateFavorites.UNAVAILABLE, favorites.entries().first { it.ref == lgRef }.state)
        assertEquals(1, favorites.prune(), "unavailable favorite is pruned")
        assertTrue(favorites.contains(ref))
        assertTrue(catalog.failLoad("m3u", ProviderCatalogState.AUTH_REQUIRED))
        assertEquals(0, favorites.prune(), "temporary auth failure is not pruned")

        assertTrue(favorites.add(lgRef) == false)
        catalog.setVisible("lg", true)
        assertTrue(favorites.add(lgRef))
        catalog.setEnabled("lg", false)
        assertEquals(AggregateFavorites.UNAVAILABLE, favorites.entries().first { it.ref == lgRef }.state)
        assertTrue(catalog.setEnabled("lg", true))
        assertEquals(AggregateFavorites.READY, favorites.entries().first { it.ref == lgRef }.state)
    }

    @Test fun loadingMissingAndHiddenStatesAreExplicit() {
        val catalog = catalog(folder("m3u"), folder("hidden", visible = false))
        catalog.append("m3u", page(shelf("news", item("m3u", "1", "One"))))
        val favorites = AggregateFavorites(catalog)
        val ref = CatalogItemRef("m3u", "1")
        assertTrue(favorites.add(ref))
        assertTrue(catalog.beginLoad("m3u", true))
        assertEquals(AggregateFavorites.LOADING, favorites.entries().single().state)
        assertFalse(favorites.entries().single().available)
        assertTrue(catalog.beginLoad("m3u", false))
        catalog.append("m3u", page(shelf("news")))
        assertEquals(AggregateFavorites.MISSING, favorites.entries().single().state)
        assertEquals(1, favorites.prune())
        assertFalse(favorites.contains(ref))
        assertFalse(favorites.add(CatalogItemRef("hidden", "1")))
    }

    @Test fun playbackTargetUsesOwningProviderWithoutChangingAggregateOrder() {
        val catalog = catalog(folder("m3u"), folder("plex", label = "Plex"))
        catalog.append("m3u", page(shelf("news", item("m3u", "1", "News"))))
        catalog.append("plex", page(shelf("movies", item("plex", "42", "Movie", CatalogItemKind.MEDIA))))
        val favorites = AggregateFavorites(catalog)
        val live = CatalogItemRef("m3u", "1")
        val media = CatalogItemRef("plex", "42", CatalogItemKind.MEDIA)
        assertTrue(favorites.add(live))
        assertTrue(favorites.add(media))
        val before = catalog.activeProviders().map { it.id }
        val liveTarget = favorites.playbackTarget(live)!!
        assertEquals("m3u", liveTarget.sourceId)
        assertEquals("1", liveTarget.channelId)
        assertEquals(PlaybackKind.LIVE, liveTarget.kind)
        val mediaTarget = favorites.playbackTarget(media)!!
        assertEquals("plex", mediaTarget.sourceId)
        assertEquals("42", mediaTarget.channelId)
        assertEquals(PlaybackKind.VOD, mediaTarget.kind)
        assertNull(favorites.playbackTarget(CatalogItemRef("plex", "1")), "not a stored favorite")
        assertEquals(before, catalog.activeProviders().map { it.id }, "playback resolution never reorders providers")
        assertEquals(listOf("m3u", "plex"), catalog.folders().map { it.id })
        assertEquals("News", catalog.resolve(live)!!.title)
    }

    @Test fun storedTitleIsBoundedAndUsesCatalogTitleWhenAvailable() {
        val catalog = catalog(folder("m3u"))
        val longTitle = "x".repeat(900)
        catalog.append("m3u", page(shelf("news", item("m3u", "1", longTitle))))
        val favorites = AggregateFavorites(catalog)
        val ref = CatalogItemRef("m3u", "1")
        assertTrue(favorites.add(ref))
        assertEquals(512, favorites.entries().single().title.length)
        assertEquals(AggregateFavorites.MAX_TITLE_LENGTH, favorites.entries().single().title.length)
    }
}
