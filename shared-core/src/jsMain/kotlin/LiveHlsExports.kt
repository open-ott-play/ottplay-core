@file:OptIn(ExperimentalJsExport::class)

import play.ott.core.LiveHlsPolicy

@JsExport fun liveHls(live: Boolean, useHls: Boolean, nativeFile: Boolean): Boolean =
    LiveHlsPolicy.liveHls(live, useHls, nativeFile)

@JsExport fun liveHlsArchive(position: Double?, playType: Int?): Boolean =
    LiveHlsPolicy.isArchive(position, playType)

@JsExport fun liveHlsSyncDurationCount(frameShown: Boolean): Int =
    LiveHlsPolicy.syncDurationCount(frameShown)

@JsExport fun liveHlsMaxLatencyDurationCount(): Int = LiveHlsPolicy.maxLatencyDurationCount()

@JsExport fun liveHlsUnchangedPlaylistLimit(targetDuration: Double, frameShown: Boolean): Int =
    LiveHlsPolicy.unchangedPlaylistLimit(targetDuration, frameShown)

@JsExport fun liveHlsParams(): dynamic {
    val params = LiveHlsPolicy.params()
    val row: dynamic = js("({})")
    row.manifestLoadingTimeOut = params.manifestLoadingTimeOut
    row.levelLoadingTimeOut = params.levelLoadingTimeOut
    row.fragLoadingTimeOut = params.fragLoadingTimeOut
    row.maxBufferHole = params.maxBufferHole
    row.nudgeOffset = params.nudgeOffset
    row.nudgeMaxRetry = params.nudgeMaxRetry
    row.highBufferWatchdogPeriod = params.highBufferWatchdogPeriod
    return row
}

@JsExport fun liveHlsResetTrigger(detail: String, live: Boolean): Boolean =
    LiveHlsPolicy.resetTrigger(detail, live)

@JsExport fun liveHlsNativeDecodeReset(kind: String, live: Boolean, nativeMode: Boolean): Boolean =
    LiveHlsPolicy.nativeLiveDecodeReset(kind, live, nativeMode)

@JsExport fun liveHlsNudgeLimit(frameShown: Boolean): Int = LiveHlsPolicy.nudgeLimit(frameShown)

@JsExport fun liveHlsPlaylistResetRequired(nudges: Int, frameShown: Boolean, bufferDry: Boolean): Boolean =
    LiveHlsPolicy.playlistResetRequired(nudges, frameShown, bufferDry)

@JsExport fun liveHlsNudgeTickMs(): Int = LiveHlsPolicy.NUDGE_TICK_MS

/** Per-incident live reset budget; JS passes explicit limits for deterministic hosts. */
@JsExport
class LiveHlsResetBudget(maxResets: Int = LiveHlsPolicy.MAX_LIVE_RESETS, healthyPlayback: Double = LiveHlsPolicy.HEALTHY_PLAYBACK_SECONDS) {
    private val core = play.ott.core.LiveHlsResetBudget(maxResets, healthyPlayback)
    fun resets(): Int = core.resets()
    fun playedSeconds(): Double = core.playedSeconds()
    fun sample(position: Double) = core.sample(position)
    fun rebaseline() = core.rebaseline()
    fun admit(): Boolean = core.admit()
    fun reset() = core.reset()
}

/** Bounded grace tracker for an unchanged live playlist. */
@JsExport
class LivePlaylistGrace {
    private val core = play.ott.core.LivePlaylistGrace()
    fun begin() = core.begin()
    fun cancel() = core.cancel()
    fun tracking(): Boolean = core.tracking()
    fun nudges(): Int = core.nudges()
    fun limit(frameShown: Boolean): Int = core.limit(frameShown)
    fun step(frameShown: Boolean, bufferDry: Boolean): String = core.step(frameShown, bufferDry)
}
