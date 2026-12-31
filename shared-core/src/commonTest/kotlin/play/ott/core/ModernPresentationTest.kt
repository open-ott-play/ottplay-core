package play.ott.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ModernPresentationTest {
    private fun status(
        providerId: String,
        state: ProviderCatalogState,
        itemCount: Int = 0,
    ) = ProviderStatus(providerId = providerId, state = state, itemCount = itemCount)

    @Test fun mediaAndLiveShareAnatomyExceptArtFitAndProgrammeLine() {
        val media = ModernPresentation.cardAnatomy(ModernCardKind.MEDIA)
        val live = ModernPresentation.cardAnatomy(ModernCardKind.LIVE)
        val folder = ModernPresentation.cardAnatomy(ModernCardKind.FOLDER)
        assertEquals(ModernCardKind.MEDIA, media.kind)
        assertTrue(media.landscape && live.landscape)
        assertFalse(folder.landscape)
        assertEquals(ModernArtFit.COVER, media.artFit)
        assertEquals(ModernArtFit.CONTAIN, live.artFit)
        assertEquals(ModernArtFit.CONTAIN, folder.artFit)
        assertFalse(media.hasProgrammeLine)
        assertTrue(live.hasProgrammeLine)
        assertFalse(folder.hasProgrammeLine)
        assertTrue(media.hasProgress && live.hasProgress)
        assertFalse(folder.hasProgress)
        for (anatomy in listOf(media, live, folder)) {
            assertEquals(2, anatomy.titleLines)
            assertEquals(1, anatomy.metaLines)
            assertEquals(2.0, anatomy.focusRingPx)
            assertEquals(16.0, anatomy.artworkInset)
            assertEquals(6.0, anatomy.progressHeight)
        }
        assertEquals(2, ModernPresentation.TITLE_LINES)
        assertEquals(1, ModernPresentation.META_LINES)
        assertEquals(2.0, ModernPresentation.FOCUS_RING_PX)
        assertEquals(16.0, ModernPresentation.ARTWORK_INSET)
        assertEquals(6.0, ModernPresentation.PROGRESS_HEIGHT)
    }

    @Test fun folderStateMapsLazyProviderStatus() {
        val folder = ProviderFolder("m3u", "M3U")
        assertEquals(ModernFolderState.LOADING, ModernPresentation.folderState(folder, null))
        assertEquals(ModernFolderState.LOADING, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.IDLE)))
        assertEquals(ModernFolderState.LOADING, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.LOADING)))
        assertEquals(ModernFolderState.READY, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.READY, 3)))
        assertEquals(ModernFolderState.EMPTY, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.READY, 0)))
        assertEquals(ModernFolderState.EMPTY, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.EMPTY)))
        assertEquals(ModernFolderState.SIGN_IN_REQUIRED, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.AUTH_REQUIRED)))
        assertEquals(ModernFolderState.OFFLINE, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.OFFLINE)))
        assertEquals(ModernFolderState.UNAVAILABLE, ModernPresentation.folderState(folder, status("m3u", ProviderCatalogState.ERROR)))
        assertEquals(
            ModernFolderState.UNAVAILABLE,
            ModernPresentation.folderState(folder.copy(enabled = false), status("m3u", ProviderCatalogState.READY, 3)),
        )
        assertEquals(
            ModernFolderState.UNAVAILABLE,
            ModernPresentation.folderState(folder.copy(visible = false), status("m3u", ProviderCatalogState.READY, 3)),
        )
        assertEquals(
            ModernFolderState.LOADING,
            ModernPresentation.folderState(folder, status("plex", ProviderCatalogState.READY, 9)),
            "a status for another provider must not mark this folder ready",
        )
    }

    @Test fun folderCountIsShownOnlyWhenReadyAndOwned() {
        val folder = ProviderFolder("m3u", "M3U")
        val ready = ModernPresentation.folder(folder, status("m3u", ProviderCatalogState.READY, 3))
        assertEquals(ModernFolderPresentation("m3u", "M3U", ModernFolderState.READY, 3), ready)
        assertEquals(0, ModernPresentation.folder(folder, status("m3u", ProviderCatalogState.LOADING, 3)).itemCount)
        assertEquals(0, ModernPresentation.folder(folder, status("m3u", ProviderCatalogState.ERROR, 3)).itemCount)
        assertEquals(0, ModernPresentation.folder(folder, status("plex", ProviderCatalogState.READY, 3)).itemCount)
        assertEquals(0, ModernPresentation.folder(folder, status("m3u", ProviderCatalogState.READY, -2)).itemCount)
        assertEquals(0, ModernPresentation.folder(folder, null).itemCount)
    }

    @Test fun shelfAndHeroUseTrimmedTextAndHomeTitleToken() {
        val shelf = ModernPresentation.shelf("  Continue  ", -3)
        assertEquals(ModernShelfPresentation("Continue", 0), shelf)
        assertEquals(ModernShelfPresentation("News", 4), ModernPresentation.shelf("News", 4))
        val hero = ModernPresentation.hero("  Title  ", "  20:00  ", "  Summary  ", hasProgress = true, home = true)
        assertEquals("Title", hero.title)
        assertEquals("20:00", hero.meta)
        assertEquals("Summary", hero.summary)
        assertTrue(hero.hasProgress)
        assertEquals("--modern-type-hero-title-home", hero.titleToken)
        assertEquals("", hero.eyebrow)
        val plain = ModernPresentation.hero("Title")
        assertEquals("--modern-type-hero-title", plain.titleToken)
        assertFalse(plain.hasProgress)
        assertNotEquals(hero.titleToken, plain.titleToken)
    }

    @Test fun contractNamesTokensAndSlotsUsedByRenderers() {
        val typeNames = ModernPresentation.typeTokens.map { it.first }
        val shapeNames = ModernPresentation.shapeTokens.map { it.first }
        assertTrue("--modern-font-family" in typeNames)
        assertTrue("--modern-type-hero-title" in typeNames)
        assertTrue("--modern-type-card-title" in typeNames)
        assertTrue("--modern-type-badge" in typeNames)
        assertTrue("--modern-card-radius" in shapeNames)
        assertTrue("--modern-card-title-lines" in shapeNames)
        assertTrue("--modern-progress-height" in shapeNames)
        assertEquals(typeNames.size, typeNames.toSet().size)
        assertEquals(shapeNames.size, shapeNames.toSet().size)
        assertEquals(
            listOf("modern-number", "modern-art", "modern-copy", "modern-title", "modern-meta", "modern-progress"),
            ModernPresentation.cardSlots,
        )
        assertEquals(listOf("modern-shelf", "modern-shelf-heading", "modern-shelf-track"), ModernPresentation.shelfSlots)
        assertEquals(
            listOf(
                "modern-hero", "modern-hero-eyebrow", "modern-hero-title", "modern-hero-meta",
                "modern-hero-progress", "modern-hero-summary", "modern-hero-actions",
            ),
            ModernPresentation.heroSlots,
        )
        assertEquals(listOf("media", "live", "folder"), ModernCardKind.values().map { it.wire })
        assertEquals(
            listOf("ready", "loading", "empty", "sign-in-required", "offline", "unavailable"),
            ModernFolderState.values().map { it.wire },
        )
        assertEquals(0.72, ModernPresentation.SHEET_OPACITY)
        assertEquals(0.52, ModernPresentation.SCRIM_OPACITY_TOP)
        assertEquals(0.88, ModernPresentation.SCRIM_OPACITY_BOTTOM)
        assertEquals(2, ModernPresentation.HUD_TITLE_MAX_LINES)
        assertEquals(4, ModernPresentation.HUD_BADGE_MAX)
    }
}
