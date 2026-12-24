package play.ott.core

/**
 * plex_folders request admission and receipt validation, mirroring the
 * control-server's parsePlexFoldersRequest / validPlexFoldersResult. Folder
 * roots are the only paths this profile accepts; titles are display text with
 * a UTF-8 byte ceiling plus a UTF-16 unit ceiling.
 */

enum class PlexFolderOp(val wire: String) {
    LIST("list"), ADD("add"), REMOVE("remove"), CLEAR("clear");
    companion object { fun parse(value: String) = entries.firstOrNull { it.wire == value } }
}

data class PlexFoldersRequest(
    val op: PlexFolderOp,
    val runtime: String,
    val context: String = "",
    val cursor: String = "",
    val limit: Int = 10,
    val path: String? = null,
    val title: String? = null,
    val revision: String = "",
)

object PlexFolders {
    private val REASONS = setOf("invalid_request", "invalid_value", "runtime_changed", "source_changed",
        "revision_conflict", "policy_restricted", "unsupported", "storage_failed", "capacity_exceeded")
    private val LIST_REQUIRED = setOf("op", "runtime")
    private val LIST_OPTIONAL = setOf("limit", "cursor")

    /** `title_utf8_bytes` 4096 and `title_utf16_units` 1024; whitespace-only is valid. */
    fun titleValid(value: ProviderValue): Boolean =
        WireChecks.profileText(value, 4096) && value.scalar.length <= 1024

    /** parsePlexFoldersRequest over a decoded params object. */
    fun parse(params: ProviderValue): PlexFoldersRequest? {
        if (!params.isObject) return null
        val runtime = WireChecks.string(params["runtime"])
        if (!WireChecks.tokenValid(runtime)) return null
        val op = PlexFolderOp.parse(WireChecks.string(params["op"])) ?: return null
        if (op == PlexFolderOp.LIST) {
            if (!WireChecks.settingKeys(params, LIST_REQUIRED, LIST_OPTIONAL)) return null
            var limit = 10
            val rawLimit = params["limit"]
            if (rawLimit.kind != ProviderValueKind.MISSING) {
                if (!WireChecks.profileInteger(rawLimit, 1, 10)) return null
                limit = rawLimit.scalar.toInt()
            }
            var cursor = ""
            val rawCursor = params["cursor"]
            if (rawCursor.kind != ProviderValueKind.MISSING) {
                cursor = WireChecks.string(rawCursor)
                if (rawCursor.kind != ProviderValueKind.TEXT || !WireChecks.tokenValid(cursor)) return null
            }
            return PlexFoldersRequest(op, runtime, cursor = cursor, limit = limit)
        }
        val required = mutableSetOf("op", "runtime", "context", "revision")
        when (op) {
            PlexFolderOp.ADD -> { required += "path"; required += "title" }
            PlexFolderOp.REMOVE -> required += "path"
            PlexFolderOp.CLEAR -> {}
            PlexFolderOp.LIST -> return null
        }
        if (!WireChecks.settingKeys(params, required)) return null
        val context = WireChecks.string(params["context"])
        val revision = WireChecks.string(params["revision"])
        if (params["context"].kind != ProviderValueKind.TEXT || !WireChecks.tokenValid(context) ||
            params["revision"].kind != ProviderValueKind.TEXT || !WireChecks.tokenValid(revision)) return null
        var path: String? = null
        if (op != PlexFolderOp.CLEAR) {
            val raw = params["path"]
            path = WireChecks.string(raw)
            if (raw.kind != ProviderValueKind.TEXT || !PlexIdentity.folderPathValid(path)) return null
        }
        var title: String? = null
        if (op == PlexFolderOp.ADD) {
            if (!titleValid(params["title"])) return null
            title = params["title"].scalar
        }
        return PlexFoldersRequest(op, runtime, context, "", 10, path, title, revision)
    }

    private val RESULT_BASE = setOf("version", "op", "runtime", "context", "revision", "total")

    /** validPlexFoldersResult over a decoded response and its admitted request. */
    fun resultOk(value: ProviderValue, okStatus: Boolean, request: PlexFoldersRequest): Boolean {
        if (!value.isObject || WireJson.bytes(value) > 65536) return false
        if (!WireChecks.profileInteger(value["version"], 1, 1)) return false
        if (WireChecks.string(value["runtime"]) != request.runtime ||
            WireChecks.string(value["op"]) != request.op.wire) return false
        if (!okStatus) {
            if (!WireChecks.settingKeys(value, setOf("version", "op", "runtime", "error", "reason"))) return false
            val reason = WireChecks.string(value["reason"])
            return value["error"].kind == ProviderValueKind.TEXT &&
                WireChecks.profileText(value["error"], 256) && reason in REASONS &&
                (reason != "capacity_exceeded" || request.op == PlexFolderOp.ADD)
        }
        if (!WireChecks.settingContext(value["context"], request.context)) return false
        if (value["revision"].kind != ProviderValueKind.TEXT || !WireChecks.tokenValid(WireChecks.string(value["revision"])))
            return false
        if (!WireChecks.profileInteger(value["total"], 0, PlexLimits.MAX_LIBRARIES)) return false
        val context = value["context"]
        if (context["provider"].kind != ProviderValueKind.TEXT || context["provider"].scalar != "plex") return false
        if (request.op == PlexFolderOp.LIST) return listOk(value, request)
        if (!WireChecks.settingKeys(value, RESULT_BASE + setOf("changed", "persisted", "application"))) return false
        val changed = value["changed"]
        if (changed.kind != ProviderValueKind.BOOLEAN) return false
        if (value["persisted"].kind != ProviderValueKind.BOOLEAN || value["persisted"].scalar != "true") return false
        val total = value["total"]
        if (request.op == PlexFolderOp.ADD && !WireChecks.profileInteger(total, 1, PlexLimits.MAX_LIBRARIES)) return false
        if (request.op == PlexFolderOp.CLEAR && !WireChecks.profileInteger(total, 0, 0)) return false
        val application = value["application"]
        if (!application.isObject || !WireChecks.settingKeys(application, setOf("state", "reason"))) return false
        val state = WireChecks.string(application["state"])
        val reason = WireChecks.string(application["reason"])
        return (state == "deferred" && reason == "next_catalogue") || (state == "failed" && reason == "effect_failed")
    }

    private fun listOk(value: ProviderValue, request: PlexFoldersRequest): Boolean {
        if (!WireChecks.settingKeys(value, RESULT_BASE + setOf("items", "max_items", "next_cursor"))) return false
        if (!WireChecks.profileInteger(value["max_items"], PlexLimits.MAX_LIBRARIES, PlexLimits.MAX_LIBRARIES)) return false
        val cursor = value["next_cursor"]
        if (cursor.kind != ProviderValueKind.NULL &&
            (cursor.kind != ProviderValueKind.TEXT || !WireChecks.tokenValid(cursor.scalar))) return false
        val items = value["items"]
        if (!items.isArray) return false
        val total = value["total"]
        val totalCount = if (total.kind == ProviderValueKind.NUMBER) total.scalar.toIntOrNull() ?: -1 else -1
        if (items.elements.size > request.limit || items.elements.size > totalCount ||
            (items.elements.isEmpty() && totalCount > 0)) return false
        if (cursor.kind != ProviderValueKind.NULL &&
            (items.elements.isEmpty() || items.elements.size == totalCount || cursor.scalar == request.cursor)) return false
        if (request.cursor.isEmpty() && cursor.kind == ProviderValueKind.NULL && items.elements.size != totalCount)
            return false
        val seen = mutableSetOf<String>()
        for (item in items.elements) {
            if (!WireChecks.settingKeys(item, setOf("path", "title"))) return false
            val path = item["path"]
            if (path.kind != ProviderValueKind.TEXT || !PlexIdentity.folderPathValid(path.scalar)) return false
            if (!titleValid(item["title"])) return false
            if (!seen.add(path.scalar)) return false
        }
        return true
    }
}
