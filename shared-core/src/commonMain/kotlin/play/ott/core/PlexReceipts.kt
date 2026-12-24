package play.ott.core

/**
 * Receipt admission for plex_queue / plex_library responses, mirroring the
 * control-server's validPlexQueueResult / validPlexPreviewResult /
 * validPlexQueueResponse / validPlexLibraryResult over decoded ProviderValue
 * graphs. Byte ceilings are measured on the canonical re-encoding; hosts that
 * need the original raw-byte bound apply it before decoding.
 */

/** Echo of the admitted request used for request-bound receipt checks. */
data class PlexQueueReceiptRequest(
    val runtime: String,
    val op: String,
    val ids: List<String>? = null,
    val repeat: String? = null,
    val stateVersion: PlexStateVersion = PlexStateVersion.V1,
)

data class PlexLibraryReceiptRequest(
    val runtime: String,
    val op: String,
    val libraryId: String? = null,
    val shuffle: Boolean = false,
    val allowTruncate: Boolean = false,
)

object PlexReceipts {
    private val QUEUE_REQUIRED = listOf("version", "runtime", "active", "state", "ids", "index", "repeat", "order")
    private val QUEUE_ALLOWED = QUEUE_REQUIRED + listOf("title", "error")
    private val PREVIEW_ALLOWED = setOf("version", "runtime", "state", "ids", "titles", "order", "error")
    private val LIBRARY_BASE = setOf("version", "runtime", "op", "state")

    private fun runtimePattern(value: String): Boolean =
        value.isNotEmpty() && value.length <= 64 && value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }

    private fun present(value: ProviderValue, key: String) = value.properties.containsKey(key)

    /** validPlexQueueResult: state envelope for status/step/repeat/play receipts. */
    fun queueResult(value: ProviderValue, request: PlexQueueReceiptRequest?,
                    version: PlexStateVersion = PlexStateVersion.V1): Boolean {
        val maxItems = version.itemLimit
        if (!value.isObject || WireJson.bytes(value) > version.byteLimit) return false
        for (key in value.properties.keys) if (key !in QUEUE_ALLOWED) return false
        for (key in QUEUE_REQUIRED) if (!present(value, key)) return false
        if (!WireChecks.profileInteger(value["version"], version.number, version.number)) return false
        val runtime = WireChecks.string(value["runtime"])
        if (!runtimePattern(runtime)) return false
        if (request != null && runtime != request.runtime) return false
        val activeValue = value["active"]
        if (activeValue.kind != ProviderValueKind.BOOLEAN) return false
        val active = activeValue.scalar == "true"
        val state = WireChecks.string(value["state"])
        val repeat = WireChecks.string(value["repeat"])
        if (repeat != "none" && repeat != "all") return false
        if (WireChecks.string(value["order"]) != "listed") return false
        val ids = PlexIds.parseAllowEmpty(value["ids"], maxItems) ?: return false
        val index = value["index"]
        if (ids.isEmpty()) {
            if (index.kind != ProviderValueKind.NULL) return false
        } else if (!WireChecks.profileInteger(index, 0, ids.size - 1)) return false
        val valid = when (state) {
            "idle" -> !active && ids.isEmpty()
            "preparing", "playing", "paused" -> active && ids.isNotEmpty()
            "ended" -> active && ids.isNotEmpty() && WireChecks.profileInteger(index, ids.size - 1, ids.size - 1)
            "error" -> active == ids.isNotEmpty()
            else -> false
        }
        if (!valid) return false
        if (present(value, "title") && !WireChecks.profileText(value["title"], PlexLimits.MAX_TITLE_BYTES)) return false
        if (present(value, "error") &&
            (state != "error" || PlexQueueError.fromMessage(WireChecks.string(value["error"])) == null)) return false
        if (request != null) {
            if (request.op == "play" && (ids != request.ids || !WireChecks.profileInteger(index, 0, 0))) return false
            if (request.op == "stop" && state != "idle") return false
            if (request.op == "repeat" && (repeat != request.repeat || !active || ids.isEmpty())) return false
        }
        return true
    }

    /** validPlexPreviewResult: ready/error preview receipt bound to request ids. */
    fun previewResult(value: ProviderValue, request: PlexQueueReceiptRequest?): Boolean {
        if (request == null || request.ids == null) return false
        if (!value.isObject || WireJson.bytes(value) > PlexLimits.MAX_PREVIEW_RESULT_BYTES) return false
        val keys = value.properties.keys
        if (keys.size < 6 || keys.size > 7 || keys.any { it !in PREVIEW_ALLOWED }) return false
        val ids = PlexIds.parse(value["ids"]) ?: return false
        if (ids != request.ids) return false
        if (!WireChecks.profileInteger(value["version"], 1, 1)) return false
        if (WireChecks.string(value["runtime"]) != request.runtime) return false
        val state = WireChecks.string(value["state"])
        if (state != "ready" && state != "error") return false
        if (WireChecks.string(value["order"]) != "listed") return false
        val titles = value["titles"]
        if (!titles.isArray) return false
        if (titles.elements.size != 0 && titles.elements.size != ids.size) return false
        if (state == "ready" && titles.elements.size != ids.size) return false
        if (titles.elements.any { !WireChecks.profileText(it, PlexLimits.MAX_TITLE_BYTES) }) return false
        if (present(value, "error") &&
            (state != "error" || PlexQueueError.fromMessage(WireChecks.string(value["error"])) == null)) return false
        return true
    }

    /** validPlexQueueResponse: ok receipts plus the closed negative envelopes. */
    fun queueResponse(value: ProviderValue, okStatus: Boolean, request: PlexQueueReceiptRequest?): Boolean {
        if (okStatus) {
            return if (request?.op == "preview") previewResult(value, request)
            else queueResult(value, request, request?.stateVersion ?: PlexStateVersion.V1)
        }
        val version = request?.stateVersion ?: PlexStateVersion.V1
        // Repeat negatives use the negotiated state ceiling; other v1 negatives
        // keep the 1 MiB preview bound, v2 negatives the 32 KiB state bound.
        val maxBytes = if (request?.op == "repeat" || version == PlexStateVersion.V2) version.byteLimit
            else PlexLimits.MAX_PREVIEW_RESULT_BYTES
        if (WireJson.bytes(value) > maxBytes) return false
        if (request?.op == "repeat") {
            // Common policy/expiry fences reject before the adapter: one bounded error string.
            return WireChecks.settingKeys(value, setOf("error")) &&
                WireChecks.profileText(value["error"], PlexLimits.MAX_REPEAT_ERROR_BYTES) &&
                WireChecks.string(value["error"]).isNotEmpty()
        }
        if (version == PlexStateVersion.V2) {
            // Rejected v2 requests may carry the fixed upgrade-required message.
            return value.isObject && WireChecks.transferJsonOk(value)
        }
        // Legacy negative envelope: any bounded JSON value.
        return true
    }

    /** plexLibraryID: {id,title,type} row inside a list or prepare receipt. */
    private fun libraryRowValid(value: ProviderValue): Boolean =
        WireChecks.settingKeys(value, setOf("id", "title", "type")) &&
            PlexIds.valid(WireChecks.string(value["id"])) &&
            WireChecks.nonemptyText(value["title"], PlexLimits.MAX_LIBRARY_TITLE_BYTES) &&
            WireChecks.string(value["type"]) in listOf("movie", "show")

    /** validPlexLibraryResult: list/preview/play receipts and error envelope. */
    fun libraryResult(value: ProviderValue, okStatus: Boolean, request: PlexLibraryReceiptRequest): Boolean {
        if (!value.isObject || WireJson.bytes(value) > PlexLimits.MAX_LIBRARY_RESULT_BYTES) return false
        if (!WireChecks.profileInteger(value["version"], 1, 1)) return false
        if (WireChecks.string(value["runtime"]) != request.runtime) return false
        if (WireChecks.string(value["op"]) != request.op) return false
        val state = WireChecks.string(value["state"])
        if (state == "error") {
            if (!WireChecks.settingKeys(value, LIBRARY_BASE + "error")) return false
            val problem = WireChecks.string(value["error"])
            return value["error"].kind == ProviderValueKind.TEXT &&
                (PlexLibraryError.entries.any { it.code == problem } || PlexQueueError.fromMessage(problem) != null)
        }
        if (state != "ready" || !okStatus) return false
        if (request.op == "list") {
            if (!WireChecks.settingKeys(value, LIBRARY_BASE + "libraries")) return false
            val libraries = value["libraries"]
            if (!libraries.isArray || libraries.elements.size > PlexLimits.MAX_LIBRARIES) return false
            val seen = mutableSetOf<String>()
            for (row in libraries.elements) {
                if (!libraryRowValid(row) || !seen.add(WireChecks.string(row["id"]))) return false
            }
            return true
        }
        // preview/play: base seven fields plus an optional proven truncation flag.
        var expected = 7
        val truncated = present(value, "truncated")
        if (truncated) {
            if (!request.allowTruncate || value["truncated"].kind != ProviderValueKind.BOOLEAN ||
                value["truncated"].scalar != "true") return false
            expected++
        }
        if (value.properties.size != expected ||
            !WireChecks.settingKeys(value, LIBRARY_BASE + setOf("library", "shuffled", "queue") +
                if (truncated) setOf("truncated") else emptySet())) return false
        if (!libraryRowValid(value["library"])) return false
        val libraryId = WireChecks.string(value["library"]["id"])
        if (request.libraryId != null && request.libraryId != libraryId) return false
        val shuffled = value["shuffled"]
        if (shuffled.kind != ProviderValueKind.BOOLEAN || (shuffled.scalar == "true") != request.shuffle) return false
        val queue = value["queue"]
        if (!queue.isObject) return false
        val ids = PlexIds.parse(queue["ids"]) ?: return false
        if (truncated && ids.size != PlexLimits.MAX_ITEMS) return false
        val queueState = queue["state"]
        if (queueState.kind != ProviderValueKind.TEXT || queueState.scalar == "error") return false
        // Discovery established these ids inside the player; the queue validator
        // still checks runtime, preview titles and a play receipt at index zero.
        return if (request.op == "preview")
            previewResult(queue, PlexQueueReceiptRequest(request.runtime, "preview", ids))
        else queueResult(queue, PlexQueueReceiptRequest(request.runtime, "play", ids), PlexStateVersion.V1)
    }
}
