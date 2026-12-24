package play.ott.core

import kotlin.test.*

class SettingsPatchTest {
    private fun t(value: String) = ProviderValue.text(value)
    private fun n(value: Int) = ProviderValue(ProviderValueKind.NUMBER, value.toString())
    private fun b(value: Boolean) = ProviderValue(ProviderValueKind.BOOLEAN, value.toString())
    private fun obj(vararg fields: Pair<String, ProviderValue>) = ProviderValue.obj(linkedMapOf(*fields))

    private val runtime = "page-123"
    private val contextToken = "context:abc"
    private val revision = "revision:xyz"

    private fun getParams(group: String = "command_server", rt: String = runtime) =
        obj("op" to t("get"), "runtime" to t(rt), "group" to t(group))

    private fun setParams(group: String = "command_server", rt: String = runtime,
                          values: ProviderValue? = null, extra: Map<String, ProviderValue> = emptyMap()) =
        obj("op" to t("set"), "runtime" to t(rt), "group" to t(group),
            "context" to t(contextToken), "revision" to t(revision),
            "values" to (values ?: obj("commandServerEnabled" to n(1))), *extra.toList().toTypedArray())

    private fun parseOk(params: ProviderValue): SettingsPatchRequest {
        val parsed = SettingsPatch.parse(params)
        assertIs<SettingsPatchParse.Ok>(parsed)
        return parsed.request
    }

    private fun parseReason(params: ProviderValue): SettingsPatchReason {
        val parsed = SettingsPatch.parse(params)
        assertIs<SettingsPatchParse.Failure>(parsed)
        return parsed.reason
    }

    private fun setRequest(values: ProviderValue? = null, group: SettingsPatchGroup = SettingsPatchGroup.COMMAND_SERVER): SettingsPatchRequest.Set {
        val request = parseOk(setParams(group.wire, values = values ?: obj("commandServerEnabled" to n(1))))
        assertIs<SettingsPatchRequest.Set>(request)
        return request
    }

    private fun facts(
        runtimeMatches: Boolean = true, expired: Boolean = false, locked: Boolean = false,
        contextMatches: Boolean = true, receiptValid: Boolean = true,
    ) = SettingsPatchFacts(runtimeMatches, expired, locked, contextMatches, receiptValid)

    // ---------- request shape ----------

    @Test fun parseGetBothGroups() {
        for (group in SettingsPatchGroup.entries) {
            val request = parseOk(getParams(group.wire))
            assertIs<SettingsPatchRequest.Get>(request)
            assertEquals(group, request.group)
            assertEquals(runtime, request.runtime)
        }
    }

    @Test fun parseSetExactKeys() {
        val request = setRequest()
        assertEquals(SettingsPatchGroup.COMMAND_SERVER, request.group)
        assertEquals(contextToken, request.contextToken())
        assertEquals(revision, request.revisionToken())
        // Missing or extra parameter keys are invalid_request.
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(obj("op" to t("get"), "runtime" to t(runtime), "group" to t("command_server"), "x" to n(1))))
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(obj("op" to t("set"), "runtime" to t(runtime), "group" to t("command_server"),
                "context" to t(contextToken), "revision" to t(revision))))
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(getParams().let { ProviderValue.obj(it.properties - "group") }))
    }

    @Test fun parseRejectsBadEnvelope() {
        assertEquals(SettingsPatchReason.INVALID_REQUEST, parseReason(ProviderValue.nil))
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(obj("op" to t("delete"), "runtime" to t(runtime), "group" to t("command_server"))))
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(obj("op" to n(1), "runtime" to t(runtime), "group" to t("command_server"))))
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(getParams(group = "language")))
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(getParams(group = "swop")))
        assertEquals(SettingsPatchReason.INVALID_REQUEST, parseReason(getParams(rt = "")))
        assertEquals(SettingsPatchReason.INVALID_REQUEST, parseReason(getParams(rt = "has space")))
        assertEquals(SettingsPatchReason.INVALID_REQUEST, parseReason(getParams(rt = "x".repeat(129))))
        assertEquals(SettingsPatchReason.INVALID_REQUEST,
            parseReason(getParams().let { ProviderValue.obj(it.properties + ("runtime" to n(7))) }))
    }

    // ---------- values ----------

    @Test fun valuesValidPerGroup() {
        val cs = SettingsPatchGroup.COMMAND_SERVER
        val lh = SettingsPatchGroup.LOCAL_HTTP
        assertTrue(SettingsPatch.valuesValid(cs, obj("commandServerEnabled" to n(0))))
        assertTrue(SettingsPatch.valuesValid(cs, obj("commandServerEnabled" to n(1))))
        assertTrue(SettingsPatch.valuesValid(lh, obj("localHttpEnabled" to n(0))))
        assertTrue(SettingsPatch.valuesValid(cs, obj(
            "commandServerAddress" to t("https://control.example/api"),
            "commandServerToken" to t("tok_123"),
            "commandServerEnabled" to n(1))))
        // Partial patch may name any nonempty subset of the group ids.
        assertTrue(SettingsPatch.valuesValid(lh, obj("localCmdUrl" to t(""))))
        // Unknown group field, wrong group field, empty and oversized patches.
        assertFalse(SettingsPatch.valuesValid(cs, obj("localHttpEnabled" to n(1))))
        assertFalse(SettingsPatch.valuesValid(cs, obj("bogus" to n(1))))
        assertFalse(SettingsPatch.valuesValid(cs, ProviderValue.obj(emptyMap())))
        assertFalse(SettingsPatch.valuesValid(cs, obj(
            "commandServerAddress" to t("a"), "commandServerToken" to t("b"),
            "commandServerEnabled" to n(1), "extra" to n(1))))
        assertFalse(SettingsPatch.valuesValid(cs, ProviderValue.nil))
        assertFalse(SettingsPatch.valuesValid(cs, ProviderValue.array(listOf(n(1)))))
    }

    @Test fun valuesValidBoundsAndTypes() {
        val cs = SettingsPatchGroup.COMMAND_SERVER
        // Integer flags accept only the declared 0/1 integers.
        for (bad in listOf(n(2), n(-1), t("1"), b(true), ProviderValue.nil,
            ProviderValue(ProviderValueKind.NUMBER, "1.0"), ProviderValue(ProviderValueKind.NUMBER, "01")))
            assertFalse(SettingsPatch.valuesValid(cs, obj("commandServerEnabled" to bad)), "$bad")
        // Strings: utf8 ceiling per field, no control characters.
        assertTrue(SettingsPatch.valuesValid(cs, obj("commandServerToken" to t("x".repeat(256)))))
        assertFalse(SettingsPatch.valuesValid(cs, obj("commandServerToken" to t("x".repeat(257)))))
        assertTrue(SettingsPatch.valuesValid(cs, obj("commandServerAddress" to t("x".repeat(4096)))))
        assertFalse(SettingsPatch.valuesValid(cs, obj("commandServerAddress" to t("x".repeat(4097)))))
        assertFalse(SettingsPatch.valuesValid(cs, obj("commandServerToken" to t("bad\nvalue"))))
        assertFalse(SettingsPatch.valuesValid(cs, obj("commandServerToken" to t("badvalue"))))
        // Multi-byte characters count as UTF-8 bytes, not UTF-16 units.
        assertTrue(SettingsPatch.valuesValid(cs, obj("commandServerToken" to t("é".repeat(128)))))
        assertFalse(SettingsPatch.valuesValid(cs, obj("commandServerToken" to t("é".repeat(129)))))
        // local_http device code bound is 256 bytes like the command token.
        val lh = SettingsPatchGroup.LOCAL_HTTP
        assertFalse(SettingsPatch.valuesValid(lh, obj("localHttpDeviceCode" to t("x".repeat(257)))))
    }

    // ---------- admit ordering ----------

    @Test fun admitGetChecksRuntimeAndExpiryOnly() {
        val get = parseOk(getParams()) as SettingsPatchRequest.Get
        assertNull(SettingsPatch.admit(get, facts()))
        assertEquals(SettingsPatchReason.RUNTIME_CHANGED,
            SettingsPatch.admit(get, facts(runtimeMatches = false)))
        assertEquals(SettingsPatchReason.SOURCE_CHANGED,
            SettingsPatch.admit(get, facts(expired = true)))
        // Policy/context/receipt facts do not apply to get.
        assertNull(SettingsPatch.admit(get, facts(locked = true, contextMatches = false, receiptValid = false)))
        // runtime_changed is reported before the expiry check.
        assertEquals(SettingsPatchReason.RUNTIME_CHANGED,
            SettingsPatch.admit(get, facts(runtimeMatches = false, expired = true)))
    }

    @Test fun admitSetReasonOrder() {
        val set = setRequest()
        assertNull(SettingsPatch.admit(set, facts()))
        // runtime_changed beats every later check.
        assertEquals(SettingsPatchReason.RUNTIME_CHANGED,
            SettingsPatch.admit(set, facts(runtimeMatches = false, expired = true, locked = true,
                contextMatches = false, receiptValid = false)))
        // Expiry beats policy.
        assertEquals(SettingsPatchReason.SOURCE_CHANGED,
            SettingsPatch.admit(set, facts(expired = true, locked = true)))
        // Locked beats context.
        assertEquals(SettingsPatchReason.POLICY_RESTRICTED,
            SettingsPatch.admit(set, facts(locked = true, contextMatches = false)))
        // Context mismatch beats malformed revision/values and receipt.
        assertEquals(SettingsPatchReason.SOURCE_CHANGED,
            SettingsPatch.admit(setRequest(values = ProviderValue.nil), facts(contextMatches = false, receiptValid = false)))
        // Malformed revision reports invalid_value before the receipt lookup.
        val badRevision = parseOk(setParams().let {
            ProviderValue.obj(it.properties + ("revision" to t("not a token!")))
        }) as SettingsPatchRequest.Set
        assertEquals(SettingsPatchReason.INVALID_VALUE, SettingsPatch.admit(badRevision, facts()))
        // Malformed values report invalid_value.
        assertEquals(SettingsPatchReason.INVALID_VALUE,
            SettingsPatch.admit(setRequest(values = ProviderValue.nil), facts()))
        assertEquals(SettingsPatchReason.INVALID_VALUE,
            SettingsPatch.admit(setRequest(values = obj("bogus" to n(1))), facts()))
        // A well-formed request with no live receipt conflicts.
        assertEquals(SettingsPatchReason.REVISION_CONFLICT,
            SettingsPatch.admit(set, facts(receiptValid = false)))
        // Missing/non-string context can never match the live token.
        val noContext = parseOk(obj("op" to t("set"), "runtime" to t(runtime), "group" to t("command_server"),
            "context" to n(1), "revision" to t(revision), "values" to obj("commandServerEnabled" to n(1)))) as SettingsPatchRequest.Set
        assertNull(noContext.contextToken())
        assertEquals(SettingsPatchReason.SOURCE_CHANGED,
            SettingsPatch.admit(noContext, facts(contextMatches = false)))
    }

    // ---------- reason vocabulary ----------

    @Test fun reasonVocabulary() {
        val expected = listOf("invalid_request", "invalid_value", "runtime_changed",
            "source_changed", "revision_conflict", "policy_restricted", "unsupported",
            "storage_failed", "effect_failed")
        assertEquals(expected, SettingsPatchReason.entries.map { it.wire })
        expected.forEach { assertNotNull(SettingsPatchReason.parse(it)) }
        assertNull(SettingsPatchReason.parse("bogus"))
        assertNull(SettingsPatchReason.parse("superseded"))
        assertNull(SettingsPatchReason.parse("ack_timeout"))
    }

    // ---------- transition matrix ----------

    @Test fun transitionMatrixEveryEdge() {
        val silent = listOf(SettingsPatchState.IDLE, SettingsPatchState.PENDING, SettingsPatchState.APPLIED)
        for (state in silent) {
            assertTrue(SettingsPatchTransitions.valid(state, null), "$state without reason")
            for (reason in SettingsPatchTransitionReason.entries)
                assertFalse(SettingsPatchTransitions.valid(state, reason), "$state with $reason")
        }
        val rolledBack = setOf("handshake_timeout", "authorization_failed", "network_error",
            "storage_failed", "ack_timeout", "effect_failed")
        val failed = rolledBack + "superseded"
        for (wire in rolledBack) {
            val reason = SettingsPatchTransitionReason.parse(wire)!!
            assertTrue(SettingsPatchTransitions.valid(SettingsPatchState.ROLLED_BACK, reason), wire)
            assertTrue(SettingsPatchTransitions.valid(SettingsPatchState.FAILED, reason), wire)
        }
        assertTrue(SettingsPatchTransitions.valid(SettingsPatchState.FAILED,
            SettingsPatchTransitionReason.SUPERSEDED))
        assertFalse(SettingsPatchTransitions.valid(SettingsPatchState.ROLLED_BACK,
            SettingsPatchTransitionReason.SUPERSEDED))
        for (state in listOf(SettingsPatchState.ROLLED_BACK, SettingsPatchState.FAILED)) {
            assertFalse(SettingsPatchTransitions.valid(state, null), "$state requires a reason")
            assertFalse(SettingsPatchTransitions.valid(state, SettingsPatchTransitionReason.parse("bogus") ))
        }
        assertEquals(failed, SettingsPatchTransitions.allowedReasons(SettingsPatchState.FAILED).map { it.wire }.toSet())
        assertEquals(rolledBack, SettingsPatchTransitions.allowedReasons(SettingsPatchState.ROLLED_BACK).map { it.wire }.toSet())
        silent.forEach { assertTrue(SettingsPatchTransitions.allowedReasons(it).isEmpty()) }
    }

    @Test fun transitionParse() {
        assertEquals(SettingsPatchState.IDLE to null,
            SettingsPatchTransitions.parse(obj("state" to t("idle"))))
        assertEquals(SettingsPatchState.PENDING to null,
            SettingsPatchTransitions.parse(obj("state" to t("pending"))))
        assertEquals(SettingsPatchState.APPLIED to null,
            SettingsPatchTransitions.parse(obj("state" to t("applied"))))
        assertEquals(SettingsPatchState.ROLLED_BACK to SettingsPatchTransitionReason.ACK_TIMEOUT,
            SettingsPatchTransitions.parse(obj("state" to t("rolled_back"), "reason" to t("ack_timeout"))))
        assertEquals(SettingsPatchState.FAILED to SettingsPatchTransitionReason.SUPERSEDED,
            SettingsPatchTransitions.parse(obj("state" to t("failed"), "reason" to t("superseded"))))
        // Matrix violations and malformed shapes are rejected.
        assertNull(SettingsPatchTransitions.parse(obj("state" to t("rolled_back"))))
        assertNull(SettingsPatchTransitions.parse(obj("state" to t("rolled_back"), "reason" to t("superseded"))))
        assertNull(SettingsPatchTransitions.parse(obj("state" to t("applied"), "reason" to t("ack_timeout"))))
        assertNull(SettingsPatchTransitions.parse(obj("state" to t("idle"), "reason" to ProviderValue.nil)))
        assertNull(SettingsPatchTransitions.parse(obj("state" to t("bogus"))))
        assertNull(SettingsPatchTransitions.parse(obj("state" to t("idle"), "extra" to n(1))))
        assertNull(SettingsPatchTransitions.parse(ProviderValue.nil))
        // Round-trip wire form.
        val wire = SettingsPatchTransitions.wire(SettingsPatchState.FAILED, SettingsPatchTransitionReason.EFFECT_FAILED)
        assertEquals(SettingsPatchState.FAILED to SettingsPatchTransitionReason.EFFECT_FAILED,
            SettingsPatchTransitions.parse(wire))
    }

    // ---------- journal machine ----------

    @Test fun journalPendingLifecycle() {
        val record = SettingsPatchJournal.begin("change:1")!!
        assertEquals(SettingsPatchState.PENDING, record.state)
        assertTrue(record.pending)
        // pending -> applied
        val applied = SettingsPatchJournal.reduce(record, SettingsPatchEvent.Applied)!!
        assertEquals(SettingsPatchState.APPLIED, applied.state)
        // terminal records reject every event.
        assertNull(SettingsPatchJournal.reduce(applied, SettingsPatchEvent.Applied))
        assertNull(SettingsPatchJournal.reduce(applied, SettingsPatchEvent.Failed(SettingsPatchTransitionReason.SUPERSEDED)))
        // pending -> rolled_back with each allowed reason
        for (reason in SettingsPatchTransitions.allowedReasons(SettingsPatchState.ROLLED_BACK)) {
            val rolled = SettingsPatchJournal.reduce(record, SettingsPatchEvent.RolledBack(reason))!!
            assertEquals(SettingsPatchState.ROLLED_BACK, rolled.state)
            assertEquals(reason, rolled.reason)
        }
        // pending -> failed including superseded
        for (reason in SettingsPatchTransitions.allowedReasons(SettingsPatchState.FAILED)) {
            val failed = SettingsPatchJournal.reduce(record, SettingsPatchEvent.Failed(reason))!!
            assertEquals(SettingsPatchState.FAILED, failed.state)
            assertTrue(failed.terminal)
        }
        // rolled_back never admits superseded; failed does.
        assertNull(SettingsPatchJournal.reduce(record, SettingsPatchEvent.RolledBack(SettingsPatchTransitionReason.SUPERSEDED)))
        // Non-token operation ids cannot open a journal record.
        assertNull(SettingsPatchJournal.begin("not a token!"))
        assertNull(SettingsPatchJournal.begin(""))
    }

    // ---------- context ----------

    @Test fun contextShape() {
        val ctx = SettingsPatch.context(contextToken, "m3u", 7)!!
        assertTrue(WireChecks.settingContext(ctx, contextToken))
        assertTrue(WireChecks.settingContext(ctx, ""))
        assertFalse(WireChecks.settingContext(ctx, "context:other"))
        assertNull(SettingsPatch.context("bad token!", "m3u", 7))
        assertNull(SettingsPatch.context(contextToken, "Bad Provider", 7))
        assertNotNull(SettingsPatch.context(contextToken, "1ott", 7))
        assertNull(SettingsPatch.context(contextToken, "m3u", 0))
        assertNull(SettingsPatch.context(contextToken, "m3u", 16))
        val empty = SettingsPatch.context(contextToken, null, null)!!
        assertTrue(WireChecks.settingContext(empty, contextToken))
    }

    // ---------- responses ----------

    private fun captures(group: SettingsPatchGroup = SettingsPatchGroup.COMMAND_SERVER,
                         enabled: Int = 1): List<SettingsSnapshots.Capture> = listOf(
        SettingsSnapshots.Capture("commandServerAddress", "https://x", true, t("https://x"), t("https://x")),
        SettingsSnapshots.Capture("commandServerToken", "tok", true, t("tok"), t("tok")),
        SettingsSnapshots.Capture("commandServerEnabled", "1", true, n(enabled), n(enabled)),
    ).let { list -> if (group == SettingsPatchGroup.COMMAND_SERVER) list else listOf(
        SettingsSnapshots.Capture("localCmdUrl", null, false, t(""), ProviderValue.nil),
        SettingsSnapshots.Capture("localHttpDeviceCode", null, false, t(""), ProviderValue.nil),
        SettingsSnapshots.Capture("localHttpEnabled", "0", true, n(0), n(0)),
    ) }

    private fun settings(group: SettingsPatchGroup = SettingsPatchGroup.COMMAND_SERVER,
                         enabled: Int = 1): ProviderValue =
        SettingsSnapshots.array(group, captures(group, enabled))!!

    @Test fun okResponseGet() {
        val context = SettingsPatch.context(contextToken, "m3u", 1)!!
        val transition = SettingsPatchTransitions.wire(SettingsPatchState.IDLE)
        val result = SettingsPatch.okResponse("get", runtime, "command_server", context, revision,
            settings(), transition, null, null, null, expectedContextToken = contextToken)
        assertNotNull(result)
        assertEquals(ProviderValueKind.NUMBER, result["version"].kind)
        assertEquals("1", result["version"].scalar)
        assertEquals("get", result["op"].scalar)
        assertTrue(SettingsPatch.withinResultLimit(result))
        // Set-only fields are forbidden on get.
        assertNull(SettingsPatch.okResponse("get", runtime, "command_server", context, revision,
            settings(), transition, true, false, null))
        // Context token binding.
        assertNull(SettingsPatch.okResponse("get", runtime, "command_server", context, revision,
            settings(), transition, null, null, null, expectedContextToken = "context:other"))
        // Unknown group/op/runtime/revision rejected.
        assertNull(SettingsPatch.okResponse("get", runtime, "language", context, revision,
            settings(), transition, null, null, null))
        assertNull(SettingsPatch.okResponse("wat", runtime, "command_server", context, revision,
            settings(), transition, null, null, null))
        assertNull(SettingsPatch.okResponse("get", "bad token!", "command_server", context, revision,
            settings(), transition, null, null, null))
        assertNull(SettingsPatch.okResponse("get", runtime, "command_server", context, "bad!",
            settings(), transition, null, null, null))
    }

    @Test fun okResponseSetApplicationMatrix() {
        val context = SettingsPatch.context(contextToken, "m3u", 1)!!
        val pending = SettingsPatchTransitions.wire(SettingsPatchState.PENDING)
        val deferred = obj("state" to t("deferred"), "reason" to t("after_ack"))
        val applied = SettingsPatchTransitions.wire(SettingsPatchState.APPLIED)
        val completed = obj("state" to t("completed"))
        // changed -> deferred/after_ack + pending transition.
        assertNotNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), pending, true, true, deferred, expectedContextToken = contextToken,
            requestedValues = obj("commandServerEnabled" to n(1))))
        // unchanged_pending -> deferred/after_ack + pending, changed=false.
        assertNotNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), pending, true, false, deferred, expectedContextToken = contextToken))
        // unchanged with owner evidence -> completed + applied.
        assertNotNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), applied, true, false, completed, expectedContextToken = contextToken))
        // persisted is mandatory and must be true.
        assertNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), pending, false, true, deferred))
        assertNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), pending, null, true, deferred))
        // changed=false requires completed+applied; deferred requires pending.
        assertNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), pending, true, false, completed))
        assertNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), applied, true, true, deferred))
        assertNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), pending, true, true, obj("state" to t("deferred"))))
        assertNull(SettingsPatch.okResponse("set", runtime, "command_server", context, revision,
            settings(), pending, true, true, obj("state" to t("completed"), "reason" to t("after_ack"))))
    }

    @Test fun errorResponseShape() {
        val error = SettingsPatch.errorResponse("set", runtime, "command_server", SettingsPatchReason.REVISION_CONFLICT)
        assertEquals(ProviderValueKind.NUMBER, error["version"].kind)
        assertEquals("1", error["version"].scalar)
        assertEquals("set", error["op"].scalar)
        assertEquals(runtime, error["runtime"].scalar)
        assertEquals("command_server", error["group"].scalar)
        assertEquals("revision_conflict", error["reason"].scalar)
        assertEquals("The player settings patch could not be completed.", error["error"].scalar)
        assertTrue(SettingsPatch.withinResultLimit(error))
    }
}
