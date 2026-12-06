package ch.snapper.android

import ch.snapper.android.data.*
import ch.snapper.android.features.live.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCoordinatorTest {
    private val epoch = Instant.parse("2026-10-16T12:00:00Z")
    private val selection = LiveSelection("venue", "BTC", "1m")
    private val permissions = setOf("read:market_data", "read:orders", "read:signals", "read:ai_reviews", "read:system_status", "read:processes", "manage:processes", "read:strategies")
    private fun identity(caps: Set<String> = permissions, generation: Long = 1) =
        LiveIdentity("https://example.test", OrderScope("u", "viewer", "w", caps), "operator", "delegate", generation)
    private fun TestScope.binding(transport: Transport, actor: LiveIdentity = identity(), tickets: LiveSessionClient = LiveSessionClient { LiveTicket("ticket") }) =
        LiveBinding(actor, tickets, transport, object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = epoch.plusMillis(testScheduler.currentTime)
        })

    @Test fun initialAckReauthAndReconnectHaveExactlyOneSnapshotPerRequiredLoad() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {})
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        assertEquals(0, snapshots.size)
        val first = establish(transport)
        assertEquals(1, snapshots.size)
        advanceTimeBy(80_000); runCurrent()
        assertEquals("reauth", first.sent.last()["type"]?.jsonPrimitive?.content)
        first.control("reauth_ok", """, "exp":"2026-10-16T12:03:00Z""""); runCurrent()
        assertEquals(1, snapshots.size)
        first.observer.closed(); runCurrent(); advanceTimeBy(500); runCurrent()
        establish(transport)
        assertEquals(3, snapshots.size)
        assertNotEquals(snapshots.first().generation, snapshots.last().generation)
        coordinator.invalidate()
    }

    @Test fun marketStreamFollowsTheSocketNotTheSnapshot() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {}) { testScheduler.currentTime }
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        runCurrent()
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        val first = establish(transport)
        // The acknowledgement is not data: no green dot until the first accepted market frame.
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        // Frames for other topics are not market data for the selection.
        first.event("order_event", "orders.events.venue.BTC.accepted"); runCurrent()
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        first.tick(seq = 2); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        // The snapshot is still outstanding, and its failure does not change the stream.
        coordinator.snapshotFailed(snapshots.single())
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)

        advanceTimeBy(20_000); first.tick(seq = 3); runCurrent()
        advanceTimeBy(29_999); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        advanceTimeBy(1); runCurrent()
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)
        // A duplicate (same publisher and sequence) fails sequence validation and is no sign of life.
        first.tick(seq = 3); runCurrent()
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)
        first.tick(seq = 4); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)

        first.observer.closed(); runCurrent()
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        advanceTimeBy(500); runCurrent()
        assertEquals(2, transport.sockets.size)
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        val second = establish(transport)
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        second.tick(seq = 5); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)

        coordinator.setMarketVisible(false)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        runCurrent()
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.setMarketVisible(true); runCurrent()
        val third = establish(transport)
        third.tick(seq = 6); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        coordinator.setForeground(false)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun aReplayedNoOpCandleCannotRefreshAStaleStream() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        val socket = establish(transport)
        socket.candle(seq = 10, complete = true); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        // A provisional update for a bar that is already final changes nothing but is accepted (and watermarked).
        val before = coordinator.state.market.candles to coordinator.state.market.pending
        socket.candle(seq = 11, complete = false); runCurrent()
        assertEquals(before, coordinator.state.market.candles to coordinator.state.market.pending)
        advanceTimeBy(MarketStream.STALE_AFTER_MILLIS); runCurrent()
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)
        socket.candle(seq = 11, complete = false); runCurrent()
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)
        socket.candle(seq = 12, complete = false); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun aSnapshotRetryKeepsTheMonitorsReplayWatermarks() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        val socket = establish(transport)
        socket.tick(seq = 2); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        coordinator.snapshotFailed(snapshots.single())
        assertTrue(coordinator.state.market.snapshotFailed)
        // Retry: a REST-only refresh of the same selection on the same socket.
        coordinator.selectMarket(selection, forceRefresh = true); runCurrent()
        assertEquals(2, snapshots.size)
        assertEquals(1, transport.sockets.size)
        advanceTimeBy(MarketStream.STALE_AFTER_MILLIS); runCurrent()
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)
        socket.tick(seq = 2); runCurrent()
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)
        socket.tick(seq = 3); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        // A replaced socket starts from fresh watermarks.
        socket.observer.closed(); runCurrent(); advanceTimeBy(500); runCurrent()
        establish(transport).tick(seq = 1); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun aRetryKeepsTheChartWhileReplaysStillCannotReviveTheDot() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        val socket = establish(transport)
        socket.candle(seq = 10, complete = false); socket.tick(seq = 2); runCurrent()
        coordinator.snapshotFailed(snapshots.single())
        val candle = coordinator.state.market.candles.single()
        val tick = requireNotNull(coordinator.state.market.tick)
        advanceTimeBy(MarketStream.STALE_AFTER_MILLIS); runCurrent()
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)

        coordinator.selectMarket(selection, forceRefresh = true); runCurrent()
        assertEquals(2, snapshots.size)
        assertTrue(coordinator.state.market.loading)
        assertEquals(listOf(candle), coordinator.state.market.candles)
        assertEquals(tick, coordinator.state.market.tick)
        socket.candle(seq = 10, complete = false); socket.tick(seq = 2); runCurrent()
        assertTrue(coordinator.state.market.pending.isEmpty())
        assertEquals(MarketStreamState.STALE, coordinator.marketStream.value)
        coordinator.snapshotFailed(snapshots[0])
        assertTrue(coordinator.state.market.loading)
        coordinator.snapshotFailed(snapshots.last())
        assertEquals(listOf(candle), coordinator.state.market.candles)
        coordinator.selectMarket(selection, forceRefresh = true); runCurrent()
        coordinator.snapshotCompleted(snapshots.last(), emptyList())
        assertEquals(listOf(candle), coordinator.state.market.candles)
        assertFalse(coordinator.state.market.snapshotFailed)
        socket.candle(seq = 11, complete = false, close = "2"); runCurrent()
        assertEquals(java.math.BigDecimal("2"), coordinator.state.market.candles.single().close)
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun aForcedLoadOfAnotherTimeframeStillResetsTheChart() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {})
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        val socket = establish(transport)
        socket.candle(seq = 10, complete = false); socket.tick(seq = 2); runCurrent()
        coordinator.snapshotCompleted(snapshots.single(), emptyList())
        assertEquals(1, coordinator.state.market.candles.size)
        val other = selection.copy(timeframe = "5m")
        coordinator.selectMarket(other, forceRefresh = true); runCurrent()
        assertEquals(other, coordinator.state.market.selection)
        assertTrue(coordinator.state.market.candles.isEmpty())
        assertNull(coordinator.state.market.tick)
        assertTrue(coordinator.state.market.live.isEmpty())
        coordinator.invalidate()
    }

    @Test fun aSelectionSwitchNeedsTheNewMarketsFirstFrame() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        val first = establish(transport)
        first.tick(seq = 2); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        listOf(selection.copy(instrument = "ETH"), selection.copy(instrument = "ETH", timeframe = "5m"),
            selection.copy(exchange = "other", instrument = "ETH", timeframe = "5m")).forEachIndexed { index, next ->
            val previous = transport.sockets.last()
            coordinator.selectMarket(next)
            assertNotEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
            runCurrent()
            assertTrue(previous.cancelled)
            val socket = establish(transport)
            assertTrue(next.candleTopic in socket.subscriptions() && next.tickTopic in socket.subscriptions())
            assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
            // The previous market's frames are not the new market's data.
            socket.tick(seq = 10 + index); runCurrent()
            assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
            socket.tick(seq = 1, exchange = next.exchange, instrument = next.instrument); runCurrent()
            assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        }
        coordinator.invalidate()
    }

    @Test fun anEventOnlySocketRetryIsNotAMarketReconnect() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, {}, {}) { testScheduler.currentTime }
        coordinator.setForeground(true); runCurrent()
        val socket = establish(transport)
        assertTrue(socket.subscriptions().none { it.startsWith("market.") })
        assertEquals(LiveConnectionStatus.SUBSCRIBED, coordinator.state.status)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        socket.observer.closed(); runCurrent()
        assertEquals(LiveConnectionStatus.RECONNECTING, coordinator.state.status)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        advanceTimeBy(500); runCurrent()
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        // The market screen is open but nothing is selected yet: still not the market's reconnect.
        coordinator.setMarketVisible(true); runCurrent()
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun deniedMarketTopicsLeaveTheStreamDisconnected() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        establish(transport, denyMarket = true)
        assertEquals(LiveConnectionStatus.SUBSCRIBED, coordinator.state.status)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun allTopicsDenialShowsOfflineThroughBackoffKeepsRestFallbackAndRecoversOnLaterAck() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:market_data")))
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        runCurrent()
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)

        // Attempt 0: server denies every requested topic.
        val first = transport.sockets.single()
        first.control("auth_required")
        first.control("auth_complete", """, "available_topics":["market."],"ws_token_exp":"2026-10-16T12:01:40Z"""")
        runCurrent()
        val requested = first.sent.last().getValue("topics").jsonArray
        first.control("subscription_success", """, "action":"subscribe","status":"denied","topics":[],"denied_topics":$requested,"active_subscriptions":[]""")
        runCurrent()

        assertTrue(first.cancelled)
        assertEquals(LiveConnectionStatus.RECONNECTING, coordinator.state.status)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        assertEquals(1, snapshots.size)
        coordinator.snapshotCompleted(snapshots.single(), emptyList())
        assertFalse(coordinator.state.market.loading)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)

        // Attempt 1 during reconnect: still Offline before acknowledgement.
        advanceTimeBy(500); runCurrent()
        assertEquals(2, transport.sockets.size)
        val second = transport.sockets.last()
        second.control("auth_required"); runCurrent()
        assertEquals(LiveConnectionStatus.AUTHENTICATING, coordinator.state.status)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)

        // Later attempt acknowledged with the market topics: RECONNECTING, fresh snapshot, then LIVE on first frame.
        second.control("auth_complete", """, "available_topics":["market."],"ws_token_exp":"2026-10-16T12:01:40Z"""")
        runCurrent()
        val retryRequested = second.sent.last().getValue("topics").jsonArray
        second.control("subscription_success", """, "action":"subscribe","status":"subscribed","topics":$retryRequested,"denied_topics":[],"active_subscriptions":$retryRequested""")
        runCurrent()
        assertEquals(LiveConnectionStatus.SUBSCRIBED, coordinator.state.status)
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        assertEquals(2, snapshots.size)

        second.tick(seq = 1); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun sameSelectionRetryDuringAllTopicsDenialKeepsTheChartAndTheOfflineDot() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:market_data")))
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        runCurrent()

        // Attempt 0 denies every requested topic; the REST fallback displays a candle.
        val first = transport.sockets.single()
        first.control("auth_required")
        first.control("auth_complete", """, "available_topics":["market."],"ws_token_exp":"2026-10-16T12:01:40Z"""")
        runCurrent()
        val requested = first.sent.last().getValue("topics").jsonArray
        first.control("subscription_success", """, "action":"subscribe","status":"denied","topics":[],"denied_topics":$requested,"active_subscriptions":[]""")
        runCurrent()
        assertEquals(LiveConnectionStatus.RECONNECTING, coordinator.state.status)
        val row = CandleDto("BTC", "venue", "1m", "2026-10-16T11:59:00Z",
            java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, java.math.BigDecimal.ONE,
            java.math.BigDecimal.ONE, java.math.BigDecimal.ZERO, complete = true)
        coordinator.snapshotCompleted(snapshots.single(), listOf(row))
        val candle = coordinator.state.market.candles.single()
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)

        // Retry during the reconnect backoff: REST is asked at once, the chart and the Offline dot stay.
        coordinator.selectMarket(selection, forceRefresh = true)
        assertEquals(2, snapshots.size)
        assertEquals(coordinator.state.market.generation, snapshots.last().generation)
        assertEquals(listOf(candle), coordinator.state.market.candles)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        runCurrent()
        assertEquals(1, transport.sockets.size)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.snapshotFailed(snapshots.last())
        assertEquals(listOf(candle), coordinator.state.market.candles)

        // Retry during a later attempt's initial authentication: same outcome.
        advanceTimeBy(500); runCurrent()
        assertEquals(2, transport.sockets.size)
        val second = transport.sockets.last()
        second.control("auth_required"); runCurrent()
        assertEquals(LiveConnectionStatus.AUTHENTICATING, coordinator.state.status)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.selectMarket(selection, forceRefresh = true)
        assertEquals(3, snapshots.size)
        assertEquals(coordinator.state.market.generation, snapshots.last().generation)
        assertEquals(listOf(candle), coordinator.state.market.candles)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        runCurrent()
        assertEquals(2, transport.sockets.size)
        assertFalse(second.cancelled)
        assertEquals(LiveConnectionStatus.AUTHENTICATING, coordinator.state.status)
        assertEquals(MarketStreamState.DISCONNECTED, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun plainNetworkDropShowsReconnectingInsteadOfOffline() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:market_data")))
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {}) { testScheduler.currentTime }
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        runCurrent()
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)

        val first = transport.sockets.single()
        first.observer.closed(); runCurrent()
        assertEquals(LiveConnectionStatus.RECONNECTING, coordinator.state.status)
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        assertEquals(1, snapshots.size)

        advanceTimeBy(500); runCurrent()
        assertEquals(2, transport.sockets.size)
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        val second = establish(transport)
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        second.tick(seq = 1); runCurrent()
        assertEquals(MarketStreamState.LIVE, coordinator.marketStream.value)

        second.observer.closed(); runCurrent()
        assertEquals(LiveConnectionStatus.RECONNECTING, coordinator.state.status)
        assertEquals(MarketStreamState.RECONNECTING, coordinator.marketStream.value)
        coordinator.invalidate()
    }

    @Test fun delayedAcknowledgementDoesNotStartRestAndFailedHandshakeRecoversAfterFallback() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {})
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        runCurrent(); advanceTimeBy(1_000); runCurrent()
        assertTrue(snapshots.isEmpty())
        transport.sockets.single().observer.closed(); runCurrent()
        assertEquals(1, snapshots.size)
        val fallback = snapshots.single()
        advanceTimeBy(500); runCurrent(); establish(transport)
        assertEquals(2, snapshots.size)
        assertTrue(coordinator.state.acceptedTopics.contains(selection.candleTopic))
        coordinator.snapshotFailed(fallback)
        assertFalse(coordinator.state.market.snapshotFailed)
        coordinator.invalidate()
    }

    @Test fun deniedMarketTopicsUseRestAndExplicitRefreshCannotLeaveLoadingForever() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {})
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        establish(transport, denyMarket = true)
        assertEquals(1, snapshots.size)
        assertFalse(selection.candleTopic in coordinator.state.acceptedTopics)
        coordinator.snapshotCompleted(snapshots.last(), emptyList())
        assertFalse(coordinator.state.market.loading)
        coordinator.selectMarket(selection, forceRefresh = true)
        assertEquals(2, snapshots.size)
        coordinator.snapshotFailed(snapshots.last())
        assertFalse(coordinator.state.market.loading)
        assertTrue(coordinator.state.market.snapshotFailed)
        coordinator.invalidate()
    }

    @Test fun marketVisibilityRetainsSelectionWhileBackgroundStopsAllTrafficAndInvalidatesReads() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:orders", "read:market_data")))
        val snapshots = mutableListOf<MarketLoadTicket>(); val refreshed = mutableListOf<LiveRefreshTarget>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, { refreshed += it }, {})
        coordinator.selectMarket(selection); coordinator.setMarketVisible(true); coordinator.setForeground(true)
        establish(transport)
        val oldTicket = snapshots.single()
        coordinator.setMarketVisible(false)
        val eventsOnly = establish(transport)
        assertFalse(eventsOnly.subscriptions().any { it.startsWith("market.") })
        assertEquals(selection, coordinator.state.market.selection)
        eventsOnly.event("order_event", "orders.events.venue.BTC.accepted")
        runCurrent(); advanceTimeBy(200); runCurrent()
        assertEquals(listOf(LiveRefreshTarget.ORDERS), refreshed)
        coordinator.snapshotFailed(oldTicket)
        assertFalse(coordinator.state.market.snapshotFailed)
        coordinator.setForeground(false); runCurrent()
        assertTrue(eventsOnly.cancelled)
        eventsOnly.event("order_event", "orders.events.venue.BTC.accepted", 2)
        runCurrent(); advanceTimeBy(500); runCurrent()
        assertEquals(1, refreshed.size)
        coordinator.setForeground(true); establish(transport)
        assertEquals(1, snapshots.size)
        coordinator.setMarketVisible(true); establish(transport)
        assertEquals(2, snapshots.size)
        coordinator.invalidate()
    }

    @Test fun selectionAndSessionReplacementSuppressOldSnapshotsAndSocketEvents() = runTest {
        val transport = Transport(); var bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {})
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        val old = establish(transport); val first = snapshots.single()
        coordinator.selectMarket(selection.copy(instrument = "ETH")); establish(transport)
        coordinator.selectMarket(selection); establish(transport)
        coordinator.snapshotFailed(first)
        assertFalse(coordinator.state.market.snapshotFailed)
        assertEquals(3, snapshots.size)
        bound = binding(transport, identity(generation = 2))
        coordinator.synchronizeBinding(); runCurrent()
        old.event("order_event", "orders.events.venue.BTC.accepted")
        coordinator.snapshotFailed(snapshots.last())
        assertNull(coordinator.state.market.selection)
        assertFalse(coordinator.state.market.snapshotFailed)
        coordinator.invalidate()
    }

    @Test fun validatedEventBurstWaitsForReadCompletionAndRunsOneFollowUp() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:orders")))
        val held = CompletableDeferred<Unit>(); var reads = 0
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, {
            reads++
            if (reads == 1) held.await()
        }, {})
        coordinator.setForeground(true)
        val socket = establish(transport)
        socket.event("order_event", "orders.events.venue.BTC.accepted")
        runCurrent(); advanceTimeBy(200); runCurrent(); assertEquals(1, reads)
        socket.event("order_event", "orders.events.venue.BTC.accepted", 2)
        socket.event("execution", "orders.events.venue.BTC.executed", 3)
        runCurrent(); advanceTimeBy(500); runCurrent(); assertEquals(1, reads)
        held.complete(Unit); runCurrent(); advanceTimeBy(200); runCurrent()
        assertEquals(2, reads)
        coordinator.invalidate()
    }

    @Test fun permissionWalletProvenanceAndDuplicateChecksPreventSpuriousReads() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:orders")))
        val reads = mutableListOf<LiveRefreshTarget>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, { reads += it }, {})
        coordinator.setForeground(true); val socket = establish(transport)
        assertEquals(setOf("orders.events."), socket.subscriptions())
        advanceTimeBy(200); runCurrent()
        assertEquals(listOf(LiveRefreshTarget.ORDERS), reads)
        reads.clear()
        socket.event("order_event", "orders.events.venue.BTC.accepted", wallet = "other")
        socket.event("signal", "orders.events.venue.BTC.accepted", 2)
        socket.observer.frame("""{"type":"order_event","topic":"orders.events.venue.BTC.accepted"}""".toByteArray())
        runCurrent(); advanceTimeBy(200); runCurrent(); assertTrue(reads.isEmpty())
        socket.event("order_event", "orders.events.venue.BTC.accepted", 3)
        socket.event("order_event", "orders.events.venue.BTC.accepted", 3)
        runCurrent(); advanceTimeBy(200); runCurrent(); assertEquals(1, reads.size)
        socket.event("order_event", "orders.events.venue.BTC.accepted", 2)
        runCurrent(); advanceTimeBy(200); runCurrent(); assertEquals(1, reads.size)
        coordinator.invalidate()
    }

    @Test fun bufferedSocketCandleWinsOlderSnapshotWithoutRoundingAndForeignFramesAreIgnored() = runTest {
        val transport = Transport(); val bound = binding(transport)
        val snapshots = mutableListOf<MarketLoadTicket>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, snapshots::add, {}, {})
        coordinator.setMarketVisible(true); coordinator.selectMarket(selection); coordinator.setForeground(true)
        val socket = establish(transport)
        val price = java.math.BigDecimal("123.123456789012345678901234567890")
        val frame = """{"type":"candle","topic":"${selection.candleTopic}",
            "session_id":"publisher","sequence_id":2,"public_id":"candle-2",
            "timestamp":"2026-10-16T12:00:00Z","exchange":"venue","instrument":"BTC",
            "timeframe":"1m","open_at":"2026-10-16T11:59:00Z","complete":false,
            "open":"$price","high":"$price","low":"$price","close":"$price","volume":"0.000000000000000001"}"""
        socket.observer.frame(frame.replace("BTC", "ETH").toByteArray())
        runCurrent(); assertTrue(coordinator.state.market.pending.isEmpty())
        socket.observer.frame(frame.toByteArray()); runCurrent()
        assertEquals(1, coordinator.state.market.pending.size)
        val old = CandleDto("BTC", "venue", "1m", "2026-10-16T11:59:00Z",
            java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, java.math.BigDecimal.ONE,
            java.math.BigDecimal.ONE, java.math.BigDecimal.ZERO, complete = false,
            timestamp = "2026-10-16T11:59:59Z", sessionId = "publisher", sequenceId = 1)
        coordinator.snapshotCompleted(snapshots.single(), listOf(old))
        assertFalse(coordinator.state.market.loading)
        assertEquals(price, coordinator.state.market.candles.single().close)
        assertEquals(java.math.BigDecimal("0.000000000000000001"), coordinator.state.market.candles.single().volume)
        assertTrue(coordinator.state.market.pending.isEmpty())
        coordinator.invalidate()
    }

    @Test fun acceptedFeedsRecoverAfterBackgroundAndReconnectWithoutEventsAndExcludeDeniedFeeds() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:orders", "read:signals")).copy(delegatePublicId = null))
        val reads = mutableListOf<LiveRefreshTarget>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, { reads += it }, {})
        coordinator.setForeground(true)
        establish(transport, deniedRoots = setOf("orders.events."))
        advanceTimeBy(200); runCurrent()
        assertEquals(listOf(LiveRefreshTarget.SIGNALS), reads)
        coordinator.setForeground(false); runCurrent()
        advanceTimeBy(500); runCurrent()
        assertEquals(1, reads.size)
        coordinator.setForeground(true)
        val socket = establish(transport, deniedRoots = setOf("orders.events."))
        advanceTimeBy(200); runCurrent()
        assertEquals(listOf(LiveRefreshTarget.SIGNALS, LiveRefreshTarget.SIGNALS), reads)
        socket.observer.closed(); runCurrent(); advanceTimeBy(500); runCurrent()
        establish(transport, deniedRoots = setOf("orders.events."))
        advanceTimeBy(200); runCurrent()
        assertEquals(List(3) { LiveRefreshTarget.SIGNALS }, reads)
        coordinator.invalidate()
    }

    @Test fun sameConnectionTicketRenewalDoesNotRefreshFeedsAgain() = runTest {
        val transport = Transport(); val bound = binding(transport, identity(setOf("read:signals")).copy(delegatePublicId = null))
        val reads = mutableListOf<LiveRefreshTarget>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, { reads += it }, {})
        coordinator.setForeground(true); val socket = establish(transport)
        advanceTimeBy(80_000); runCurrent()
        assertEquals(listOf(LiveRefreshTarget.SIGNALS), reads)
        assertEquals("reauth", socket.sent.last()["type"]?.jsonPrimitive?.content)
        socket.control("reauth_ok", """, "exp":"2026-10-16T12:03:00Z"""")
        runCurrent(); advanceTimeBy(200); runCurrent()
        assertEquals(listOf(LiveRefreshTarget.SIGNALS), reads)
        coordinator.invalidate()
    }

    @Test fun removingLastRequestedTopicsPublishesStoppedState() = runTest(timeout = 10.seconds) {
        val transport = Transport()
        val bound = binding(transport, identity(setOf("read:market_data")))
        val published = mutableListOf<LiveViewState>()
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, {}, { published += it })
        coordinator.selectMarket(selection)
        coordinator.setMarketVisible(true)
        coordinator.setForeground(true)
        val socket = establish(transport)
        assertEquals(LiveConnectionStatus.SUBSCRIBED, coordinator.state.status)
        val beforeRemoval = published.size

        coordinator.setMarketVisible(false)
        runCurrent()

        assertTrue(socket.cancelled)
        assertTrue(published.size > beforeRemoval)
        assertEquals(LiveConnectionStatus.STOPPED, published.last().status)
        assertTrue(published.last().acceptedTopics.isEmpty())
        assertNull(published.last().connectedAt)
        assertNull(published.last().lastHeartbeatAt)
        coordinator.invalidate()
    }

    @Test fun logoutWhileTicketMintIsSuspendedCannotOpenSocket() = runTest {
        val transport = Transport(); val ticket = CompletableDeferred<LiveTicket>()
        var bound: LiveBinding? = binding(transport, tickets = LiveSessionClient { ticket.await() })
        val coordinator = LiveCoordinator(backgroundScope, { bound }, {}, {}, {})
        coordinator.setForeground(true); runCurrent()
        bound = null; coordinator.synchronizeBinding()
        ticket.complete(LiveTicket("late")); runCurrent()
        assertTrue(transport.sockets.isEmpty())
        assertEquals(LiveConnectionStatus.STOPPED, coordinator.state.status)
        coordinator.invalidate()
    }

    private fun TestScope.establish(transport: Transport, denyMarket: Boolean = false, deniedRoots: Set<String> = emptySet()): Socket {
        runCurrent()
        val socket = transport.sockets.last()
        socket.control("auth_required")
        socket.control("auth_complete", """, "available_topics":["market.","orders.events.","signals.","ai_reviews.","processes.events.summary.","processes.events.configured.","processes.events.runs.","strategies.events.list.","system.heartbeats."],"ws_token_exp":"2026-10-16T12:01:40Z"""")
        runCurrent()
        val requested = socket.sent.last().getValue("topics").jsonArray
        val topics = JsonArray(requested.filter { (!denyMarket || !it.jsonPrimitive.content.startsWith("market.")) && it.jsonPrimitive.content !in deniedRoots })
        val denied = JsonArray(requested.filter { it !in topics })
        val status = if (denied.isNotEmpty()) "partial" else "subscribed"
        socket.control("subscription_success", """, "action":"subscribe","status":"$status","topics":$topics,"denied_topics":$denied,"active_subscriptions":$topics""")
        runCurrent()
        return socket
    }

    private class Transport : LiveSocketTransport {
        val sockets = mutableListOf<Socket>()
        override fun connect(observer: LiveSocketObserver): LiveSocket = Socket(observer).also { sockets += it }
    }
    private class Socket(val observer: LiveSocketObserver) : LiveSocket {
        val sent = mutableListOf<JsonObject>()
        var cancelled = false
        private var sequence = 0
        override fun send(text: String): Boolean { sent += Json.parseToJsonElement(text).jsonObject; return true }
        override fun cancel() { cancelled = true }
        fun subscriptions(): Set<String> = sent.last { it["type"]?.jsonPrimitive?.content == "subscribe" }
            .getValue("topics").jsonArray.map { it.jsonPrimitive.content }.toSet()
        fun control(type: String, extra: String = "") {
            observer.frame("""{"type":"$type","session_id":"server","sequence_id":${++sequence},"public_id":"control-$sequence","timestamp":"2026-10-16T12:00:00Z"$extra}""".toByteArray())
        }
        fun tick(seq: Int = 2, exchange: String = "venue", instrument: String = "BTC") {
            observer.frame("""{"type":"tick","topic":"market.$exchange.$instrument.ticks","session_id":"publisher","sequence_id":$seq,
                "public_id":"tick-$seq","timestamp":"2026-10-16T12:00:00Z","exchange":"$exchange","instrument":"$instrument",
                "last":"1","volume":"1"}""".toByteArray())
        }
        fun candle(seq: Int, complete: Boolean, close: String = "1") {
            observer.frame("""{"type":"candle","topic":"market.venue.BTC.candles.1m","session_id":"publisher",
                "sequence_id":$seq,"public_id":"candle-$seq","timestamp":"2026-10-16T12:00:00Z","exchange":"venue",
                "instrument":"BTC","timeframe":"1m","open_at":"2026-10-16T11:59:00Z","complete":$complete,
                "open":"$close","high":"$close","low":"$close","close":"$close","volume":"1"}""".toByteArray())
        }
        fun event(type: String, topic: String, seq: Int = 1, wallet: String = "w") {
            observer.frame("""{"type":"$type","topic":"$topic","session_id":"publisher","sequence_id":$seq,"public_id":"event-$seq","timestamp":"2026-10-16T12:00:00Z","wallet_public_id":"$wallet"}""".toByteArray())
        }
    }
}
