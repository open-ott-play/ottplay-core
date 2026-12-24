package play.ott.core

/**
 * Plex media-version playback selection only. Transport, decoder probes and
 * effects belong to the host. Media rows arrive as decoded ProviderValue
 * objects; [PlexPlaybackPorts.path] resolves a Part key and
 * [PlexPlaybackPorts.canPlayType] is the host codec probe.
 */
object PlexPlaybackPolicy {
    enum class Mode { AUTO, ORIGINAL, COMPATIBLE }

    interface Ports {
        /** Host URL/path resolution for a media Part key; null when unplayable. */
        fun path(key: String): String?
        /** Host `canPlayType` probe on the full codecs parameter. */
        fun canPlayType(mime: String): Boolean
    }

    data class Plan(
        val direct: Boolean,
        val mediaIndex: Int,
        val mime: String,
        val path: String,
        val videoCodec: String,
        val media: ProviderValue,
    )

    private fun rows(value: ProviderValue): List<ProviderValue> = when {
        value.isArray -> value.elements
        value.isObject -> listOf(value)
        else -> emptyList()
    }

    private fun highDepthProfile(value: String): Boolean {
        // ^\s*high[ _-]*10(?:[ _-]|$) case-insensitive, without a runtime regex.
        var at = 0
        while (at < value.length && CoreText.space(value[at])) at++
        if (!value.regionMatches(at, "high", 0, 4, ignoreCase = true)) return false
        at += 4
        while (at < value.length && value[at] in " _-".toCharArray()) at++
        if (!value.regionMatches(at, "10", 0, 2, ignoreCase = true)) return false
        at += 2
        return at == value.length || value[at] in " _-".toCharArray()
    }

    private fun highDepth(media: ProviderValue, avc: Boolean): Boolean {
        val part = rows(media["Part"]).firstOrNull()
        if (avc && highDepthProfile(media["videoProfile"].scalar)) return true
        return rows(part?.get("Stream") ?: ProviderValue.missing).any { stream ->
            stream.isObject && stream["streamType"].number() == 1.0 &&
                (stream["bitDepth"].number() > 8.0 ||
                    (avc && highDepthProfile(stream["profile"].scalar)))
        }
    }

    private fun codec(media: ProviderValue, video: Boolean): String {
        val name = (if (video) media["videoCodec"] else media["audioCodec"]).scalar.lowercase()
        if (video) return when (name) {
            "h264" -> if (highDepth(media, true)) "" else "avc1.42E01E"
            "hevc", "h265" -> if (highDepth(media, false)) "hvc1.2.4.L153.B0" else "hvc1.1.6.L123.B0"
            "vp9" -> "vp09.00.10.08"
            "vp8" -> "vp8"
            "av1" -> "av01.0.08M.08"
            else -> ""
        }
        return when (name) {
            "aac" -> "mp4a.40.2"
            "mp3" -> "mp3"
            "opus", "vorbis", "flac" -> name
            else -> ""
        }
    }

    fun mime(media: ProviderValue): String = when (media["container"].scalar.lowercase()) {
        "mp4", "m4v", "mov" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        else -> "application/octet-stream"
    }

    private fun supported(media: ProviderValue, ports: Ports): Boolean {
        val type = mime(media)
        if (type == "application/octet-stream" || type == "video/x-matroska") return false
        val video = codec(media, true)
        val audio = codec(media, false)
        if ((video.isEmpty() && media["videoCodec"].truthy()) ||
            (audio.isEmpty() && media["audioCodec"].truthy()) || (video.isEmpty() && audio.isEmpty())) return false
        return try {
            ports.canPlayType(type + "; codecs=\"" + listOf(video, audio).filter { it.isNotEmpty() }.joinToString(",") + "\"")
        } catch (_: Throwable) { false }
    }

    /**
     * Media entries are alternate versions; Part entries are consecutive pieces.
     * Never skip to a later Part or optimize across a multipart presentation.
     * The first usable candidate is the fallback; AUTO returns the first direct
     * (host-supported) plan, ORIGINAL/COMPATIBLE stop at the first usable part.
     */
    fun plan(values: ProviderValue, mode: Mode, ports: Ports): Plan? {
        val media = rows(values)
        var fallback: Plan? = null
        for (index in 0 until minOf(media.size, 32)) {
            val candidate = media[index]
            if (!candidate.isObject) continue
            val parts = rows(candidate["Part"])
            val part = parts.firstOrNull()
            val key = part?.get("key")
            val path = key?.takeIf { it.kind == ProviderValueKind.TEXT || it.kind == ProviderValueKind.NUMBER ||
                it.kind == ProviderValueKind.BOOLEAN }
                ?.let { ports.path(it.scalar)?.takeIf(String::isNotEmpty) } ?: continue
            if (fallback != null && (parts.size != 1 || !candidate["videoCodec"].truthy())) continue
            val direct = mode == Mode.ORIGINAL || !candidate["videoCodec"].truthy() ||
                (mode == Mode.AUTO && supported(candidate, ports))
            val value = Plan(direct, index, mime(candidate), path, codec(candidate, true), candidate)
            if (fallback == null) fallback = value
            if (direct || mode != Mode.AUTO || parts.size != 1) return value
        }
        return fallback
    }
}
