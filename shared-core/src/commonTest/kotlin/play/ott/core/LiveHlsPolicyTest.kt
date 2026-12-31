package play.ott.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveHlsPolicyTest {
    @Test fun onlyLiveHlsStreamsUseTheLivePolicy() {
        assertTrue(LiveHlsPolicy.liveHls(live = true, useHls = true, nativeFile = false))
        assertFalse(LiveHlsPolicy.liveHls(live = true, useHls = false, nativeFile = false))
        assertFalse(LiveHlsPolicy.liveHls(live = false, useHls = true, nativeFile = false))
        assertFalse(LiveHlsPolicy.liveHls(live = true, useHls = true, nativeFile = true))
    }

    @Test fun archiveIsOnlyAPositiveOffsetOrPlayType() {
        assertFalse(LiveHlsPolicy.isArchive(null, null))
        assertFalse(LiveHlsPolicy.isArchive(0.0, 0))
        assertFalse(LiveHlsPolicy.isArchive(-1.0, 0))
        assertFalse(LiveHlsPolicy.isArchive(Double.NaN, null))
        assertFalse(LiveHlsPolicy.isArchive(Double.POSITIVE_INFINITY, null))
        assertTrue(LiveHlsPolicy.isArchive(0.5, null))
        assertTrue(LiveHlsPolicy.isArchive(null, 1))
        assertTrue(LiveHlsPolicy.isArchive(0.0, 2))
    }

    @Test fun syncAndLatencyBoundsAreDeterministic() {
        assertEquals(2, LiveHlsPolicy.syncDurationCount(frameShown = false))
        assertEquals(1, LiveHlsPolicy.syncDurationCount(frameShown = true))
        assertEquals(4, LiveHlsPolicy.maxLatencyDurationCount())
        assertEquals(4, LiveHlsPolicy.MAX_LATENCY_DURATION_COUNT)
    }

    @Test fun unchangedPlaylistLimitRefreshesFastAfterTheFirstFrame() {
        assertEquals(4, LiveHlsPolicy.unchangedPlaylistLimit(2.0, frameShown = true))
        assertEquals(4, LiveHlsPolicy.unchangedPlaylistLimit(0.5, frameShown = true))
        assertEquals(4, LiveHlsPolicy.unchangedPlaylistLimit(Double.NaN, frameShown = true))
        assertEquals(8, LiveHlsPolicy.unchangedPlaylistLimit(2.0, frameShown = false))
        assertEquals(6, LiveHlsPolicy.unchangedPlaylistLimit(3.0, frameShown = false))
        assertEquals(4, LiveHlsPolicy.unchangedPlaylistLimit(4.0, frameShown = false))
        assertEquals(4, LiveHlsPolicy.unchangedPlaylistLimit(5.0, frameShown = false))
        assertEquals(12, LiveHlsPolicy.unchangedPlaylistLimit(1.0, frameShown = false))
        assertEquals(12, LiveHlsPolicy.unchangedPlaylistLimit(0.5, frameShown = false))
        assertEquals(8, LiveHlsPolicy.unchangedPlaylistLimit(0.0, frameShown = false))
        assertEquals(8, LiveHlsPolicy.unchangedPlaylistLimit(-2.0, frameShown = false))
        assertEquals(8, LiveHlsPolicy.unchangedPlaylistLimit(Double.NaN, frameShown = false))
        assertEquals(8, LiveHlsPolicy.DEFAULT_UNCHANGED_REFRESH)
        assertEquals(16.0, LiveHlsPolicy.STARTUP_TARGET_SECONDS)
    }

    @Test fun explicitParamsReplaceEngineDefaults() {
        val params = LiveHlsPolicy.params()
        assertEquals(15000, params.manifestLoadingTimeOut)
        assertEquals(20000, params.levelLoadingTimeOut)
        assertEquals(25000, params.fragLoadingTimeOut)
        assertEquals(0.5, params.maxBufferHole)
        assertEquals(0.2, params.nudgeOffset)
        assertEquals(5, params.nudgeMaxRetry)
        assertEquals(3, params.highBufferWatchdogPeriod)
    }

    @Test fun resetTriggersAndNativeDecodeAttachment() {
        assertTrue(LiveHlsPolicy.resetTrigger("levelParsingError", liveHls = true))
        assertTrue(LiveHlsPolicy.resetTrigger("levelEmptyError", liveHls = true))
        assertFalse(LiveHlsPolicy.resetTrigger("levelParsingError", liveHls = false))
        assertFalse(LiveHlsPolicy.resetTrigger("fragParsingError", liveHls = true))
        assertTrue(LiveHlsPolicy.nativeLiveDecodeReset("live-reset", live = false, nativeMode = false))
        assertTrue(LiveHlsPolicy.nativeLiveDecodeReset("decode", live = true, nativeMode = true))
        assertFalse(LiveHlsPolicy.nativeLiveDecodeReset("decode", live = true, nativeMode = false))
        assertFalse(LiveHlsPolicy.nativeLiveDecodeReset("decode", live = false, nativeMode = true))
        assertFalse(LiveHlsPolicy.nativeLiveDecodeReset("detach", live = true, nativeMode = true))
    }

    @Test fun boundedNudgesResetOnExhaustionOrDryBuffer() {
        assertEquals(6, LiveHlsPolicy.nudgeLimit(frameShown = true))
        assertEquals(10, LiveHlsPolicy.nudgeLimit(frameShown = false))
        assertFalse(LiveHlsPolicy.playlistResetRequired(5, frameShown = true, bufferDry = false))
        assertTrue(LiveHlsPolicy.playlistResetRequired(6, frameShown = true, bufferDry = false))
        assertFalse(LiveHlsPolicy.playlistResetRequired(9, frameShown = false, bufferDry = false))
        assertTrue(LiveHlsPolicy.playlistResetRequired(10, frameShown = false, bufferDry = false))
        assertTrue(LiveHlsPolicy.playlistResetRequired(0, frameShown = false, bufferDry = true))
    }

    @Test fun resetBudgetAllowsThreePerIncidentThenRefuses() {
        val budget = LiveHlsResetBudget()
        assertTrue(budget.admit())
        assertTrue(budget.admit())
        assertTrue(budget.admit())
        assertFalse(budget.admit())
        assertEquals(3, budget.resets())
        assertFalse(budget.admit(), "elapsed time without advancing playback never renews")
        budget.reset()
        assertEquals(0, budget.resets())
        assertEquals(0.0, budget.playedSeconds())
    }

    @Test fun resetBudgetRenewsOnlyAfterHealthyAdvancingPlayback() {
        val budget = LiveHlsResetBudget()
        assertTrue(budget.admit())
        budget.sample(0.0)
        budget.sample(15.0)
        budget.sample(30.0)
        assertEquals(30.0, budget.playedSeconds())
        assertTrue(budget.admit(), "30s of advancing playback renews the budget")
        assertEquals(1, budget.resets())
        assertEquals(0.0, budget.playedSeconds())
        assertTrue(budget.admit())
        assertTrue(budget.admit())
        assertFalse(budget.admit())
        val strict = LiveHlsResetBudget(maxResets = 1, healthyPlayback = 10.0)
        assertTrue(strict.admit())
        assertFalse(strict.admit())
        strict.sample(0.0)
        strict.sample(10.0)
        assertTrue(strict.admit())
        assertEquals(1, strict.resets())
    }

    @Test fun rewindAndRebaselineNeverCountAsHealth() {
        val budget = LiveHlsResetBudget()
        budget.sample(100.0)
        budget.sample(90.0)
        assertEquals(0.0, budget.playedSeconds())
        budget.sample(95.0)
        assertEquals(5.0, budget.playedSeconds())
        budget.rebaseline()
        budget.sample(10.0)
        assertEquals(5.0, budget.playedSeconds(), "a new engine timeline starts a fresh baseline")
        budget.sample(20.0)
        assertEquals(15.0, budget.playedSeconds())
        budget.sample(Double.NaN)
        assertEquals(15.0, budget.playedSeconds())
        budget.sample(20.0)
        assertEquals(15.0, budget.playedSeconds())
    }

    @Test fun invalidResetBudgetArgumentsAreRejected() {
        assertFailsWith<IllegalArgumentException> { LiveHlsResetBudget(maxResets = 0) }
        assertFailsWith<IllegalArgumentException> { LiveHlsResetBudget(maxResets = -1) }
        assertFailsWith<IllegalArgumentException> { LiveHlsResetBudget(healthyPlayback = 0.0) }
        assertFailsWith<IllegalArgumentException> { LiveHlsResetBudget(healthyPlayback = Double.NaN) }
    }

    @Test fun graceCountsSixShownNudgesThenResets() {
        val grace = LivePlaylistGrace()
        assertFalse(grace.tracking())
        assertEquals("idle", grace.step(frameShown = true, bufferDry = false))
        grace.begin()
        assertTrue(grace.tracking())
        assertEquals(0, grace.nudges())
        assertEquals(6, grace.limit(frameShown = true))
        assertEquals(10, grace.limit(frameShown = false))
        for (expected in 1..6) {
            assertEquals("nudge", grace.step(frameShown = true, bufferDry = false))
            assertEquals(expected, grace.nudges())
        }
        assertEquals("reset", grace.step(frameShown = true, bufferDry = false))
        assertFalse(grace.tracking())
        assertEquals("idle", grace.step(frameShown = true, bufferDry = false))
        grace.begin()
        assertEquals(0, grace.nudges(), "a fresh begin restarts the grace count")
    }

    @Test fun graceAllowsTenNudgesBeforeTheFirstFrame() {
        val grace = LivePlaylistGrace()
        grace.begin()
        for (expected in 1..10) {
            assertEquals("nudge", grace.step(frameShown = false, bufferDry = false))
            assertEquals(expected, grace.nudges())
        }
        assertEquals("reset", grace.step(frameShown = false, bufferDry = false))
        assertFalse(grace.tracking())
    }

    @Test fun dryBufferResetsImmediatelyAndCancelStopsTracking() {
        val grace = LivePlaylistGrace()
        grace.begin()
        assertEquals("reset", grace.step(frameShown = false, bufferDry = true))
        assertTrue(!grace.tracking())
        grace.begin()
        assertEquals("nudge", grace.step(frameShown = true, bufferDry = false))
        grace.cancel()
        assertFalse(grace.tracking())
        assertEquals("idle", grace.step(frameShown = true, bufferDry = false))
        assertEquals(2000, LiveHlsPolicy.NUDGE_TICK_MS)
    }
}
