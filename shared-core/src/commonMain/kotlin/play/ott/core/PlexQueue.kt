package play.ott.core

/** Contract constants shared by the plex_queue / plex_library wire profiles. */
object PlexLimits {
    const val MAX_ITEMS = 500
    const val MAX_STATE_ITEMS_V2 = 1000
    const val MAX_QUEUE_RESULT_BYTES = 16 * 1024
    const val MAX_QUEUE_STATE_V2_BYTES = 32 * 1024
    const val MAX_PREVIEW_RESULT_BYTES = 1024 * 1024
    const val MAX_LIBRARY_RESULT_BYTES = 1024 * 1024
    const val MAX_METADATA_BYTES = 8 * 1024 * 1024
    const val MAX_TITLE_BYTES = 512
    const val MAX_LIBRARY_TITLE_BYTES = 160
    const val MAX_QUERY_BYTES = 256
    const val MAX_LIBRARIES = 1000
    const val MAX_LOCAL_RESULT_BYTES = 196608
    const val MAX_REPEAT_ERROR_BYTES = 1024
}

/** Every queue refusal message in the v1 contract vocabulary, in contract order. */
enum class PlexQueueError(val message: String) {
    CONFIGURATION("Plex configuration is missing or invalid."),
    PROVIDER_MODULE("Plex provider module could not be loaded."),
    SERVER_UNAVAILABLE("Plex server is unreachable or access was denied."),
    MISSING_ITEM("One or more Plex items are unavailable or not playable."),
    UNAVAILABLE("Plex playback is unavailable on this player."),
    TIMED_OUT("Plex queue request timed out."),
    CANCELLED("Plex queue request was cancelled."),
    BUSY("Plex queue request is already in progress."),
    CONTEXT_CHANGED("Player context changed before Plex playback."),
    START_FAILED("Plex playback could not start."),
    EMPTY("Plex queue is empty."),
    FIRST("Plex queue is already at its first item."),
    LAST("Plex queue is already at its last item."),
    PARENTAL("Unlock parental access before starting the Plex queue."),
    RESTRICTED("Kiosk mode does not allow a Plex queue."),
    ;

    companion object {
        private val byMessage = entries.associateBy { it.message }
        fun fromMessage(value: String): PlexQueueError? = byMessage[value]
    }
}

enum class PlexLibraryError(val code: String) {
    AMBIGUOUS("ambiguous_library"),
    NOT_FOUND("library_not_found"),
    UNSUPPORTED("unsupported_library"),
    TOO_MANY_LIBRARIES("too_many_libraries"),
    TOO_MANY_ITEMS("too_many_items"),
    INCOMPLETE("incomplete_library"),
}

enum class PlexDomainFailure {
    /** Request-shape violation; hosts reject before any queue state is consulted. */
    INVALID_REQUEST,
    /** A produced value exceeded a contract byte ceiling or failed receipt validation. */
    INVALID_RESULT,
}

/** Domain failure carried by a [PlexResult.Err]; never a transport or policy verdict. */
sealed interface PlexDomainError {
    data class Queue(val error: PlexQueueError) : PlexDomainError
    data class Library(val error: PlexLibraryError) : PlexDomainError
}

sealed interface PlexResult<out T> {
    data class Ok<T>(val value: T) : PlexResult<T>
    data class Err(val error: PlexDomainError) : PlexResult<Nothing>
    data object InvalidRequest : PlexResult<Nothing>
    data object InvalidResult : PlexResult<Nothing>
}

internal fun plexOk(value: ProviderValue): PlexResult<ProviderValue> = PlexResult.Ok(value)
internal fun plexDomain(error: PlexDomainError): PlexResult<Nothing> = PlexResult.Err(error)
internal fun plexQueueError(error: PlexQueueError): PlexDomainError = PlexDomainError.Queue(error)
internal fun plexLibraryError(error: PlexLibraryError): PlexDomainError = PlexDomainError.Library(error)

/** Decimal Plex item identity: `^[1-9][0-9]{0,19}$`, never narrowed to an integer. */
object PlexIds {
    fun valid(value: String): Boolean {
        if (value.isEmpty() || value.length > 20 || value[0] !in '1'..'9') return false
        return value.all { it in '0'..'9' }
    }
    fun valid(value: ProviderValue): Boolean = value.kind == ProviderValueKind.TEXT && valid(value.scalar)

    /** Strict wire array: nonempty, bounded, every element a decimal id string. */
    fun parse(value: ProviderValue, limit: Int = PlexLimits.MAX_ITEMS): List<String>? {
        if (!value.isArray || value.elements.isEmpty() || value.elements.size > limit) return null
        val ids = value.elements.map { if (it.kind == ProviderValueKind.TEXT) it.scalar else return null }
        return ids.takeIf { all -> all.all(::valid) }
    }

    /** Same bounds with an empty array allowed, for validating produced state. */
    fun parseAllowEmpty(value: ProviderValue, limit: Int): List<String>? {
        if (!value.isArray || value.elements.size > limit) return null
        val ids = value.elements.map { if (it.kind == ProviderValueKind.TEXT) it.scalar else return null }
        return ids.takeIf { all -> all.all(::valid) }
    }
}

/** UTF-8 byte ceiling plus the control-character fence shared by Plex wire text. */
internal object PlexWireText {
    /** `value.len() <= limit` in the Rust profiles is a UTF-8 byte count. */
    fun valid(value: String, limitBytes: Int, nonempty: Boolean): Boolean =
        WireJson.utf8(value) <= limitBytes && (!nonempty || CoreText.trim(value).isNotEmpty()) &&
            WireChecks.textClean(value)

    /** Local-media text fence additionally rejects the C1 range 0x7f..0x9f. */
    fun localValid(value: String, limitBytes: Int, nonempty: Boolean): Boolean =
        WireJson.utf8(value) <= limitBytes && (!nonempty || CoreText.trim(value).isNotEmpty()) &&
            value.none { it.code <= 0x1f || it.code in 0x7f..0x9f } &&
            WireChecks.surrogatesClean(value)

    internal fun plexRuntimeValid(value: String): Boolean =
        value.isNotEmpty() && value.length <= 64 && value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
}

/**
 * Canonical public title shaping (Rust `public_title`): trim, map C0/DEL
 * controls to spaces, cut at a UTF-8 byte ceiling on scalar boundaries, and fall
 * back to "Plex" when nothing visible remains. Lone surrogates become spaces.
 */
object PlexText {
    fun publicTitle(value: String, limitBytes: Int = PlexLimits.MAX_TITLE_BYTES): String {
        val input = CoreText.trim(value)
        val out = StringBuilder()
        var bytes = 0
        var at = 0
        while (at < input.length) {
            val first = input[at].code
            val paired = first in 0xd800..0xdbff && at + 1 < input.length && input[at + 1].code in 0xdc00..0xdfff
            val lone = (first in 0xd800..0xdfff) && !paired
            val end = if (paired) at + 2 else at + 1
            val scalar = if (paired) 0x10000 + (first - 0xd800) * 0x400 + (input[at + 1].code - 0xdc00) else first
            var text = if (lone) " " else input.substring(at, end)
            var size = when {
                lone -> 1
                scalar <= 0x1f || scalar == 0x7f -> { text = " "; 1 }
                scalar < 0x80 -> 1
                scalar < 0x800 -> 2
                scalar < 0x10000 -> 3
                else -> 4
            }
            if (bytes + size > limitBytes) break
            out.append(text)
            bytes += size
            at = end
        }
        val result = out.toString()
        return if (CoreText.trim(result).isEmpty()) "Plex" else result
    }

    /**
     * FOSS catalog decoration spelling (TS `title`): no trim, falsy input becomes
     * "Plex", controls become spaces, surrogate pairs count as four UTF-8 bytes.
     */
    fun catalogTitle(value: String?, limitBytes: Int): String {
        val input = value?.takeIf { it.isNotEmpty() } ?: "Plex"
        val out = StringBuilder()
        var bytes = 0
        var at = 0
        while (at < input.length) {
            val first = input[at].code
            val paired = first in 0xd800..0xdbff && at + 1 < input.length && input[at + 1].code in 0xdc00..0xdfff
            val lone = first in 0xd800..0xdfff && !paired
            val end = if (paired) at + 2 else at + 1
            val scalar = if (paired) 0x10000 + (first - 0xd800) * 0x400 + (input[at + 1].code - 0xdc00) else first
            var text = if (lone) " " else input.substring(at, end)
            var size = when {
                lone -> 1
                scalar < 0x20 || scalar == 0x7f -> { text = " "; 1 }
                paired -> 4
                scalar < 0x80 -> 1
                scalar < 0x800 -> 2
                else -> 3
            }
            if (bytes + size > limitBytes) break
            out.append(text)
            bytes += size
            at = end
        }
        return out.toString()
    }
}

enum class PlexMediaKind { MOVIE, EPISODE }

/** Receiver-owned validated playability projection; never a stream URL or token. */
data class PlexRecord(
    val id: String,
    val title: String,
    val kind: PlexMediaKind = PlexMediaKind.EPISODE,
    val playable: Boolean = true,
)

/** Ordered, duplicate-preserving prepared queue. Records are already wire-shaped. */
data class PlexPreparedQueue(val records: List<PlexRecord>) {
    val ids: List<String> get() = records.map { it.id }
    val titles: List<String> get() = records.map { it.title }

    /** A permutation must name every position exactly once or the queue is untouched. */
    fun applyPermutation(order: List<Int>): PlexPreparedQueue? {
        if (order.size != records.size) return null
        if (order.any { it < 0 || it >= records.size } || order.toSet().size != order.size) return null
        return PlexPreparedQueue(order.map { records[it] })
    }
}

enum class PlexPrepareFailure {
    INVALID_REQUEST,
    INVALID_RESULT,
}

sealed interface PlexPrepareResult {
    data class Ready(val queue: PlexPreparedQueue) : PlexPrepareResult
    data class Failed(val error: PlexQueueError) : PlexPrepareResult
    data class Invalid(val fault: PlexPrepareFailure) : PlexPrepareResult
}

object PlexPrepare {
    /**
     * Bind requested decimal ids to playable records. Duplicate requested ids keep
     * every occurrence; duplicate metadata rows must be identical or the whole
     * preparation fails. Titles are shaped to the 512-byte public bound.
     */
    fun run(ids: List<String>, records: List<PlexRecord>, limit: Int = PlexLimits.MAX_ITEMS): PlexPrepareResult {
        if (ids.isEmpty() || ids.size > limit || records.size > limit || ids.any { !PlexIds.valid(it) })
            return PlexPrepareResult.Invalid(PlexPrepareFailure.INVALID_REQUEST)
        var total = 0L
        val found = LinkedHashMap<String, PlexRecord>()
        for (record in records) {
            total += WireJson.utf8(record.title) + WireJson.utf8(record.id)
            if (total > PlexLimits.MAX_METADATA_BYTES || !PlexIds.valid(record.id))
                return PlexPrepareResult.Invalid(PlexPrepareFailure.INVALID_RESULT)
            val previous = found[record.id]
            if (previous == null) found[record.id] = record
            else if (previous != record)
                return PlexPrepareResult.Failed(PlexQueueError.MISSING_ITEM)
        }
        val ordered = mutableListOf<PlexRecord>()
        for (id in ids) {
            val record = found[id]?.takeIf { it.playable } ?: return PlexPrepareResult.Failed(PlexQueueError.MISSING_ITEM)
            ordered += PlexRecord(id, PlexText.publicTitle(record.title), record.kind, playable = true)
        }
        return PlexPrepareResult.Ready(PlexPreparedQueue(ordered))
    }

    /** Read-state restore admits up to the negotiated v2 item bound, never wider. */
    fun restore(ids: List<String>, records: List<PlexRecord>): PlexPrepareResult =
        run(ids, records, PlexLimits.MAX_STATE_ITEMS_V2)

    fun preview(queue: PlexPreparedQueue, runtime: String): ProviderValue? {
        if (!PlexWireText.plexRuntimeValid(runtime)) return null
        val value = ProviderValue.obj(linkedMapOf(
            "version" to num(1), "runtime" to text(runtime), "state" to text("ready"),
            "ids" to ProviderValue.array(queue.ids.map(::text)),
            "titles" to ProviderValue.array(queue.titles.map(::text)),
            "order" to text("listed")))
        return value.takeIf { WireJson.bytes(it) <= PlexLimits.MAX_PREVIEW_RESULT_BYTES }
    }

    /** Preview failure receipt: requested ids, empty titles, contract error message. */
    fun previewError(runtime: String, ids: List<String>, error: PlexQueueError): ProviderValue? {
        if (!PlexWireText.plexRuntimeValid(runtime) || ids.isEmpty() || ids.size > PlexLimits.MAX_ITEMS) return null
        val value = ProviderValue.obj(linkedMapOf(
            "version" to num(1), "runtime" to text(runtime), "state" to text("error"),
            "ids" to ProviderValue.array(ids.map(::text)),
            "titles" to ProviderValue.array(emptyList()),
            "order" to text("listed"), "error" to text(error.message)))
        return value.takeIf { WireJson.bytes(it) <= PlexLimits.MAX_PREVIEW_RESULT_BYTES }
    }

    fun idleSnapshot(runtime: String, version: PlexStateVersion = PlexStateVersion.V1): ProviderValue? {
        if (!PlexWireText.plexRuntimeValid(runtime)) return null
        return ProviderValue.obj(linkedMapOf(
            "version" to num(version.number), "runtime" to text(runtime), "active" to bool(false),
            "state" to text("idle"), "ids" to ProviderValue.array(emptyList()), "index" to ProviderValue.nil,
            "repeat" to text("none"), "order" to text("listed")))
    }

    /** Empty-queue error status: inactive envelope with a state/error pair. */
    fun emptyErrorSnapshot(runtime: String, error: PlexQueueError, version: PlexStateVersion = PlexStateVersion.V1): ProviderValue? {
        val idle = idleSnapshot(runtime, version) ?: return null
        val fields = LinkedHashMap(idle.properties)
        fields["state"] = text("error"); fields["error"] = text(error.message)
        return ProviderValue.obj(fields).takeIf { WireJson.bytes(it) <= version.byteLimit }
    }
}

enum class PlexRepeatPolicy(val wire: String) {
    NONE("none"), ALL("all");
    companion object {
        fun parse(value: String): PlexRepeatPolicy? = entries.firstOrNull { it.wire == value }
    }
}

enum class PlexQueueCursor(val wire: String) {
    STOPPED("idle"), PREPARING("preparing"), PLAYING("playing"),
    PAUSED("paused"), ENDED("ended"), ERROR("error");
}

enum class PlexPlaybackPhase { PLAYING, PAUSED }

/** Opaque owner/playback tickets are compared by equality, never inspected. */
data class PlexQueue(
    val owner: Any,
    val prepared: PlexPreparedQueue,
    val index: Int = 0,
    val playback: Any? = null,
    val state: PlexQueueCursor = PlexQueueCursor.PREPARING,
    val repeat: PlexRepeatPolicy = PlexRepeatPolicy.NONE,
    val kioskRepeat: Boolean = false,
    val error: PlexQueueError? = null,
) {
    fun stopped() = state == PlexQueueCursor.STOPPED
    fun ids() = prepared.ids
}

sealed interface PlexQueueDecision {
    data object Ignore : PlexQueueDecision
    data object Ended : PlexQueueDecision
    data class Start(val index: Int) : PlexQueueDecision
}

data class PlexQueueResult(
    val queue: PlexQueue,
    val decision: PlexQueueDecision = PlexQueueDecision.Ignore,
    val error: PlexQueueError? = null,
)

data class PlexIndexResult(val index: Int? = null, val error: PlexQueueError? = null)

enum class PlexStateVersion(val number: Int, val itemLimit: Int, val byteLimit: Int) {
    V1(1, PlexLimits.MAX_ITEMS, PlexLimits.MAX_QUEUE_RESULT_BYTES),
    V2(2, PlexLimits.MAX_STATE_ITEMS_V2, PlexLimits.MAX_QUEUE_STATE_V2_BYTES),
}

/**
 * Pure Plex queue admission and cursor policy. Owner and playback tickets are
 * host-minted opaque values compared by equality; tokens are never minted here.
 * The host performs every media effect, deadline, cancellation and storage write.
 */
object PlexQueues {
    private fun contextError(queue: PlexQueue, owner: Any) =
        if (queue.owner == owner) null else PlexQueueError.CONTEXT_CHANGED

    fun begin(queue: PlexQueue, owner: Any, playback: Any, index: Int): PlexQueueResult {
        contextError(queue, owner)?.let { return PlexQueueResult(queue, error = it) }
        if (index < 0 || index >= queue.prepared.records.size)
            return PlexQueueResult(queue, error = PlexQueueError.MISSING_ITEM)
        return PlexQueueResult(
            queue.copy(index = index, playback = playback, state = PlexQueueCursor.PREPARING, error = null),
            PlexQueueDecision.Start(index))
    }

    /** Choose a step destination without changing the admitted cursor or ticket. */
    fun targetIndex(queue: PlexQueue, owner: Any, offset: Long): PlexIndexResult {
        contextError(queue, owner)?.let { return PlexIndexResult(error = it) }
        if (queue.stopped()) return PlexIndexResult(error = PlexQueueError.UNAVAILABLE)
        // i64 checked_add: an overflowing step reports by the offset's sign.
        val target = if (offset > 0 && queue.index > Long.MAX_VALUE - offset) Long.MAX_VALUE
            else if (offset < 0 && queue.index < Long.MIN_VALUE - offset) Long.MIN_VALUE
            else queue.index.toLong() + offset
        if (target < 0) return PlexIndexResult(error = PlexQueueError.FIRST)
        if (target >= queue.prepared.records.size) return PlexIndexResult(error = PlexQueueError.LAST)
        return PlexIndexResult(index = target.toInt())
    }

    /** A stale owner or ticket is ignored, never an error state. */
    fun observe(queue: PlexQueue, owner: Any, playback: Any, phase: PlexPlaybackPhase): PlexQueue? {
        if (queue.owner != owner || queue.playback != playback ||
            queue.state in listOf(PlexQueueCursor.STOPPED, PlexQueueCursor.ENDED, PlexQueueCursor.ERROR)) return null
        return queue.copy(state = if (phase == PlexPlaybackPhase.PLAYING) PlexQueueCursor.PLAYING else PlexQueueCursor.PAUSED)
    }

    fun fail(queue: PlexQueue, owner: Any, playback: Any, error: PlexQueueError): PlexQueue? {
        if (queue.owner != owner || queue.playback != playback || queue.state == PlexQueueCursor.ENDED) return null
        return queue.copy(state = PlexQueueCursor.ERROR, error = error)
    }

    /** A consumed EOF has no live ticket; only a preparing cursor with none may fail. */
    fun failPending(queue: PlexQueue, owner: Any, error: PlexQueueError): PlexQueue? {
        if (queue.owner != owner || queue.playback != null || queue.state != PlexQueueCursor.PREPARING) return null
        return queue.copy(state = PlexQueueCursor.ERROR, error = error)
    }

    fun park(queue: PlexQueue, owner: Any): PlexQueueResult {
        contextError(queue, owner)?.let { return PlexQueueResult(queue, error = it) }
        val state = if (queue.state in listOf(PlexQueueCursor.PREPARING, PlexQueueCursor.PLAYING, PlexQueueCursor.PAUSED))
            PlexQueueCursor.PAUSED else queue.state
        return PlexQueueResult(queue.copy(playback = null, state = state))
    }

    fun stop(queue: PlexQueue, owner: Any): PlexQueueResult {
        contextError(queue, owner)?.let { return PlexQueueResult(queue, error = it) }
        return PlexQueueResult(queue.copy(playback = null, state = PlexQueueCursor.STOPPED))
    }

    fun setRepeat(queue: PlexQueue, owner: Any, repeat: PlexRepeatPolicy): PlexQueueResult {
        contextError(queue, owner)?.let { return PlexQueueResult(queue, error = it) }
        return PlexQueueResult(queue.copy(repeat = repeat))
    }

    /** The durable kiosk owner can force All without overwriting ordinary intent. */
    fun setKioskRepeat(queue: PlexQueue, owner: Any, forced: Boolean): PlexQueueResult {
        contextError(queue, owner)?.let { return PlexQueueResult(queue, error = it) }
        return PlexQueueResult(queue.copy(kioskRepeat = forced))
    }

    private fun effectiveRepeat(queue: PlexQueue, requested: PlexRepeatPolicy) =
        if (queue.kioskRepeat) PlexRepeatPolicy.ALL else requested

    /**
     * One EOF advances exactly once. The old ticket is consumed while the caller
     * admits the successor; re-observing it must not re-arm the EOF.
     */
    fun ended(queue: PlexQueue, owner: Any, playback: Any): PlexQueueResult {
        if (queue.owner != owner || queue.playback != playback || queue.state != PlexQueueCursor.PLAYING)
            return PlexQueueResult(queue, PlexQueueDecision.Ignore)
        val next = if (queue.index + 1 < queue.prepared.records.size) queue.index + 1
            else if (effectiveRepeat(queue, queue.repeat) == PlexRepeatPolicy.ALL) 0 else -1
        return if (next >= 0) PlexQueueResult(
            queue.copy(playback = null, state = PlexQueueCursor.PREPARING), PlexQueueDecision.Start(next))
        else PlexQueueResult(queue.copy(state = PlexQueueCursor.ENDED), PlexQueueDecision.Ended)
    }

    fun stateFits(queue: PlexQueue, version: PlexStateVersion): Boolean =
        queue.stopped() || queue.prepared.records.size <= version.itemLimit

    /**
     * Wire state snapshot as a ProviderValue graph. [repeat] preflights a
     * proposed repeat response without mutating the queue. Returns
     * [PlexResult.InvalidResult] when the negotiated envelope would exceed its
     * item or byte ceiling.
     */
    fun snapshot(queue: PlexQueue, runtime: String, version: PlexStateVersion = PlexStateVersion.V1,
                 repeat: PlexRepeatPolicy? = null): PlexResult<ProviderValue> {
        if (!PlexWireText.plexRuntimeValid(runtime) || !stateFits(queue, version)) return PlexResult.InvalidResult
        if (queue.stopped()) return PlexPrepare.idleSnapshot(runtime, version)?.let { PlexResult.Ok(it) } ?: PlexResult.InvalidResult
        val requested = repeat ?: queue.repeat
        val fields = linkedMapOf<String, ProviderValue>(
            "version" to num(version.number), "runtime" to text(runtime), "active" to bool(true),
            "state" to text(queue.state.wire), "ids" to ProviderValue.array(queue.ids().map(::text)),
            "index" to num(queue.index), "repeat" to text(effectiveRepeat(queue, requested).wire),
            "order" to text("listed"), "title" to text(queue.prepared.records[queue.index].title))
        queue.error?.let { fields["error"] = text(it.message) }
        val value = ProviderValue.obj(fields)
        return if (WireJson.bytes(value) <= version.byteLimit) PlexResult.Ok(value) else PlexResult.InvalidResult
    }
}

/** Request operations that may negotiate the additive v2 read-state format. */
private val QUEUE_STATE_OPERATIONS = setOf("play", "status", "next", "previous", "stop")

enum class PlexQueueOp(val wire: String) { STATUS("status"), NEXT("next"), PREVIOUS("previous"), STOP("stop") }
enum class PlexPrepareKind(val wire: String) { PLAY("play"), PREVIEW("preview") }

sealed interface PlexLibrarySelector {
    data class Id(val id: String) : PlexLibrarySelector
    data class Query(val query: String) : PlexLibrarySelector
}

sealed interface PlexRequest {
    data class QueuePrepare(val kind: PlexPrepareKind, val ids: List<String>) : PlexRequest
    data class QueueRepeat(val mode: PlexRepeatPolicy) : PlexRequest
    data class QueueOp(val op: PlexQueueOp) : PlexRequest
    data object LibraryList : PlexRequest
    data class LibraryPrepare(val kind: PlexPrepareKind, val selector: PlexLibrarySelector,
                              val shuffle: Boolean, val allowTruncate: Boolean) : PlexRequest
}

data class PlexParsedRequest(val request: PlexRequest, val version: PlexStateVersion)

/**
 * Strict closed-parameter wire parsing for plex_queue and plex_library. The
 * host decodes JSON into ProviderValue; this owns only shape, bounds and the
 * state_version negotiation. Runtime equality and capability advertisement are
 * host fences applied around this result.
 */
object PlexRequests {
    /** Null when [params] may not carry state_version for this action/op/value. */
    fun stateVersion(action: String, params: ProviderValue): PlexStateVersion? {
        if (!params.isObject) return null
        val raw = params["state_version"]
        if (raw.kind == ProviderValueKind.MISSING) return PlexStateVersion.V1
        val op = params["op"]
        val allowed = action == "plex_queue" && op.kind == ProviderValueKind.TEXT &&
            (op.scalar == "repeat" || op.scalar in QUEUE_STATE_OPERATIONS)
        // serde_json as_u64 accepts only the canonical unsigned spelling.
        val two = raw.kind == ProviderValueKind.NUMBER && raw.scalar == "2"
        return if (allowed && two) PlexStateVersion.V2 else null
    }

    private fun runtimeValid(params: ProviderValue, runtime: String): Boolean =
        PlexWireText.plexRuntimeValid(runtime) && params["runtime"].kind == ProviderValueKind.TEXT &&
            params["runtime"].scalar == runtime

    private fun keys(params: ProviderValue, count: Int): Boolean = params.isObject && params.properties.size == count

    fun parse(action: String, params: ProviderValue, runtime: String): PlexResult<PlexParsedRequest> {
        val version = stateVersion(action, params) ?: return PlexResult.InvalidRequest
        if (!runtimeValid(params, runtime)) return PlexResult.InvalidRequest
        val op = params["op"]
        if (op.kind != ProviderValueKind.TEXT) return PlexResult.InvalidRequest
        val extension = if (params["state_version"].kind == ProviderValueKind.MISSING) 0 else 1
        val request = when (action) {
            "plex_queue" -> when (op.scalar) {
                "play", "preview" -> {
                    if (!keys(params, 3 + extension)) return PlexResult.InvalidRequest
                    val ids = PlexIds.parse(params["ids"]) ?: return PlexResult.InvalidRequest
                    PlexRequest.QueuePrepare(if (op.scalar == "play") PlexPrepareKind.PLAY else PlexPrepareKind.PREVIEW, ids)
                }
                "repeat" -> {
                    if (!keys(params, 3 + extension)) return PlexResult.InvalidRequest
                    val mode = params["repeat"].takeIf { it.kind == ProviderValueKind.TEXT }
                        ?.let { PlexRepeatPolicy.parse(it.scalar) } ?: return PlexResult.InvalidRequest
                    PlexRequest.QueueRepeat(mode)
                }
                "status" -> if (keys(params, 2 + extension)) PlexRequest.QueueOp(PlexQueueOp.STATUS) else return PlexResult.InvalidRequest
                "next" -> if (keys(params, 2 + extension)) PlexRequest.QueueOp(PlexQueueOp.NEXT) else return PlexResult.InvalidRequest
                "previous" -> if (keys(params, 2 + extension)) PlexRequest.QueueOp(PlexQueueOp.PREVIOUS) else return PlexResult.InvalidRequest
                "stop" -> if (keys(params, 2 + extension)) PlexRequest.QueueOp(PlexQueueOp.STOP) else return PlexResult.InvalidRequest
                else -> return PlexResult.InvalidRequest
            }
            "plex_library" -> when (op.scalar) {
                "list" -> if (keys(params, 2)) PlexRequest.LibraryList else return PlexResult.InvalidRequest
                "play", "preview" -> {
                    val allowed = setOf("runtime", "op", "library_id", "query", "shuffle", "allow_truncate")
                    if (!params.isObject || params.properties.keys.any { it !in allowed }) return PlexResult.InvalidRequest
                    val selector = when {
                        params["library_id"].kind != ProviderValueKind.MISSING && params["query"].kind == ProviderValueKind.MISSING ->
                            params["library_id"].takeIf { PlexIds.valid(it) }?.let { PlexLibrarySelector.Id(it.scalar) }
                                ?: return PlexResult.InvalidRequest
                        params["query"].kind == ProviderValueKind.TEXT && params["library_id"].kind == ProviderValueKind.MISSING ->
                            params["query"].takeIf { PlexWireText.valid(it.scalar, PlexLimits.MAX_QUERY_BYTES, true) }
                                ?.let { PlexLibrarySelector.Query(it.scalar) } ?: return PlexResult.InvalidRequest
                        else -> return PlexResult.InvalidRequest
                    }
                    val shuffle = when (val raw = params["shuffle"]) {
                        ProviderValue.missing -> false
                        else -> if (raw.kind == ProviderValueKind.BOOLEAN) raw.scalar == "true" else return PlexResult.InvalidRequest
                    }
                    val allowTruncate = when (val raw = params["allow_truncate"]) {
                        ProviderValue.missing -> false
                        else -> if (raw.kind == ProviderValueKind.BOOLEAN && raw.scalar == "true") true else return PlexResult.InvalidRequest
                    }
                    PlexRequest.LibraryPrepare(if (op.scalar == "play") PlexPrepareKind.PLAY else PlexPrepareKind.PREVIEW,
                        selector, shuffle, allowTruncate)
                }
                else -> return PlexResult.InvalidRequest
            }
            else -> return PlexResult.InvalidRequest
        }
        return PlexResult.Ok(PlexParsedRequest(request, version))
    }
}

internal fun num(value: Int) = ProviderValue(ProviderValueKind.NUMBER, value.toString())
internal fun text(value: String) = ProviderValue.text(value)
internal fun bool(value: Boolean) = ProviderValue(ProviderValueKind.BOOLEAN, value.toString())

/** Capability advertisements are fixed contract shapes, not negotiated state. */
object PlexCapabilities {
    private val QUEUE_OPERATIONS = listOf("play", "preview", "status", "next", "previous", "stop")
    private val STATE_OPERATIONS = listOf("play", "status", "next", "previous", "stop")
    fun queue(): ProviderValue = ProviderValue.obj(linkedMapOf(
        "version" to num(1), "operations" to ProviderValue.array(QUEUE_OPERATIONS.map(::text)),
        "max_items" to num(PlexLimits.MAX_ITEMS)))
    fun queueRepeat(): ProviderValue = ProviderValue.obj(linkedMapOf(
        "version" to num(1), "modes" to ProviderValue.array(listOf("none", "all").map(::text))))
    fun queueStateV2(): ProviderValue = ProviderValue.obj(linkedMapOf(
        "version" to num(2), "operations" to ProviderValue.array(STATE_OPERATIONS.map(::text)),
        "max_write_items" to num(PlexLimits.MAX_ITEMS),
        "max_state_items" to num(PlexLimits.MAX_STATE_ITEMS_V2),
        "max_state_bytes" to num(PlexLimits.MAX_QUEUE_STATE_V2_BYTES)))
    fun library(): ProviderValue = ProviderValue.obj(linkedMapOf(
        "version" to num(1), "operations" to ProviderValue.array(listOf("list", "preview", "play").map(::text)),
        "max_items" to num(PlexLimits.MAX_ITEMS)))
    fun libraryTruncation(): ProviderValue = ProviderValue.obj(linkedMapOf("version" to num(1)))
}
