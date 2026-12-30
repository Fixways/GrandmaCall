package com.home.grandmacall.shared

import java.util.UUID

/** Starts and stops the real alarm. */
interface AlarmPort {
    /** Must return true only if the person can actually notice the alert. */
    fun start(test: Boolean): Boolean
    fun stop()
}

/** Permanent record of calls, shown as history. */
interface CallJournal {
    fun received(callId: UUID, test: Boolean)
    fun alarmStarted(callId: UUID)
    fun alarmFailed(callId: UUID)
    fun duplicate(callId: UUID)

    /** Grandma pressed again while [ringing] was already sounding. */
    fun repeated(callId: UUID, ringing: UUID)
    fun acknowledged(callId: UUID)
    fun expired(callId: UUID)
}

/** Keeps [CallDesk.snapshot] across restarts, so an old call can never ring twice. */
interface DeskStore {
    fun load(): String?
    fun save(snapshot: String)
}

/**
 * The receiver's single source of truth about calls: one call ID starts one alarm, whatever
 * the network repeats, and only a person can move a call to ACKNOWLEDGED.
 */
class CallDesk(
    private val alarm: AlarmPort,
    private val journal: CallJournal,
    private val store: DeskStore,
) {
    private val states = object : LinkedHashMap<UUID, RingState>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<UUID, RingState>?) = size > MEMORY
    }

    init {
        restore(store.load())
    }

    val ringing: List<UUID>
        @Synchronized get() = states.filterValues { it == RingState.RINGING }.keys.toList()

    @Synchronized
    fun call(callId: UUID, test: Boolean, fresh: Boolean): RingState {
        when (states[callId]) {
            RingState.RINGING, RingState.ACKNOWLEDGED -> {
                journal.duplicate(callId)
                return states.getValue(callId)
            }
            else -> Unit
        }
        if (!fresh) {
            journal.expired(callId)
            return RingState.EXPIRED
        }
        val current = ringing.firstOrNull()
        if (current != null) {
            journal.repeated(callId, current)
            put(callId, RingState.RINGING)
            return RingState.RINGING
        }
        journal.received(callId, test)
        val started = try {
            alarm.start(test)
        } catch (e: RuntimeException) {
            false
        }
        return if (started) {
            journal.alarmStarted(callId)
            put(callId, RingState.RINGING)
            RingState.RINGING
        } else {
            // Not remembered as seen, so the sender's next attempt gets a real second chance.
            journal.alarmFailed(callId)
            RingState.ALARM_FAILED
        }
    }

    @Synchronized
    fun stateOf(callId: UUID): RingState = states[callId] ?: RingState.UNKNOWN

    /** The person touched the screen. Returns every call this answers. */
    @Synchronized
    fun acknowledge(): List<UUID> {
        val answered = ringing
        try {
            alarm.stop()
        } finally {
            answered.forEach {
                states[it] = RingState.ACKNOWLEDGED
                journal.acknowledged(it)
            }
            save()
        }
        return answered
    }

    /** Ends ringing without claiming that anyone responded, for example after a crash long ago. */
    @Synchronized
    fun abandon(): List<UUID> {
        val lost = ringing
        try {
            alarm.stop()
        } finally {
            lost.forEach { states.remove(it) }
            save()
        }
        return lost
    }

    private fun put(callId: UUID, state: RingState) {
        states[callId] = state
        save()
    }

    private fun save() = store.save(snapshot())

    fun snapshot(): String = states.entries.joinToString("\n") { "${it.key} ${it.value.code}" }

    private fun restore(text: String?) {
        text?.lineSequence()?.forEach { line ->
            val parts = line.split(' ')
            if (parts.size == 2) {
                try {
                    states[UUID.fromString(parts[0])] = RingState.of(parts[1].toInt())
                } catch (e: IllegalArgumentException) {
                    // Skip a damaged line rather than lose the listener.
                } catch (e: ProtocolException) {
                    // Same.
                }
            }
        }
    }

    private companion object {
        const val MEMORY = 200
    }
}
