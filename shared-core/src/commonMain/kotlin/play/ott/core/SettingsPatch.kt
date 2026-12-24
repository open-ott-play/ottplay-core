package play.ott.core

/**
 * player_settings_patch v1 contract rules: group/field shapes, request
 * admission order, reason vocabulary, the journal transition matrix and the
 * response envelope. Storage writes, journal persistence, receipt lookup,
 * owner apply/rollback effects, timers and HTTP stay with the host; this
 * module only decides what is valid and what the wire shapes must be.
 *
 * Consumer mapping: TS `plugins/remote-settings-lifecycle.ts` `patch()` /
 * `saveValues()` admission order and reason strings, Rust
 * `app/ott_settings.rs` `patch()` parameter fences, and the control-server
 * `requests_settings_patch.go` request/result validators.
 */
object SettingsPatchLimits {
    const val MAX_FIELDS = 3
    const val RESULT_BYTES = 65536
    const val STRING_UTF8_BYTES = 4096
    const val RECEIPT_TTL_SECONDS = 120
    const val MAX_TOKEN_CHARS = 128
}

/** One contract field. `sensitive` selects the redacted snapshot shape. */
data class SettingsPatchField(
    val id: String,
    val sensitive: Boolean,
    /** UTF-8 byte ceiling for string fields; 0 for integer fields. */
    val maxUtf8Bytes: Int,
    /** Allowed integers for flag fields; empty for string fields. */
    val values: Set<Int>,
)

/** The two contract groups. Field order is the snapshot order. */
enum class SettingsPatchGroup(val wire: String, val fields: List<SettingsPatchField>) {
    COMMAND_SERVER("command_server", listOf(
        SettingsPatchField("commandServerAddress", sensitive = true, maxUtf8Bytes = 4096, values = emptySet()),
        SettingsPatchField("commandServerToken", sensitive = true, maxUtf8Bytes = 256, values = emptySet()),
        SettingsPatchField("commandServerEnabled", sensitive = false, maxUtf8Bytes = 0, values = setOf(0, 1)),
    )),
    LOCAL_HTTP("local_http", listOf(
        SettingsPatchField("localCmdUrl", sensitive = true, maxUtf8Bytes = 4096, values = emptySet()),
        SettingsPatchField("localHttpDeviceCode", sensitive = true, maxUtf8Bytes = 256, values = emptySet()),
        SettingsPatchField("localHttpEnabled", sensitive = false, maxUtf8Bytes = 0, values = setOf(0, 1)),
    )),
    ;

    val ids: List<String> get() = fields.map { it.id }
    val byId: Map<String, SettingsPatchField> get() = fields.associateBy { it.id }

    companion object {
        fun parse(wire: String): SettingsPatchGroup? = entries.firstOrNull { it.wire == wire }
    }
}

/** Top-level `reason` vocabulary from the contract `reasons` list. */
enum class SettingsPatchReason(val wire: String) {
    INVALID_REQUEST("invalid_request"),
    INVALID_VALUE("invalid_value"),
    RUNTIME_CHANGED("runtime_changed"),
    SOURCE_CHANGED("source_changed"),
    REVISION_CONFLICT("revision_conflict"),
    POLICY_RESTRICTED("policy_restricted"),
    UNSUPPORTED("unsupported"),
    STORAGE_FAILED("storage_failed"),
    EFFECT_FAILED("effect_failed"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun parse(wire: String): SettingsPatchReason? = byWire[wire]
    }
}

/** Journal record states. `idle` means no journal record exists. */
enum class SettingsPatchState(val wire: String) {
    IDLE("idle"),
    PENDING("pending"),
    APPLIED("applied"),
    ROLLED_BACK("rolled_back"),
    FAILED("failed"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun parse(wire: String): SettingsPatchState? = byWire[wire]
    }
}

/** `transition.reason` vocabulary from the contract `transition_matrix`. */
enum class SettingsPatchTransitionReason(val wire: String) {
    HANDSHAKE_TIMEOUT("handshake_timeout"),
    AUTHORIZATION_FAILED("authorization_failed"),
    NETWORK_ERROR("network_error"),
    STORAGE_FAILED("storage_failed"),
    SUPERSEDED("superseded"),
    ACK_TIMEOUT("ack_timeout"),
    EFFECT_FAILED("effect_failed"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun parse(wire: String): SettingsPatchTransitionReason? = byWire[wire]
    }
}

/**
 * The contract transition matrix: idle/pending/applied carry no reason;
 * rolled_back and failed require one of their listed reasons (superseded is
 * failed-only). This validates a produced `transition` object; it does not
 * schedule effects.
 */
object SettingsPatchTransitions {
    private val rolledBackReasons = setOf(
        SettingsPatchTransitionReason.HANDSHAKE_TIMEOUT,
        SettingsPatchTransitionReason.AUTHORIZATION_FAILED,
        SettingsPatchTransitionReason.NETWORK_ERROR,
        SettingsPatchTransitionReason.STORAGE_FAILED,
        SettingsPatchTransitionReason.ACK_TIMEOUT,
        SettingsPatchTransitionReason.EFFECT_FAILED,
    )
    private val failedReasons = rolledBackReasons + SettingsPatchTransitionReason.SUPERSEDED

    fun allowedReasons(state: SettingsPatchState): Set<SettingsPatchTransitionReason> = when (state) {
        SettingsPatchState.ROLLED_BACK -> rolledBackReasons
        SettingsPatchState.FAILED -> failedReasons
        else -> emptySet()
    }

    fun valid(state: SettingsPatchState, reason: SettingsPatchTransitionReason?): Boolean = when (state) {
        SettingsPatchState.IDLE, SettingsPatchState.PENDING, SettingsPatchState.APPLIED -> reason == null
        SettingsPatchState.ROLLED_BACK -> reason != null && reason in rolledBackReasons
        SettingsPatchState.FAILED -> reason != null && reason in failedReasons
    }

    /** Decode a wire `transition` object ({state, reason?}); null when malformed. */
    fun parse(value: ProviderValue): Pair<SettingsPatchState, SettingsPatchTransitionReason?>? {
        if (!WireChecks.settingKeys(value, setOf("state"), setOf("reason"))) return null
        val state = SettingsPatchState.parse(WireChecks.string(value["state"])) ?: return null
        val reasonValue = value["reason"]
        val reason = if (reasonValue === ProviderValue.missing) null
            else if (reasonValue.kind == ProviderValueKind.TEXT)
                SettingsPatchTransitionReason.parse(reasonValue.scalar) ?: return null
            else return null
        return (state to reason).takeIf { valid(state, it.second) }
    }

    fun wire(state: SettingsPatchState, reason: SettingsPatchTransitionReason? = null): ProviderValue {
        val fields = LinkedHashMap<String, ProviderValue>()
        fields["state"] = text(state.wire)
        if (reason != null) fields["reason"] = text(reason.wire)
        return ProviderValue.obj(fields)
    }
}

/**
 * Pure journal record. Only a pending record transitions, and only into the
 * matrix-terminal states; applied/rolled_back/failed are final until the host
 * writes a new pending record for the next operation.
 */
data class SettingsPatchRecord(
    val id: String,
    val state: SettingsPatchState,
    val reason: SettingsPatchTransitionReason? = null,
) {
    val pending: Boolean get() = state == SettingsPatchState.PENDING
    val terminal: Boolean get() = state != SettingsPatchState.PENDING
}

sealed interface SettingsPatchEvent {
    data object Applied : SettingsPatchEvent
    data class RolledBack(val reason: SettingsPatchTransitionReason) : SettingsPatchEvent
    data class Failed(val reason: SettingsPatchTransitionReason) : SettingsPatchEvent
}

object SettingsPatchJournal {
    /** A pending record needs a token-shaped operation id (host-minted). */
    fun begin(id: String): SettingsPatchRecord? =
        if (WireChecks.tokenValid(id)) SettingsPatchRecord(id, SettingsPatchState.PENDING) else null

    /** Next record, or null when the event is not admitted for this record. */
    fun reduce(record: SettingsPatchRecord, event: SettingsPatchEvent): SettingsPatchRecord? {
        if (!record.pending) return null
        return when (event) {
            SettingsPatchEvent.Applied ->
                record.copy(state = SettingsPatchState.APPLIED, reason = null)
            is SettingsPatchEvent.RolledBack ->
                if (SettingsPatchTransitions.valid(SettingsPatchState.ROLLED_BACK, event.reason))
                    record.copy(state = SettingsPatchState.ROLLED_BACK, reason = event.reason) else null
            is SettingsPatchEvent.Failed ->
                if (SettingsPatchTransitions.valid(SettingsPatchState.FAILED, event.reason))
                    record.copy(state = SettingsPatchState.FAILED, reason = event.reason) else null
        }
    }
}

/** Parsed patch request. `context`/`revision`/`values` stay raw ProviderValues;
 * their token/field checks run in [SettingsPatch.admit] to preserve the
 * consumer's reason ordering (context mismatch reports source_changed even
 * when sibling fields are malformed). */
sealed interface SettingsPatchRequest {
    val group: SettingsPatchGroup
    val runtime: String

    data class Get(override val group: SettingsPatchGroup, override val runtime: String) : SettingsPatchRequest

    data class Set(
        override val group: SettingsPatchGroup,
        override val runtime: String,
        val context: ProviderValue,
        val revision: ProviderValue,
        val values: ProviderValue,
    ) : SettingsPatchRequest {
        /** The context token when it is a well-formed string, else null. */
        fun contextToken(): String? =
            if (context.kind == ProviderValueKind.TEXT && WireChecks.tokenValid(context.scalar)) context.scalar else null

        fun revisionToken(): String? =
            if (revision.kind == ProviderValueKind.TEXT && WireChecks.tokenValid(revision.scalar)) revision.scalar else null
    }
}

sealed interface SettingsPatchParse {
    data class Ok(val request: SettingsPatchRequest) : SettingsPatchParse
    data class Failure(val reason: SettingsPatchReason) : SettingsPatchParse
}

/** Host-observed facts the pure rules cannot know. */
data class SettingsPatchFacts(
    val runtimeMatches: Boolean,
    val expired: Boolean = false,
    val locked: Boolean = false,
    val contextMatches: Boolean = false,
    val receiptValid: Boolean = false,
)

object SettingsPatch {
    private val getKeys = setOf("op", "runtime", "group")
    private val setKeys = setOf("context", "group", "op", "revision", "runtime", "values")

    /**
     * Structural admission (TS `patch()` phase one / Go parse fences): exact
     * parameter keys, known op and group, token-shaped runtime. Value, revision,
     * context, receipt and policy checks are deferred to [admit].
     */
    fun parse(params: ProviderValue): SettingsPatchParse {
        if (!params.isObject) return SettingsPatchParse.Failure(SettingsPatchReason.INVALID_REQUEST)
        val op = WireChecks.string(params["op"])
        if (op != "get" && op != "set") return SettingsPatchParse.Failure(SettingsPatchReason.INVALID_REQUEST)
        val group = SettingsPatchGroup.parse(WireChecks.string(params["group"]))
            ?: return SettingsPatchParse.Failure(SettingsPatchReason.INVALID_REQUEST)
        val runtime = params["runtime"]
        if (runtime.kind != ProviderValueKind.TEXT || !WireChecks.tokenValid(runtime.scalar))
            return SettingsPatchParse.Failure(SettingsPatchReason.INVALID_REQUEST)
        if (op == "get") {
            if (!WireChecks.settingKeys(params, getKeys))
                return SettingsPatchParse.Failure(SettingsPatchReason.INVALID_REQUEST)
            return SettingsPatchParse.Ok(SettingsPatchRequest.Get(group, runtime.scalar))
        }
        if (!WireChecks.settingKeys(params, setKeys))
            return SettingsPatchParse.Failure(SettingsPatchReason.INVALID_REQUEST)
        return SettingsPatchParse.Ok(SettingsPatchRequest.Set(
            group, runtime.scalar, params["context"], params["revision"], params["values"]))
    }

    /**
     * Ordered admission facts (TS `patch()` phases two through seven):
     * runtime_changed, source_changed (expiry), policy_restricted (set+locked),
     * source_changed (context), invalid_value (revision/values), then
     * revision_conflict (receipt). Returns null when admitted; storage write,
     * journal and owner-apply outcomes remain host-owned.
     */
    fun admit(request: SettingsPatchRequest, facts: SettingsPatchFacts): SettingsPatchReason? {
        if (!facts.runtimeMatches) return SettingsPatchReason.RUNTIME_CHANGED
        if (facts.expired) return SettingsPatchReason.SOURCE_CHANGED
        if (request is SettingsPatchRequest.Set) {
            if (facts.locked) return SettingsPatchReason.POLICY_RESTRICTED
            if (!facts.contextMatches) return SettingsPatchReason.SOURCE_CHANGED
            if (request.revisionToken() == null) return SettingsPatchReason.INVALID_VALUE
            if (!valuesValid(request.group, request.values)) return SettingsPatchReason.INVALID_VALUE
            if (!facts.receiptValid) return SettingsPatchReason.REVISION_CONFLICT
        }
        return null
    }

    /**
     * Partial-patch value rules: a nonempty object naming only the group's
     * field ids (at most [SettingsPatchLimits.MAX_FIELDS]), each value matching
     * its field type — profileText-bounded strings or the declared integers.
     */
    fun valuesValid(group: SettingsPatchGroup, values: ProviderValue): Boolean {
        if (!values.isObject) return false
        val entries = values.properties
        if (entries.isEmpty() || entries.size > SettingsPatchLimits.MAX_FIELDS) return false
        for ((id, value) in entries) {
            val field = group.byId[id] ?: return false
            if (!fieldValueValid(field, value)) return false
        }
        return true
    }

    fun fieldValueValid(field: SettingsPatchField, value: ProviderValue): Boolean {
        if (field.values.isEmpty()) return WireChecks.profileText(value, field.maxUtf8Bytes)
        if (value.kind != ProviderValueKind.NUMBER) return false
        val digits = value.scalar
        // JSON integer grammar: digits only, no sign, fraction or leading zeros.
        if (digits.isEmpty() || !digits.all { it in '0'..'9' } ||
            (digits.length > 1 && digits[0] == '0')) return false
        val number = digits.toLongOrNull() ?: return false
        return number in field.values.map { it.toLong() }
    }

    /** Contract setting context: exactly {token, provider, profile}. */
    fun context(token: String, provider: String?, profile: Int?): ProviderValue? {
        if (!WireChecks.tokenValid(token)) return null
        if (provider != null && !WireChecks.providerValid(provider)) return null
        if (profile != null && profile !in 1..15) return null
        val fields = LinkedHashMap<String, ProviderValue>()
        fields["token"] = text(token)
        fields["provider"] = provider?.let(::text) ?: ProviderValue.nil
        fields["profile"] = profile?.let { num(it) } ?: ProviderValue.nil
        return ProviderValue.obj(fields)
    }

    /** Error envelope shared by get/set refusals; `group` is always echoed. */
    fun errorResponse(op: String, runtime: String, group: String, reason: SettingsPatchReason): ProviderValue =
        ProviderValue.obj(linkedMapOf(
            "version" to num(1),
            "op" to text(op),
            "runtime" to text(runtime),
            "group" to text(group),
            "error" to text("The player settings patch could not be completed."),
            "reason" to text(reason.wire),
        ))

    /**
     * Successful get/set envelope. Validates the produced pieces against the
     * contract (context shape, token revision, snapshot rules via
     * [SettingsSnapshots.settingsValid], transition matrix, application
     * matrix, 64KiB ceiling) and returns null when any rule fails — the same
     * checks the control server applies to delivered results.
     */
    fun okResponse(
        op: String,
        runtime: String,
        groupWire: String,
        context: ProviderValue,
        revision: String,
        settings: ProviderValue,
        transition: ProviderValue,
        persisted: Boolean?,
        changed: Boolean?,
        application: ProviderValue?,
        expectedContextToken: String? = null,
        requestedValues: ProviderValue? = null,
    ): ProviderValue? {
        val group = SettingsPatchGroup.parse(groupWire) ?: return null
        if (op != "get" && op != "set") return null
        if (!WireChecks.tokenValid(runtime) || !WireChecks.tokenValid(revision)) return null
        if (!WireChecks.settingContext(context, expectedContextToken ?: "")) return null
        val parsedTransition = SettingsPatchTransitions.parse(transition) ?: return null
        if (!SettingsSnapshots.settingsValid(settings, group, op == "set", requestedValues)) return null
        val fields = LinkedHashMap<String, ProviderValue>()
        fields["version"] = num(1)
        fields["op"] = text(op)
        fields["runtime"] = text(runtime)
        fields["group"] = text(groupWire)
        fields["context"] = context
        fields["revision"] = text(revision)
        fields["settings"] = settings
        fields["transition"] = transition
        if (op == "set") {
            if (persisted != true || changed == null || application == null) return null
            fields["persisted"] = bool(true)
            fields["changed"] = bool(changed)
            if (changed == false && WireChecks.string(application["state"]) == "completed") {
                // Unchanged with live-owner evidence: application completed,
                // transition applied, no reason keys anywhere.
                if (!WireChecks.settingKeys(application, setOf("state")) ||
                    parsedTransition.first != SettingsPatchState.APPLIED) return null
            } else {
                if (!WireChecks.settingKeys(application, setOf("state", "reason")) ||
                    WireChecks.string(application["state"]) != "deferred" ||
                    WireChecks.string(application["reason"]) != "after_ack" ||
                    parsedTransition.first != SettingsPatchState.PENDING) return null
            }
            fields["application"] = application
        } else if (persisted != null || changed != null || application != null) {
            return null
        }
        val result = ProviderValue.obj(fields)
        return result.takeIf { WireJson.bytes(it) <= SettingsPatchLimits.RESULT_BYTES }
    }

    /** Whole-result byte ceiling shared by every patch response. */
    fun withinResultLimit(value: ProviderValue): Boolean = WireJson.bytes(value) <= SettingsPatchLimits.RESULT_BYTES
}
