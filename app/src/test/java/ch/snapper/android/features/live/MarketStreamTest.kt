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

    private fun TestScope.monitor() = MarketStreamMonitor(backgroundScope, elapsedMillis = { testScheduler.currentTime })

    @Test fun derivationCoversEveryConnectionStatus() {
        assertEquals(LIVE, MarketStream.derive(SUBSCRIBED, marketSubscribed = true, retrying = false, stale = false))
        assertEquals(STALE, MarketStream.derive(SUBSCRIBED, marketSubscribed = true, retrying = false, stale = true))
        // A re-authentication keeps the socket and its subscription.
        assertEquals(LIVE, MarketStream.derive(AUTHENTICATING, marketSubscribed = true, retrying = false, stale = false))
        assertEquals(MarketStreamState.RECONNECTING, MarketStream.derive(RECONNECTING, marketSubscribed = false, retrying = true, stale = false))
        assertEquals(MarketStreamState.RECONNECTING, MarketStream.derive(CONNECTING, marketSubscribed = false, retrying = true, stale = false))
        assertEquals(MarketStreamState.RECONNECTING, MarketStream.derive(AUTHENTICATING, marketSubscribed = false, retrying = true, stale = false))
        // The first attempt of a fresh connection has not started streaming yet.
        assertEquals(DISCONNECTED, MarketStream.derive(CONNECTING, marketSubscribed = false, retrying = false, stale = false))
        assertEquals(DISCONNECTED, MarketStream.derive(AUTHENTICATING, marketSubscribed = false, retrying = false, stale = false))
        // Subscribed without the market topics (denied, or the market screen is hidden).
        assertEquals(DISCONNECTED, MarketStream.derive(SUBSCRIBED, marketSubscribed = false, retrying = false, stale = false))
        assertEquals(DISCONNECTED, MarketStream.derive(STOPPED, marketSubscribed = false, retrying = false, stale = false))
        assertEquals(DISCONNECTED, MarketStream.derive(FAILED, marketSubscribed = false, retrying = true, stale = false))
    }

    @Test fun connectMessageSilenceCloseBackoffAndLiveAgain() = runTest {
        val stream = monitor()
        assertEquals(DISCONNECTED, stream.state.value)
        stream.connection(CONNECTING, false); stream.connection(AUTHENTICATING, false)
        assertEquals(DISCONNECTED, stream.state.value)

        stream.connection(SUBSCRIBED, true)
        assertEquals(LIVE, stream.state.value)

        // Messages keep it live past the threshold measured from the subscription.
        advanceTimeBy(stale - 5_000); stream.message()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(LIVE, stream.state.value)

        // Silence: stale exactly one threshold after the last message, not before.
        advanceTimeBy(stale - 10_000 - 1); runCurrent()
        assertEquals(LIVE, stream.state.value)
        advanceTimeBy(1); runCurrent()
        assertEquals(STALE, stream.state.value)

        stream.message()
        assertEquals(LIVE, stream.state.value)

        // Close: the connection enters its backoff, then retries.
        stream.connection(RECONNECTING, false)
        assertEquals(MarketStreamState.RECONNECTING, stream.state.value)
        advanceTimeBy(stale * 3); runCurrent()
        assertEquals(MarketStreamState.RECONNECTING, stream.state.value)
        stream.connection(CONNECTING, false); stream.connection(AUTHENTICATING, false)
        assertEquals(MarketStreamState.RECONNECTING, stream.state.value)

        stream.connection(SUBSCRIBED, true)
        assertEquals(LIVE, stream.state.value)
        // The new subscription restarts the silence clock.
        advanceTimeBy(stale - 1); runCurrent()
        assertEquals(LIVE, stream.state.value)
        advanceTimeBy(1); runCurrent()
        assertEquals(STALE, stream.state.value)

        stream.connection(STOPPED, false)
        assertEquals(DISCONNECTED, stream.state.value)
        advanceTimeBy(stale * 2); runCurrent()
        assertEquals(DISCONNECTED, stream.state.value)
    }

    @Test fun reauthenticationKeepsTheStreamLiveAndExhaustedRetriesAreDisconnected() = runTest {
        val stream = monitor()
        stream.connection(SUBSCRIBED, true)
        stream.connection(AUTHENTICATING, true)
        assertEquals(LIVE, stream.state.value)
        stream.connection(SUBSCRIBED, true)
        assertEquals(LIVE, stream.state.value)
        stream.connection(RECONNECTING, false)
        stream.message()
        assertEquals(MarketStreamState.RECONNECTING, stream.state.value)
        stream.connection(FAILED, false)
        assertEquals(DISCONNECTED, stream.state.value)
        // A fresh connection after failure is not a reconnect.
        stream.connection(CONNECTING, false)
        assertEquals(DISCONNECTED, stream.state.value)
    }

    @Test fun aSubscriptionThatNeverDeliversGoesStaleAndStaysStale() = runTest {
        val stream = monitor()
        stream.connection(SUBSCRIBED, true)
        advanceTimeBy(stale); runCurrent()
        assertEquals(STALE, stream.state.value)
        advanceTimeBy(stale * 10); runCurrent()
        assertEquals(STALE, stream.state.value)
    }
}
