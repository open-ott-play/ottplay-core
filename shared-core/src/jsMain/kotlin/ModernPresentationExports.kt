@file:OptIn(ExperimentalJsExport::class)

import play.ott.core.ModernCardAnatomy
import play.ott.core.ModernCardKind
import play.ott.core.ModernFolderPresentation
import play.ott.core.ModernHeroPresentation
import play.ott.core.ModernPresentation
import play.ott.core.ModernShelfPresentation
import play.ott.core.ProviderCatalogState
import play.ott.core.ProviderStatus

private fun modernCardKind(value: String): ModernCardKind = when (value) {
    "media" -> ModernCardKind.MEDIA
    "live" -> ModernCardKind.LIVE
    "folder" -> ModernCardKind.FOLDER
    else -> error("Unknown Modern card kind: " + value)
}

private fun modernAnatomyValue(anatomy: ModernCardAnatomy): dynamic {
    val row: dynamic = js("({})")
    row.kind = anatomy.kind.wire
    row.landscape = anatomy.landscape
    row.art_fit = anatomy.artFit.wire
    row.has_programme_line = anatomy.hasProgrammeLine
    row.has_progress = anatomy.hasProgress
    row.title_lines = anatomy.titleLines
    row.meta_lines = anatomy.metaLines
    row.focus_ring_px = anatomy.focusRingPx
    row.artwork_inset = anatomy.artworkInset
    row.progress_height = anatomy.progressHeight
    return row
}

private fun modernFolderValue(value: ModernFolderPresentation): dynamic {
    val row: dynamic = js("({})")
    row.id = value.id
    row.label = value.label
    row.state = value.state.wire
    row.itemCount = value.itemCount
    return row
}

private fun modernFolderState(value: String): ProviderCatalogState = when (value) {
    "idle" -> ProviderCatalogState.IDLE
    "loading" -> ProviderCatalogState.LOADING
    "ready" -> ProviderCatalogState.READY
    "empty" -> ProviderCatalogState.EMPTY
    "error" -> ProviderCatalogState.ERROR
    "auth-required" -> ProviderCatalogState.AUTH_REQUIRED
    "offline" -> ProviderCatalogState.OFFLINE
    else -> error("Unknown provider state: " + value)
}

private fun modernStatus(value: dynamic, fallbackId: String): ProviderStatus? {
    if (value == null) return null
    require(jsTypeOf(value) == "object") { "Provider status must be an object" }
    return ProviderStatus(
        providerId = aggOptionalString(value.providerId, fallbackId),
        state = modernFolderState(aggOptionalString(value.state, "idle")),
        message = "",
        itemCount = aggInt(value.itemCount, 0),
        shelfCount = 0,
        hasMore = false,
        nextCursor = "",
        totalCount = null,
        capped = false,
        revision = 0L,
    )
}

private fun modernShelfValue(value: ModernShelfPresentation): dynamic {
    val row: dynamic = js("({})")
    row.label = value.label
    row.itemCount = value.itemCount
    return row
}

private fun modernHeroValue(value: ModernHeroPresentation): dynamic {
    val row: dynamic = js("({})")
    row.eyebrow = value.eyebrow
    row.title = value.title
    row.meta = value.meta
    row.summary = value.summary
    row.hasProgress = value.hasProgress
    row.titleToken = value.titleToken
    return row
}

@JsExport fun modernCardAnatomy(kind: String): dynamic =
    modernAnatomyValue(ModernPresentation.cardAnatomy(modernCardKind(kind)))

@JsExport fun modernFolderState(folder: dynamic, status: dynamic): String {
    val parsed = aggFolder(folder)
    return ModernPresentation.folderState(parsed, modernStatus(status, parsed.id)).wire
}

@JsExport fun modernFolder(folder: dynamic, status: dynamic): dynamic {
    val parsed = aggFolder(folder)
    return modernFolderValue(ModernPresentation.folder(parsed, modernStatus(status, parsed.id)))
}

@JsExport fun modernShelf(label: String, itemCount: Int): dynamic =
    modernShelfValue(ModernPresentation.shelf(label, itemCount))

@JsExport fun modernHero(title: String, meta: String, summary: String, hasProgress: Boolean, home: Boolean): dynamic =
    modernHeroValue(ModernPresentation.hero(title, meta, summary, hasProgress, home))

@JsExport fun modernPresentationContract(): dynamic {
    val result: dynamic = js("({})")
    val typeTokens: dynamic = js("({})")
    for ((token, role) in ModernPresentation.typeTokens) typeTokens[token] = role
    val shapeTokens: dynamic = js("({})")
    for ((token, role) in ModernPresentation.shapeTokens) shapeTokens[token] = role
    result.typeTokens = typeTokens
    result.shapeTokens = shapeTokens
    result.cardSlots = ModernPresentation.cardSlots.toTypedArray()
    result.shelfSlots = ModernPresentation.shelfSlots.toTypedArray()
    result.heroSlots = ModernPresentation.heroSlots.toTypedArray()
    result.cardKinds = ModernCardKind.values().map { it.wire }.toTypedArray()
    result.folderStates = play.ott.core.ModernFolderState.values().map { it.wire }.toTypedArray()
    result.media = modernAnatomyValue(ModernPresentation.cardAnatomy(ModernCardKind.MEDIA))
    result.live = modernAnatomyValue(ModernPresentation.cardAnatomy(ModernCardKind.LIVE))
    result.folder = modernAnatomyValue(ModernPresentation.cardAnatomy(ModernCardKind.FOLDER))
    result.hud = {
        val hud: dynamic = js("({})")
        hud.sheetOpacity = ModernPresentation.SHEET_OPACITY
        hud.scrimOpacityTop = ModernPresentation.SCRIM_OPACITY_TOP
        hud.scrimOpacityBottom = ModernPresentation.SCRIM_OPACITY_BOTTOM
        hud.titleMaxLines = ModernPresentation.HUD_TITLE_MAX_LINES
        hud.badgeMax = ModernPresentation.HUD_BADGE_MAX
        hud
    }()
    return result
}
