package ch.snapper.android.features.live

import ch.snapper.android.data.*
import java.time.Instant

/** Caller captures generation before each snapshot and socket callback; equality of selection alone is insufficient. */
data class LiveMarketState(
    val generation: Long = 0,
    val selection: LiveSelection? = null,
    val loading: Boolean = false,
    val snapshotFailed: Boolean = false,
    val candles: List<CandleDto> = emptyList(),
    val pending: Map<Instant, LiveMarketFrame.Candle> = emptyMap(),
    val live: Map<Instant, LiveMarketFrame.Candle> = emptyMap(),
    val tick: LiveMarketFrame.Tick? = null,
    val watermarks: Map<Pair<String, String>, Long> = emptyMap(),
)

/**
 * One market's chart state. Three row sets interact:
 * - displayed: [LiveMarketState.candles], what the chart draws. Once a row is displayed its bucket is validated and is
 *   never re-validated against the clock, so a clock that moves backwards cannot drop it.
 * - live provenance: [LiveMarketState.live], the socket frame behind each displayed row that came from the socket. Its
 *   keys are always a subset of the displayed buckets.
 * - pending: [LiveMarketState.pending], socket frames buffered while a REST read is in flight. The display is frozen
 *   until the read completes.
 *
 * [select] (a new instrument or timeframe, or any load other than a Retry) clears all three, as on master. [retry] (the
 * same selection) keeps all three plus the tick and the watermarks, and only starts a new generation.
 *
 * On REST success, the chart becomes the validated REST rows plus every socket frame (live provenance, overridden by
 * newer pending frames) that [replacesSnapshot] lets win its bucket. Displayed REST rows the server no longer returns
 * are dropped, and a finalized REST row always beats a provisional socket frame. On REST failure, nothing displayed is
 * dropped: pending frames are applied onto the display with the same rules as a frame arriving outside a load, and live
 * provenance is kept, so later frames and a later empty Retry still apply.
 */
object LiveMarketReducer {
    const val MAX_CANDLES = 100
    const val MAX_PENDING = 100
    const val MAX_SNAPSHOT_ROWS = 1_000

    fun select(state: LiveMarketState, selection: LiveSelection): LiveMarketState =
        if (LiveFrameDecoder.validSelection(selection)) LiveMarketState(state.generation + 1, selection, loading = true)
        else reset(state)

    fun reset(state: LiveMarketState): LiveMarketState = LiveMarketState(generation = state.generation + 1)

    /**
     * A same-selection snapshot Retry: a new generation that stops any earlier read's ticket, keeping the displayed
     * rows, their live provenance, any pending frames, the tick and the watermarks. A state with no selection is unchanged.
     */
    fun retry(state: LiveMarketState): LiveMarketState =
        if (state.selection == null) state else state.copy(generation = state.generation + 1, loading = true, snapshotFailed = false)

    fun receive(state: LiveMarketState, generation: Long, frame: LiveMarketFrame): LiveMarketState {
        if (generation != state.generation || frame.selection != state.selection) return state
        val topic = if (frame is LiveMarketFrame.Candle) frame.selection.candleTopic else frame.selection.tickTopic
        val key = frame.stamp.sessionId to topic
        if (frame.stamp.sequenceId <= (state.watermarks[key] ?: -1)) return state
        val result = when (frame) {
            is LiveMarketFrame.Tick -> if (newer(frame.stamp, state.tick?.stamp)) state.copy(tick = frame) else state
            is LiveMarketFrame.Candle -> receiveCandle(state, frame)
        }
        if (result == state) return state
        val marks = (state.watermarks - key) + (key to frame.stamp.sequenceId)
        return result.copy(watermarks = marks.entries.toList().takeLast(100).associate { it.toPair() })
    }

    /**
     * Completes the generation's REST read. The server's rows replace every displayed REST row, even when the answer is
     * empty. Socket frames (live provenance, then the newer pending frames) stay when they may replace the REST row for
     * their bucket. After a [select] there is no live provenance, so this matches master.
     */
    fun snapshot(state: LiveMarketState, generation: Long, rows: List<CandleDto>, now: Instant): LiveMarketState {
        if (generation != state.generation || !state.loading) return state
        val selection = state.selection ?: return state
        val validated = state.candles.mapNotNull { parsedTime(it.openAt) }.toSet() + state.pending.keys
        val valid = rows.takeLast(MAX_SNAPSHOT_ROWS).mapNotNull { row -> snapshotRow(row, selection, now, validated) }.toMap()
        val accepted = (state.live + state.pending).filter { (time, frame) -> replacesSnapshot(frame, valid[time]) }
        val merged = (valid + accepted.mapValues { stampedValue(it.value) }).toSortedMap().entries.toList().takeLast(MAX_CANDLES)
        val retained = merged.map { it.key }.toSet()
        return state.copy(loading = false, snapshotFailed = false, candles = merged.map { it.value },
            live = accepted.filterKeys { it in retained }, pending = emptyMap())
    }

    /**
     * Streaming continues if REST fails; preserve the failure independently of usable live candles. With nothing
     * displayed (any load but a Retry) this matches master. Otherwise the displayed rows and their live provenance
     * stay, and the pending frames are applied in bucket order as if they had arrived after the load.
     */
    fun snapshotFailed(state: LiveMarketState, generation: Long, now: Instant): LiveMarketState {
        if (generation != state.generation || !state.loading) return state
        if (state.candles.isEmpty()) return snapshot(state, generation, emptyList(), now).copy(snapshotFailed = true)
        val idle = state.copy(loading = false, snapshotFailed = true, pending = emptyMap())
        return state.pending.toSortedMap().values.fold(idle, ::display)
    }

    /** A bucket that was already validated (displayed or buffered) stays valid if the clock later moves backwards. */
    private fun snapshotRow(row: CandleDto, selection: LiveSelection, now: Instant, validated: Set<Instant>): Pair<Instant, CandleDto>? {
        if (row.exchange != selection.exchange || row.instrument != selection.instrument || row.timeframe != selection.timeframe) return null
        if (!LiveFrameDecoder.validCandle(row)) return null
        val openAt = LiveFrameDecoder.validTime(row.openAt, now) ?: parsedTime(row.openAt)?.takeIf { it in validated } ?: return null
        return openAt to row.copy(openAt = openAt.toString())
    }

    private fun parsedTime(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()

    private fun receiveCandle(state: LiveMarketState, frame: LiveMarketFrame.Candle): LiveMarketState {
        val previous = state.pending[frame.openAt] ?: state.live[frame.openAt]
        if (!newer(frame.stamp, previous?.stamp)) return state
        if (previous?.complete == true && !frame.complete) return state
        if (state.loading) return state.copy(pending = bounded(state.pending + (frame.openAt to frame), MAX_PENDING))
        return display(state, frame)
    }

    /** Applies a frame already checked against its bucket's newest socket frame; a REST row is protected by [replacesSnapshot]. */
    private fun display(state: LiveMarketState, frame: LiveMarketFrame.Candle): LiveMarketState {
        val rows = state.candles.associateBy { Instant.parse(it.openAt) }
        if (frame.openAt !in state.live && !replacesSnapshot(frame, rows[frame.openAt])) return state
        if (rows.isNotEmpty() && frame.openAt !in rows && frame.openAt < rows.keys.max()) return state
        val merged = (rows + (frame.openAt to stampedValue(frame))).toSortedMap().entries.toList().takeLast(MAX_CANDLES)
        val retained = merged.map { it.key }.toSet()
        return state.copy(candles = merged.map { it.value }, live = (state.live + (frame.openAt to frame)).filterKeys { it in retained })
    }

    private fun stampedValue(frame: LiveMarketFrame.Candle): CandleDto = frame.value.copy(
        complete = frame.complete, timestamp = frame.stamp.timestamp.toString(),
        sessionId = frame.stamp.sessionId, sequenceId = frame.stamp.sequenceId,
    )

    /**
     * Unknown REST finality is protected conservatively; synthetic cache provenance is domain time. The row's timestamp
     * is bounded by the frame's own stamp, never by the device clock: a clock stepping backwards must not turn an older
     * REST row into an unknown one that then beats the validated socket candle.
     */
    private fun replacesSnapshot(frame: LiveMarketFrame.Candle, row: CandleDto?): Boolean {
        if (row == null) return true
        if (row.complete != false && !frame.complete) return false
        val timestamp = row.timestamp?.let { LiveFrameDecoder.validTime(it, frame.stamp.timestamp) } ?: return false
        val session = row.sessionId ?: return false
        val sequence = row.sequenceId ?: return false
        return newer(frame.stamp, LiveStamp(session, sequence, row.publicId, timestamp))
    }

    private fun bounded(rows: Map<Instant, LiveMarketFrame.Candle>, limit: Int): Map<Instant, LiveMarketFrame.Candle> =
        rows.toSortedMap().entries.toList().takeLast(limit).associate { it.key to it.value }

    private fun newer(candidate: LiveStamp, previous: LiveStamp?): Boolean {
        if (previous == null) return true
        if (candidate.timestamp < previous.timestamp) return false
        return candidate.sessionId != previous.sessionId || candidate.sequenceId > previous.sequenceId
    }
}
