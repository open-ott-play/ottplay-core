package play.ott.core

import kotlin.math.ceil

/** Explicit live hls.js tolerances instead of version-dependent defaults. */
data class LiveHlsParams(
    val manifestLoadingTimeOut: Int = 15000,
    val levelLoadingTimeOut: Int = 20000,
    val fragLoadingTimeOut: Int = 25000,
    val maxBufferHole: Double = 0.5,
    val nudgeOffset: Double = 0.2,
    val nudgeMaxRetry: Int = 5,
    val highBufferWatchdogPeriod: Int = 3,
)

/**
 * Shared live HLS start/resync policy extracted from the browser player.
 *
 * A live provider may restart its encoder: the playlist freezes, empties or rewinds
 * its media sequence. The policy keeps live playback deterministic across clients:
 * explicit sync distance, bounded unchanged-playlist refresh, bounded playlist
 * nudges before reset, a per-incident live-reset budget and native live decode
 * re-attachment. Transport, timers and decoder handles stay with the host.
 */
object LiveHlsPolicy {
    const val MAX_LATENCY_DURATION_COUNT = 4
    /** Startup before the first frame tolerates roughly 16 seconds of target durations. */
    const val STARTUP_PLAYLIST_REFRESH = 4
    const val STARTUP_TARGET_SECONDS = 16.0
    const val MIN_UNCHANGED_REFRESH = 4
    const val MAX_UNCHANGED_REFRESH = 12
    const val DEFAULT_UNCHANGED_REFRESH = 8
    const val NUDGE_TICK_MS = 2000
    const val NUDGE_LIMIT_SHOWN = 6
    const val NUDGE_LIMIT_BEFORE_FRAME = 10
    const val MAX_LIVE_RESETS = 3
    const val HEALTHY_PLAYBACK_SECONDS = 30.0

    /** Only live HLS streams use the live policy; native files and VOD keep theirs. */
    fun liveHls(live: Boolean, useHls: Boolean, nativeFile: Boolean): Boolean =
        live && useHls && !nativeFile

    /** A stream is archive when a positive offset or playType was requested. */
    fun isArchive(position: Double?, playType: Int?): Boolean =
        (position != null && position.isFinite() && position > 0) || (playType != null && playType > 0)

    /** Settle two target durations behind the edge, or one after a native edge frame. */
    fun syncDurationCount(frameShown: Boolean): Int = if (frameShown) 1 else 2

    /** Bound how far live latency may drift from the sync distance. */
    fun maxLatencyDurationCount(): Int = MAX_LATENCY_DURATION_COUNT

    /**
     * Unchanged-playlist threshold. After the first frame a fixed 4 target durations
     * is enough; before it a slow proxy may legitimately repeat the live playlist
     * while the decoder warms up, so allow about 16 seconds clamped to 4..12.
     */
    fun unchangedPlaylistLimit(targetDuration: Double, frameShown: Boolean): Int {
        if (frameShown) return STARTUP_PLAYLIST_REFRESH
        if (!targetDuration.isFinite() || targetDuration <= 0) return DEFAULT_UNCHANGED_REFRESH
        return ceil(STARTUP_TARGET_SECONDS / targetDuration).toInt()
            .coerceIn(MIN_UNCHANGED_REFRESH, MAX_UNCHANGED_REFRESH)
    }

    fun params(): LiveHlsParams = LiveHlsParams()

    /** Empty or unparsable live playlists recreate the engine at the live edge. */
    fun resetTrigger(detail: String, liveHls: Boolean): Boolean =
        liveHls && (detail == "levelParsingError" || detail == "levelEmptyError")

    /** A native live decoder reclaimed by standby re-attaches like a live reset. */
    fun nativeLiveDecodeReset(kind: String, live: Boolean, nativeMode: Boolean): Boolean =
        kind == "live-reset" || (kind == "decode" && live && nativeMode)

    fun nudgeLimit(frameShown: Boolean): Int =
        if (frameShown) NUDGE_LIMIT_SHOWN else NUDGE_LIMIT_BEFORE_FRAME

    /** Reset on a bounded grace exhaustion or when the buffer runs dry. */
    fun playlistResetRequired(nudges: Int, frameShown: Boolean, bufferDry: Boolean): Boolean =
        nudges >= nudgeLimit(frameShown) || bufferDry
}

/**
 * Per-incident live reset budget. Elapsed time is not health: only advancing playback
 * renews the budget, and a rewind or new engine timeline re-baselines instead of
 * subtracting. Allowed resets: 3 per incident, renewed after 30s of advancing media.
 */
class LiveHlsResetBudget(
    private val maxResets: Int = LiveHlsPolicy.MAX_LIVE_RESETS,
    private val healthyPlayback: Double = LiveHlsPolicy.HEALTHY_PLAYBACK_SECONDS,
) {
    private var resetCount = 0
    private var played = 0.0
    private var position: Double? = null

    init {
        require(maxResets > 0) { "Live reset budget must be positive" }
        require(healthyPlayback > 0 && healthyPlayback.isFinite()) { "Healthy playback window must be positive" }
    }

    fun resets(): Int = resetCount
    fun playedSeconds(): Double = played

    /** Samples one valid decoder position; non-advancing positions do not add health. */
    fun sample(current: Double) {
        if (!current.isFinite()) return
        val previous = position
        if (previous != null && current >= previous) played += current - previous
        position = current
    }

    /** Re-baselines after a new engine timeline without changing accrued health. */
    fun rebaseline() {
        position = null
    }

    /** Admits one live reset, renewing the budget after a healthy playback window. */
    fun admit(): Boolean {
        if (played >= healthyPlayback) {
            resetCount = 0
            played = 0.0
        }
        if (resetCount >= maxResets) return false
        resetCount++
        return true
    }

    fun reset() {
        resetCount = 0
        played = 0.0
        position = null
    }
}

/**
 * Bounded grace for an unchanged live playlist. Each 2000ms tick reloads only the
 * playlist; after a shown frame 6 nudges are allowed (10 before the first frame),
 * and a dry buffer resets immediately. [step] returns "nudge", "reset" or "idle".
 */
class LivePlaylistGrace {
    private var count = -1

    fun begin() {
        count = 0
    }

    fun cancel() {
        count = -1
    }

    fun tracking(): Boolean = count >= 0

    fun nudges(): Int = count

    fun limit(frameShown: Boolean): Int = LiveHlsPolicy.nudgeLimit(frameShown)

    fun step(frameShown: Boolean, bufferDry: Boolean): String {
        if (count < 0) return "idle"
        if (LiveHlsPolicy.playlistResetRequired(count, frameShown, bufferDry)) {
            count = -1
            return "reset"
        }
        count++
        return "nudge"
    }
}
