package play.ott.core

import kotlin.test.*

class LocalMediaTest {
    private fun t(value: String) = ProviderValue.text(value)
    private fun n(value: Int) = ProviderValue(ProviderValueKind.NUMBER, value.toString())
    private fun b(value: Boolean) = ProviderValue(ProviderValueKind.BOOLEAN, value.toString())
    private fun arr(vararg values: ProviderValue) = ProviderValue.array(values.toList())
    private fun obj(vararg fields: Pair<String, ProviderValue>) = ProviderValue.obj(linkedMapOf(*fields))

    private val runtime = "page-123"
    private val owner = Any()

    private fun source(id: String = "src-1", name: String = "Movies", kind: LocalSourceKind = LocalSourceKind.FOLDER,
                       available: Boolean = true, path: String? = "/media/movies", generation: Long = 1) =
        LocalBoundSource(id, name, kind, available, Any(), generation, path)

    @Test fun requestParsing() {
        val sources = LocalMedia.parse(obj("op" to t("sources"), "runtime" to t(runtime)))!!
        assertEquals(LocalMediaOp.SOURCES, sources.op)
        assertNull(sources.selector)
        val withPath = LocalMedia.parse(obj("op" to t("sources"), "runtime" to t(runtime), "path" to t("/media"), "include_paths" to b(true)))!!
        assertEquals(LocalMediaSelector.Absolute("/media"), withPath.selector)
        assertTrue(withPath.includePaths)
        // play by name, by absolute path, and by opaque handle.
        val byName = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Movies"), "session" to b(true)))!!
        assertEquals(LocalMediaSelector.Name("Movies"), byName.selector)
        assertTrue(byName.session)
        val byPath = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("/media/movies")))!!
        assertEquals(LocalMediaSelector.Absolute("/media/movies"), byPath.selector)
        val byHandle = LocalMedia.parse(obj("op" to t("shuffle"), "runtime" to t(runtime), "source_handle" to t("h_1.2:3")))!!
        assertEquals(LocalMediaSelector.Handle("h_1.2:3"), byHandle.selector)
        // Rejections: bad runtime, extra keys, bad selectors, non-true flags, both selectors.
        assertNull(LocalMedia.parse(obj("op" to t("play"), "runtime" to t("Page-1"), "source" to t("Movies"))))
        assertNull(LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Movies"), "extra" to n(1))))
        assertNull(LocalMedia.parse(obj("op" to t("connect"), "runtime" to t(runtime), "source" to t("Movies"), "session" to b(true))))
        assertNull(LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Movies"), "session" to b(false))))
        assertNull(LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "session" to b(true))))
        assertNull(LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("a/b"))))
        assertNull(LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t(".."))))
        assertNull(LocalMedia.parse(obj("op" to t("sources"), "runtime" to t(runtime), "path" to t("relative"))))
        assertNull(LocalMedia.parse(obj("op" to t("sources"), "runtime" to t(runtime), "source" to t("Movies"))))
        assertNull(LocalMedia.parse(t("not object")))
        assertNull(LocalMedia.parse(obj("op" to t("bogus"), "runtime" to t(runtime))))
    }

    @Test fun sourceSelection() {
        val bound = source()
        val snapshot = LocalSourceSnapshot(null, listOf(bound))
        val request = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Movies")))!!
        val (selection, error) = selectLocalSource(request, snapshot)
        assertNull(error)
        assertEquals(LocalSourceSelection.Selected(bound), selection)
        // id match wins over name; ambiguous names fail.
        val twin = source(id = "src-2", name = "Movies")
        val ambiguous = LocalSourceSnapshot(null, listOf(bound, twin))
        assertEquals(LocalMediaError.SOURCE_AMBIGUOUS, selectLocalSource(request, ambiguous).second)
        val byId = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("src-1")))!!
        assertEquals(LocalSourceSelection.Selected(bound), selectLocalSource(byId, ambiguous).first)
        // Missing source and unavailable source.
        val missing = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Nope")))!!
        assertEquals(LocalMediaError.SOURCE_NOT_FOUND, selectLocalSource(missing, snapshot).second)
        assertEquals(LocalMediaError.SOURCE_UNAVAILABLE,
            selectLocalSource(request, LocalSourceSnapshot(null, listOf(source(available = false)))).second)
        // Single non-video file is unsupported; folders always playable shape-wise.
        val file = source(kind = LocalSourceKind.FILE, path = "/media/movie.txt")
        assertEquals(LocalMediaError.UNSUPPORTED,
            selectLocalSource(request, LocalSourceSnapshot(null, listOf(file))).second)
        val video = source(kind = LocalSourceKind.FILE, path = "/media/movie.mkv")
        assertNull(selectLocalSource(request, LocalSourceSnapshot(null, listOf(video))).second)
        // Drive-letter canonical paths work for FILE and FOLDER sources in either separator form.
        val winVideo = source(kind = LocalSourceKind.FILE, path = "C:/media/movie.mkv")
        assertNull(selectLocalSource(request, LocalSourceSnapshot(null, listOf(winVideo))).second)
        val winSlashVideo = source(kind = LocalSourceKind.FILE, path = "C:\\media\\movie.mkv")
        assertNull(selectLocalSource(request, LocalSourceSnapshot(null, listOf(winSlashVideo))).second)
        val winFolder = source(path = "C:\\Movies")
        assertNull(selectLocalSource(request, LocalSourceSnapshot(null, listOf(winFolder))).second)
        val winText = source(kind = LocalSourceKind.FILE, path = "C:/media/movie.txt")
        assertEquals(LocalMediaError.UNSUPPORTED,
            selectLocalSource(request, LocalSourceSnapshot(null, listOf(winText))).second)
        // Absolute selector drives the host lookup path.
        val abs = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("/media/movies")))!!
        assertEquals(LocalSourceSelection.LookupPath, selectLocalSource(abs, LocalSourceSnapshot("/other", listOf(bound))).first)
        assertEquals(LocalSourceSelection.Selected(bound),
            selectLocalSource(abs, LocalSourceSnapshot("/media/movies", listOf(bound))).first)
        val sourcesAbs = LocalMedia.parse(obj("op" to t("sources"), "runtime" to t(runtime), "path" to t("/media/movies")))!!
        assertEquals(LocalSourceSelection.Sources(listOf(bound)),
            selectLocalSource(sourcesAbs, LocalSourceSnapshot("/media/movies", listOf(bound))).first)
    }

    @Test fun seededShuffleIsDeterministic() {
        val values = mutableListOf("a", "b", "c", "d", "e", "f", "g", "h")
        val first = values.toMutableList().also { LocalShuffle.order(it, 42u) }
        val second = values.toMutableList().also { LocalShuffle.order(it, 42u) }
        assertEquals(first, second)
        assertEquals(values.sorted(), first.sorted())
        val other = values.toMutableList().also { LocalShuffle.order(it, 43u) }
        assertNotEquals(first, other)
        // A shuffle proposal carries the caller seed into the session order.
        val request = LocalMedia.parse(obj("op" to t("shuffle"), "runtime" to t(runtime), "source" to t("Movies")))!!
        val pending = LocalMediaPending(request, owner, Long.MAX_VALUE)
        val src = source()
        val scanOk = LocalCatalogSnapshot("src-1", src.authorityRef, 1, LocalScanState.COMPLETE,
            listOf(LocalItem("a", true), LocalItem("b", true)))
        val context = LocalAdmissionContext(runtime, owner, true, 0, true)
        val proposed = pending.evaluate(context, src, scanOk, 42u)
        assertTrue(proposed is LocalAdmission.Propose)
        assertEquals(listOf("a", "b").sorted(), (proposed as LocalAdmission.Propose).context.order().sorted())
    }

    @Test fun pendingEvaluateProposesOnce() {
        val request = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Movies")))!!
        val pending = LocalMediaPending(request, owner, Long.MAX_VALUE)
        val context = LocalAdmissionContext(runtime, owner, true, 0, true)
        val src = source()
        val good = LocalCatalogSnapshot("src-1", src.authorityRef, 1, LocalScanState.COMPLETE,
            listOf(LocalItem("a", true), LocalItem("b", true), LocalItem("c", false)))
        val proposed = pending.evaluate(context, src, good, 7u)
        assertTrue(proposed is LocalAdmission.Propose)
        val session = (proposed as LocalAdmission.Propose).context
        assertEquals(listOf("a", "b"), session.order()) // only playable ids, listed order for play
        // Awaiting admission: further evaluates wait; completion is terminal.
        assertTrue(pending.evaluate(context, src, good, 7u) is LocalAdmission.AwaitingAdmission)
        val done = pending.finishAdmission(context, src, LocalScanState.COMPLETE, null)
        assertTrue(done is LocalAdmission.Complete)
        assertTrue(pending.isCompleted())
        assertNull(pending.completionError())
        // After completion every call retires.
        assertTrue(pending.evaluate(context, src, good, 7u) is LocalAdmission.Retired)
        // Runtime change fails closed.
        val stale = LocalMediaPending(request, owner, Long.MAX_VALUE)
        assertTrue(stale.evaluate(LocalAdmissionContext("other", owner, true, 0, true), src, good, 1u) is LocalAdmission.Complete)
        assertEquals(LocalMediaError.RUNTIME_CHANGED, stale.completionError())
    }

    @Test fun sessionOrderAndIntents() {
        val src = source()
        val session = LocalMediaSession(owner, src, null)
        session.replaceOrder(listOf("a", "b", "c"))
        assertEquals(listOf("a", "b", "c"), session.order())
        // Selected intent requires membership and resets position.
        assertEquals(LocalMediaError.SOURCE_NOT_FOUND, session.noteIntent(owner, LocalIntent.Selected("z")).second)
        val (effect, error) = session.noteIntent(owner, LocalIntent.Selected("b"))
        assertNull(error); assertEquals(LocalContinuityEffect.SELECTED, effect)
        assertEquals("b", session.current()); assertEquals(0, session.positionMs())
        assertNull(session.checkpoint(owner, "b", 1500))
        assertEquals(1500, session.positionMs())
        assertEquals(LocalMediaError.RUNTIME_CHANGED, session.checkpoint(Any(), "b", 1))
        // Pause/resume/stop intents.
        assertEquals(LocalContinuityEffect.PAUSE, session.noteIntent(owner, LocalIntent.Pause).first)
        assertEquals(LocalContinuityEffect.RESUME, session.noteIntent(owner, LocalIntent.Resume).first)
        assertEquals(LocalContinuityEffect.STOP, session.noteIntent(owner, LocalIntent.Stop).first)
        // Wrong owner is always runtime_changed.
        assertEquals(LocalMediaError.RUNTIME_CHANGED, session.noteIntent(Any(), LocalIntent.Pause).second)
    }

    @Test fun localMediaReceipts() {
        val req = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Movies")))!!
        val srcRow = obj("id" to t("src-1"), "name" to t("Movies"), "kind" to t("folder"), "available" to b(true))
        val ready = obj("version" to n(1), "runtime" to t(runtime), "op" to t("play"), "state" to t("ready"),
            "source" to srcRow, "count" to n(3), "shuffled" to b(false), "accepted" to b(true),
            "playback_confirmed" to b(false))
        assertTrue(LocalMediaReceipt.resultOk(ready, true, req))
        // Selector echo: name selector must match id or name.
        val byId = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("src-1")))!!
        assertTrue(LocalMediaReceipt.resultOk(ready, true, byId))
        val wrong = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Other")))!!
        assertFalse(LocalMediaReceipt.resultOk(ready, true, wrong))
        // Absolute selector skips the echo check.
        val abs = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("/media/movies")))!!
        assertTrue(LocalMediaReceipt.resultOk(ready, true, abs))
        // Shuffle echoes op+shuffled:true; connect echoes op and allows count 0.
        val shuffleReq = LocalMedia.parse(obj("op" to t("shuffle"), "runtime" to t(runtime), "source" to t("Movies")))!!
        assertFalse(LocalMediaReceipt.resultOk(ready, true, shuffleReq))
        val shuffled = ProviderValue.obj(ready.properties + ("op" to t("shuffle")) + ("shuffled" to b(true)))
        assertTrue(LocalMediaReceipt.resultOk(shuffled, true, shuffleReq))
        val connect = LocalMedia.parse(obj("op" to t("connect"), "runtime" to t(runtime), "source" to t("Movies")))!!
        val zeroConnect = ProviderValue.obj(ready.properties + ("op" to t("connect")) + ("count" to n(0)))
        assertTrue(LocalMediaReceipt.resultOk(zeroConnect, true, connect))
        val zeroPlay = ProviderValue.obj(ready.properties + ("count" to n(0)))
        assertFalse(LocalMediaReceipt.resultOk(zeroPlay, true, req))
        // Optional echoes must match the request.
        val sessionReq = LocalMedia.parse(obj("op" to t("play"), "runtime" to t(runtime), "source" to t("Movies"), "session" to b(true)))!!
        assertFalse(LocalMediaReceipt.resultOk(ready, true, sessionReq))
        val withSession = ProviderValue.obj(ready.properties + ("session" to b(true)))
        assertTrue(LocalMediaReceipt.resultOk(withSession, true, sessionReq))
        assertFalse(LocalMediaReceipt.resultOk(withSession, true, req))
        // Error envelope and sources listing.
        val err = obj("version" to n(1), "runtime" to t(runtime), "op" to t("play"), "state" to t("error"),
            "error" to t(LocalMediaError.SOURCE_NOT_FOUND.code))
        assertTrue(LocalMediaReceipt.resultOk(err, false, req))
        assertFalse(LocalMediaReceipt.resultOk(err, true, req))
        val sourcesReq = LocalMedia.parse(obj("op" to t("sources"), "runtime" to t(runtime)))!!
        val sources = obj("version" to n(1), "runtime" to t(runtime), "op" to t("sources"), "state" to t("ready"),
            "sources" to arr(srcRow))
        assertTrue(LocalMediaReceipt.resultOk(sources, true, sourcesReq))
        assertFalse(LocalMediaReceipt.resultOk(sources, true, req))
        // Capability shapes.
        assertTrue(LocalMediaReceipt.capabilityOk(LocalMedia.capability(true)))
        assertTrue(LocalMediaReceipt.extensionOk(LocalMedia.extensionCapability()))
        assertFalse(LocalMediaReceipt.extensionOk(obj("version" to n(1), "x" to n(1))))
    }
}
