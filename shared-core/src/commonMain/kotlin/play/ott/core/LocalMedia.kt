package play.ott.core

/**
 * Pure local_media command admission and transient selection, ported from the
 * Rust `ott_local_session` profile. The media umbrella owns the one Local/Plex
 * session enum and supplies every token; this module does not scan, resolve
 * playback, persist settings, advance EOF or cache RPCs.
 */

enum class LocalMediaError(val code: String) {
    INVALID_REQUEST("invalid_request"),
    RUNTIME_CHANGED("runtime_changed"),
    RESTRICTED("restricted"),
    UNSUPPORTED("unsupported"),
    SOURCE_NOT_FOUND("source_not_found"),
    SOURCE_AMBIGUOUS("source_ambiguous"),
    SOURCE_UNAVAILABLE("source_unavailable"),
    CATALOG_LOADING("catalog_loading"),
    CATALOG_UNAVAILABLE("catalog_unavailable"),
    EMPTY_SOURCE("empty_source"),
    TOO_MANY_ITEMS("too_many_items"),
    OPERATION_IN_PROGRESS("operation_in_progress"),
    NATIVE_ERROR("native_error"),
}

enum class LocalMediaOp(val wire: String) {
    SOURCES("sources"), CONNECT("connect"), PLAY("play"), SHUFFLE("shuffle");
    fun playback() = this == PLAY || this == SHUFFLE
    companion object {
        fun parse(value: String): LocalMediaOp? = entries.firstOrNull { it.wire == value }
    }
}

sealed interface LocalMediaSelector {
    data class Name(val value: String) : LocalMediaSelector
    data class Absolute(val path: String) : LocalMediaSelector
    /** Opaque receiver handle token; never a wire source id or path. */
    data class Handle(val token: String, val sourceId: String? = null) : LocalMediaSelector
}

data class LocalMediaRequest(
    val op: LocalMediaOp,
    val runtime: String,
    val selector: LocalMediaSelector?,
    val includePaths: Boolean = false,
    val session: Boolean = false,
    val progressive: Boolean = false,
) {
    fun errorData(error: LocalMediaError): ProviderValue = ProviderValue.obj(linkedMapOf(
        "version" to num(1), "runtime" to text(runtime), "op" to text(op.wire),
        "state" to text("error"), "error" to text(error.code)))
}

object LocalMedia {
    private fun selector(value: ProviderValue): LocalMediaSelector? {
        // offlineNonemptyText(4096) applies to both selector shapes.
        if (value.kind != ProviderValueKind.TEXT || !WireChecks.nonemptyText(value, 4096)) return null
        val text = value.scalar
        return when {
            LocalSources.absolutePath(text) -> LocalMediaSelector.Absolute(text)
            WireJson.utf8(text) <= 512 && !text.contains('/') && !text.contains('\\') &&
                text != "." && text != ".." -> LocalMediaSelector.Name(text)
            else -> null
        }
    }

    private fun trueOrAbsent(value: ProviderValue): Boolean? = when {
        value.kind == ProviderValueKind.MISSING -> false
        value.kind == ProviderValueKind.BOOLEAN && value.scalar == "true" -> true
        else -> null
    }

    fun parse(params: ProviderValue): LocalMediaRequest? {
        if (!params.isObject) return null
        val op = params["op"].takeIf { it.kind == ProviderValueKind.TEXT }
            ?.let { LocalMediaOp.parse(it.scalar) } ?: return null
        val runtime = params["runtime"].takeIf { it.kind == ProviderValueKind.TEXT }?.scalar ?: return null
        if (runtime.isEmpty() || runtime.length > 64 || !runtime.all { it in 'a'..'z' || it in '0'..'9' || it == '-' })
            return null
        val allowed = when (op) {
            LocalMediaOp.SOURCES -> setOf("op", "runtime", "include_paths", "path")
            LocalMediaOp.CONNECT -> setOf("op", "runtime", "source", "source_handle")
            else -> setOf("op", "runtime", "source", "source_handle", "session", "progressive")
        }
        if (params.properties.keys.any { it !in allowed }) return null
        val includePaths = when (val raw = params["include_paths"]) {
            ProviderValue.missing -> false
            else -> if (raw.kind == ProviderValueKind.BOOLEAN) raw.scalar == "true" else return null
        }
        val selected = if (op == LocalMediaOp.SOURCES) {
            when (val path = params["path"]) {
                ProviderValue.missing -> null
                else -> selector(path)?.takeIf { it is LocalMediaSelector.Absolute } ?: return null
            }
        } else when {
            params["source"].kind != ProviderValueKind.MISSING && params["source_handle"].kind == ProviderValueKind.MISSING ->
                selector(params["source"]) ?: return null
            params["source"].kind == ProviderValueKind.MISSING && params["source_handle"].kind == ProviderValueKind.TEXT -> {
                val handle = params["source_handle"].scalar
                if (handle.isEmpty() || handle.encodeToByteArray().size > 256 ||
                    handle.any { !(it.isAsciiAlphanumeric() || it in "_.:-") }) return null
                LocalMediaSelector.Handle(handle)
            }
            else -> return null
        }
        val session = trueOrAbsent(params["session"]) ?: return null
        val progressive = trueOrAbsent(params["progressive"]) ?: return null
        // session/progressive are playback-only flags; other ops reject them by key allowlist already.
        return LocalMediaRequest(op, runtime, selected, includePaths, session, progressive)
    }

    /** handle_failure shape for requests that never produced a parsed request. */
    fun failureData(params: ProviderValue, fallbackRuntime: String, error: LocalMediaError): ProviderValue {
        val runtime = params["runtime"].takeIf { it.kind == ProviderValueKind.TEXT }?.scalar
            ?.takeIf { it.isNotEmpty() && it.length <= 64 && it.all { c -> c in 'a'..'z' || c in '0'..'9' || c == '-' } }
            ?: fallbackRuntime
        val op = when (params["op"].scalarOrText()) {
            "connect" -> "connect"; "play" -> "play"; "shuffle" -> "shuffle"; else -> "unknown"
        }
        return ProviderValue.obj(linkedMapOf(
            "status" to text("rejected"),
            "data" to ProviderValue.obj(linkedMapOf(
                "version" to num(1), "runtime" to text(runtime), "op" to text(op),
                "state" to text("error"), "error" to text(error.code)))))
    }

    private fun ProviderValue.scalarOrText() = if (kind == ProviderValueKind.TEXT) scalar else ""

    fun capability(absolutePaths: Boolean): ProviderValue = ProviderValue.obj(linkedMapOf(
        "version" to num(1), "operations" to ProviderValue.array(listOf("sources", "play", "shuffle", "connect").map(::text)),
        "absolute_paths" to bool(absolutePaths), "max_sources" to num(32), "max_items" to num(50000)))

    fun extensionCapability(): ProviderValue = ProviderValue.obj(linkedMapOf("version" to num(1)))
}

enum class LocalSourceKind { FOLDER, FILE }

/** Private receiver-owned authority handle. Never a wire source id or path. */
data class LocalBoundSource(
    val id: String,
    val name: String,
    val kind: LocalSourceKind,
    val available: Boolean,
    val authorityRef: Any,
    val generation: Long,
    val canonicalPath: String? = null,
)

object LocalSources {
    const val MAX_SOURCES = 32
    const val MAX_ITEMS = 50000

    /** Relative media identity rules shared with the local catalog profile. */
    fun validRelativePath(path: String): Boolean {
        if (path.isEmpty() || WireJson.utf8(path) > 8192 || path.startsWith('/') ||
            path.contains('\\') || path.contains('\u0000') ||
            path.any { it.code <= 0x1f || it.code in 0x7f..0x9f }) return false
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return false
        val bytes = path.encodeToByteArray()
        if (bytes.size > 1 && bytes[1] == ':'.code.toByte()) return false
        return true
    }

    fun isVideoPath(path: String): Boolean {
        val extension = path.substringAfterLast('.', path).lowercase()
        return extension in setOf("mp4", "m4v", "mkv", "avi", "mov", "webm", "ts", "m2ts",
            "mts", "mpg", "mpeg", "vob", "wmv", "flv", "ogv")
    }

    /** Display label: bytes, not path or selector authority; controls rejected. */
    fun validLabel(value: String): Boolean =
        value.isNotEmpty() && WireJson.utf8(value) <= 512 && value.none { it.code <= 0x1f || it.code in 0x7f..0x9f }

    internal fun absolutePath(value: String): Boolean {
        val bytes = value.encodeToByteArray()
        return value.startsWith('/') ||
            (bytes.size >= 3 && (bytes[0] in 'A'.code..'Z'.code || bytes[0] in 'a'.code..'z'.code) &&
                bytes[1] == ':'.code.toByte() && (bytes[2] == '/'.code.toByte() || bytes[2] == '\\'.code.toByte()))
    }

    /** Lexical descriptor identity only; never a directory grant or availability proof. */
    fun singleFileName(source: LocalBoundSource): String? {
        if (source.kind != LocalSourceKind.FILE) return null
        val path = source.canonicalPath ?: return null
        if (!absolutePath(path) || !PlexWireText.localValid(path, 4096, true)) return null
        // Drive-letter paths accept either separator; POSIX paths stay strict.
        val drive = !path.startsWith('/')
        if (!drive && path.contains('\\')) return null
        val relative = if (drive) path.substring(2).trimStart { it == '/' || it == '\\' }
            else path.substring(1)
        val segments = if (drive) relative.split(Regex("[\\\\/]")) else relative.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments.last().takeIf(::validRelativePath)
    }

    fun validate(source: LocalBoundSource): Boolean {
        if (source.id.isEmpty() || WireJson.utf8(source.id) > 256 ||
            source.id.any { !(it.isAsciiAlphanumeric() || it in "_.:-") } || !validLabel(source.name)) return false
        val path = source.canonicalPath
        if (path != null && (!absolutePath(path) || !PlexWireText.localValid(path, 4096, true))) return false
        return true
    }

    fun playable(source: LocalBoundSource): LocalMediaError? {
        if (!validate(source)) return LocalMediaError.NATIVE_ERROR
        if (source.kind == LocalSourceKind.FILE &&
            !(singleFileName(source)?.let(::isVideoPath) == true)) return LocalMediaError.UNSUPPORTED
        if (!source.available) return LocalMediaError.SOURCE_UNAVAILABLE
        if (source.generation == 0L) return LocalMediaError.NATIVE_ERROR
        return null
    }

    fun wire(source: LocalBoundSource, paths: Boolean): ProviderValue {
        val fields = linkedMapOf<String, ProviderValue>(
            "id" to text(source.id), "name" to text(source.name),
            "kind" to text(if (source.kind == LocalSourceKind.FOLDER) "folder" else "file"),
            "available" to bool(source.available))
        if (paths) source.canonicalPath?.let { fields["path"] = text(it) }
        return ProviderValue.obj(fields)
    }
}

data class LocalSourceSnapshot(val lookupPath: String?, val sources: List<LocalBoundSource>)

sealed interface LocalSourceSelection {
    data class Sources(val sources: List<LocalBoundSource>) : LocalSourceSelection
    data object LookupPath : LocalSourceSelection
    data object ConnectPath : LocalSourceSelection
    data class Selected(val source: LocalBoundSource) : LocalSourceSelection
}

fun selectLocalSource(request: LocalMediaRequest, snapshot: LocalSourceSnapshot): Pair<LocalSourceSelection?, LocalMediaError?> {
    if (snapshot.sources.size > LocalSources.MAX_SOURCES) return null to LocalMediaError.NATIVE_ERROR
    val ids = mutableSetOf<String>()
    for (source in snapshot.sources) {
        if (!LocalSources.validate(source) || !ids.add(source.id)) return null to LocalMediaError.NATIVE_ERROR
    }
    val source = when (val selector = request.selector) {
        is LocalMediaSelector.Absolute -> {
            val path = selector.path
            if (snapshot.lookupPath != path) return LocalSourceSelection.LookupPath to null
            if (snapshot.sources.size > 1) return null to LocalMediaError.SOURCE_AMBIGUOUS
            if (request.op == LocalMediaOp.SOURCES) return LocalSourceSelection.Sources(snapshot.sources) to null
            snapshot.sources.firstOrNull() ?: return LocalSourceSelection.ConnectPath to null
        }
        is LocalMediaSelector.Handle -> {
            val id = selector.sourceId ?: return null to LocalMediaError.SOURCE_NOT_FOUND
            if (snapshot.lookupPath != null) return null to LocalMediaError.NATIVE_ERROR
            snapshot.sources.firstOrNull { it.id == id } ?: return null to LocalMediaError.SOURCE_NOT_FOUND
        }
        is LocalMediaSelector.Name -> {
            if (snapshot.lookupPath != null) return null to LocalMediaError.NATIVE_ERROR
            snapshot.sources.firstOrNull { it.id == selector.value }
                ?: run {
                    val matches = snapshot.sources.filter { it.name == selector.value }
                    if (matches.isEmpty()) return null to LocalMediaError.SOURCE_NOT_FOUND
                    if (matches.size > 1) return null to LocalMediaError.SOURCE_AMBIGUOUS
                    matches[0]
                }
        }
        null -> {
            if (request.op == LocalMediaOp.SOURCES && snapshot.lookupPath == null)
                return LocalSourceSelection.Sources(snapshot.sources) to null
            return null to LocalMediaError.INVALID_REQUEST
        }
    }
    LocalSources.playable(source)?.let { return null to it }
    return LocalSourceSelection.Selected(source) to null
}

enum class LocalScanState { PENDING, SCANNING, COMPLETE, FAILED }
data class LocalItem(val id: String, val playable: Boolean)
data class LocalCatalogSnapshot(
    val sourceId: String,
    val authorityRef: Any,
    val sourceGeneration: Long,
    val state: LocalScanState,
    val items: List<LocalItem>,
)

/** Complete discovered prefix, already scoped by the worker. */
fun localPlayableIds(source: LocalBoundSource, scan: LocalCatalogSnapshot): Pair<List<String>?, LocalMediaError?> {
    LocalSources.playable(source)?.let { return null to it }
    if (scan.sourceId != source.id || scan.authorityRef != source.authorityRef ||
        scan.sourceGeneration != source.generation) return null to LocalMediaError.RUNTIME_CHANGED
    if (scan.items.size > LocalSources.MAX_ITEMS) return null to LocalMediaError.TOO_MANY_ITEMS
    val ids = mutableSetOf<String>()
    val result = mutableListOf<String>()
    for (item in scan.items) {
        if (!PlexWireText.localValid(item.id, 256, true) || !ids.add(item.id))
            return null to LocalMediaError.CATALOG_UNAVAILABLE
        if (item.playable) result += item.id
    }
    return result to null
}

/** Caller-seeded Fisher-Yates over the low 32 bits; deterministic across hosts. */
object LocalShuffle {
    fun order(values: MutableList<String>, seed: UInt) {
        // JavaScript's default sort compares UTF-16 code units; Kotlin String order matches.
        values.sort()
        shuffleOrder(values, seed)
    }

    /** Common seeded permutation without Local's string ordering. */
    fun <T> shuffleOrder(values: MutableList<T>, seed: UInt) {
        var state = seed
        for (i in values.size - 1 downTo 1) {
            state = state xor (state shl 13)
            state = state xor (state shr 17)
            state = state xor (state shl 5)
            // Exact integer form of floor((state / 2^32) * (i + 1)).
            val at = ((state.toULong() * (i + 1).toULong()) shr 32).toInt()
            val swap = values[i]; values[i] = values[at]; values[at] = swap
        }
    }
}

/** Sampled admission context; the host owns clocks, locks and invocation state. */
data class LocalAdmissionContext(
    val runtime: String,
    val owner: Any,
    val invocationCurrent: Boolean,
    val nowMs: Long,
    val mutationsAllowed: Boolean,
)

sealed interface LocalAdmission {
    data object Wait : LocalAdmission
    data class Propose(val context: LocalMediaSession) : LocalAdmission
    data object AwaitingAdmission : LocalAdmission
    data class Complete(val data: ProviderValue) : LocalAdmission
    data object Retired : LocalAdmission
}

private data class LocalAdmissionPlan(val source: LocalBoundSource, val count: Int, val scanning: Boolean)

/**
 * One pending local_media invocation. Completion is terminal and single; a
 * propose is not a success receipt — the umbrella submits it through the normal
 * play-ticket admission, then calls [LocalMediaPending.finishAdmission].
 */
class LocalMediaPending(private val request: LocalMediaRequest, private val owner: Any, private val deadlineMs: Long) {
    var completion: LocalMediaError? = null
        private set
    private var completed = false
    private var bound: Triple<String, Any, Long>? = null
    private var awaiting: LocalAdmissionPlan? = null

    /** Completion is single and terminal; check [isCompleted] before reading [completionError]. */
    fun isCompleted(): Boolean = completed
    fun completionError(): LocalMediaError? = completion

    private fun check(context: LocalAdmissionContext): LocalMediaError? = when {
        request.runtime != context.runtime || owner != context.owner || !context.invocationCurrent ->
            LocalMediaError.RUNTIME_CHANGED
        context.nowMs >= deadlineMs -> LocalMediaError.CATALOG_LOADING
        request.op != LocalMediaOp.SOURCES && !context.mutationsAllowed -> LocalMediaError.RESTRICTED
        else -> null
    }

    private fun finish(result: Pair<ProviderValue?, LocalMediaError?>): LocalAdmission {
        if (completed) return LocalAdmission.Retired
        completed = true
        awaiting = null
        val (data, error) = result
        completion = error
        return LocalAdmission.Complete(data ?: request.errorData(error!!))
    }

    fun fail(context: LocalAdmissionContext, error: LocalMediaError): LocalAdmission =
        finish(null to (check(context) ?: error))

    /** Called with the runner's sampled context while a native result is pending. */
    fun checkPending(context: LocalAdmissionContext): LocalAdmission {
        if (completed) return LocalAdmission.Retired
        check(context)?.let { return finish(null to it) }
        return if (awaiting != null) LocalAdmission.AwaitingAdmission else LocalAdmission.Wait
    }

    fun completeSources(context: LocalAdmissionContext, snapshot: LocalSourceSnapshot): LocalAdmission {
        if (completed) return LocalAdmission.Retired
        val result = run {
            check(context)?.let { return@run null to it }
            if (request.op != LocalMediaOp.SOURCES) return@run null to LocalMediaError.INVALID_REQUEST
            val (selection, error) = selectLocalSource(request, snapshot)
            error?.let { return@run null to it }
            val sources = (selection as? LocalSourceSelection.Sources)?.sources
                ?: return@run null to LocalMediaError.NATIVE_ERROR
            val data = ProviderValue.obj(linkedMapOf(
                "version" to num(1), "runtime" to text(request.runtime), "op" to text("sources"),
                "state" to text("ready"),
                "sources" to ProviderValue.array(sources.map { LocalSources.wire(it, request.includePaths) })))
            data to null
        }
        return finishBanded(result)
    }

    fun completeConnect(context: LocalAdmissionContext, source: LocalBoundSource): LocalAdmission {
        if (completed) return LocalAdmission.Retired
        val result = run {
            check(context)?.let { return@run null to it }
            if (request.op != LocalMediaOp.CONNECT) return@run null to LocalMediaError.INVALID_REQUEST
            LocalSources.playable(source)?.let { return@run null to it }
            selectedMatches(source)?.let { return@run null to it }
            playbackData(request, source, 0, false)
        }
        return finishBanded(result)
    }

    private fun selectedMatches(source: LocalBoundSource): LocalMediaError? = when (val selector = request.selector) {
        is LocalMediaSelector.Name ->
            if (selector.value == source.id || selector.value == source.name) null else LocalMediaError.SOURCE_NOT_FOUND
        is LocalMediaSelector.Handle ->
            if (selector.sourceId != null && selector.sourceId == source.id) null else LocalMediaError.SOURCE_NOT_FOUND
        is LocalMediaSelector.Absolute -> null
        null -> LocalMediaError.SOURCE_NOT_FOUND
    }

    private fun pinSource(source: LocalBoundSource): LocalMediaError? {
        val previous = bound
        return if (previous != null && (previous.first != source.id || previous.second != source.authorityRef ||
                previous.third != source.generation)) LocalMediaError.RUNTIME_CHANGED
        else {
            if (previous == null) bound = Triple(source.id, source.authorityRef, source.generation)
            null
        }
    }

    fun evaluate(context: LocalAdmissionContext, source: LocalBoundSource, scan: LocalCatalogSnapshot,
                 seed: UInt): LocalAdmission {
        if (completed) return LocalAdmission.Retired
        if (awaiting != null) {
            check(context)?.let { return finish(null to it) }
            pinSource(source)?.let { return finish(null to it) }
            return LocalAdmission.AwaitingAdmission
        }
        val proposed = run {
            check(context)?.let { return@run null to it }
            if (!request.op.playback()) return@run null to LocalMediaError.INVALID_REQUEST
            selectedMatches(source)?.let { return@run null to it }
            val (ids, error) = localPlayableIds(source, scan)
            error?.let { return@run null to it }
            pinSource(source)?.let { return@run null to it }
            if (scan.state == LocalScanState.FAILED) return@run null to LocalMediaError.CATALOG_UNAVAILABLE
            if (scan.state == LocalScanState.PENDING ||
                (scan.state != LocalScanState.COMPLETE && (!request.progressive || ids!!.isEmpty())))
                return@run null to null // Wait
            if (ids!!.isEmpty()) return@run null to LocalMediaError.EMPTY_SOURCE
            val effective = if (request.op == LocalMediaOp.SHUFFLE) seed else null
            // A zero seed is never a valid shuffle state.
            if (request.op == LocalMediaOp.SHUFFLE && seed == 0u) return@run null to LocalMediaError.NATIVE_ERROR
            val local = LocalMediaSession(owner, source, effective)
            local.replaceOrder(ids)
            local.complete = scan.state == LocalScanState.COMPLETE
            awaiting = LocalAdmissionPlan(source, local.order.size, !local.complete)
            local to null
        }
        return when {
            proposed.first == null && proposed.second == null -> LocalAdmission.Wait
            proposed.second != null -> finish(null to proposed.second!!)
            else -> LocalAdmission.Propose(proposed.first!!)
        }
    }

    /** Only for the result of the umbrella's existing native admission. */
    fun finishAdmission(context: LocalAdmissionContext, source: LocalBoundSource, scanState: LocalScanState,
                        admitted: LocalMediaError?): LocalAdmission {
        if (completed) return LocalAdmission.Retired
        if (awaiting == null) return LocalAdmission.Wait
        val result = run {
            check(context)?.let { return@run null to it }
            LocalSources.playable(source)?.let { return@run null to it }
            pinSource(source)?.let { return@run null to it }
            admitted?.let { return@run null to it }
            if (scanState == LocalScanState.PENDING || scanState == LocalScanState.FAILED)
                return@run null to LocalMediaError.CATALOG_UNAVAILABLE
            val plan = awaiting ?: return@run null to LocalMediaError.NATIVE_ERROR
            playbackData(request, plan.source, plan.count,
                plan.scanning && scanState == LocalScanState.SCANNING)
        }
        return finishBanded(result)
    }

    private fun finishBanded(result: Pair<ProviderValue?, LocalMediaError?>): LocalAdmission {
        val (data, error) = result
        if (error == null && data != null && WireJson.bytes(data) > PlexLimits.MAX_LOCAL_RESULT_BYTES)
            return finish(null to LocalMediaError.NATIVE_ERROR)
        return finish(result)
    }
}

private fun playbackData(request: LocalMediaRequest, source: LocalBoundSource, count: Int, scanning: Boolean): Pair<ProviderValue?, LocalMediaError?> {
    val fields = linkedMapOf<String, ProviderValue>(
        "version" to num(1), "runtime" to text(request.runtime), "op" to text(request.op.wire),
        "state" to text("ready"), "source" to LocalSources.wire(source, false), "count" to num(count),
        "shuffled" to bool(request.op == LocalMediaOp.SHUFFLE), "accepted" to bool(true),
        "playback_confirmed" to bool(false))
    (request.selector as? LocalMediaSelector.Handle)?.let { fields["source_handle"] = text(it.token) }
    if (request.session) fields["session"] = bool(true)
    if (scanning && request.progressive) fields["scanning"] = bool(true)
    return ProviderValue.obj(fields) to null
}

enum class LocalContinuityEffect { NONE, STOP, PAUSE, RESUME, SELECTED }

sealed interface LocalReorder {
    data object Changed : LocalReorder
    data object Unchanged : LocalReorder
    data class Failed(val error: LocalMediaError) : LocalReorder
}
sealed interface LocalIntent {
    data object Stop : LocalIntent
    data object Pause : LocalIntent
    data object Resume : LocalIntent
    data class Selected(val id: String) : LocalIntent
}
data class LocalUpdate(val continuationAllowed: Boolean)

/**
 * Transient local session: one canonical pre-shuffle order underlies All and
 * category slot edits. Not serializable — persistence is an explicit verified
 * promotion at the umbrella. Contains no Favorites document or durable copy.
 */
class LocalMediaSession(
    val owner: Any,
    val source: LocalBoundSource,
    seed: UInt?,
) {
    internal var order = mutableListOf<String>()
    private var seed = seed
    private var orderBefore: MutableList<String>? = null
    private val shuffledScopes = mutableSetOf<String>()
    private var current: String? = null
    private var positionMs = 0L
    var complete = false
        internal set
    private var stopped = false
    private var paused = false
    private var category = ""
    private var favoritesSelected = false

    fun order(): List<String> = order
    fun current(): String? = current
    fun positionMs(): Long = positionMs
    fun viewSelection(): Pair<String, Boolean> = category to favoritesSelected

    fun setViewSelection(owner: Any, category: String, favorites: Boolean): LocalMediaError? {
        if (this.owner != owner) return LocalMediaError.RUNTIME_CHANGED
        if (!PlexWireText.localValid(category, 4096, false)) return LocalMediaError.INVALID_REQUEST
        this.category = category
        favoritesSelected = favorites
        return null
    }

    fun canResetOrder(category: String): Boolean =
        orderBefore != null && (category.isEmpty() || "" in shuffledScopes || category in shuffledScopes)

    /**
     * One canonical pre-shuffle order underlies All and category slot edits.
     * Resetting a category cannot resurrect an older All shuffle.
     */
    fun reorder(owner: Any, category: String, visible: List<String>, seed: UInt?): LocalReorder {
        if (this.owner != owner) return LocalReorder.Failed(LocalMediaError.RUNTIME_CHANGED)
        if (!PlexWireText.localValid(category, 4096, false) || seed == 0u) return LocalReorder.Failed(LocalMediaError.INVALID_REQUEST)
        val present = visible.toSet()
        val known = order.toSet()
        if (present.size != visible.size || !present.all { it in known } ||
            (category.isEmpty() && present.size != known.size)) return LocalReorder.Failed(LocalMediaError.INVALID_REQUEST)
        val values = order.filter { it in present }.toMutableList()
        var changed = false
        if (seed != null) {
            if (values.size < 2) return LocalReorder.Unchanged // Ok(false): valid no-op
            orderBefore = orderBefore ?: order.toMutableList()
            shuffledScopes += category
            LocalShuffle.shuffleOrder(values, seed)
            changed = true
        } else {
            if (!canResetOrder(category)) return LocalReorder.Unchanged
            val before = orderBefore ?: return LocalReorder.Unchanged
            val restored = before.filter { it in present }.toMutableList()
            val seen = restored.toSet()
            val added = values.filter { it !in seen }
            restored += added
            values.clear(); values += restored
            if (category.isEmpty()) shuffledScopes.clear() else shuffledScopes -= category
            if (shuffledScopes.isEmpty()) orderBefore = null
            changed = true
        }
        if (category.isEmpty()) this.seed = seed
        val queue = values.iterator()
        for (index in order.indices) if (order[index] in present) order[index] = queue.next()
        return if (changed) LocalReorder.Changed else LocalReorder.Unchanged
    }

    internal fun replaceOrder(ids: List<String>) {
        if (orderBefore == null && seed != null) {
            orderBefore = mutableListOf()
            shuffledScopes += ""
        }
        val present = ids.toSet()
        order.removeAll { it !in present }
        orderBefore?.let { before ->
            before.removeAll { it !in present }
            val known = before.toSet()
            before += ids.filter { it !in known }
        }
        val old = order.toSet()
        val added = ids.filter { it !in old }.map { it }.toMutableList()
        seed?.let { LocalShuffle.order(added, it) }
        order += added
    }

    /** No command deadline here: the common session token and source generation own the stream. */
    fun update(owner: Any, scan: LocalCatalogSnapshot): Pair<LocalUpdate?, LocalMediaError?> {
        if (this.owner != owner) return null to LocalMediaError.RUNTIME_CHANGED
        val (ids, error) = localPlayableIds(source, scan)
        error?.let { return null to it }
        if (scan.state == LocalScanState.FAILED) return null to LocalMediaError.CATALOG_UNAVAILABLE
        if (scan.state == LocalScanState.PENDING || (complete && scan.state != LocalScanState.COMPLETE))
            return null to LocalMediaError.CATALOG_UNAVAILABLE
        replaceOrder(ids!!)
        complete = scan.state == LocalScanState.COMPLETE
        return LocalUpdate(!stopped && !paused) to null
    }

    /** Forward the returned effect to the existing Continuity; never advances a queue or wraps EOF. */
    fun noteIntent(owner: Any, intent: LocalIntent): Pair<LocalContinuityEffect?, LocalMediaError?> {
        if (this.owner != owner) return null to LocalMediaError.RUNTIME_CHANGED
        return when (intent) {
            LocalIntent.Stop -> { stopped = true; paused = false; LocalContinuityEffect.STOP to null }
            LocalIntent.Pause -> { paused = true; LocalContinuityEffect.PAUSE to null }
            LocalIntent.Resume -> when {
                stopped -> LocalContinuityEffect.NONE to null
                else -> { paused = false; LocalContinuityEffect.RESUME to null }
            }
            is LocalIntent.Selected -> {
                if (intent.id !in order) return null to LocalMediaError.SOURCE_NOT_FOUND
                current = intent.id
                positionMs = 0
                stopped = false
                paused = false
                LocalContinuityEffect.SELECTED to null
            }
        }
    }

    fun checkpoint(owner: Any, id: String, positionMs: Long): LocalMediaError? {
        if (this.owner != owner) return LocalMediaError.RUNTIME_CHANGED
        if (current != id) return LocalMediaError.RUNTIME_CHANGED
        this.positionMs = positionMs
        return null
    }
}

/** `^[A-Za-z0-9_.:-]{1,256}$` source id and handle token alphabet. */
private fun localIDValid(value: String): Boolean =
    value.isNotEmpty() && value.length <= 256 && value.all { it.isAsciiAlphanumeric() || it in "_.:-" }

/** localBrowserName: profileText(512), nonempty, no Unicode control runes. */
private fun localBrowserNameValid(value: ProviderValue): Boolean =
    WireChecks.profileText(value, 512) && value.scalar.isNotEmpty() &&
        value.scalar.none { it.code in 0x7f..0x9f }

/** validLocalMediaSource: {id,name,kind,available} plus path only when asked. */
private fun localSourceRow(value: ProviderValue, includePaths: Boolean): String? {
    if (!value.isObject) return null
    var count = value.properties.size
    val path = value["path"]
    if (path.kind != ProviderValueKind.MISSING) {
        if (!includePaths || !WireChecks.nonemptyText(path, 4096) ||
            !LocalSources.absolutePath(path.scalar)) return null
        count--
    }
    if (count != 4) return null
    val id = value["id"]
    if (id.kind != ProviderValueKind.TEXT || !localIDValid(id.scalar)) return null
    if (!localBrowserNameValid(value["name"])) return null
    val kind = WireChecks.string(value["kind"])
    if (kind != "folder" && kind != "file") return null
    val available = value["available"]
    if (available.kind != ProviderValueKind.BOOLEAN) return null
    return id.scalar
}

/** validLocalMediaResult: sources/play/shuffle/connect receipts and errors. */
object LocalMediaReceipt {
    fun resultOk(value: ProviderValue, okStatus: Boolean, request: LocalMediaRequest): Boolean {
        if (!value.isObject || WireJson.bytes(value) > PlexLimits.MAX_LOCAL_RESULT_BYTES) return false
        if (!WireChecks.profileInteger(value["version"], 1, 1)) return false
        if (WireChecks.string(value["runtime"]) != request.runtime ||
            WireChecks.string(value["op"]) != request.op.wire) return false
        val state = WireChecks.string(value["state"])
        if (state == "error") {
            return !okStatus && WireChecks.settingKeys(value,
                setOf("version", "runtime", "op", "state", "error")) &&
                value["error"].kind == ProviderValueKind.TEXT &&
                LocalMediaError.entries.any { it.code == value["error"].scalar }
        }
        if (state != "ready" || !okStatus) return false
        if (request.op == LocalMediaOp.SOURCES) {
            if (!WireChecks.settingKeys(value, setOf("version", "runtime", "op", "state", "sources"))) return false
            val rows = value["sources"]
            if (!rows.isArray || rows.elements.size > LocalSources.MAX_SOURCES) return false
            val seen = mutableSetOf<String>()
            for (row in rows.elements) {
                val id = localSourceRow(row, request.includePaths) ?: return false
                if (!seen.add(id)) return false
            }
            return true
        }
        val source = value["source"]
        if (localSourceRow(source, false) == null) return false
        val sourceID = WireChecks.string(source["id"])
        val sourceName = WireChecks.string(source["name"])
        val selectorText = when (val selector = request.selector) {
            is LocalMediaSelector.Name -> selector.value
            is LocalMediaSelector.Absolute -> selector.path
            is LocalMediaSelector.Handle -> ""
            null -> ""
        }
        val handleRequest = request.selector is LocalMediaSelector.Handle
        if (!handleRequest && !LocalSources.absolutePath(selectorText) &&
            selectorText != sourceID && selectorText != sourceName) return false
        var count = value.properties.size
        val echoedHandle = value["source_handle"]
        if (echoedHandle.kind != ProviderValueKind.MISSING) {
            val token = (request.selector as? LocalMediaSelector.Handle)?.token
            if (token == null || echoedHandle.kind != ProviderValueKind.TEXT || echoedHandle.scalar != token)
                return false
            count--
        } else if (handleRequest) return false
        val echoedSession = value["session"]
        if (echoedSession.kind != ProviderValueKind.MISSING) {
            if (!request.session || !request.op.playback() ||
                echoedSession.kind != ProviderValueKind.BOOLEAN || echoedSession.scalar != "true") return false
            count--
        } else if (request.session) return false
        val echoedScanning = value["scanning"]
        if (echoedScanning.kind != ProviderValueKind.MISSING) {
            if (!request.progressive || !request.op.playback() ||
                echoedScanning.kind != ProviderValueKind.BOOLEAN || echoedScanning.scalar != "true") return false
            count--
        }
        val minimum = if (request.op == LocalMediaOp.CONNECT) 0 else 1
        val shuffled = value["shuffled"]
        return count == 9 &&
            source["available"].kind == ProviderValueKind.BOOLEAN && source["available"].scalar == "true" &&
            WireChecks.profileInteger(value["count"], minimum, LocalSources.MAX_ITEMS) &&
            shuffled.kind == ProviderValueKind.BOOLEAN && shuffled.scalar == (request.op == LocalMediaOp.SHUFFLE).toString() &&
            value["accepted"].kind == ProviderValueKind.BOOLEAN && value["accepted"].scalar == "true" &&
            value["playback_confirmed"].kind == ProviderValueKind.BOOLEAN && value["playback_confirmed"].scalar == "false"
    }

    /** validLocalMediaCapability: fixed five-field advertisement. */
    fun capabilityOk(value: ProviderValue): Boolean {
        if (!WireChecks.settingKeys(value,
                setOf("version", "operations", "absolute_paths", "max_sources", "max_items"))) return false
        if (!WireChecks.profileInteger(value["version"], 1, 1) ||
            !WireChecks.profileInteger(value["max_sources"], 1, LocalSources.MAX_SOURCES) ||
            !WireChecks.profileInteger(value["max_items"], 1, LocalSources.MAX_ITEMS)) return false
        val absolute = value["absolute_paths"]
        if (absolute.kind != ProviderValueKind.BOOLEAN) return false
        val operations = value["operations"]
        if (!operations.isArray || operations.elements.size > 4) return false
        val seen = mutableSetOf<String>()
        for (op in operations.elements) {
            val wire = WireChecks.string(op)
            if (op.kind != ProviderValueKind.TEXT || wire !in listOf("sources", "play", "shuffle", "connect") ||
                !seen.add(wire)) return false
        }
        return true
    }

    /** validLocalMediaExtensionCapability: exactly {version:1}. */
    fun extensionOk(value: ProviderValue): Boolean =
        value.isObject && value.properties.size == 1 &&
            WireChecks.profileInteger(value["version"], 1, 1)
}
