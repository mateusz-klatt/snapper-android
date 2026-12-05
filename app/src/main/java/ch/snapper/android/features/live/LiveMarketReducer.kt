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
    /** A same-socket refresh is in flight: the chart keeps showing its candles, and accepted socket candles, meanwhile. */
    val refreshing: Boolean = false,
)

object LiveMarketReducer {
    const val MAX_CANDLES = 100
    const val MAX_PENDING = 100
    const val MAX_SNAPSHOT_ROWS = 1_000

    /**
     * Starts a new generation for [selection]. [keepWatermarks] marks a REST-only refresh of the same selection on the same
     * subscription: it carries the replay watermarks, so a frame the socket already delivered cannot count again, and with
     * them the data those frames delivered: the last tick, and the live candles as the refresh's pending candles, which
     * the snapshot merges like buffered frames whether it returns rows, none, or fails. The displayed candles stay on
     * screen while it loads, and a failed refresh keeps them. A new selection or a replaced socket/subscription starts
     * from nothing.
     */
    fun select(state: LiveMarketState, selection: LiveSelection, keepWatermarks: Boolean = false): LiveMarketState {
        if (!LiveFrameDecoder.validSelection(selection)) return reset(state)
        val fresh = LiveMarketState(state.generation + 1, selection, loading = true)
        if (!keepWatermarks || selection != state.selection) return fresh
        return fresh.copy(watermarks = state.watermarks, tick = state.tick, candles = state.candles,
            pending = bounded(state.live + state.pending, MAX_PENDING), refreshing = true)
    }

    fun reset(state: LiveMarketState): LiveMarketState = LiveMarketState(generation = state.generation + 1)

    /**
     * Sequence validation alone: the frame belongs to this generation and selection and is newer than its publisher's
     * watermark. Duplicates and replays fail it; an accepted frame may still leave the chart unchanged.
     */
    fun accepts(state: LiveMarketState, generation: Long, frame: LiveMarketFrame): Boolean {
        if (generation != state.generation || frame.selection != state.selection) return false
        return frame.stamp.sequenceId > (state.watermarks[watermarkKey(frame)] ?: -1)
    }

    private fun watermarkKey(frame: LiveMarketFrame): Pair<String, String> =
        frame.stamp.sessionId to (if (frame is LiveMarketFrame.Candle) frame.selection.candleTopic else frame.selection.tickTopic)

    /** Every accepted frame advances its watermark, even when merging it changes nothing, so it cannot be replayed. */
    fun receive(state: LiveMarketState, generation: Long, frame: LiveMarketFrame): LiveMarketState {
        if (!accepts(state, generation, frame)) return state
        val key = watermarkKey(frame)
        val result = when (frame) {
            is LiveMarketFrame.Tick -> if (newer(frame.stamp, state.tick?.stamp)) state.copy(tick = frame) else state
            is LiveMarketFrame.Candle -> receiveCandle(state, frame)
        }
        val marks = (state.watermarks - key) + (key to frame.stamp.sequenceId)
        return result.copy(watermarks = marks.entries.toList().takeLast(100).associate { it.toPair() })
    }

    fun snapshot(state: LiveMarketState, generation: Long, rows: List<CandleDto>, now: Instant): LiveMarketState {
        if (generation != state.generation || !state.loading) return state
        val selection = state.selection ?: return state
        val valid = rows.takeLast(MAX_SNAPSHOT_ROWS).mapNotNull { row -> snapshotRow(row, selection, now) }.toMap()
        val accepted = state.pending.filter { (time, frame) -> replacesSnapshot(frame, valid[time], now) }
        val merged = (valid + accepted.mapValues { stampedValue(it.value) }).toSortedMap().entries.toList().takeLast(MAX_CANDLES)
        val retained = merged.map { it.key }.toSet()
        return state.copy(loading = false, snapshotFailed = false, refreshing = false, candles = merged.map { it.value },
            live = accepted.filterKeys { it in retained }, pending = emptyMap())
    }

    /** Streaming continues if REST fails; preserve the failure independently of usable live candles. */
    fun snapshotFailed(state: LiveMarketState, generation: Long, now: Instant): LiveMarketState {
        if (generation != state.generation || !state.loading) return state
        val kept = if (state.refreshing) state.candles else emptyList()
        return snapshot(state, generation, kept, now).copy(snapshotFailed = true)
    }

    private fun snapshotRow(row: CandleDto, selection: LiveSelection, now: Instant): Pair<Instant, CandleDto>? {
        if (row.exchange != selection.exchange || row.instrument != selection.instrument || row.timeframe != selection.timeframe) return null
        if (!LiveFrameDecoder.validCandle(row)) return null
        val openAt = LiveFrameDecoder.validTime(row.openAt, now) ?: return null
        return openAt to row.copy(openAt = openAt.toString())
    }

    private fun receiveCandle(state: LiveMarketState, frame: LiveMarketFrame.Candle): LiveMarketState {
        val previous = state.pending[frame.openAt] ?: state.live[frame.openAt]
        if (!newer(frame.stamp, previous?.stamp)) return state
        if (previous?.complete == true && !frame.complete) return state
        if (state.loading) {
            val buffered = state.copy(pending = bounded(state.pending + (frame.openAt to frame), MAX_PENDING))
            return if (state.refreshing) buffered.copy(candles = displayed(state.candles, frame, previous) ?: state.candles) else buffered
        }
        val merged = displayed(state.candles, frame, previous) ?: return state
        val retained = merged.map { Instant.parse(it.openAt) }.toSet()
        return state.copy(candles = merged, live = (state.live + (frame.openAt to frame)).filterKeys { it in retained })
    }

    /** [candles] with [frame] merged in, or null when the frame may not replace what the chart shows. */
    private fun displayed(candles: List<CandleDto>, frame: LiveMarketFrame.Candle, previous: LiveMarketFrame.Candle?): List<CandleDto>? {
        val rows = candles.associateBy { Instant.parse(it.openAt) }
        if (previous == null && !replacesSnapshot(frame, rows[frame.openAt], frame.stamp.timestamp)) return null
        if (rows.isNotEmpty() && frame.openAt !in rows && frame.openAt < rows.keys.max()) return null
        return (rows + (frame.openAt to stampedValue(frame))).toSortedMap().entries.toList().takeLast(MAX_CANDLES).map { it.value }
    }

    private fun stampedValue(frame: LiveMarketFrame.Candle): CandleDto = frame.value.copy(
        complete = frame.complete, timestamp = frame.stamp.timestamp.toString(),
        sessionId = frame.stamp.sessionId, sequenceId = frame.stamp.sequenceId,
    )

    /** Unknown REST finality is protected conservatively; synthetic cache provenance is domain time. */
    private fun replacesSnapshot(frame: LiveMarketFrame.Candle, row: CandleDto?, now: Instant): Boolean {
        if (row == null) return true
        if (row.complete != false && !frame.complete) return false
        val timestamp = row.timestamp?.let { LiveFrameDecoder.validTime(it, now) } ?: return false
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
