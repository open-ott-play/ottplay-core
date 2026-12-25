package play.ott.core

import kotlin.test.*

class PlexReceiptsTest {
    private fun t(value: String) = ProviderValue.text(value)
    private fun n(value: Int) = ProviderValue(ProviderValueKind.NUMBER, value.toString())
    private fun b(value: Boolean) = ProviderValue(ProviderValueKind.BOOLEAN, value.toString())
    private fun arr(vararg values: ProviderValue) = ProviderValue.array(values.toList())
    private fun obj(vararg fields: Pair<String, ProviderValue>) = ProviderValue.obj(linkedMapOf(*fields))

    private val runtime = "page-123"

    private fun queueState(state: String, ids: List<String>, index: ProviderValue,
                           active: Boolean, repeat: String = "none", extra: List<Pair<String, ProviderValue>> = emptyList()): ProviderValue =
        obj("version" to n(1), "runtime" to t(runtime), "active" to b(active), "state" to t(state),
            "ids" to arr(*ids.map(::t).toTypedArray()), "index" to index, "repeat" to t(repeat),
            "order" to t("listed"), *extra.toTypedArray())

    private fun queueRequest(op: String, ids: List<String>? = null, repeat: String? = null,
                             version: PlexStateVersion = PlexStateVersion.V1) =
        PlexQueueReceiptRequest(runtime, op, ids, repeat, version)

    @Test fun queueResultStates() {
        val idle = queueState("idle", emptyList(), ProviderValue.nil, false)
        assertTrue(PlexReceipts.queueResult(idle, queueRequest("status")))
        val playing = queueState("playing", listOf("11", "12"), n(0), true, "all", listOf("title" to t("Film")))
        assertTrue(PlexReceipts.queueResult(playing, queueRequest("play", listOf("11", "12"))))
        // play receipts must echo request ids and start at index zero.
        assertFalse(PlexReceipts.queueResult(playing, queueRequest("play", listOf("11"))))
        assertFalse(PlexReceipts.queueResult(ProviderValue.obj(playing.properties + ("index" to n(1))),
            queueRequest("play", listOf("11", "12"))))
        val paused = queueState("paused", listOf("11"), n(0), true)
        assertTrue(PlexReceipts.queueResult(paused, queueRequest("status")))
        val ended = queueState("ended", listOf("11", "12"), n(1), true)
        assertTrue(PlexReceipts.queueResult(ended, queueRequest("status")))
        assertFalse(PlexReceipts.queueResult(queueState("ended", listOf("11", "12"), n(0), true), queueRequest("status")))
        val error = queueState("error", listOf("11"), n(0), true, extra = listOf("error" to t(PlexQueueError.MISSING_ITEM.message)))
        assertTrue(PlexReceipts.queueResult(error, queueRequest("status")))
        assertFalse(PlexReceipts.queueResult(
            queueState("error", listOf("11"), n(0), true, extra = listOf("error" to t("bogus message"))), queueRequest("status")))
        // idle with active=true is not a valid state pairing.
        assertFalse(PlexReceipts.queueResult(queueState("idle", emptyList(), ProviderValue.nil, true), queueRequest("status")))
        // error with no ids must be inactive.
        assertFalse(PlexReceipts.queueResult(
            queueState("error", emptyList(), ProviderValue.nil, true, extra = listOf("error" to t(PlexQueueError.EMPTY.message))), queueRequest("status")))
        val emptyError = queueState("error", emptyList(), ProviderValue.nil, false, extra = listOf("error" to t(PlexQueueError.EMPTY.message)))
        assertTrue(PlexReceipts.queueResult(emptyError, queueRequest("status")))
        // stop receipts must report idle.
        assertTrue(PlexReceipts.queueResult(idle, queueRequest("stop")))
        assertFalse(PlexReceipts.queueResult(playing, queueRequest("stop")))
        // repeat receipts echo the mode and stay active with ids.
        assertTrue(PlexReceipts.queueResult(playing, queueRequest("repeat", repeat = "all")))
        assertFalse(PlexReceipts.queueResult(playing, queueRequest("repeat", repeat = "none")))
        // v2 allows 1000 ids / 32KiB; v1 caps at 500.
        val ids1000 = (1..1000).map { it.toString() }
        val v2 = queueState("playing", ids1000, n(0), true).let {
            ProviderValue.obj(it.properties + ("version" to n(2)))
        }
        assertTrue(PlexReceipts.queueResult(v2, queueRequest("status", version = PlexStateVersion.V2), PlexStateVersion.V2))
        assertFalse(PlexReceipts.queueResult(v2, queueRequest("status")))
    }

    @Test fun previewResult() {
        val ids = listOf("11", "12")
        val ready = obj("version" to n(1), "runtime" to t(runtime), "state" to t("ready"),
            "ids" to arr(*ids.map(::t).toTypedArray()),
            "titles" to arr(t("One"), t("Two")), "order" to t("listed"))
        assertTrue(PlexReceipts.previewResult(ready, queueRequest("preview", ids)))
        assertFalse(PlexReceipts.previewResult(ready, queueRequest("preview", listOf("11"))))
        // ready requires one title per id.
        assertFalse(PlexReceipts.previewResult(obj("version" to n(1), "runtime" to t(runtime), "state" to t("ready"),
            "ids" to arr(t("11"), t("12")), "titles" to arr(t("Only")), "order" to t("listed")), queueRequest("preview", ids)))
        // error state allows empty titles and the allowlisted message.
        val failed = obj("version" to n(1), "runtime" to t(runtime), "state" to t("error"),
            "ids" to arr(t("11"), t("12")), "titles" to arr(), "order" to t("listed"),
            "error" to t(PlexQueueError.MISSING_ITEM.message))
        assertTrue(PlexReceipts.previewResult(failed, queueRequest("preview", ids)))
        assertFalse(PlexReceipts.previewResult(ProviderValue.obj(ready.properties + ("extra" to n(1))),
            queueRequest("preview", ids)))
    }

    @Test fun queueResponseEnvelopes() {
        // ok status routes to the state validator.
        val playing = queueState("playing", listOf("11"), n(0), true)
        assertTrue(PlexReceipts.queueResponse(playing, true, queueRequest("status")))
        // v1 negative: any bounded JSON.
        assertTrue(PlexReceipts.queueResponse(obj("error" to t("anything")), false, queueRequest("status")))
        // repeat negative: exactly one bounded nonempty error string.
        assertTrue(PlexReceipts.queueResponse(obj("error" to t("denied")), false, queueRequest("repeat", repeat = "all")))
        assertFalse(PlexReceipts.queueResponse(obj("error" to t("denied"), "x" to n(1)), false, queueRequest("repeat", repeat = "all")))
        assertFalse(PlexReceipts.queueResponse(obj("error" to t("")), false, queueRequest("repeat", repeat = "all")))
        // v2 negative: object passing the transfer JSON fence.
        assertTrue(PlexReceipts.queueResponse(obj("error" to t("upgrade required")), false,
            queueRequest("status", version = PlexStateVersion.V2)))
        assertFalse(PlexReceipts.queueResponse(arr(t("x")), false,
            queueRequest("status", version = PlexStateVersion.V2)))
    }

    @Test fun prepareBindsIdsToPlayableRecords() {
        val records = listOf(
            PlexRecord("11", "  One\n", PlexMediaKind.MOVIE),
            PlexRecord("12", "Two", PlexMediaKind.MOVIE),
            PlexRecord("13", "Hidden", PlexMediaKind.MOVIE, playable = false),
        )
        val prepared = PlexPrepare.run(listOf("12", "11", "12"), records)
        assertTrue(prepared is PlexPrepareResult.Ready)
        val queue = (prepared as PlexPrepareResult.Ready).queue
        assertEquals(listOf("12", "11", "12"), queue.ids)
        assertEquals(listOf("Two", "One", "Two"), queue.titles)
        // Missing or unplayable ids fail the whole preparation.
        assertEquals(PlexPrepareResult.Failed(PlexQueueError.MISSING_ITEM), PlexPrepare.run(listOf("99"), records))
        assertEquals(PlexPrepareResult.Failed(PlexQueueError.MISSING_ITEM), PlexPrepare.run(listOf("13"), records))
        // Conflicting duplicate metadata rows fail; identical duplicates pass.
        val conflict = records + PlexRecord("11", "Different", PlexMediaKind.MOVIE)
        assertEquals(PlexPrepareResult.Failed(PlexQueueError.MISSING_ITEM), PlexPrepare.run(listOf("11"), conflict))
        assertTrue(PlexPrepare.run(listOf("11"), records + PlexRecord("11", "  One\n", PlexMediaKind.MOVIE)) is PlexPrepareResult.Ready)
        // Permutation must name every position once.
        assertEquals(listOf("11", "12", "12"), queue.applyPermutation(listOf(1, 2, 0))?.ids)
        assertNull(queue.applyPermutation(listOf(0, 1)))
        assertNull(queue.applyPermutation(listOf(0, 0, 2)))
        assertNull(queue.applyPermutation(listOf(0, 1, 3)))
    }

    @Test fun queueStateMachine() {
        val owner = Any(); val other = Any()
        val prepared = PlexPreparedQueue(listOf(
            PlexRecord("11", "One"), PlexRecord("12", "Two"), PlexRecord("13", "Three")))
        var queue = PlexQueue(owner, prepared)
        assertEquals(PlexQueueCursor.PREPARING, queue.state)
        // begin requires the owner and a valid index.
        assertEquals(PlexQueueError.CONTEXT_CHANGED, PlexQueues.begin(queue, other, "t", 0).error)
        assertEquals(PlexQueueError.MISSING_ITEM, PlexQueues.begin(queue, owner, "t", 3).error)
        // Interior controls become spaces in public titles.
        assertEquals("A B", PlexText.publicTitle("A\u0001B"))
        val begun = PlexQueues.begin(queue, owner, "ticket", 1)
        assertEquals(PlexQueueDecision.Start(1), begun.decision)
        queue = begun.queue
        // observe only accepts the live ticket.
        assertNull(PlexQueues.observe(queue, owner, "other", PlexPlaybackPhase.PLAYING))
        queue = PlexQueues.observe(queue, owner, "ticket", PlexPlaybackPhase.PLAYING)!!
        assertEquals(PlexQueueCursor.PLAYING, queue.state)
        // targetIndex bounds and context.
        assertEquals(PlexIndexResult(error = PlexQueueError.FIRST), PlexQueues.targetIndex(queue, owner, -2L))
        assertEquals(PlexIndexResult(error = PlexQueueError.LAST), PlexQueues.targetIndex(queue, owner, 3L))
        assertEquals(2, PlexQueues.targetIndex(queue, owner, 1L).index)
        assertEquals(PlexQueueError.CONTEXT_CHANGED, PlexQueues.targetIndex(queue, other, 1L).error)
        assertEquals(PlexQueueError.UNAVAILABLE, PlexQueues.targetIndex(PlexQueues.stop(queue, owner).queue, owner, 1L).error)
        // EOF advances once, consuming the ticket.
        val ended = PlexQueues.ended(queue, owner, "ticket")
        assertEquals(PlexQueueDecision.Start(2), ended.decision)
        queue = ended.queue
        assertNull(queue.playback)
        assertEquals(PlexQueueCursor.PREPARING, queue.state)
        // Re-observing the consumed ticket cannot re-arm.
        assertNull(PlexQueues.observe(queue, owner, "ticket", PlexPlaybackPhase.PLAYING))
        // Repeat All wraps; None ends.
        queue = PlexQueues.setRepeat(queue, owner, PlexRepeatPolicy.ALL).queue
        queue = PlexQueues.begin(queue, owner, "t2", 2).queue
        queue = PlexQueues.observe(queue, owner, "t2", PlexPlaybackPhase.PLAYING)!!
        val wrapped = PlexQueues.ended(queue, owner, "t2")
        assertEquals(PlexQueueDecision.Start(0), wrapped.decision)
        queue = PlexQueues.setRepeat(queue, owner, PlexRepeatPolicy.NONE).queue
        queue = PlexQueues.begin(queue, owner, "t3", 2).queue
        queue = PlexQueues.observe(queue, owner, "t3", PlexPlaybackPhase.PLAYING)!!
        val finished = PlexQueues.ended(queue, owner, "t3")
        assertEquals(PlexQueueDecision.Ended, finished.decision)
        assertEquals(PlexQueueCursor.ENDED, finished.queue.state)
        // Kiosk repeat forces All in snapshots without touching requested intent.
        val kiosk = PlexQueues.setKioskRepeat(finished.queue, owner, true).queue
        val snap = PlexQueues.snapshot(kiosk, runtime)
        assertTrue(snap is PlexResult.Ok)
        assertEquals("all", (snap as PlexResult.Ok).value["repeat"].scalar)
    }

    @Test fun snapshotsRespectVersionAndRuntime() {
        val owner = Any()
        val prepared = PlexPreparedQueue(listOf(PlexRecord("11", "One")))
        val queue = PlexQueues.begin(PlexQueue(owner, prepared), owner, "t", 0).queue
        assertTrue(PlexQueues.snapshot(queue, "BAD RUNTIME") is PlexResult.InvalidResult)
        val v1 = PlexQueues.snapshot(queue, runtime)
        assertTrue(v1 is PlexResult.Ok)
        assertEquals(1, (v1 as PlexResult.Ok).value["version"].scalar.toInt())
        val idle = PlexQueues.snapshot(PlexQueue(owner, prepared).let { PlexQueues.stop(it, owner).queue }, runtime)
        assertTrue(idle is PlexResult.Ok)
        assertEquals("idle", (idle as PlexResult.Ok).value["state"].scalar)
        assertEquals(ProviderValueKind.NULL, idle.value["index"].kind)
        // Stopped queues never exceed version item limits.
        val huge = PlexPreparedQueue((1..1000).map { PlexRecord(it.toString(), "T$it") })
        val stoppedHuge = PlexQueues.stop(PlexQueue(owner, huge), owner).queue
        assertTrue(PlexQueues.snapshot(stoppedHuge, runtime, PlexStateVersion.V2) is PlexResult.Ok)
        assertTrue(PlexQueues.snapshot(PlexQueues.begin(PlexQueue(owner, huge), owner, "t", 0).queue, runtime) is PlexResult.InvalidResult)
    }

    @Test fun librarySelectAndPrepare() {
        val rows = listOf(
            PlexLibrary("16", "Action Films", PlexLibraryKind.MOVIE),
            PlexLibrary("17", "Action Serials", PlexLibraryKind.SHOW),
            PlexLibrary("18", "Other", PlexLibraryKind.OTHER),
        )
        assertEquals(PlexLibraryChoice.Found(rows[0]), PlexLibraries.select(rows, PlexLibrarySelector.Id("16")))
        assertEquals(PlexLibraryChoice.Failed(PlexLibraryError.AMBIGUOUS),
            PlexLibraries.select(rows, PlexLibrarySelector.Query("Action")))
        assertEquals(PlexLibraryChoice.Found(rows[1]), PlexLibraries.select(rows, PlexLibrarySelector.Query("serials"), { it.lowercase() }))
        assertEquals(PlexLibraryChoice.Failed(PlexLibraryError.UNSUPPORTED), PlexLibraries.select(rows, PlexLibrarySelector.Id("18")))
        assertEquals(PlexLibraryChoice.Failed(PlexLibraryError.NOT_FOUND), PlexLibraries.select(rows, PlexLibrarySelector.Id("99")))
        // Exact normalized title beats substring.
        assertEquals(PlexLibraryChoice.Found(rows[0]),
            PlexLibraries.select(rows + PlexLibrary("19", "Action", PlexLibraryKind.MOVIE), PlexLibrarySelector.Query("action films"), { it.lowercase() }))

        val library = rows[0]
        val records = listOf(PlexRecord("11", "One", PlexMediaKind.MOVIE), PlexRecord("12", "Two", PlexMediaKind.MOVIE))
        val request = PlexRequest.LibraryPrepare(PlexPrepareKind.PLAY, PlexLibrarySelector.Id("16"), shuffle = false, allowTruncate = false)
        val prepared = PlexLibraries.prepare(request, library, records, truncated = false, permutation = null)
        assertTrue(prepared is PlexResult.Ok)
        assertEquals(listOf("11", "12"), (prepared as PlexResult.Ok).value.ids)
        // Wrong-kind records and duplicates fail as incomplete.
        val wrongKind = listOf(PlexRecord("11", "One", PlexMediaKind.EPISODE))
        assertEquals(PlexResult.Err(PlexDomainError.Library(PlexLibraryError.INCOMPLETE)),
            PlexLibraries.prepare(request, library, wrongKind, false, null))
        val dup = records + PlexRecord("11", "One again", PlexMediaKind.MOVIE)
        assertEquals(PlexResult.Err(PlexDomainError.Library(PlexLibraryError.INCOMPLETE)),
            PlexLibraries.prepare(request, library, dup, false, null))
        // Truncation must be proven, allowed and fill the ceiling.
        val many = (1..500).map { PlexRecord(it.toString(), "T$it", PlexMediaKind.MOVIE) }
        assertEquals(PlexResult.Err(PlexDomainError.Library(PlexLibraryError.TOO_MANY_ITEMS)),
            PlexLibraries.prepare(request, library, many, truncated = true, permutation = null))
        val allow = request.copy(allowTruncate = true)
        assertTrue(PlexLibraries.prepare(allow, library, many, truncated = true, permutation = null) is PlexResult.Ok)
        assertEquals(PlexResult.Err(PlexDomainError.Library(PlexLibraryError.INCOMPLETE)),
            PlexLibraries.prepare(allow, library, records, truncated = true, permutation = null))
        // Shuffle needs an explicit permutation.
        val shuffleReq = request.copy(shuffle = true)
        assertEquals(PlexResult.InvalidRequest, PlexLibraries.prepare(shuffleReq, library, records, false, null))
        assertTrue(PlexLibraries.prepare(shuffleReq, library, records, false, listOf(1, 0)) is PlexResult.Ok)
        // Selector id must match the chosen library.
        val other = request.copy(selector = PlexLibrarySelector.Id("17"))
        assertEquals(PlexResult.InvalidResult, PlexLibraries.prepare(other, library, records, false, null))
    }

    @Test fun libraryListValue() {
        val rows = listOf(
            PlexLibrary("16", "Action Films", PlexLibraryKind.MOVIE),
            PlexLibrary("17", "Action Serials", PlexLibraryKind.SHOW),
            PlexLibrary("18", "Other", PlexLibraryKind.OTHER),
        )
        // Valid input produces a ready list receipt with movie/show rows only.
        assertNotNull(PlexLibraries.listValue(runtime, rows))
        assertNotNull(PlexLibraries.listValue(runtime, emptyList()))
        // Invalid metadata fails the whole list instead of emitting partial rows.
        assertNull(PlexLibraries.listValue(runtime, listOf(PlexLibrary("", "Action", PlexLibraryKind.MOVIE))))
        assertNull(PlexLibraries.listValue(runtime, listOf(rows[0], rows[0])))
        assertNull(PlexLibraries.listValue("Bad Runtime", rows))
    }

    @Test fun libraryReceipts() {
        val libraryRow = obj("id" to t("16"), "title" to t("Action"), "type" to t("movie"))
        val list = obj("version" to n(1), "runtime" to t(runtime), "op" to t("list"), "state" to t("ready"),
            "libraries" to arr(libraryRow))
        val listReq = PlexLibraryReceiptRequest(runtime, "list")
        assertTrue(PlexReceipts.libraryResult(list, true, listReq))
        // Empty library list is a valid ready receipt.
        assertTrue(PlexReceipts.libraryResult(obj("version" to n(1), "runtime" to t(runtime), "op" to t("list"),
            "state" to t("ready"), "libraries" to arr()), true, listReq))
        // Duplicate library ids and bad rows fail.
        assertFalse(PlexReceipts.libraryResult(obj("version" to n(1), "runtime" to t(runtime), "op" to t("list"),
            "state" to t("ready"), "libraries" to arr(libraryRow, libraryRow)), true, listReq))
        assertFalse(PlexReceipts.libraryResult(obj("version" to n(1), "runtime" to t(runtime), "op" to t("list"),
            "state" to t("ready"), "libraries" to arr(obj("id" to t("16"), "title" to t("A"), "type" to t("other")))), true, listReq))
        // Error envelope: exactly five keys, code from either vocabulary.
        val err = obj("version" to n(1), "runtime" to t(runtime), "op" to t("play"), "state" to t("error"),
            "error" to t(PlexLibraryError.AMBIGUOUS.code))
        assertTrue(PlexReceipts.libraryResult(err, false, PlexLibraryReceiptRequest(runtime, "play")))
        assertTrue(PlexReceipts.libraryResult(obj("version" to n(1), "runtime" to t(runtime), "op" to t("play"),
            "state" to t("error"), "error" to t(PlexQueueError.MISSING_ITEM.message)), false,
            PlexLibraryReceiptRequest(runtime, "play")))
        assertFalse(PlexReceipts.libraryResult(obj("version" to n(1), "runtime" to t(runtime), "op" to t("play"),
            "state" to t("error"), "error" to t("bogus")), false, PlexLibraryReceiptRequest(runtime, "play")))

        // Prepare receipt: nested queue validated recursively.
        val nested = obj("version" to n(1), "runtime" to t(runtime), "active" to b(true), "state" to t("playing"),
            "ids" to arr(t("11"), t("12")), "index" to n(0), "repeat" to t("none"), "order" to t("listed"),
            "title" to t("One"))
        val prepared = obj("version" to n(1), "runtime" to t(runtime), "op" to t("play"), "state" to t("ready"),
            "library" to libraryRow, "shuffled" to b(false), "queue" to nested)
        val playReq = PlexLibraryReceiptRequest(runtime, "play", "16", shuffle = false, allowTruncate = false)
        assertTrue(PlexReceipts.libraryResult(prepared, true, playReq))
        assertFalse(PlexReceipts.libraryResult(prepared, true, playReq.copy(libraryId = "17")))
        assertFalse(PlexReceipts.libraryResult(prepared, true, playReq.copy(shuffle = true)))
        // Nested queue must start at index zero for play.
        val badNested = ProviderValue.obj(nested.properties + ("index" to n(1)))
        assertFalse(PlexReceipts.libraryResult(ProviderValue.obj(prepared.properties + ("queue" to badNested)), true, playReq))
        // truncated requires the request flag and a full 500-item queue.
        val truncatedFlag = ProviderValue.obj(prepared.properties + ("truncated" to b(true)))
        assertFalse(PlexReceipts.libraryResult(truncatedFlag, true, playReq))
        assertFalse(PlexReceipts.libraryResult(truncatedFlag, true, playReq.copy(allowTruncate = true)))
    }
}
