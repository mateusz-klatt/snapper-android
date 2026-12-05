package ch.snapper.android.features.live

import java.time.Instant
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
     * [marketRequested]: the socket is asking for the selected market's candle and tick topics, so a socket that only carries
     * events never moves the dot. Live once that subscription has delivered an accepted market frame (a re-authentication
     * keeps the socket and its subscription); stale once it goes quiet. Like the iOS Home badge, which is orange while
     * connecting or connected without a heartbeat, every attempt in progress and an acknowledged subscription still
     * waiting for its first frame are orange RECONNECTING. Stopped, failed, not requested, or subscribed without the market
     * topics is DISCONNECTED.
     */
    fun derive(
        status: LiveConnectionStatus, marketRequested: Boolean, marketSubscribed: Boolean, delivered: Boolean, stale: Boolean,
    ): MarketStreamState = when {
        !marketRequested -> MarketStreamState.DISCONNECTED
        marketSubscribed && status in subscribedStatuses -> when {
            stale -> MarketStreamState.STALE
            delivered -> MarketStreamState.LIVE
            else -> MarketStreamState.RECONNECTING
        }
        status in attemptStatuses -> MarketStreamState.RECONNECTING
        else -> MarketStreamState.DISCONNECTED
    }

    private val subscribedStatuses = setOf(LiveConnectionStatus.SUBSCRIBED, LiveConnectionStatus.AUTHENTICATING)
    private val attemptStatuses = setOf(LiveConnectionStatus.CONNECTING, LiveConnectionStatus.AUTHENTICATING, LiveConnectionStatus.RECONNECTING)
}

/**
 * Derives [MarketStreamState] from connection status changes and market frames. Confined to the owner's dispatcher.
 * Liveness has its own replay protection, independent of what the chart reducer does with a frame: a frame is a sign of
 * life only when its sequence is above the highest one seen from its publisher on its topic during the current
 * subscription. Those watermarks reset only when the subscription is replaced (a selection change or a reconnect), never
 * on a REST snapshot retry, so duplicates and replays cannot revive a stale dot. The watchdog starts with the subscription acknowledgement and marks the stream stale after
 * [staleAfterMillis] without an accepted frame; it only re-arms when a frame arrived during its wait, so a quiet stream
 * settles on [MarketStreamState.STALE] instead of polling.
 */
class MarketStreamMonitor(
    private val scope: CoroutineScope,
    private val staleAfterMillis: Long = MarketStream.STALE_AFTER_MILLIS,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val mutable = MutableStateFlow(MarketStreamState.DISCONNECTED)
    val state: StateFlow<MarketStreamState> = mutable.asStateFlow()
    private var status = LiveConnectionStatus.STOPPED
    private var acknowledged = false
    private var requested = false
    private var subscribed = false
    private var delivered = false
    private var stale = false
    private var lastMessageAt = 0L
    private var messages = 0L
    /**
     * Highest sequence and newest frame time per (publisher, topic) for the current subscription. Past [MAX_PUBLISHERS]
     * pairs the pair with the oldest frame time is evicted and [evictedFloor] rises to that time, so a frame from an
     * untracked pair counts only if it is newer than every evicted pair's last frame: an evicted pair's replay can never
     * look new, and a genuinely new publisher still revives the dot.
     */
    private val watermarks = HashMap<Pair<String, String>, Pair<Long, Instant>>()
    private var evictedFloor: Instant = Instant.MIN
    private var watchdog: Job? = null

    fun connection(status: LiveConnectionStatus, marketRequested: Boolean, marketSubscribed: Boolean) {
        if (status == this.status && marketRequested == requested && marketSubscribed == subscribed) return
        acknowledged = when (status) {
            LiveConnectionStatus.SUBSCRIBED -> true
            LiveConnectionStatus.AUTHENTICATING -> acknowledged
            else -> false
        }
        this.status = status
        requested = marketRequested
        if (marketSubscribed && !subscribed) {
            lastMessageAt = elapsedMillis()
            delivered = false
            stale = false
            watermarks.clear()
            evictedFloor = Instant.MIN
        }
        subscribed = marketSubscribed
        publish()
    }

    /**
     * A decoded frame for the selected market from [publisher] on [topic], stamped [at]; replays of a seen [sequence] are
     * ignored, and so is a frame from an untracked pair that is not newer than [evictedFloor].
     */
    fun message(publisher: String, topic: String, sequence: Long, at: Instant) {
        if (!subscribed) return
        val key = publisher to topic
        val known = watermarks[key]
        if (known == null && !at.isAfter(evictedFloor)) return
        if (sequence <= (known?.first ?: -1L)) return
        watermarks[key] = sequence to maxOf(at, known?.second ?: at)
        if (watermarks.size > MAX_PUBLISHERS) {
            val oldest = watermarks.entries.filter { it.key != key }.minBy { it.value.second }
            watermarks.remove(oldest.key)
            evictedFloor = maxOf(evictedFloor, oldest.value.second)
        }
        lastMessageAt = elapsedMillis()
        messages++
        if (stale || !delivered) {
            stale = false
            delivered = true
            publish()
        }
    }

    private fun publish() {
        mutable.value = MarketStream.derive(effectiveStatus(), requested, subscribed, delivered, stale)
        if (requested && subscribed && !stale) watch(staleAfterMillis)
        else {
            watchdog?.cancel()
            watchdog = null
        }
    }

    /**
     * A token renewal on an acknowledged socket reports AUTHENTICATING but keeps the socket and its subscription (or its
     * denial), so it is not a connection attempt. Only the initial authentication of a new attempt is.
     */
    private fun effectiveStatus(): LiveConnectionStatus =
        if (status == LiveConnectionStatus.AUTHENTICATING && acknowledged) LiveConnectionStatus.SUBSCRIBED else status

    internal companion object {
        const val MAX_PUBLISHERS = 100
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
