package ch.snapper.android.features.live

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the Market screen's status dot shows about the market WebSocket stream (decision D3). */
enum class MarketStreamState { LIVE, STALE, RECONNECTING, DISCONNECTED }

object MarketStream {
    /** A subscribed market stream with no market frame for longer than this is stale (iOS heartbeat stale threshold). */
    const val STALE_AFTER_MILLIS = 30_000L

    /**
     * Live while the selected market's candle and tick topics are subscribed (a re-authentication keeps the socket and its
     * subscription), stale once that subscription goes quiet, reconnecting during a backoff and the attempts that follow
     * it, and disconnected when stopped, failed, never started or subscribed without the market topics.
     */
    fun derive(status: LiveConnectionStatus, marketSubscribed: Boolean, retrying: Boolean, stale: Boolean): MarketStreamState = when {
        marketSubscribed && status in subscribedStatuses -> if (stale) MarketStreamState.STALE else MarketStreamState.LIVE
        status == LiveConnectionStatus.RECONNECTING -> MarketStreamState.RECONNECTING
        retrying && status in attemptStatuses -> MarketStreamState.RECONNECTING
        else -> MarketStreamState.DISCONNECTED
    }

    private val subscribedStatuses = setOf(LiveConnectionStatus.SUBSCRIBED, LiveConnectionStatus.AUTHENTICATING)
    private val attemptStatuses = setOf(LiveConnectionStatus.CONNECTING, LiveConnectionStatus.AUTHENTICATING)
}

/**
 * Derives [MarketStreamState] from connection status changes and market frames. Confined to the owner's dispatcher.
 * A watchdog marks the stream stale after [staleAfterMillis] without a market frame; it only re-arms when a frame
 * arrived during its wait, so a quiet stream settles on [MarketStreamState.STALE] instead of polling.
 */
class MarketStreamMonitor(
    private val scope: CoroutineScope,
    private val staleAfterMillis: Long = MarketStream.STALE_AFTER_MILLIS,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val mutable = MutableStateFlow(MarketStreamState.DISCONNECTED)
    val state: StateFlow<MarketStreamState> = mutable.asStateFlow()
    private var status = LiveConnectionStatus.STOPPED
    private var subscribed = false
    private var retrying = false
    private var stale = false
    private var lastMessageAt = 0L
    private var messages = 0L
    private var watchdog: Job? = null

    fun connection(status: LiveConnectionStatus, marketSubscribed: Boolean) {
        if (status == this.status && marketSubscribed == subscribed) return
        this.status = status
        retrying = when (status) {
            LiveConnectionStatus.RECONNECTING -> true
            LiveConnectionStatus.STOPPED, LiveConnectionStatus.FAILED -> false
            else -> retrying && !marketSubscribed
        }
        if (marketSubscribed && !subscribed) {
            lastMessageAt = elapsedMillis()
            stale = false
        }
        subscribed = marketSubscribed
        publish()
    }

    /** A market frame for the selected market arrived on the subscribed stream. */
    fun message() {
        if (!subscribed) return
        lastMessageAt = elapsedMillis()
        messages++
        if (stale) {
            stale = false
            publish()
        }
    }

    private fun publish() {
        val next = MarketStream.derive(status, subscribed, retrying, stale)
        mutable.value = next
        if (next == MarketStreamState.LIVE) watch(staleAfterMillis)
        else {
            watchdog?.cancel()
            watchdog = null
        }
    }

    private fun watch(after: Long) {
        if (watchdog?.isActive == true) return
        val seen = messages
        watchdog = scope.launch {
            delay(after)
            watchdog = null
            val silent = elapsedMillis() - lastMessageAt
            if (messages == seen || silent >= staleAfterMillis) {
                stale = true
                publish()
            } else watch(staleAfterMillis - silent)
        }
    }
}
