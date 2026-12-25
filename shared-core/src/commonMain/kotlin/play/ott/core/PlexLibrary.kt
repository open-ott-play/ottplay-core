package play.ott.core

import play.ott.core.PlexPrepareFailure.INVALID_REQUEST
import play.ott.core.PlexPrepareFailure.INVALID_RESULT
import play.ott.core.PlexPrepareResult.Failed
import play.ott.core.PlexPrepareResult.Invalid
import play.ott.core.PlexPrepareResult.Ready
import play.ott.core.PlexResult.Err
import play.ott.core.PlexResult.InvalidRequest
import play.ott.core.PlexResult.InvalidResult
import play.ott.core.PlexResult.Ok

enum class PlexLibraryKind { MOVIE, SHOW, OTHER }

/** One PMS section row; the host supplies decoded metadata, never raw XML. */
data class PlexLibrary(val id: String, val title: String, val kind: PlexLibraryKind)

sealed interface PlexLibraryChoice {
    data class Found(val library: PlexLibrary) : PlexLibraryChoice
    data class Failed(val error: PlexLibraryError) : PlexLibraryChoice
    data object Invalid : PlexLibraryChoice
}

/**
 * Pure plex_library listing/selection/preparation rules. Library collection,
 * truncation proof, shuffle permutation supply, playback and receipts stay with
 * the host; only bounded decisions and wire-shaped values are produced here.
 */
object PlexLibraries {
    /** Rows must already be receiver-scoped; duplicates and bad metadata fail whole. */
    fun validate(rows: List<PlexLibrary>): PlexLibraryError? {
        if (rows.size > PlexLimits.MAX_LIBRARIES) return PlexLibraryError.TOO_MANY_LIBRARIES
        var bytes = 0L
        val ids = mutableSetOf<String>()
        for (row in rows) {
            bytes += WireJson.utf8(row.title) + WireJson.utf8(row.id)
            if (bytes > PlexLimits.MAX_METADATA_BYTES || !PlexIds.valid(row.id) ||
                CoreText.trim(row.title).isEmpty() || !ids.add(row.id)) return PlexLibraryError.INCOMPLETE
        }
        return null
    }

    private fun normalizeKey(value: String, normalize: (String) -> String): String =
        CoreText.normalizedSpaces(normalize(value), CoreText::unicodeSpace)

    /**
     * Exact normalized title matches win; otherwise a unique normalized
     * substring. [normalize] is the host caseless-key primitive. A single
     * unsupported kind reports UNSUPPORTED rather than NOT_FOUND.
     */
    fun select(rows: List<PlexLibrary>, selector: PlexLibrarySelector,
               normalize: (String) -> String = { it }): PlexLibraryChoice {
        validate(rows)?.let { return PlexLibraryChoice.Failed(it) }
        val indices = when (selector) {
            is PlexLibrarySelector.Id -> rows.mapIndexedNotNull { index, row -> if (row.id == selector.id) index else null }
            is PlexLibrarySelector.Query -> {
                val key = normalizeKey(selector.query, normalize)
                if (key.isEmpty()) return PlexLibraryChoice.Invalid
                val keys = rows.map { normalizeKey(it.title, normalize) }
                val exact = keys.mapIndexedNotNull { index, row -> if (row == key) index else null }
                if (exact.isNotEmpty()) exact
                else keys.mapIndexedNotNull { index, row -> if (row.contains(key)) index else null }
            }
        }
        return when (indices.size) {
            0 -> PlexLibraryChoice.Failed(PlexLibraryError.NOT_FOUND)
            1 -> if (rows[indices[0]].kind == PlexLibraryKind.OTHER) PlexLibraryChoice.Failed(PlexLibraryError.UNSUPPORTED)
                else PlexLibraryChoice.Found(rows[indices[0]])
            else -> PlexLibraryChoice.Failed(PlexLibraryError.AMBIGUOUS)
        }
    }

    private fun summary(row: PlexLibrary): ProviderValue? {
        if (validate(listOf(row)) != null) return null
        val kind = when (row.kind) {
            PlexLibraryKind.MOVIE -> "movie"
            PlexLibraryKind.SHOW -> "show"
            PlexLibraryKind.OTHER -> return null
        }
        return ProviderValue.obj(linkedMapOf(
            "id" to text(row.id), "title" to text(PlexText.publicTitle(row.title, PlexLimits.MAX_LIBRARY_TITLE_BYTES)),
            "type" to text(kind)))
    }

    /** movie/show rows only, bounded to the 1 MiB list receipt. */
    fun listValue(runtime: String, rows: List<PlexLibrary>): ProviderValue? {
        if (!PlexWireText.plexRuntimeValid(runtime)) return null
        if (validate(rows) != null) return null
        val libraries = rows.filter { it.kind != PlexLibraryKind.OTHER }.mapNotNull(::summary)
        if (libraries.size != rows.count { it.kind != PlexLibraryKind.OTHER }) return null
        val value = ProviderValue.obj(linkedMapOf(
            "version" to num(1), "runtime" to text(runtime), "op" to text("list"), "state" to text("ready"),
            "libraries" to ProviderValue.array(libraries)))
        return value.takeIf { WireJson.bytes(it) <= PlexLimits.MAX_LIBRARY_RESULT_BYTES }
    }

    /**
     * Bind a selected library to its collected records. Truncation must be both
     * proven by the bounded reader and admitted by allow_truncate; a truncated
     * result must still fill the item ceiling. Shuffle requires an explicit
     * permutation and never invents one.
     */
    fun prepare(request: PlexRequest.LibraryPrepare, library: PlexLibrary, records: List<PlexRecord>,
                truncated: Boolean, permutation: List<Int>?): PlexResult<PlexPreparedQueue> {
        validate(listOf(library))?.let { return Err(plexLibraryError(it)) }
        if (library.kind == PlexLibraryKind.OTHER) return Err(plexLibraryError(PlexLibraryError.UNSUPPORTED))
        val selectorId = (request.selector as? PlexLibrarySelector.Id)?.id
        if (selectorId != null && selectorId != library.id) return InvalidResult
        if (records.size > PlexLimits.MAX_ITEMS || (truncated && !request.allowTruncate))
            return Err(plexLibraryError(PlexLibraryError.TOO_MANY_ITEMS))
        if (truncated && records.size != PlexLimits.MAX_ITEMS) return Err(plexLibraryError(PlexLibraryError.INCOMPLETE))
        if (records.isEmpty()) return Err(plexQueueError(PlexQueueError.EMPTY))
        val kind = if (library.kind == PlexLibraryKind.MOVIE) PlexMediaKind.MOVIE else PlexMediaKind.EPISODE
        val seen = mutableSetOf<String>()
        val ids = mutableListOf<String>()
        for (record in records) {
            if (record.kind != kind || !seen.add(record.id) || !PlexIds.valid(record.id))
                return Err(plexLibraryError(PlexLibraryError.INCOMPLETE))
            ids += record.id
        }
        val prepared = when (val result = PlexPrepare.run(ids, records)) {
            is Ready -> result.queue
            is Failed -> return Err(plexQueueError(result.error))
            is Invalid -> return if (result.fault == INVALID_REQUEST) InvalidRequest else InvalidResult
        }
        return when {
            request.shuffle && permutation != null -> prepared.applyPermutation(permutation)?.let(::Ok) ?: InvalidRequest
            !request.shuffle && permutation == null -> Ok(prepared)
            else -> InvalidRequest
        }
    }

    /**
     * Receipt boundary for a nested queue value: validates the exact produced
     * shape rather than trusting adapter JSON. [nested] must be a
     * [PlexPrepare.preview] or [PlexQueues.snapshot] value.
     */
    fun validateNested(nested: ProviderValue, runtime: String, kind: PlexPrepareKind): Boolean {
        if (!nested.isObject) return false
        val fields = nested.properties
        val ids = PlexIds.parse(nested["ids"], PlexLimits.MAX_ITEMS) ?: return false
        if (!plexUint(fields["version"], 1) ||
            nested["runtime"].kind != ProviderValueKind.TEXT || nested["runtime"].scalar != runtime ||
            nested["order"].kind != ProviderValueKind.TEXT || nested["order"].scalar != "listed") return false
        val byteLimit = when (kind) {
            PlexPrepareKind.PREVIEW -> {
                if (fields.size != 6 || nested["state"].scalarOrNull() != "ready") return false
                val titles = nested["titles"]
                if (!titles.isArray || titles.elements.size != ids.size) return false
                if (titles.elements.any { it.kind != ProviderValueKind.TEXT ||
                        !PlexWireText.valid(it.scalar, PlexLimits.MAX_TITLE_BYTES, false) }) return false
                PlexLimits.MAX_PREVIEW_RESULT_BYTES
            }
            PlexPrepareKind.PLAY -> {
                val allowed = setOf("version", "runtime", "active", "state", "ids", "index", "repeat", "order", "title")
                if (fields.keys.any { it !in allowed } || fields.size !in 8..9) return false
                val state = nested["state"].scalarOrNull()
                val validState = state in listOf("preparing", "playing", "paused") || (state == "ended" && ids.size == 1)
                val index = nested["index"]
                if (nested["active"].kind != ProviderValueKind.BOOLEAN || nested["active"].scalar != "true" ||
                    !plexUint(index, 0) || !validState ||
                    nested["repeat"].scalarOrNull() !in listOf("none", "all")) return false
                nested["title"].takeIf { it.kind != ProviderValueKind.MISSING }?.let {
                    if (it.kind != ProviderValueKind.TEXT ||
                        !PlexWireText.valid(it.scalar, PlexLimits.MAX_TITLE_BYTES, false)) return false
                }
                PlexLimits.MAX_QUEUE_RESULT_BYTES
            }
        }
        return WireJson.bytes(nested) <= byteLimit
    }

    private fun ProviderValue.scalarOrNull() = if (kind == ProviderValueKind.TEXT) scalar else null

    /** serde_json as_u64 spelling: canonical unsigned integer text only. */
    private fun plexUint(value: ProviderValue?, expected: Int): Boolean =
        value != null && value.kind == ProviderValueKind.NUMBER && value.scalar == expected.toString()

    /**
     * library preview/play receipt. The nested queue must already satisfy
     * [validateNested]; truncated receipts require allow_truncate and a full
     * item ceiling.
     */
    fun preparedValue(runtime: String, request: PlexRequest.LibraryPrepare, library: PlexLibrary,
                      nested: ProviderValue, truncated: Boolean): ProviderValue? {
        if (!PlexWireText.plexRuntimeValid(runtime)) return null
        val selectorId = (request.selector as? PlexLibrarySelector.Id)?.id
        if (selectorId != null && selectorId != library.id) return null
        val summary = summary(library) ?: return null
        if (!validateNested(nested, runtime, request.kind)) return null
        val count = (nested["ids"].elements).size
        if (truncated && (!request.allowTruncate || count != PlexLimits.MAX_ITEMS)) return null
        val fields = linkedMapOf<String, ProviderValue>(
            "version" to num(1), "runtime" to text(runtime), "op" to text(request.kind.wire),
            "state" to text("ready"), "library" to summary, "shuffled" to bool(request.shuffle),
            "queue" to nested)
        if (truncated) fields["truncated"] = bool(true)
        return ProviderValue.obj(fields).takeIf { WireJson.bytes(it) <= PlexLimits.MAX_LIBRARY_RESULT_BYTES }
    }

    /** Library error receipt: queue errors carry their message, library errors their code. */
    fun errorValue(runtime: String, op: String, error: PlexDomainError): ProviderValue? {
        if (!PlexWireText.plexRuntimeValid(runtime) || op !in listOf("list", "preview", "play")) return null
        val message = when (error) {
            is PlexDomainError.Queue -> error.error.message
            is PlexDomainError.Library -> error.error.code
        }
        return ProviderValue.obj(linkedMapOf(
            "version" to num(1), "runtime" to text(runtime), "op" to text(op),
            "state" to text("error"), "error" to text(message)))
    }
}

/**
 * FOSS catalog decoration: keep source-owned TV categories without exposing
 * Plex filesystem paths. Pure record reshaping over ProviderValue payloads;
 * the host retains record identity, ordering and playback semantics.
 */
object PlexCatalog {
    private fun groupsOf(value: ProviderValue): List<ProviderValue> =
        if (value.isArray) value.elements else emptyList()

    private fun hasGroup(groups: List<ProviderValue>, id: String) = groups.any { it["id"].scalar == id }

    private fun addGroup(groups: MutableList<ProviderValue>, id: String, name: String) {
        if (!hasGroup(groups, id)) groups += ProviderValue.obj(linkedMapOf("id" to text(id), "name" to text(name)))
    }

    /** `^[a-z0-9]+-[a-z0-9]+$` without a runtime regex. */
    private fun directoryIdValid(value: String): Boolean {
        val parts = value.split('-')
        return parts.size == 2 && parts.all { part -> part.isNotEmpty() && part.all { it in 'a'..'z' || it in '0'..'9' } }
    }

    fun decorate(records: List<ProviderValue>, library: PlexLibrary?): List<ProviderValue> {
        val label = library?.let { PlexText.catalogTitle(it.title, PlexLimits.MAX_LIBRARY_TITLE_BYTES) } ?: ""
        val libraryId = library?.let { "plex:/library/sections/" + it.id + "/all" } ?: ""
        return records.map { record ->
            val fields = LinkedHashMap(record.properties)
            val groups = groupsOf(record["__ottMediaCategories"]).toMutableList()
            if (libraryId.isNotEmpty()) addGroup(groups, libraryId, label)
            val directory = record["__ottMediaFileDirectory"]
            fields.remove("__ottMediaFileDirectory")
            if (directory.isObject) {
                val id = directory["id"]
                val name = directory["name"]
                if (id.kind == ProviderValueKind.TEXT && directoryIdValid(id.scalar) &&
                    name.kind == ProviderValueKind.TEXT && CoreText.trim(name.scalar).isNotEmpty()) {
                    val groupName = (if (label.isNotEmpty()) "$label / " else "") + PlexText.catalogTitle(name.scalar, PlexLimits.MAX_LIBRARY_TITLE_BYTES)
                    addGroup(groups, (if (libraryId.isNotEmpty()) libraryId else "plex") + ":directory:" + id.scalar, groupName)
                    if (!record["__ottMediaCollection"].truthy() && !record["__ottMediaSequence"].truthy())
                        fields["__ottMediaCollection"] = text(groupName)
                }
            }
            if (fields["__ottMediaCollection"]?.truthy() != true && label.isNotEmpty())
                fields["__ottMediaCollection"] = text(label)
            if (groups.isNotEmpty()) fields["__ottMediaCategories"] = ProviderValue.array(groups)
            ProviderValue.obj(fields)
        }
    }
}
