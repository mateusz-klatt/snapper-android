package ch.snapper.android

import ch.snapper.android.features.access.Capabilities
import ch.snapper.android.features.access.Permission
import ch.snapper.android.features.live.LiveFrameDecoder
import ch.snapper.android.features.live.LiveRefreshTarget
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Event contents are never rendered or applied as account truth; validated headers only invalidate authorized REST reads. */
internal class LiveEventRouting {
    /**
     * The server's subscription policy of each topic root's category (`CATEGORY_PERMISSIONS` and
     * `CATEGORY_READ_PERMISSIONS` in `snapper.auth.domain.permissions`): any of the alternatives, each needing all of
     * its permissions. A read-only alternative (`read:all_scopes` with the content read) is how a token without write
     * permissions may subscribe to the Processes and AI Reviews topics.
     */
    private companion object {
        const val ORDER_EVENTS_ROOT = "orders.events."
        const val AI_REVIEWS_ROOT = "ai_reviews."
        val TRADE_EVENTS = listOf(setOf(Permission.READ_ORDERS))
        val SIGNALS = listOf(setOf(Permission.READ_SIGNALS))
        val SYSTEM = listOf(setOf(Permission.READ_SYSTEM_STATUS))
        val STRATEGIES_READ = listOf(setOf(Permission.READ_STRATEGIES))
        val AI_REVIEWS = listOf(setOf(Permission.READ_SIGNALS, Permission.CREATE_ORDERS), setOf(Permission.READ_AI_REVIEWS, Permission.READ_ALL_SCOPES))
        val PROCESSES_ADMIN = listOf(setOf(Permission.MANAGE_PROCESSES), setOf(Permission.READ_PROCESSES, Permission.READ_ALL_SCOPES))
    }

    /** A topic [root], the screen [target] it refreshes and the server's [subscription] policy for it. */
    private data class Rule(val root: String, val target: LiveRefreshTarget, val subscription: List<Set<String>>)
    private val json = Json { ignoreUnknownKeys = true }
    private val sequence = linkedMapOf<Pair<String, String>, Long>()
    private val rules = mapOf(
        "order" to Rule(ORDER_EVENTS_ROOT, LiveRefreshTarget.ORDERS, TRADE_EVENTS),
        "order_event" to Rule(ORDER_EVENTS_ROOT, LiveRefreshTarget.ORDERS, TRADE_EVENTS),
        "order_cancel" to Rule(ORDER_EVENTS_ROOT, LiveRefreshTarget.ORDERS, TRADE_EVENTS),
        "execution" to Rule(ORDER_EVENTS_ROOT, LiveRefreshTarget.ORDERS, TRADE_EVENTS),
        "signal" to Rule("signals.", LiveRefreshTarget.SIGNALS, SIGNALS),
        "ai_review.request" to Rule(AI_REVIEWS_ROOT, LiveRefreshTarget.AI_REVIEWS, AI_REVIEWS),
        "ai_review.decision_ack" to Rule(AI_REVIEWS_ROOT, LiveRefreshTarget.AI_REVIEWS, AI_REVIEWS),
        "ai_review.caps_violation" to Rule(AI_REVIEWS_ROOT, LiveRefreshTarget.AI_REVIEWS, AI_REVIEWS),
        "process_summary_event" to Rule("processes.events.summary.", LiveRefreshTarget.PROCESSES, SYSTEM),
        "process_configured_event" to Rule("processes.events.configured.", LiveRefreshTarget.PROCESSES, PROCESSES_ADMIN),
        "process_run_event" to Rule("processes.events.runs.", LiveRefreshTarget.PROCESSES, PROCESSES_ADMIN),
        "strategy_list_event" to Rule("strategies.events.list.", LiveRefreshTarget.STRATEGIES, STRATEGIES_READ),
        "heartbeat" to Rule("system.heartbeats.", LiveRefreshTarget.SYSTEM, SYSTEM),
    )

    fun clear() { sequence.clear() }
    fun topics(identity: LiveIdentity): Set<String> = rules.values.filter { allowed(it, identity) }.map { it.root }.toSet()

    /** A target refreshes only while the shared [Capabilities] gate of its screen is open for [identity]. */
    fun permitted(target: LiveRefreshTarget, identity: LiveIdentity): Boolean =
        Capabilities.of(identity.auth, identity.delegatePublicId).allows(target)

    /**
     * A topic is subscribed and routed only while its screen gate is open for [identity] and the server lets that token
     * subscribe: the intersection never broadens the screen gate, and a read-only token that may see a screen gets its
     * live refresh whenever the server allows it.
     */
    private fun allowed(rule: Rule, identity: LiveIdentity): Boolean =
        permitted(rule.target, identity) && rule.subscription.any { identity.auth.effectivePermissions.containsAll(it) }

    fun route(bytes: ByteArray, identity: LiveIdentity, now: Instant): LiveRefreshTarget? = runCatching {
        if (bytes.size > LiveFrameDecoder.MAX_FRAME_BYTES) return null
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        val depth = EventDepth()
        if (!text.all(depth::accept) || !depth.complete) return null
        val event = json.decodeFromString<InvalidationFrame>(text)
        val rule = rules[event.type] ?: return null
        if (!valid(event, rule, identity, now)) return null
        val key = event.sessionId to event.topic
        if (event.sequenceId <= (sequence[key] ?: -1L)) return null
        sequence.remove(key)
        sequence[key] = event.sequenceId
        if (sequence.size > 128) sequence.remove(sequence.keys.first())
        rule.target
    }.getOrNull()

    private fun valid(event: InvalidationFrame, rule: Rule, identity: LiveIdentity, now: Instant): Boolean =
        allowed(rule, identity) && event.topic.startsWith(rule.root) && event.topic.length > rule.root.length &&
            event.topic.length <= 512 && event.origin == "live" && event.sequenceId >= 0 &&
            identifier(event.sessionId) && identifier(event.publicId) && validTime(event.timestamp, now) &&
            walletMatches(event.walletPublicId, identity.auth.activeWalletPublicId)

    private fun identifier(value: String): Boolean = value.isNotBlank() && value.length <= 256
    private fun validTime(value: String, now: Instant): Boolean = runCatching { Instant.parse(value) }
        .getOrNull()?.let { it >= Instant.EPOCH && it <= now } == true
    private fun walletMatches(wallet: String?, selected: String?): Boolean = wallet.isNullOrBlank() || selected == null || wallet == selected
}

@Serializable
private data class InvalidationFrame(
    val type: String, val topic: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("sequence_id") val sequenceId: Long,
    @SerialName("public_id") val publicId: String,
    val timestamp: String,
    @SerialName("wallet_public_id") val walletPublicId: String? = null,
    val origin: String = "live",
)

private class EventDepth {
    private var depth = 0
    private var quoted = false
    private var escaped = false
    val complete: Boolean get() = !quoted && depth == 0
    fun accept(char: Char): Boolean {
        when {
            escaped -> escaped = false
            quoted && char == '\\' -> escaped = true
            char == '"' -> quoted = !quoted
            !quoted -> depth += change(char)
        }
        return depth in 0..16
    }
    private fun change(char: Char): Int = when (char) {
        '[', '{' -> 1
        ']', '}' -> -1
        else -> 0
    }
}
