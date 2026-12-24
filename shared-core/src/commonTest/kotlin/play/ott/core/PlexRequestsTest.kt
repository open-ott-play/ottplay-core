package play.ott.core

import kotlin.test.*

class PlexRequestsTest {
    private fun t(value: String) = ProviderValue.text(value)
    private fun n(value: Int) = ProviderValue(ProviderValueKind.NUMBER, value.toString())
    private fun b(value: Boolean) = ProviderValue(ProviderValueKind.BOOLEAN, value.toString())
    private fun arr(vararg values: ProviderValue) = ProviderValue.array(values.toList())
    private fun obj(vararg fields: Pair<String, ProviderValue>) = ProviderValue.obj(linkedMapOf(*fields))
    private fun ids(vararg values: String) = arr(*values.map(::t).toTypedArray())

    private val runtime = "page-123"

    private fun parse(action: String, params: ProviderValue) = PlexRequests.parse(action, params, runtime)
    private fun accepted(action: String, params: ProviderValue): PlexParsedRequest {
        val result = parse(action, params)
        assertTrue(result is PlexResult.Ok, "expected accept: $params")
        return (result as PlexResult.Ok).value
    }
    private fun rejected(action: String, params: ProviderValue) {
        val result = parse(action, params)
        assertTrue(result is PlexResult.InvalidRequest, "expected reject: $params")
    }

    // plex-request-cases.json accept cases.
    @Test fun queueOperationsAccept() {
        accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("11", "11", "12")))
        accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("preview"), "ids" to ids("11", "11", "12")))
        for (op in listOf("status", "next", "previous", "stop"))
            accepted("plex_queue", obj("runtime" to t(runtime), "op" to t(op)))
        accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("99999999999999999999")))
        accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("play"),
            "ids" to arr(*(1..500).map { t(it.toString()) }.toTypedArray())))
    }

    @Test fun libraryOperationsAccept() {
        accepted("plex_library", obj("runtime" to t(runtime), "op" to t("list")))
        val play = accepted("plex_library", obj("runtime" to t(runtime), "op" to t("play"),
            "library_id" to t("16"), "shuffle" to b(true)))
        val request = play.request as PlexRequest.LibraryPrepare
        assertEquals(PlexLibrarySelector.Id("16"), request.selector)
        assertTrue(request.shuffle)
        accepted("plex_library", obj("runtime" to t(runtime), "op" to t("preview"),
            "query" to t("é".repeat(128))))
        accepted("plex_library", obj("runtime" to t(runtime), "op" to t("play"),
            "query" to t("Series"), "allow_truncate" to b(true)))
        accepted("plex_library", obj("runtime" to t(runtime), "op" to t("play"),
            "query" to t("Series"), "shuffle" to b(false)))
    }

    // plex-request-cases.json reject cases.
    @Test fun queueRejects() {
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play")))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("preview"), "ids" to arr()))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("11"), "shuffle" to b(true)))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("11"), "loop" to b(true)))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("11"), "repeat" to t("all")))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ProviderValue.nil))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"),
            "ids" to arr(*(1..501).map { t(it.toString()) }.toTypedArray())))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to arr(n(11))))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("01")))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("0")))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("../11")))
    }

    @Test fun libraryRejects() {
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("Series"), "library_id" to t("16")))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play")))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("   ")))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("é".repeat(129))))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("Series\n")))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("Series"), "shuffle" to ProviderValue.nil))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("Series"), "allow_truncate" to b(false)))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("list"), "query" to t("Series")))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("Series"), "token" to t("synthetic")))
        rejected("plex_queue", obj("runtime" to t("page-other"), "op" to t("status")))
        rejected("plex_queue", obj("runtime" to t("PAGE-123"), "op" to t("status")))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "library_id" to t("016")))
        rejected("plex_library", obj("runtime" to t(runtime), "op" to t("play"), "query" to t("Series"), "state_version" to n(2)))
    }

    @Test fun stateVersionNegotiation() {
        val play = accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("1"), "state_version" to n(2)))
        assertEquals(PlexStateVersion.V2, play.version)
        val repeat = accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("repeat"), "repeat" to t("all"), "state_version" to n(2)))
        assertEquals(PlexStateVersion.V2, repeat.version)
        assertEquals(PlexRequest.QueueRepeat(PlexRepeatPolicy.ALL), repeat.request)
        for (op in listOf("status", "next", "previous", "stop"))
            assertEquals(PlexStateVersion.V2,
                accepted("plex_queue", obj("runtime" to t(runtime), "op" to t(op), "state_version" to n(2))).version)
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("preview"), "ids" to ids("1"), "state_version" to n(2)))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("1"), "state_version" to n(1)))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("1"), "state_version" to t("2")))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("play"), "ids" to ids("1"), "state_version" to n(3)))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("bogus"), "state_version" to n(2)))
        // Absent state_version is v1 everywhere.
        assertEquals(PlexStateVersion.V1, accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("status"))).version)
    }

    @Test fun repeatModes() {
        assertEquals(PlexRequest.QueueRepeat(PlexRepeatPolicy.NONE),
            accepted("plex_queue", obj("runtime" to t(runtime), "op" to t("repeat"), "repeat" to t("none"))).request)
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("repeat"), "repeat" to t("on")))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("repeat")))
        rejected("plex_queue", obj("runtime" to t(runtime), "op" to t("repeat"), "repeat" to t("all"), "ids" to ids("1")))
    }

    @Test fun capabilitiesAreFixedShapes() {
        assertEquals(listOf("play", "preview", "status", "next", "previous", "stop"),
            PlexCapabilities.queue()["operations"].elements.map { it.scalar })
        assertEquals(500, PlexCapabilities.queue()["max_items"].scalar.toInt())
        assertEquals(listOf("none", "all"), PlexCapabilities.queueRepeat()["modes"].elements.map { it.scalar })
        assertEquals(2, PlexCapabilities.queueStateV2()["version"].scalar.toInt())
        assertEquals(1000, PlexCapabilities.queueStateV2()["max_state_items"].scalar.toInt())
        assertEquals(32768, PlexCapabilities.queueStateV2()["max_state_bytes"].scalar.toInt())
        assertEquals(listOf("list", "preview", "play"), PlexCapabilities.library()["operations"].elements.map { it.scalar })
        assertEquals(1, PlexCapabilities.libraryTruncation()["version"].scalar.toInt())
    }
}
