package ch.snapper.android.features.live

import ch.snapper.android.features.live.LiveConnectionStatus.AUTHENTICATING
import ch.snapper.android.features.live.LiveConnectionStatus.CONNECTING
import ch.snapper.android.features.live.LiveConnectionStatus.FAILED
import ch.snapper.android.features.live.LiveConnectionStatus.RECONNECTING
import ch.snapper.android.features.live.LiveConnectionStatus.STOPPED
import ch.snapper.android.features.live.LiveConnectionStatus.SUBSCRIBED
import ch.snapper.android.features.live.MarketStreamState.DISCONNECTED
import ch.snapper.android.features.live.MarketStreamState.LIVE
import ch.snapper.android.features.live.MarketStreamState.STALE
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MarketStreamTest {
    private val stale = MarketStream.STALE_AFTER_MILLIS
    private val waiting = MarketStreamState.RECONNECTING

    private var sequence = 0L

    /** A fresh (never seen) frame from one publisher on one topic. */
    private fun MarketStreamMonitor.frame() = message("publisher", "market.venue.BTC.ticks", ++sequence)

    private fun TestScope.monitor() = MarketStreamMonitor(backgroundScope, elapsedMillis = { testScheduler.currentTime })

    private fun derive(status: LiveConnectionStatus, requested: Boolean = true, subscribed: Boolean = false,
        delivered: Boolean = false, stale: Boolean = false, denied: Boolean = false) =
        MarketStream.derive(status, requested, subscribed, delivered, stale, denied)

    @Test fun derivationCoversEveryConnectionStatus() {
        assertEquals(LIVE, derive(SUBSCRIBED, subscribed = true, delivered = true))
        // An acknowledged subscription is not live until its first accepted frame.
        assertEquals(waiting, derive(SUBSCRIBED, subscribed = true))
        assertEquals(STALE, derive(SUBSCRIBED, subscribed = true, stale = true))
        assertEquals(STALE, derive(SUBSCRIBED, subscribed = true, delivered = true, stale = true))
        // A re-authentication keeps the socket and its subscription.
        assertEquals(LIVE, derive(AUTHENTICATING, subscribed = true, delivered = true))
        listOf(CONNECTING, AUTHENTICATING, RECONNECTING).forEach { assertEquals(waiting, derive(it)) }
        // Subscribed without the market topics (denied), or holding an all-topics denial during reconnect attempts.
        assertEquals(DISCONNECTED, derive(SUBSCRIBED))
        listOf(CONNECTING, AUTHENTICATING, RECONNECTING).forEach { assertEquals(DISCONNECTED, derive(it, denied = true)) }
        assertEquals(DISCONNECTED, derive(STOPPED))
        assertEquals(DISCONNECTED, derive(FAILED))
        // A socket that does not ask for the selected market (event topics only, or no market selected).
        LiveConnectionStatus.entries.forEach { assertEquals(DISCONNECTED, derive(it, requested = false)) }
    }

    @Test fun connectFirstFrameSilenceCloseBackoffAndLiveAgain() = runTest {
        val stream = monitor()
        assertEquals(DISCONNECTED, stream.state.value)
        stream.connection(CONNECTING, true, false)
        assertEquals(waiting, stream.state.value)
        stream.connection(AUTHENTICATING, true, false)
        assertEquals(waiting, stream.state.value)

        // The acknowledgement starts the stale clock but is not data.
        stream.connection(SUBSCRIBED, true, true)
        assertEquals(waiting, stream.state.value)
        advanceTimeBy(10_000); stream.frame()
        assertEquals(LIVE, stream.state.value)

        // Messages keep it live past the threshold measured from the acknowledgement.
        advanceTimeBy(20_000); stream.frame()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(LIVE, stream.state.value)

        // Silence: stale exactly one threshold after the last message, not before.
        advanceTimeBy(stale - 10_000 - 1); runCurrent()
        assertEquals(LIVE, stream.state.value)
        advanceTimeBy(1); runCurrent()
        assertEquals(STALE, stream.state.value)

        stream.frame()
        assertEquals(LIVE, stream.state.value)

        // Close: the connection enters its backoff, then retries the market topics.
        stream.connection(RECONNECTING, true, false)
        assertEquals(waiting, stream.state.value)
        stream.frame()
        advanceTimeBy(stale * 3); runCurrent()
        assertEquals(waiting, stream.state.value)
        stream.connection(CONNECTING, true, false); stream.connection(AUTHENTICATING, true, false)
        assertEquals(waiting, stream.state.value)

        // A new subscription needs its own first frame.
        stream.connection(SUBSCRIBED, true, true)
        assertEquals(waiting, stream.state.value)
        stream.frame()
        assertEquals(LIVE, stream.state.value)

        stream.connection(STOPPED, false, false)
        assertEquals(DISCONNECTED, stream.state.value)
        advanceTimeBy(stale * 2); runCurrent()
        assertEquals(DISCONNECTED, stream.state.value)
    }

    @Test fun anAcknowledgementWithoutDataGoesStaleOnTheThreshold() = runTest {
        val stream = monitor()
        stream.connection(SUBSCRIBED, true, true)
        advanceTimeBy(stale - 1); runCurrent()
        assertEquals(waiting, stream.state.value)
        advanceTimeBy(1); runCurrent()
        assertEquals(STALE, stream.state.value)
        advanceTimeBy(stale * 10); runCurrent()
        assertEquals(STALE, stream.state.value)
        stream.frame()
        assertEquals(LIVE, stream.state.value)
    }

    @Test fun reauthenticationKeepsTheStreamLiveAndExhaustedRetriesAreDisconnected() = runTest {
        val stream = monitor()
        stream.connection(SUBSCRIBED, true, true); stream.frame()
        stream.connection(AUTHENTICATING, true, true)
        assertEquals(LIVE, stream.state.value)
        stream.connection(SUBSCRIBED, true, true)
        assertEquals(LIVE, stream.state.value)
        stream.connection(RECONNECTING, true, false)
        assertEquals(waiting, stream.state.value)
        stream.connection(FAILED, true, false)
        assertEquals(DISCONNECTED, stream.state.value)
    }

    @Test fun aTokenRenewalIsNotAConnectionAttempt() = runTest {
        val stream = monitor()
        // Market topics denied: Offline, and a renewal on that acknowledged socket keeps it Offline.
        stream.connection(CONNECTING, true, false); stream.connection(AUTHENTICATING, true, false)
        assertEquals(waiting, stream.state.value)
        stream.connection(SUBSCRIBED, true, false)
        assertEquals(DISCONNECTED, stream.state.value)
        stream.connection(AUTHENTICATING, true, false)
        assertEquals(DISCONNECTED, stream.state.value)
        stream.connection(SUBSCRIBED, true, false)
        assertEquals(DISCONNECTED, stream.state.value)
        // After a drop, the next attempt's initial authentication is an attempt again.
        stream.connection(RECONNECTING, true, false); stream.connection(CONNECTING, true, false)
        stream.connection(AUTHENTICATING, true, false)
        assertEquals(waiting, stream.state.value)
    }

    @Test fun replaysPerPublisherAndTopicNeverReviveAStaleStream() = runTest {
        val stream = monitor()
        val ticks = "market.venue.BTC.ticks"; val candles = "market.venue.BTC.candles.1m"
        stream.connection(SUBSCRIBED, true, true)
        stream.message("a", ticks, 5)
        assertEquals(LIVE, stream.state.value)
        advanceTimeBy(stale); runCurrent()
        assertEquals(STALE, stream.state.value)
        stream.message("a", ticks, 5); stream.message("a", ticks, 4)
        assertEquals(STALE, stream.state.value)
        // Watermarks are per (publisher, topic): the same sequence on another topic or from another publisher is new.
        stream.message("a", candles, 5)
        assertEquals(LIVE, stream.state.value)
        advanceTimeBy(stale); runCurrent()
        stream.message("b", ticks, 1)
        assertEquals(LIVE, stream.state.value)
        advanceTimeBy(stale); runCurrent()
        // A re-authentication keeps the subscription and its watermarks.
        stream.connection(AUTHENTICATING, true, true); stream.connection(SUBSCRIBED, true, true)
        stream.message("b", ticks, 1)
        assertEquals(STALE, stream.state.value)
        // A replaced subscription starts from none: its first frame counts even with an old sequence.
        stream.connection(RECONNECTING, true, false); stream.connection(SUBSCRIBED, true, true)
        assertEquals(waiting, stream.state.value)
        stream.message("a", ticks, 1)
        assertEquals(LIVE, stream.state.value)
    }

    @Test fun manyPublishersNeverEvictAWatermarkSoReplaysStayStaleAndNewPublishersCount() = runTest {
        val stream = monitor()
        val ticks = "market.venue.BTC.ticks"
        stream.connection(SUBSCRIBED, true, true)
        stream.message("p0", ticks, 7)
        (1..500).forEach { stream.message("p$it", ticks, 1) }
        advanceTimeBy(stale); runCurrent()
        assertEquals(STALE, stream.state.value)
        stream.message("p0", ticks, 7); stream.message("p250", ticks, 1)
        assertEquals(STALE, stream.state.value)
        stream.message("fresh", ticks, 1)
        assertEquals(LIVE, stream.state.value)
    }

    @Test fun eventOnlyRetriesNeverShowTheMarketReconnecting() = runTest {
        val stream = monitor()
        listOf(CONNECTING, AUTHENTICATING, SUBSCRIBED, RECONNECTING, CONNECTING).forEach { status ->
            stream.connection(status, false, false)
            assertEquals(DISCONNECTED, stream.state.value)
        }
    }

    @Test fun allTopicsDenialShowsOfflineAcrossRetriesUntilLaterAckRecovers() = runTest {
        val stream = monitor()
        stream.connection(CONNECTING, true, false)
        assertEquals(waiting, stream.state.value)
        stream.connection(AUTHENTICATING, true, false)
        assertEquals(waiting, stream.state.value)

        // All topics denied: Offline through backoff and subsequent reconnect attempts until a later ack arrives.
        stream.denied()
        assertEquals(DISCONNECTED, stream.state.value)
        listOf(RECONNECTING, CONNECTING, AUTHENTICATING, RECONNECTING, CONNECTING, AUTHENTICATING).forEach { status ->
            stream.connection(status, true, false)
            assertEquals(DISCONNECTED, stream.state.value)
        }

        // Acknowledged with market topics: recovers to RECONNECTING, then LIVE on the first frame.
        stream.connection(SUBSCRIBED, true, true)
        assertEquals(waiting, stream.state.value)
        stream.frame()
        assertEquals(LIVE, stream.state.value)

        // A later drop on the recovered stream shows RECONNECTING as usual.
        stream.connection(RECONNECTING, true, false)
        assertEquals(waiting, stream.state.value)
    }

    @Test fun allTopicsDenialClearedByNonMarketAckOrStop() = runTest {
        val stream = monitor()
        stream.connection(CONNECTING, true, false)
        stream.denied()
        assertEquals(DISCONNECTED, stream.state.value)

        // Partial ack without market topics clears the all-topics denial while keeping the dot Offline.
        stream.connection(SUBSCRIBED, true, false)
        assertEquals(DISCONNECTED, stream.state.value)
        stream.connection(RECONNECTING, true, false)
        assertEquals(waiting, stream.state.value)

        // Stopping a denied connection clears the denial for the replacement connection.
        stream.denied()
        assertEquals(DISCONNECTED, stream.state.value)
        stream.connection(STOPPED, false, false)
        assertEquals(DISCONNECTED, stream.state.value)
        stream.connection(CONNECTING, true, false)
        assertEquals(waiting, stream.state.value)
    }
}
