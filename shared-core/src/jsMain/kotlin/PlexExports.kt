@file:OptIn(ExperimentalJsExport::class)

import play.ott.core.*

/**
 * Plex/local-media wire facade: JSON in, JSON out. Every admission and receipt
 * decision lives in commonMain; this file only converts dynamic values and
 * shapes descriptors. Host ports (PMS HTTP, canPlayType, storage) stay native.
 */

private fun parseJson(text: String): ProviderValue? = try {
    wire(js("JSON.parse")(text))
} catch (error: dynamic) { null }

private fun jsonOf(value: ProviderValue): String = js("JSON.stringify")(unwire(value)).unsafeCast<String>()

private fun requestDescriptor(parsed: PlexParsedRequest): dynamic {
    val result: dynamic = js("({})")
    result.accept = true
    result.stateVersion = parsed.version.number
    when (val request = parsed.request) {
        is PlexRequest.QueuePrepare -> {
            result.kind = "queue"; result.op = request.kind.wire
            result.ids = request.ids.toTypedArray()
        }
        is PlexRequest.QueueRepeat -> { result.kind = "queue"; result.op = "repeat"; result.repeat = request.mode.wire }
        is PlexRequest.QueueOp -> { result.kind = "queue"; result.op = request.op.wire }
        PlexRequest.LibraryList -> { result.kind = "library"; result.op = "list" }
        is PlexRequest.LibraryPrepare -> {
            result.kind = "library"; result.op = request.kind.wire
            result.selector = when (val selector = request.selector) {
                is PlexLibrarySelector.Id -> "id:" + selector.id
                is PlexLibrarySelector.Query -> "query:" + selector.query
            }
            result.shuffle = request.shuffle; result.allowTruncate = request.allowTruncate
        }
    }
    return result
}

@JsExport
fun plexRequestParse(action: String, paramsJson: String, runtime: String): dynamic {
    val params = parseJson(paramsJson) ?: return null
    return when (val parsed = PlexRequests.parse(action, params, runtime)) {
        is PlexResult.Ok -> requestDescriptor(parsed.value)
        else -> null
    }
}

@JsExport
fun plexQueueReceiptOk(resultJson: String, okStatus: Boolean, runtime: String, op: String,
                        idsJson: String?, repeat: String, stateVersion: Int): Boolean {
    val result = parseJson(resultJson) ?: return false
    val ids = idsJson?.let { parseJson(it) }?.let { PlexIds.parse(it) }
    val version = if (stateVersion == 2) PlexStateVersion.V2 else PlexStateVersion.V1
    val request = PlexQueueReceiptRequest(runtime, op, ids, repeat.takeIf { it.isNotEmpty() }, version)
    return PlexReceipts.queueResponse(result, okStatus, request)
}

@JsExport
fun plexLibraryReceiptOk(resultJson: String, okStatus: Boolean, runtime: String, op: String,
                          libraryId: String?, shuffle: Boolean, allowTruncate: Boolean): Boolean {
    val result = parseJson(resultJson) ?: return false
    return PlexReceipts.libraryResult(result, okStatus,
        PlexLibraryReceiptRequest(runtime, op, libraryId?.takeIf { it.isNotEmpty() }, shuffle, allowTruncate))
}

@JsExport
fun plexFoldersParse(paramsJson: String): dynamic {
    val params = parseJson(paramsJson) ?: return null
    val request = PlexFolders.parse(params) ?: return null
    val result: dynamic = js("({})")
    result.op = request.op.wire; result.runtime = request.runtime; result.context = request.context
    result.cursor = request.cursor; result.limit = request.limit
    result.path = request.path; result.title = request.title; result.revision = request.revision
    return result
}

@JsExport
fun plexFoldersResultOk(resultJson: String, okStatus: Boolean, op: String, runtime: String,
                         context: String, cursor: String, limit: Int): Boolean {
    val result = parseJson(resultJson) ?: return false
    val folderOp = PlexFolderOp.parse(op) ?: return false
    return PlexFolders.resultOk(result, okStatus,
        PlexFoldersRequest(folderOp, runtime, context, cursor, limit))
}

@JsExport
fun localMediaParse(paramsJson: String): dynamic {
    val params = parseJson(paramsJson) ?: return null
    val request = LocalMedia.parse(params) ?: return null
    val result: dynamic = js("({})")
    result.op = request.op.wire; result.runtime = request.runtime
    result.selector = when (val selector = request.selector) {
        is LocalMediaSelector.Name -> "name:" + selector.value
        is LocalMediaSelector.Absolute -> "absolute:" + selector.path
        is LocalMediaSelector.Handle -> "handle:" + selector.token
        null -> "none"
    }
    result.includePaths = request.includePaths; result.session = request.session
    result.progressive = request.progressive
    return result
}

@JsExport
fun localMediaReceiptOk(resultJson: String, okStatus: Boolean, runtime: String, op: String,
                         selector: String, includePaths: Boolean, session: Boolean, progressive: Boolean): Boolean {
    val result = parseJson(resultJson) ?: return false
    val mediaOp = LocalMediaOp.parse(op) ?: return false
    val parsed = when {
        selector.startsWith("name:") -> LocalMediaSelector.Name(selector.removePrefix("name:"))
        selector.startsWith("absolute:") -> LocalMediaSelector.Absolute(selector.removePrefix("absolute:"))
        selector.startsWith("handle:") -> LocalMediaSelector.Handle(selector.removePrefix("handle:"))
        selector == "none" -> null
        else -> return false
    }
    return LocalMediaReceipt.resultOk(result, okStatus,
        LocalMediaRequest(mediaOp, runtime, parsed, includePaths, session, progressive))
}

@JsExport fun plexIdValid(value: String): Boolean = PlexIds.valid(value)
@JsExport fun plexRuntimeValid(value: String): Boolean = PlexWireText.plexRuntimeValid(value)
@JsExport fun plexPublicTitle(value: String, limitBytes: Int): String = PlexText.publicTitle(value, limitBytes)
@JsExport fun plexCatalogTitle(value: String?, limitBytes: Int): String = PlexText.catalogTitle(value, limitBytes)
@JsExport fun plexServerIdValid(value: String): Boolean = PlexIdentity.serverIdValid(value)
@JsExport fun plexRatingKeyValid(value: String): Boolean = PlexIdentity.ratingKeyValid(value)
@JsExport fun plexMetadataPath(ratingKey: String): String? = PlexIdentity.metadataPath(ratingKey)
@JsExport fun plexMetadataRatingKey(path: String): String? = PlexIdentity.metadataRatingKey(path)
@JsExport fun plexFolderPathValid(path: String): Boolean = PlexIdentity.folderPathValid(path)
@JsExport fun plexFolderTitleValid(value: String): Boolean = PlexIdentity.folderTitleValid(value)
@JsExport fun plexQueueErrorMessage(value: String): String? = PlexQueueError.fromMessage(value)?.message
@JsExport fun plexLibraryErrorCode(value: String): String? = PlexLibraryError.entries.firstOrNull { it.code == value }?.code

@JsExport fun plexCapabilitiesQueue(): String = jsonOf(PlexCapabilities.queue())
@JsExport fun plexCapabilitiesQueueRepeat(): String = jsonOf(PlexCapabilities.queueRepeat())
@JsExport fun plexCapabilitiesQueueStateV2(): String = jsonOf(PlexCapabilities.queueStateV2())
@JsExport fun plexCapabilitiesLibrary(): String = jsonOf(PlexCapabilities.library())
@JsExport fun plexCapabilitiesLibraryTruncation(): String = jsonOf(PlexCapabilities.libraryTruncation())
@JsExport fun localMediaCapability(): String = jsonOf(LocalMedia.capability(absolutePaths = true))
@JsExport fun localMediaExtensionCapability(): String = jsonOf(LocalMedia.extensionCapability())

@JsExport fun localRelativePathValid(path: String): Boolean = LocalSources.validRelativePath(path)
@JsExport fun localVideoPath(path: String): Boolean = LocalSources.isVideoPath(path)
@JsExport fun localLabelValid(value: String): Boolean = LocalSources.validLabel(value)

/** Caller-seeded shuffle over a JSON string array; returns the reordered JSON. */
@JsExport
fun localShuffleOrder(valuesJson: String, seed: Int): String? {
    val values = parseJson(valuesJson) ?: return null
    if (!values.isArray || values.elements.any { it.kind != ProviderValueKind.TEXT }) return null
    val list = values.elements.map { it.scalar }.toMutableList()
    LocalShuffle.order(list, seed.toUInt())
    return jsonOf(ProviderValue.array(list.map(::text)))
}

private class DynamicPorts(private val pathFn: dynamic, private val canPlayFn: dynamic) : PlexPlaybackPolicy.Ports {
    override fun path(key: String): String? = try {
        val value = pathFn(key)
        if (jsTypeOf(value) == "string" && value.unsafeCast<String>().isNotEmpty()) value.unsafeCast<String>() else null
    } catch (error: dynamic) { null }
    override fun canPlayType(mime: String): Boolean = try {
        val answer = canPlayFn(mime)
        (jsTypeOf(answer) == "string" && answer.unsafeCast<String>().isNotEmpty()) || answer == true
    } catch (error: dynamic) { false }
}

@JsExport fun plexPlaybackMime(mediaJson: String): String? =
    parseJson(mediaJson)?.let(PlexPlaybackPolicy::mime)

/** media JSON + "auto"|"original"|"compatible" + host path/canPlayType callbacks. */
@JsExport
fun plexPlaybackPlan(valuesJson: String, mode: String, pathFn: dynamic, canPlayTypeFn: dynamic): dynamic {
    val values = parseJson(valuesJson) ?: return null
    val parsed = when (mode) {
        "auto" -> PlexPlaybackPolicy.Mode.AUTO
        "original" -> PlexPlaybackPolicy.Mode.ORIGINAL
        "compatible" -> PlexPlaybackPolicy.Mode.COMPATIBLE
        else -> return null
    }
    val plan = PlexPlaybackPolicy.plan(values, parsed, DynamicPorts(pathFn, canPlayTypeFn)) ?: return null
    val result: dynamic = js("({})")
    result.direct = plan.direct; result.mediaIndex = plan.mediaIndex; result.mime = plan.mime
    result.path = plan.path; result.videoCodec = plan.videoCodec; result.media = unwire(plan.media)
    return result
}
