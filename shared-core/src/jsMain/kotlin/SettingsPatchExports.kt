@file:OptIn(ExperimentalJsExport::class)

import play.ott.core.*

/**
 * player_settings_patch v1 facade: JSON in, JSON out. Request admission,
 * snapshot rules, the transition matrix, reason vocabulary and response
 * envelopes live in commonMain; this file only converts dynamic values.
 * Journal storage, revision receipts, owner apply/rollback, timers, parental
 * policy and HTTP remain host ports.
 */

private fun patchJson(text: String): ProviderValue? = try {
    wire(js("JSON.parse")(text))
} catch (error: dynamic) { null }

private fun patchEncode(value: ProviderValue): String? = try {
    js("JSON.stringify")(unwire(value)).unsafeCast<String>()
} catch (error: dynamic) { null }

private fun patchGroup(wire: String): SettingsPatchGroup? = SettingsPatchGroup.parse(wire)

/**
 * Structural parse of a `player_settings_patch` params object. Returns
 * {accept, op, group, runtime, contextJson, revisionJson, valuesJson} or null.
 * JSON payloads stay strings so the host re-admits with
 * [settingsPatchAdmit] once its runtime/context/receipt facts are known.
 */
@JsExport
fun settingsPatchParse(paramsJson: String): dynamic {
    val params = patchJson(paramsJson) ?: return null
    return when (val parsed = SettingsPatch.parse(params)) {
        is SettingsPatchParse.Failure -> null
        is SettingsPatchParse.Ok -> {
            val request = parsed.request
            val result: dynamic = js("({})")
            result.accept = true
            result.op = when (request) {
                is SettingsPatchRequest.Get -> "get"
                is SettingsPatchRequest.Set -> "set"
            }
            result.group = request.group.wire
            result.runtime = request.runtime
            result.contextJson = when (request) {
                is SettingsPatchRequest.Set -> patchEncode(request.context)
                else -> null
            }
            result.revisionJson = when (request) {
                is SettingsPatchRequest.Set -> patchEncode(request.revision)
                else -> null
            }
            result.valuesJson = when (request) {
                is SettingsPatchRequest.Set -> patchEncode(request.values)
                else -> null
            }
            result
        }
    }
}

/**
 * Ordered admission against host facts. `paramsJson` is the raw request
 * params; the reason wire string is returned, or null when admitted.
 * Facts: hostRuntime (current runtime token), expired (request deadline
 * passed), locked (kiosk/parental policy), contextMatches (request context
 * token equals the live context token), receiptValid (revision receipt found,
 * unexpired, bound to this group/context/captures).
 */
@JsExport
fun settingsPatchAdmit(paramsJson: String, hostRuntime: String, expired: Boolean,
                       locked: Boolean, contextMatches: Boolean, receiptValid: Boolean): String? {
    val params = patchJson(paramsJson) ?: return SettingsPatchReason.INVALID_REQUEST.wire
    val parsed = SettingsPatch.parse(params)
    if (parsed is SettingsPatchParse.Failure) return parsed.reason.wire
    val request = (parsed as SettingsPatchParse.Ok).request
    val reason = SettingsPatch.admit(request, SettingsPatchFacts(
        runtimeMatches = request.runtime == hostRuntime,
        expired = expired,
        locked = locked,
        contextMatches = contextMatches,
        receiptValid = receiptValid,
    ))
    return reason?.wire
}

/** Partial-patch value rules for one group; valuesJson is the `values` object. */
@JsExport
fun settingsPatchValuesValid(group: String, valuesJson: String): Boolean {
    val parsed = patchGroup(group) ?: return false
    val values = patchJson(valuesJson) ?: return false
    return SettingsPatch.valuesValid(parsed, values)
}

/** Contract setting-context check; empty expectedToken accepts any valid token. */
@JsExport
fun settingsPatchContextValid(contextJson: String, expectedToken: String): Boolean {
    val context = patchJson(contextJson) ?: return false
    return WireChecks.settingContext(context, expectedToken)
}

/**
 * Build the `settings` snapshot array for a group. capturesJson is an array of
 * {id, raw, valid, value, stored}; raw is a string or null. Returns the JSON
 * array, or null unless the captures cover the group tuple exactly.
 */
@JsExport
fun settingsPatchSnapshots(group: String, capturesJson: String): String? {
    val parsed = patchGroup(group) ?: return null
    val capturesValue = patchJson(capturesJson) ?: return null
    if (!capturesValue.isArray) return null
    val captures = capturesValue.elements.map { element ->
        if (!element.isObject) return null
        val raw = element["raw"]
        if (raw.kind != ProviderValueKind.NULL && raw.kind != ProviderValueKind.TEXT) return null
        fun wireOrNil(key: String): ProviderValue =
            element[key].let { if (it === ProviderValue.missing) ProviderValue.nil else it }
        SettingsSnapshots.Capture(
            id = WireChecks.string(element["id"]),
            raw = if (raw.kind == ProviderValueKind.TEXT) raw.scalar else null,
            valid = element["valid"].kind == ProviderValueKind.BOOLEAN && element["valid"].scalar == "true",
            value = wireOrNil("value"),
            stored = wireOrNil("stored"),
        )
    }
    val array = SettingsSnapshots.array(parsed, captures) ?: return null
    return patchEncode(array)
}

/**
 * Receipt-side validation of a produced `settings` array against the group,
 * op ("get"/"set") and optional requested `values` object JSON.
 */
@JsExport
fun settingsPatchSnapshotsOk(settingsJson: String, group: String, op: String, valuesJson: String?): Boolean {
    val parsed = patchGroup(group) ?: return false
    val settings = patchJson(settingsJson) ?: return false
    val requested = valuesJson?.let { patchJson(it) }
    return SettingsSnapshots.settingsValid(settings, parsed, op == "set", requested)
}

/** transition {state, reason?} matrix check; reasonJson null/"" means absent. */
@JsExport
fun settingsPatchTransitionValid(state: String, reason: String?): Boolean {
    val parsedState = SettingsPatchState.parse(state) ?: return false
    val parsedReason = if (reason == null || reason.isEmpty()) null
        else SettingsPatchTransitionReason.parse(reason) ?: return false
    return SettingsPatchTransitions.valid(parsedState, parsedReason)
}

/** JSON array of transition reasons admitted for a state (empty for idle/pending/applied). */
@JsExport
fun settingsPatchAllowedReasons(state: String): String {
    val parsed = SettingsPatchState.parse(state) ?: return "[]"
    val wires = SettingsPatchTransitions.allowedReasons(parsed).map { it.wire }.toTypedArray()
    return js("JSON.stringify")(wires).unsafeCast<String>()
}

/** Canonical error envelope; returns null when the reason is not in the vocabulary. */
@JsExport
fun settingsPatchError(op: String, runtime: String, group: String, reason: String): String? {
    val parsed = SettingsPatchReason.parse(reason) ?: return null
    return patchEncode(SettingsPatch.errorResponse(op, runtime, group, parsed))
}

/**
 * Canonical ok envelope. Assembles and contract-checks a get/set response;
 * returns the JSON string or null when any rule fails. For "set", persisted
 * must be true, changed a boolean, and applicationJson a {state, reason?}
 * object obeying the application matrix; for "get" those must be null.
 * expectedContextToken optionally binds the context token.
 */
@JsExport
fun settingsPatchResult(op: String, runtime: String, group: String, contextJson: String,
                        revision: String, transitionJson: String, settingsJson: String,
                        persisted: Boolean?, changed: Boolean?, applicationJson: String?,
                        expectedContextToken: String?, valuesJson: String?): String? {
    val context = patchJson(contextJson) ?: return null
    val transition = patchJson(transitionJson) ?: return null
    val settings = patchJson(settingsJson) ?: return null
    val application = applicationJson?.let { patchJson(it) }
    val requested = valuesJson?.let { patchJson(it) }
    val result = SettingsPatch.okResponse(
        op, runtime, group, context, revision, settings, transition,
        persisted, changed, application, expectedContextToken, requested)
    return result?.let(::patchEncode)
}
