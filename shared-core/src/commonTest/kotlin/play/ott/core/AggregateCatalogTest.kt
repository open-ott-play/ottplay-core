package play.ott.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AggregateCatalogTest {
    private fun folder(id: String, label: String = id.uppercase(), visible: Boolean = true, enabled: Boolean = true, kind: String = "") =
        ProviderFolder(id, label, visible, enabled, kind)

    private fun item(provider: String, id: String, title: String, kind: CatalogItemKind = CatalogItemKind.LIVE,
        logo: String = "", locator: String = "$provider://$id") =
        CatalogItem(CatalogItemRef(provider, id, kind), title, logo, locator)

    private fun page(vararg shelves: CatalogShelfPage, cursor: String = "", hasMore: Boolean = false, total: Int? = null) =
        CatalogPage(shelves.toList(), cursor, hasMore, total)

    private fun shelf(category: String, label: String = category, vararg items: CatalogItem) =
        CatalogShelfPage(category, label, items.toList())

    @Test fun foldersKeepStableOrderAndNormalizeWithoutDuplicates() {
        val folders = listOf(
            folder("m3u", "  M3U  ", kind = " m3u "),
            folder("", "Ignored"),
            folder("plex", "Plex", kind = "plex"),
            folder("m3u", "Duplicate"),
            folder("bad\nid", "Ignored"),
        )
        val normalized = ProviderFolders.normalize(folders)
        assertEquals(listOf("m3u", "plex"), normalized.map { it.id })
        assertEquals("M3U", normalized[0].label)
        assertEquals("m3u", normalized[0].kind)
        assertEquals("Plex", normalized[1].label)
        assertEquals(listOf("plex", "m3u"), ProviderFolders.ordered(normalized, listOf("plex", "missing", "plex")).map { it.id })
        assertEquals(listOf("m3u", "plex"), ProviderFolders.ordered(normalized, emptyList()).map { it.id })
        assertEquals(64, ProviderFolders.normalize((0 until 100).map { folder("p$it") }).size)
        assertFalse(ProviderFolders.validId(""))
        assertFalse(ProviderFolders.validId("a\u007fb"))
    }

    @Test fun providerOrderVisibilityAndEnabledStateControlAggregation() {
        val catalog = AggregateCatalog(listOf(
            folder("vportal"), folder("m3u"), folder("plex", visible = false), folder("xtream", enabled = false),
        ))
        assertEquals(listOf("vportal", "m3u"), catalog.activeProviders().map { it.id })
        assertEquals(4, catalog.folders().size)
        assertTrue(catalog.append("vportal", page(shelf("news", "News", item("vportal", "1", "One")))).active)
        assertTrue(catalog.append("m3u", page(shelf("news", "News", item("m3u", "2", "Two")))).active)
        val hidden = catalog.append("plex", page(shelf("movies", "Movies", item("plex", "3", "Three", CatalogItemKind.MEDIA))))
        assertFalse(hidden.active)
        assertEquals(1, hidden.rejected)
        assertEquals(ProviderCatalogState.IDLE, hidden.status.state)
        assertTrue(catalog.shelves("plex").isEmpty())
        assertTrue(catalog.shelves("xtream").isEmpty())
        assertEquals(listOf("vportal", "m3u"), catalog.allShelf().items.map { it.providerId })
        assertNull(catalog.resolve(CatalogItemRef("plex", "3", CatalogItemKind.MEDIA)))

        assertTrue(catalog.setVisible("plex", true))
        assertTrue(catalog.append("plex", page(shelf("movies", "Movies", item("plex", "3", "Three", CatalogItemKind.MEDIA)))).active)
        assertEquals(listOf("vportal", "m3u", "plex"), catalog.activeProviders().map { it.id })
        assertEquals(listOf("vportal", "m3u", "plex"), catalog.allShelf().items.map { it.providerId })

        assertTrue(catalog.setEnabled("m3u", false))
        assertTrue(catalog.shelves("m3u").isEmpty())
        assertEquals(listOf("vportal", "plex"), catalog.activeProviders().map { it.id })
        assertEquals(listOf("vportal", "plex"), catalog.allShelf().items.map { it.providerId })
        assertNull(catalog.resolve(CatalogItemRef("m3u", "2")))
        assertFalse(catalog.beginLoad("m3u"))
        assertFalse(catalog.failLoad("m3u", ProviderCatalogState.ERROR))

        assertTrue(catalog.setEnabled("m3u", true))
        assertEquals(listOf("2"), catalog.shelves("m3u").single().items.map { it.itemId })

        assertTrue(catalog.moveProvider("plex", 0))
        assertEquals(listOf("plex", "vportal", "m3u"), catalog.activeProviders().map { it.id })
        assertEquals(listOf("plex", "vportal", "m3u"), catalog.allShelf().items.map { it.providerId })
        assertFalse(catalog.moveProvider("missing", 0))
    }

    @Test fun providerShelvesPreserveCategoryAndItemOrderAndCanonicalIdentity() {
        val catalog = AggregateCatalog(listOf(folder("m3u")))
        val first = catalog.append("m3u", page(
            shelf("news", "News", item("m3u", "1", " One ", logo = "logo://1"), item("m3u", "2", "Two")),
            shelf("sport", "Sport", item("m3u", "3", "Three")),
            shelf("news", "Renamed", item("m3u", "4", "Four")),
            shelf("news", "News", item("m3u", "1", "Duplicate id"), item("m3u", "1", "Live variant", CatalogItemKind.MEDIA)),
            shelf("empty", "Empty"),
        ))
        assertEquals(5, first.accepted)
        assertEquals(1, first.duplicates)
        assertEquals(ProviderCatalogState.READY, first.status.state)
        assertEquals(2, first.status.shelfCount)
        assertEquals(5, first.status.itemCount)
        val shelves = catalog.shelves("m3u")
        assertEquals(listOf("news", "sport"), shelves.map { it.categoryId })
        assertEquals("News", shelves[0].label)
        assertEquals(listOf("1", "2", "4", "1"), shelves[0].items.map { it.itemId })
        assertEquals(listOf("3"), shelves[1].items.map { it.itemId })
        assertEquals(1, shelves[0].items.count { it.itemId == "1" && it.kind == CatalogItemKind.LIVE })
        assertEquals(1, shelves[0].items.count { it.itemId == "1" && it.kind == CatalogItemKind.MEDIA })
        assertEquals("One", catalog.item(CatalogItemRef("m3u", "1"))!!.title)
        assertEquals("logo://1", catalog.item(CatalogItemRef("m3u", "1"))!!.logo)
        assertEquals("m3u://1", catalog.resolve(CatalogItemRef("m3u", "1"))!!.locator)
    }

    @Test fun foreignProviderItemsAreRejectedAndUnknownProviderIsInactive() {
        val catalog = AggregateCatalog(listOf(folder("m3u")))
        val result = catalog.append("m3u", page(
            shelf("news", "News", item("m3u", "1", "One"), item("other", "2", "Foreign")),
            shelf("news", "News", item("m3u", "3", "Three")),
        ))
        assertEquals(2, result.accepted)
        assertEquals(1, result.rejected)
        assertEquals(2, result.status.itemCount)
        assertNull(catalog.resolve(CatalogItemRef("other", "2")))
        val unknown = catalog.append("unknown", CatalogPage(listOf(shelf("x", "X", item("unknown", "1", "One")))))
        assertFalse(unknown.active)
        assertEquals(1, unknown.rejected)
        assertNull(catalog.status("unknown"))
        assertFalse(catalog.beginLoad("unknown"))
        assertFalse(catalog.failLoad("unknown", ProviderCatalogState.AUTH_REQUIRED, "login"))
        assertNull(catalog.provider("unknown"))
    }

    @Test fun lazyPagesAppendProgressivelyAndTrackStateCursorAndTotal() {
        val catalog = AggregateCatalog(listOf(folder("m3u")))
        assertEquals(ProviderCatalogState.IDLE, catalog.status("m3u")!!.state)
        assertTrue(catalog.beginLoad("m3u", reset = true))
        assertEquals(ProviderCatalogState.LOADING, catalog.status("m3u")!!.state)
        val first = catalog.append("m3u", page(
            shelf("news", "News", item("m3u", "1", "One"), item("m3u", "2", "Two")),
            cursor = "c1", hasMore = true, total = 5,
        ))
        assertEquals(2, first.accepted)
        assertTrue(first.status.hasMore)
        assertEquals("c1", first.status.nextCursor)
        assertEquals(5, first.status.totalCount)
        assertTrue(first.status.revision >= 2L)
        val second = catalog.append("m3u", page(
            shelf("news", "News", item("m3u", "2", "Two again"), item("m3u", "3", "Three")),
            shelf("sport", "Sport", item("m3u", "4", "Four")),
            cursor = "c2", hasMore = true, total = 5,
        ))
        assertEquals(2, second.accepted)
        assertEquals(1, second.duplicates)
        assertEquals("c2", second.status.nextCursor)
        assertEquals(listOf("1", "2", "3"), catalog.shelves("m3u")[0].items.map { it.itemId })
        assertEquals(listOf("news", "sport"), catalog.shelves("m3u").map { it.categoryId })
        assertEquals("Two", catalog.item(CatalogItemRef("m3u", "2"))!!.title)

        val last = catalog.append("m3u", page(shelf("sport", "Sport", item("m3u", "5", "Five")), cursor = "ignored", hasMore = false, total = 5))
        assertEquals(1, last.accepted)
        assertFalse(last.status.hasMore)
        assertEquals("", last.status.nextCursor)
        assertEquals(ProviderCatalogState.READY, last.status.state)
        assertEquals(5, last.status.itemCount)
        assertEquals(listOf("1", "2", "3", "4", "5"), catalog.allShelf().items.map { it.itemId })

        assertTrue(catalog.beginLoad("m3u", reset = true))
        assertEquals(0, catalog.status("m3u")!!.itemCount)
        assertTrue(catalog.shelves("m3u").isEmpty())
        assertEquals(ProviderCatalogState.LOADING, catalog.status("m3u")!!.state)

        val empty = catalog.append("m3u", page(cursor = "", hasMore = false))
        assertEquals(0, empty.accepted)
        assertEquals(ProviderCatalogState.EMPTY, empty.status.state)
        assertEquals(0, empty.status.itemCount)
    }

    @Test fun hasMoreRequiresNonEmptyCursorAndDoesNotResurrectAfterError() {
        val catalog = AggregateCatalog(listOf(folder("m3u")))
        catalog.beginLoad("m3u")
        val noCursor = catalog.append("m3u", page(shelf("news", "News", item("m3u", "1", "One")), cursor = "", hasMore = true))
        assertFalse(noCursor.status.hasMore)
        assertEquals("", noCursor.status.nextCursor)
        val longCursor = catalog.append("m3u", page(shelf("news", "News", item("m3u", "2", "Two")), cursor = "c".repeat(5000), hasMore = true))
        assertTrue(longCursor.status.hasMore)
        assertEquals(1024, longCursor.status.nextCursor.length)

        val error = catalog.append("m3u", page(shelf("news", "News", item("m3u", "3", "Three")), cursor = "c1", hasMore = true))
        assertEquals("c1", error.status.nextCursor)
        assertTrue(catalog.failLoad("m3u", ProviderCatalogState.ERROR, "  network down  "))
        val status = catalog.status("m3u")!!
        assertEquals(ProviderCatalogState.ERROR, status.state)
        assertEquals("network down", status.message)
        assertFalse(status.hasMore)
        assertEquals("", status.nextCursor)
        assertEquals(3, status.itemCount)
        assertEquals(3, catalog.shelves("m3u").single().items.size)
    }

    @Test fun errorAuthOfflineStatesAreDistinctAndRetryKeepsOrResetsItems() {
        val catalog = AggregateCatalog(listOf(folder("m3u"), folder("plex")))
        catalog.beginLoad("m3u")
        catalog.append("m3u", page(shelf("news", "News", item("m3u", "1", "One"))))
        assertFalse(catalog.failLoad("m3u", ProviderCatalogState.READY, "bad"))
        assertFalse(catalog.failLoad("m3u", ProviderCatalogState.LOADING, "bad"))
        assertTrue(catalog.failLoad("m3u", ProviderCatalogState.AUTH_REQUIRED, "token expired"))
        assertEquals(ProviderCatalogState.AUTH_REQUIRED, catalog.status("m3u")!!.state)
        assertEquals("token expired", catalog.status("m3u")!!.message)
        assertEquals(1, catalog.shelves("m3u").single().items.size)

        assertTrue(catalog.beginLoad("m3u"))
        assertEquals(ProviderCatalogState.LOADING, catalog.status("m3u")!!.state)
        assertEquals("", catalog.status("m3u")!!.message)
        assertEquals(1, catalog.status("m3u")!!.itemCount)
        catalog.append("m3u", page(shelf("news", "News", item("m3u", "2", "Two"))))
        assertEquals(2, catalog.shelves("m3u").single().items.size)

        assertTrue(catalog.failLoad("plex", ProviderCatalogState.OFFLINE, "no route"))
        assertEquals(ProviderCatalogState.OFFLINE, catalog.status("plex")!!.state)
        assertTrue(catalog.failLoad("plex", ProviderCatalogState.ERROR, "x".repeat(2000)))
        assertEquals(512, catalog.status("plex")!!.message.length)
        assertEquals(ProviderCatalogState.ERROR, catalog.status("plex")!!.state)
        val page = catalog.append("plex", page(shelf("movies", "Movies", item("plex", "m1", "Movie", CatalogItemKind.MEDIA))))
        assertEquals(ProviderCatalogState.READY, page.status.state)
        assertEquals("", page.status.message)
    }

    @Test fun crossProviderDedupPrefersProviderOrderAndKeepsBoundedAlternates() {
        val catalog = AggregateCatalog(listOf(folder("vportal"), folder("m3u"), folder("plex")), CatalogLimits(maxAlternates = 2))
        catalog.append("m3u", page(shelf("news", "News", item("m3u", "m1", "News HD"), item("m3u", "m2", "News"))))
        catalog.append("vportal", page(shelf("news", "News", item("vportal", "v1", "  HD   News  "))))
        catalog.append("plex", page(shelf("news", "News", item("plex", "p1", "News", CatalogItemKind.MEDIA))))

        // Provider order decides the primary, independent of append arrival order.
        val all = catalog.allShelf()
        assertEquals(listOf("vportal", "plex"), all.items.map { it.providerId })
        val items = catalog.items()
        assertEquals(listOf("vportal:v1", "plex:p1"), items.map { it.ref.providerId + ":" + it.ref.itemId })
        val primary = items[0]
        assertEquals("HD   News", primary.title)
        assertEquals("vportal", primary.ref.providerId)
        assertEquals(listOf(CatalogItemRef("m3u", "m1"), CatalogItemRef("m3u", "m2")), primary.alternates)
        // Media and live kinds never collapse into one entry.
        assertEquals(emptyList(), items[1].alternates)

        // Reordering providers changes the primary and alternates deterministically.
        assertTrue(catalog.moveProvider("plex", 0))
        val reordered = catalog.items()
        assertEquals(listOf("plex:p1", "vportal:v1"), reordered.map { it.ref.providerId + ":" + it.ref.itemId })
        assertEquals(emptyList(), reordered[0].alternates)
        assertEquals(listOf(CatalogItemRef("m3u", "m1"), CatalogItemRef("m3u", "m2")), reordered[1].alternates)
    }

    @Test fun sameProviderDuplicateTitlesStayDistinctUntilAnotherProviderMatches() {
        val catalog = AggregateCatalog(listOf(folder("m3u"), folder("vportal")))
        catalog.append("m3u", page(
            shelf("a", "A", item("m3u", "1", "News HD"), item("m3u", "2", "HD News")),
            shelf("b", "B", item("m3u", "3", "News")),
        ))
        val items = catalog.items()
        assertEquals(3, items.size)
        assertTrue(items.all { it.alternates.isEmpty() })
        assertEquals(listOf("1", "2", "3"), catalog.allShelf().items.map { it.itemId })

        catalog.append("vportal", page(shelf("a", "A", item("vportal", "9", "news"))))
        val merged = catalog.items()
        assertEquals(3, merged.size)
        assertEquals(listOf(CatalogItemRef("m3u", "1")), merged.map { it.ref }.take(1))
        assertEquals(listOf(CatalogItemRef("vportal", "9")), merged[0].alternates)
        assertTrue(merged.drop(1).all { it.alternates.isEmpty() })
    }

    @Test fun alternateLimitAndSearchWorkOverActiveProviders() {
        val folders = (0 until 8).map { folder("p$it") }
        val catalog = AggregateCatalog(folders, CatalogLimits(maxAlternates = 2))
        for (index in folders.indices) {
            catalog.append("p$index", page(shelf("news", "News", item("p$index", "id$index", "Common Title"))))
        }
        val primary = catalog.items().single()
        assertEquals("p0", primary.ref.providerId)
        assertEquals(listOf(CatalogItemRef("p1", "id1"), CatalogItemRef("p2", "id2")), primary.alternates)
        // Every provider still resolves under its own provider id.
        for (index in folders.indices) {
            val resolution = assertNotNull(catalog.resolve(CatalogItemRef("p$index", "id$index")))
            assertEquals("p$index", resolution.providerId)
            assertEquals("p$index://id$index", resolution.locator)
            assertEquals("Common Title", resolution.title)
        }

        catalog.append("p0", page(shelf("movies", "Movies", item("p0", "movie1", "Another Movie", CatalogItemKind.MEDIA))))
        assertEquals(listOf("id0"), catalog.search("  COMMON   title ").map { it.ref.itemId })
        assertEquals(listOf("movie1"), catalog.search("another", kind = CatalogItemKind.MEDIA).map { it.ref.itemId })
        assertTrue(catalog.search("another", kind = CatalogItemKind.LIVE).isEmpty())
        assertTrue(catalog.search("").isEmpty())
        assertTrue(catalog.search("common", limit = 0).isEmpty())
        assertEquals(1, catalog.search("common", limit = 1).size)
    }

    @Test fun resolutionBindsPlaybackTargetToOwningProviderWithoutActiveState() {
        val catalog = AggregateCatalog(listOf(folder("m3u"), folder("plex")))
        catalog.append("m3u", page(shelf("news", "News", item("m3u", "ch1", "News", locator = "m3u-stream://ch1"))))
        catalog.append("plex", page(shelf("movies", "Movies", item("plex", "42", "Movie", CatalogItemKind.MEDIA, locator = "plex://server/42"))))
        val live = assertNotNull(catalog.resolve(CatalogItemRef("m3u", "ch1")))
        assertEquals("m3u", live.providerId)
        assertEquals("m3u-stream://ch1", live.locator)
        assertEquals(PlaybackTarget("m3u", "ch1", PlaybackKind.LIVE), live.playbackTarget())
        val media = assertNotNull(catalog.resolve(CatalogItemRef("plex", "42", CatalogItemKind.MEDIA)))
        assertEquals("plex", media.providerId)
        assertEquals("plex://server/42", media.locator)
        assertEquals(PlaybackTarget("plex", "42", PlaybackKind.VOD), media.playbackTarget())
        assertNull(catalog.resolve(CatalogItemRef("plex", "42", CatalogItemKind.LIVE)))
        assertNull(catalog.resolve(CatalogItemRef("missing", "42")))
        assertEquals(live, catalog.resolve(catalog.item(CatalogItemRef("m3u", "ch1"))!!))
    }

    @Test fun limitsBoundShelvesItemsTitlesTextsAndAllShelfDeterministically() {
        val limits = CatalogLimits(
            maxShelvesPerProvider = 2, maxItemsPerShelf = 2, maxItemsPerProvider = 3,
            maxAllItems = 2, maxTitleLength = 8, maxTextLength = 16,
        )
        val catalog = AggregateCatalog(listOf(folder("a"), folder("b")), limits)
        val longTitle = "Long title that is truncated"
        val result = catalog.append("a", page(
            shelf("s1", "S1",
                item("a", "1", longTitle, logo = "l".repeat(100), locator = "x".repeat(100)),
                item("a", "2", "Two"),
                item("a", "3", "Three"),
            ),
            shelf("s2", "S2", item("a", "4", "Four")),
            shelf("s3", "S3", item("a", "5", "Five")),
            shelf("s4", "S4", item("a", "6", "Six")),
        ))
        assertEquals(3, result.accepted)
        assertTrue(result.truncated)
        assertTrue(result.status.capped)
        assertFalse(result.status.hasMore)
        assertEquals(listOf("s1", "s2"), catalog.shelves("a").map { it.categoryId })
        assertEquals(listOf("1", "2"), catalog.shelves("a")[0].items.map { it.itemId })
        assertEquals(listOf("4"), catalog.shelves("a")[1].items.map { it.itemId })
        val stored = catalog.item(CatalogItemRef("a", "1"))!!
        assertEquals(8, stored.title.length)
        assertEquals(longTitle.take(8), stored.title)
        assertEquals(16, stored.logo.length)
        assertEquals(16, stored.locator.length)

        catalog.append("a", page(shelf("s1", "S1", item("a", "7", "Seven")), cursor = "c", hasMore = true))
        assertEquals(3, catalog.status("a")!!.itemCount)
        assertFalse(catalog.status("a")!!.hasMore)
        assertEquals(listOf("1", "2"), catalog.allShelf().items.map { it.itemId })
        catalog.append("b", page(shelf("s1", "S1", item("b", "8", "Eight"))))
        assertEquals(listOf("1", "2"), catalog.allShelf().items.map { it.itemId })
        assertEquals(2, catalog.items().size)
    }

    @Test fun resetClearsCappedAndCursorStateAndEmptyPageAfterResetIsEmpty() {
        val catalog = AggregateCatalog(listOf(folder("m3u")), CatalogLimits(maxItemsPerProvider = 1))
        catalog.beginLoad("m3u")
        val first = catalog.append("m3u", page(shelf("news", "News", item("m3u", "1", "One"), item("m3u", "2", "Two"))))
        assertTrue(first.truncated)
        assertTrue(first.status.capped)
        val second = catalog.append("m3u", page(shelf("news", "News", item("m3u", "3", "Three"))))
        assertTrue(second.truncated)
        assertEquals(1, second.status.itemCount)

        catalog.beginLoad("m3u", reset = true)
        assertFalse(catalog.status("m3u")!!.capped)
        assertEquals(0, catalog.status("m3u")!!.itemCount)
        val fresh = catalog.append("m3u", page(shelf("news", "News", item("m3u", "4", "Four"))))
        assertFalse(fresh.truncated)
        assertEquals(listOf("4"), catalog.shelves("m3u").single().items.map { it.itemId })
        assertEquals(1, catalog.status("m3u")!!.itemCount)
    }

    @Test fun catalogChannelAdaptsToConfiguredProviderOwner() {
        val channel = CatalogChannel("xtream:stream:7", "7", "News", "xtream:category:1", "News",
            "logo", "http://example/7.m3u8")
        val adapted = channel.asCatalogItem("xtream")
        assertEquals(CatalogItemRef("xtream", "xtream:stream:7", CatalogItemKind.LIVE), adapted.ref)
        assertEquals("News", adapted.title)
        assertEquals("logo", adapted.logo)
        assertEquals("http://example/7.m3u8", adapted.locator)
        val catalog = AggregateCatalog(listOf(folder("xtream")))
        catalog.append("xtream", page(shelf(channel.groupId, channel.groupName, adapted)))
        assertEquals(channel.itemId, catalog.allShelf().items.single().itemId)

        val urlOnly = CatalogChannel("stalker:channel:http://portal/live.m3u8", "", "URL only",
            "stalker:category:Other", "Other", "", "http://portal/live.m3u8")
        val stalker = AggregateCatalog(listOf(folder("stalker")))
        val result = stalker.append("stalker", page(shelf(urlOnly.groupId, urlOnly.groupName, urlOnly.asCatalogItem("stalker"))))
        assertEquals(1, result.accepted)
        assertEquals("stalker", stalker.allShelf().items.single().providerId)
    }

    @Test fun shelfLocalTruncationKeepsProviderPaginationUntilProviderCapacityIsReached() {
        val catalog = AggregateCatalog(listOf(folder("m3u")), CatalogLimits(maxItemsPerShelf = 1))
        val first = catalog.append("m3u", page(
            shelf("news", "News", item("m3u", "1", "One"), item("m3u", "2", "Two")),
            cursor = "c1", hasMore = true,
        ))
        assertTrue(first.truncated)
        assertTrue(first.status.capped)
        assertTrue(first.status.hasMore)
        assertEquals("c1", first.status.nextCursor)
        val second = catalog.append("m3u", page(
            shelf("sport", "Sport", item("m3u", "3", "Three")),
            cursor = "c2", hasMore = true,
        ))
        assertEquals(1, second.accepted)
        assertEquals(listOf("news", "sport"), catalog.shelves("m3u").map { it.categoryId })
        assertTrue(second.status.hasMore)
        assertEquals("c2", second.status.nextCursor)

        val capped = AggregateCatalog(listOf(folder("m3u")), CatalogLimits(maxItemsPerProvider = 1))
        val filled = capped.append("m3u", page(
            shelf("news", "News", item("m3u", "1", "One"), item("m3u", "2", "Two")),
            cursor = "c1", hasMore = true,
        ))
        assertTrue(filled.truncated)
        assertFalse(filled.status.hasMore)
        assertEquals("", filled.status.nextCursor)
    }

    @Test fun searchFiltersLoadedProvidersBeforeApplyingLimit() {
        val limits = CatalogLimits(maxAllItems = 2)
        val catalog = AggregateCatalog(listOf(folder("a"), folder("b")), limits)
        catalog.append("a", page(shelf("mixed", "Mixed",
            item("a", "one", "Unrelated One"),
            item("a", "two", "Unrelated Two"))))
        catalog.append("b", page(shelf("movies", "Movies",
            item("b", "movie", "Matching Movie", CatalogItemKind.MEDIA))))
        assertEquals(listOf("movie"), catalog.search("movie").map { it.ref.itemId })
        assertEquals(listOf("movie"), catalog.search("MOVIE", kind = CatalogItemKind.MEDIA).map { it.ref.itemId })
        assertTrue(catalog.search("movie", kind = CatalogItemKind.LIVE).isEmpty())
        assertEquals(listOf("one", "two"), catalog.items().map { it.ref.itemId })
    }
}
