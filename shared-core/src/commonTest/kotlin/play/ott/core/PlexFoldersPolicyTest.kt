package play.ott.core

import kotlin.test.*

class PlexFoldersPolicyTest {
    private fun t(value: String) = ProviderValue.text(value)
    private fun n(value: Int) = ProviderValue(ProviderValueKind.NUMBER, value.toString())
    private fun b(value: Boolean) = ProviderValue(ProviderValueKind.BOOLEAN, value.toString())
    private fun arr(vararg values: ProviderValue) = ProviderValue.array(values.toList())
    private fun obj(vararg fields: Pair<String, ProviderValue>) = ProviderValue.obj(linkedMapOf(*fields))

    private val runtime = "page-123"

    @Test fun folderPaths() {
        assertTrue(PlexIdentity.folderPathValid("/library/sections/16/all"))
        assertTrue(PlexIdentity.folderPathValid("/library/sections/16/all?type=1"))
        assertTrue(PlexIdentity.folderPathValid("/library/sections/16/all?type=10"))
        assertTrue(PlexIdentity.folderPathValid("/library/sections/16/folder"))
        assertTrue(PlexIdentity.folderPathValid("/library/sections/16/folder?parent=123"))
        assertTrue(PlexIdentity.folderPathValid("/library/metadata/99/children"))
        assertFalse(PlexIdentity.folderPathValid("/library/sections/16"))
        assertFalse(PlexIdentity.folderPathValid("/library/sections/16/all?type=2"))
        assertFalse(PlexIdentity.folderPathValid("/library/sections/16/all?type=1&x=1"))
        assertFalse(PlexIdentity.folderPathValid("/library/sections/016/all"))
        assertFalse(PlexIdentity.folderPathValid("/library/sections/16/all/extra"))
        assertFalse(PlexIdentity.folderPathValid("/library/sections/16/folder?parent="))
        assertFalse(PlexIdentity.folderPathValid("/library/sections/16/folder?parent=abc"))
        assertFalse(PlexIdentity.folderPathValid("/library/metadata/99"))
        assertFalse(PlexIdentity.folderPathValid("/library/metadata/99/children/x"))
        assertFalse(PlexIdentity.folderPathValid("/other/path"))
        assertFalse(PlexIdentity.folderPathValid("relative/path"))
    }

    @Test fun identityPrimitives() {
        assertTrue(PlexIdentity.serverIdValid("server-1.example"))
        assertFalse(PlexIdentity.serverIdValid("-lead"))
        assertFalse(PlexIdentity.serverIdValid("has space"))
        assertFalse(PlexIdentity.serverIdValid(""))
        assertFalse(PlexIdentity.serverIdValid("a".repeat(257)))
        assertTrue(PlexIdentity.ratingKeyValid("78777"))
        assertFalse(PlexIdentity.ratingKeyValid("078"))
        assertEquals("/library/metadata/78777", PlexIdentity.metadataPath("78777"))
        assertNull(PlexIdentity.metadataPath("0"))
        assertEquals("78777", PlexIdentity.metadataRatingKey("/library/metadata/78777"))
        assertNull(PlexIdentity.metadataRatingKey("/library/metadata/78777/extra"))
        assertNull(PlexIdentity.metadataRatingKey("/library/sections/1/all"))
        // Folder titles: 4096 UTF-8 bytes, 1024 UTF-16 units, clean text.
        assertTrue(PlexIdentity.folderTitleValid("Kids & Family"))
        assertTrue(PlexIdentity.folderTitleValid("   "))
        assertFalse(PlexIdentity.folderTitleValid("badtitle"))
        assertFalse(PlexIdentity.folderTitleValid("x".repeat(1025)))
        assertFalse(PlexIdentity.folderTitleValid("é".repeat(2049))) // 4098 bytes
    }

    @Test fun folderRequestParsing() {
        val list = PlexFolders.parse(obj("op" to t("list"), "runtime" to t(runtime)))!!
        assertEquals(PlexFolderOp.LIST, list.op)
        assertEquals(10, list.limit)
        val paged = PlexFolders.parse(obj("op" to t("list"), "runtime" to t(runtime), "limit" to n(5), "cursor" to t("c_1")))!!
        assertEquals(5, paged.limit); assertEquals("c_1", paged.cursor)
        val add = PlexFolders.parse(obj("runtime" to t(runtime), "context" to t("ctx-1"), "revision" to t("rev-1"),
            "op" to t("add"), "path" to t("/library/sections/16/all"), "title" to t("Children's films")))!!
        assertEquals(PlexFolderOp.ADD, add.op)
        assertEquals("/library/sections/16/all", add.path)
        assertEquals("Children's films", add.title)
        assertEquals("ctx-1", add.context); assertEquals("rev-1", add.revision)
        val remove = PlexFolders.parse(obj("runtime" to t(runtime), "context" to t("ctx-1"), "revision" to t("rev-1"),
            "op" to t("remove"), "path" to t("/library/metadata/9/children")))!!
        assertEquals(PlexFolderOp.REMOVE, remove.op)
        val clear = PlexFolders.parse(obj("runtime" to t(runtime), "context" to t("ctx-1"), "revision" to t("rev-1"), "op" to t("clear")))!!
        assertEquals(PlexFolderOp.CLEAR, clear.op)
        // Rejections.
        assertNull(PlexFolders.parse(obj("op" to t("list"), "runtime" to t(runtime), "limit" to n(11))))
        assertNull(PlexFolders.parse(obj("op" to t("list"), "runtime" to t(runtime), "limit" to n(0))))
        assertNull(PlexFolders.parse(obj("op" to t("list"), "runtime" to t(runtime), "extra" to n(1))))
        assertNull(PlexFolders.parse(obj("op" to t("add"), "runtime" to t(runtime), "context" to t("c"), "revision" to t("r"),
            "path" to t("/library/sections/16/all")))) // missing title
        assertNull(PlexFolders.parse(obj("op" to t("clear"), "runtime" to t(runtime), "context" to t("c"), "revision" to t("r"),
            "path" to t("/library/sections/16/all")))) // clear takes no path
        assertNull(PlexFolders.parse(obj("op" to t("remove"), "runtime" to t(runtime), "context" to t("c"), "revision" to t("r"),
            "path" to t("/tmp/elsewhere"))))
        assertNull(PlexFolders.parse(obj("op" to t("add"), "runtime" to t(runtime), "context" to t("c"), "revision" to t("r"),
            "path" to t("/library/sections/16/all"), "title" to t("x".repeat(5000)))))
        assertNull(PlexFolders.parse(obj("op" to t("bogus"), "runtime" to t(runtime))))
    }

    @Test fun folderReceipts() {
        val listReq = PlexFoldersRequest(PlexFolderOp.LIST, runtime)
        val ctx = obj("token" to t("ctx-1"), "provider" to t("plex"), "profile" to ProviderValue.nil)
        val item = obj("path" to t("/library/sections/16/all"), "title" to t("Children's films"))
        val list = obj("version" to n(1), "op" to t("list"), "runtime" to t(runtime), "context" to ctx,
            "revision" to t("rev-1"), "total" to n(1), "items" to arr(item), "max_items" to n(1000),
            "next_cursor" to ProviderValue.nil)
        assertTrue(PlexFolders.resultOk(list, true, listReq))
        // Empty first page consistent with total 0.
        val empty = ProviderValue.obj(list.properties + ("total" to n(0)) + ("items" to arr()))
        assertTrue(PlexFolders.resultOk(empty, true, listReq))
        // Non-empty items with total 0 fail; duplicate paths fail.
        val itemsNoTotal = ProviderValue.obj(empty.properties + ("items" to arr(item)))
        assertFalse(PlexFolders.resultOk(itemsNoTotal, true, listReq))
        val dup = ProviderValue.obj(list.properties + ("items" to arr(item, item)) + ("total" to n(2)))
        assertFalse(PlexFolders.resultOk(dup, true, listReq))
        // next_cursor rules: non-null requires a partial nonempty page and a new cursor.
        val partial = ProviderValue.obj(list.properties + ("items" to arr(item)) + ("total" to n(2)) + ("next_cursor" to t("c-2")))
        assertTrue(PlexFolders.resultOk(partial, true, listReq))
        val sameCursor = ProviderValue.obj(partial.properties + ("next_cursor" to t("c-1")))
        val cursorReq = PlexFoldersRequest(PlexFolderOp.LIST, runtime, cursor = "c-1")
        assertFalse(PlexFolders.resultOk(sameCursor, true, cursorReq))
        // First page without cursor must return everything.
        val truncatedFirst = ProviderValue.obj(list.properties + ("total" to n(2)))
        assertFalse(PlexFolders.resultOk(truncatedFirst, true, listReq))
        // Error envelope.
        val err = obj("version" to n(1), "op" to t("add"), "runtime" to t(runtime),
            "error" to t("no room"), "reason" to t("capacity_exceeded"))
        val addReq = PlexFoldersRequest(PlexFolderOp.ADD, runtime, "ctx-1", revision = "rev-1",
            path = "/library/sections/16/all", title = "Kids")
        assertTrue(PlexFolders.resultOk(err, false, addReq))
        assertFalse(PlexFolders.resultOk(err, false, listReq)) // capacity_exceeded is add-only
        assertFalse(PlexFolders.resultOk(obj("version" to n(1), "op" to t("add"), "runtime" to t(runtime),
            "error" to t("x"), "reason" to t("bogus")), false, addReq))
        // add receipt.
        val added = obj("version" to n(1), "op" to t("add"), "runtime" to t(runtime), "context" to ctx,
            "revision" to t("rev-2"), "total" to n(1), "changed" to b(true), "persisted" to b(true),
            "application" to obj("state" to t("deferred"), "reason" to t("next_catalogue")))
        assertTrue(PlexFolders.resultOk(added, true, addReq))
        val failed = ProviderValue.obj(added.properties + ("application" to obj("state" to t("failed"), "reason" to t("effect_failed"))))
        assertTrue(PlexFolders.resultOk(failed, true, addReq))
        val badApp = ProviderValue.obj(added.properties + ("application" to obj("state" to t("deferred"), "reason" to t("bogus"))))
        assertFalse(PlexFolders.resultOk(badApp, true, addReq))
        // clear requires total 0.
        val clearReq = PlexFoldersRequest(PlexFolderOp.CLEAR, runtime, "ctx-1", revision = "rev-1")
        val cleared = ProviderValue.obj(added.properties + ("op" to t("clear")) + ("total" to n(0)))
        assertTrue(PlexFolders.resultOk(cleared, true, clearReq))
        assertFalse(PlexFolders.resultOk(added, true, clearReq))
    }

    @Test fun playbackMimeAndCodec() {
        fun media(container: String, video: String = "", audio: String = "", extra: List<Pair<String, ProviderValue>> = emptyList()) =
            obj("container" to t(container), "videoCodec" to t(video), "audioCodec" to t(audio), *extra.toTypedArray())
        assertEquals("video/mp4", PlexPlaybackPolicy.mime(media("mp4", "h264")))
        assertEquals("video/webm", PlexPlaybackPolicy.mime(media("webm")))
        assertEquals("video/x-matroska", PlexPlaybackPolicy.mime(media("mkv")))
        assertEquals("audio/mpeg", PlexPlaybackPolicy.mime(media("mp3")))
        assertEquals("audio/flac", PlexPlaybackPolicy.mime(media("flac")))
        assertEquals("audio/mp4", PlexPlaybackPolicy.mime(media("m4a")))
        assertEquals("audio/ogg", PlexPlaybackPolicy.mime(media("opus")))
        assertEquals("application/octet-stream", PlexPlaybackPolicy.mime(media("xyz")))
        // Codec claims ride on the plan; a Part key is required for any plan.
        fun versioned(container: String, video: String, audio: String = "",
                      extra: List<Pair<String, ProviderValue>> = emptyList()) =
            obj("container" to t(container), "videoCodec" to t(video), "audioCodec" to t(audio),
                "Part" to arr(obj("key" to t("k1"))), *extra.toTypedArray())
        fun videoCodecOf(value: ProviderValue) =
            PlexPlaybackPolicy.plan(value, PlexPlaybackPolicy.Mode.ORIGINAL, Probe)?.videoCodec
        // h264 high10 profile drops the codec claim; hevc picks by bit depth.
        assertEquals("", videoCodecOf(versioned("mp4", "h264", extra = listOf("videoProfile" to t("High 10")))))
        assertEquals("hvc1.1.6.L123.B0", videoCodecOf(versioned("mp4", "hevc")))
        // hevc high bit depth is proven by a Part Stream, not the container profile.
        val hevc10 = versioned("mp4", "hevc", extra = listOf("Part" to arr(obj("key" to t("k1"),
            "Stream" to arr(obj("streamType" to n(1), "bitDepth" to n(10)))))))
        assertEquals("hvc1.2.4.L153.B0", videoCodecOf(hevc10))
        assertEquals("avc1.42E01E", videoCodecOf(versioned("mp4", "h264")))
        assertEquals("vp09.00.10.08", videoCodecOf(versioned("webm", "vp9")))
        assertEquals("av01.0.08M.08", videoCodecOf(versioned("mp4", "av1")))
    }

    private object Probe : PlexPlaybackPolicy.Ports {
        override fun path(key: String) = "/media/" + key
        override fun canPlayType(mime: String) = mime.contains("mp4") || mime.contains("webm")
    }

    @Test fun playbackPlanSelectsFirstUsablePart() {
        fun part(key: String) = obj("key" to t(key))
        fun mediaRow(container: String, codec: String, parts: List<ProviderValue>) =
            obj("container" to t(container), "videoCodec" to t(codec), "Part" to arr(*parts.toTypedArray()))
        // First usable candidate wins for ORIGINAL; AUTO prefers a direct stream.
        val single = mediaRow("mp4", "h264", listOf(part("p1")))
        val plan = PlexPlaybackPolicy.plan(arr(single), PlexPlaybackPolicy.Mode.ORIGINAL, Probe)!!
        assertEquals("/media/p1", plan.path)
        assertTrue(plan.direct)
        assertEquals(0, plan.mediaIndex)
        // AUTO with a supported codec is direct; unsupported falls back.
        val autoDirect = PlexPlaybackPolicy.plan(arr(single), PlexPlaybackPolicy.Mode.AUTO, Probe)!!
        assertTrue(autoDirect.direct)
        val bogus = mediaRow("xyz", "h264", listOf(part("p2")))
        val autoFallback = PlexPlaybackPolicy.plan(arr(bogus), PlexPlaybackPolicy.Mode.AUTO, Probe)!!
        assertFalse(autoFallback.direct)
        assertEquals("/media/p2", autoFallback.path)
        // Later parts are never consulted.
        val multi = mediaRow("mp4", "h264", listOf(part("first"), part("second")))
        assertEquals("/media/first", PlexPlaybackPolicy.plan(arr(multi), PlexPlaybackPolicy.Mode.ORIGINAL, Probe)!!.path)
        // No usable part yields null.
        assertNull(PlexPlaybackPolicy.plan(arr(mediaRow("mp4", "h264", emptyList())), PlexPlaybackPolicy.Mode.ORIGINAL, Probe))
        assertNull(PlexPlaybackPolicy.plan(ProviderValue.nil, PlexPlaybackPolicy.Mode.AUTO, Probe))
        // AUTO scans at most 32 media entries: a supported version at index 32
        // is never reached, so the unsupported fallback wins.
        val cappedRows = (0 until 40).map { index ->
            mediaRow(if (index < 32) "xyz" else "mp4", "h264", listOf(part("k$index")))
        }
        val capped = PlexPlaybackPolicy.plan(arr(*cappedRows.toTypedArray()), PlexPlaybackPolicy.Mode.AUTO, Probe)!!
        assertEquals(0, capped.mediaIndex)
        assertFalse(capped.direct)
        assertEquals("/media/k0", capped.path)
    }
}
