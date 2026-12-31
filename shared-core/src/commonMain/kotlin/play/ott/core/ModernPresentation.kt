package play.ott.core

/** Semantic origin of a Modern card. Anatomy is shared across variants. */
enum class ModernCardKind(val wire: String) {
    MEDIA("media"),
    LIVE("live"),
    FOLDER("folder"),
}

/** How artwork occupies the card art slot. */
enum class ModernArtFit(val wire: String) {
    COVER("cover"),
    CONTAIN("contain"),
}

/** Complete source-independent card role map. Hosts map it to CSS, SDL or native views. */
data class ModernCardAnatomy(
    val kind: ModernCardKind,
    val landscape: Boolean,
    val artFit: ModernArtFit,
    val hasProgrammeLine: Boolean,
    val hasProgress: Boolean,
    val titleLines: Int = ModernPresentation.TITLE_LINES,
    val metaLines: Int = ModernPresentation.META_LINES,
    val focusRingPx: Double = ModernPresentation.FOCUS_RING_PX,
    val artworkInset: Double = ModernPresentation.ARTWORK_INSET,
    val progressHeight: Double = ModernPresentation.PROGRESS_HEIGHT,
)

/** Lazy presentation state shown by a provider folder chip. */
enum class ModernFolderState(val wire: String) {
    READY("ready"),
    LOADING("loading"),
    EMPTY("empty"),
    SIGN_IN_REQUIRED("sign-in-required"),
    OFFLINE("offline"),
    UNAVAILABLE("unavailable"),
}

data class ModernFolderPresentation(
    val id: String,
    val label: String,
    val state: ModernFolderState,
    val itemCount: Int,
)

data class ModernShelfPresentation(val label: String, val itemCount: Int)

data class ModernHeroPresentation(
    val eyebrow: String,
    val title: String,
    val meta: String,
    val summary: String,
    val hasProgress: Boolean,
    val titleToken: String,
)

/**
 * The single Modern design contract for media, live channels and provider folders.
 *
 * Roles are semantic: one type scale, one card anatomy, one shelf rhythm and one hero
 * block shared by every source. Pixels stay with the host renderer; [typeTokens] and
 * [shapeTokens] name the CSS custom properties used by the browser client, while
 * native clients map the same roles to SDL primitives or platform views.
 */
object ModernPresentation {
    const val TITLE_LINES = 2
    const val META_LINES = 1
    const val FOCUS_RING_PX = 2.0
    const val ARTWORK_INSET = 16.0
    const val PROGRESS_HEIGHT = 6.0
    const val HERO_TITLE_TOKEN = "--modern-type-hero-title"
    const val HERO_TITLE_HOME_TOKEN = "--modern-type-hero-title-home"
    const val SHEET_OPACITY = 0.72
    const val SCRIM_OPACITY_TOP = 0.52
    const val SCRIM_OPACITY_BOTTOM = 0.88
    const val HUD_TITLE_MAX_LINES = 2
    const val HUD_BADGE_MAX = 4

    val typeTokens: List<Pair<String, String>> = listOf(
        "--modern-font-family" to "one sans-serif family for the whole Modern UI",
        "--modern-type-hero-title" to "hero title",
        "--modern-type-hero-title-home" to "Home hero title",
        "--modern-type-hero-meta" to "hero metadata",
        "--modern-type-hero-summary" to "hero synopsis or programme",
        "--modern-type-card-title" to "media card and channel card title",
        "--modern-type-card-meta" to "media card and channel card meta",
        "--modern-type-badge" to "channel number, playing badge and play glyph",
        "--modern-type-shelf-title" to "shelf heading",
        "--modern-type-shelf-count" to "shelf counter",
        "--modern-type-eyebrow" to "eyebrow",
        "--modern-type-caption" to "caption",
        "--modern-type-action" to "action buttons",
    )

    val shapeTokens: List<Pair<String, String>> = listOf(
        "--modern-card-surface" to "card surface",
        "--modern-card-surface-selected" to "selected or focused card surface",
        "--modern-card-border" to "card border",
        "--modern-card-radius" to "card corner radius",
        "--modern-art-radius" to "card artwork corner radius",
        "--modern-badge-radius" to "badge corner radius",
        "--modern-card-shadow" to "resting elevation",
        "--modern-card-shadow-selected" to "focused elevation and focus ring",
        "--modern-card-copy-padding" to "text block padding",
        "--modern-card-title-line-height" to "card title line height",
        "--modern-card-meta-line-height" to "card meta line height",
        "--modern-card-title-lines" to "card title clamp (two lines)",
        "--modern-card-meta-lines" to "card meta clamp (one line)",
        "--modern-shelf-gap" to "vertical gap between shelves",
        "--modern-hero-gap" to "hero block rhythm",
        "--modern-hero-art-radius" to "hero artwork corner radius",
        "--modern-hero-art-shadow" to "hero artwork elevation",
        "--modern-progress-height" to "EPG and hero progress bar height",
    )

    val cardSlots: List<String> = listOf(
        "modern-number", "modern-art", "modern-copy", "modern-title", "modern-meta", "modern-progress",
    )
    val shelfSlots: List<String> = listOf("modern-shelf", "modern-shelf-heading", "modern-shelf-track")
    val heroSlots: List<String> = listOf(
        "modern-hero", "modern-hero-eyebrow", "modern-hero-title", "modern-hero-meta",
        "modern-hero-progress", "modern-hero-summary", "modern-hero-actions",
    )

    /** Media and live rows share every role; only art fit and the programme line differ. */
    fun cardAnatomy(kind: ModernCardKind): ModernCardAnatomy = when (kind) {
        ModernCardKind.MEDIA -> ModernCardAnatomy(kind, true, ModernArtFit.COVER, false, true)
        ModernCardKind.LIVE -> ModernCardAnatomy(kind, true, ModernArtFit.CONTAIN, true, true)
        ModernCardKind.FOLDER -> ModernCardAnatomy(kind, false, ModernArtFit.CONTAIN, false, false)
    }

    /** Maps a provider folder and its load status to the lazy folder chip state. */
    fun folderState(folder: ProviderFolder, status: ProviderStatus?): ModernFolderState {
        if (!folder.enabled || !folder.visible) return ModernFolderState.UNAVAILABLE
        val effective = if (status != null && status.providerId == folder.id) status else null
        return when (effective?.state) {
            null, ProviderCatalogState.IDLE, ProviderCatalogState.LOADING -> ModernFolderState.LOADING
            ProviderCatalogState.READY ->
                if (effective.itemCount > 0) ModernFolderState.READY else ModernFolderState.EMPTY
            ProviderCatalogState.EMPTY -> ModernFolderState.EMPTY
            ProviderCatalogState.AUTH_REQUIRED -> ModernFolderState.SIGN_IN_REQUIRED
            ProviderCatalogState.OFFLINE -> ModernFolderState.OFFLINE
            ProviderCatalogState.ERROR -> ModernFolderState.UNAVAILABLE
        }
    }

    fun folder(folder: ProviderFolder, status: ProviderStatus?): ModernFolderPresentation {
        val state = folderState(folder, status)
        val count = if (state == ModernFolderState.READY && status != null && status.providerId == folder.id) {
            status.itemCount.coerceAtLeast(0)
        } else 0
        return ModernFolderPresentation(folder.id, folder.label, state, count)
    }

    fun shelf(label: String, itemCount: Int): ModernShelfPresentation =
        ModernShelfPresentation(CoreText.trim(label), itemCount.coerceAtLeast(0))

    fun hero(
        title: String,
        meta: String = "",
        summary: String = "",
        hasProgress: Boolean = false,
        home: Boolean = false,
    ): ModernHeroPresentation = ModernHeroPresentation(
        eyebrow = "",
        title = CoreText.trim(title),
        meta = CoreText.trim(meta),
        summary = CoreText.trim(summary),
        hasProgress = hasProgress,
        titleToken = if (home) HERO_TITLE_HOME_TOKEN else HERO_TITLE_TOKEN,
    )
}
