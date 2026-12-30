package com.home.nenek

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import com.home.grandmacall.android.SecureStore
import com.home.grandmacall.shared.CallJournal
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CallStatus(val label: String) {
    RECEIVED("Received"),
    RINGING("Ringing"),
    ANSWERED("Answered"),
    ALARM_FAILED("Alarm could not start"),
    EXPIRED("Too old, not rung"),
    MISSED("Interrupted, not answered"),
}

data class CallRecord(
    val callId: String,
    val test: Boolean,
    val receivedAt: Long,
    val alarmStartedAt: Long?,
    val acknowledgedAt: Long?,
    val status: CallStatus,
    /** Extra presses and repeated network messages that did not start another alarm. */
    val duplicates: Int,
) {
    val responseMs: Long? get() = if (acknowledgedAt != null && alarmStartedAt != null) acknowledgedAt - alarmStartedAt else null
}

/** Call history in a local database. A database fault is logged and never blocks an alarm. */
class History(context: Context, private val log: EventLog) : CallJournal {
    private val database = object : SQLiteOpenHelper(SecureStore.deviceContext(context), "history.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) = db.execSQL(
            """CREATE TABLE calls (
                call_id TEXT PRIMARY KEY, test INTEGER NOT NULL, received_at INTEGER NOT NULL,
                alarm_at INTEGER, ack_at INTEGER, status TEXT NOT NULL, duplicates INTEGER NOT NULL DEFAULT 0)""",
        )

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private val _version = MutableStateFlow(0)

    /** Changes whenever the history changes. */
    val version: StateFlow<Int> = _version.asStateFlow()

    override fun received(callId: UUID, test: Boolean) = insert(callId, test, CallStatus.RECEIVED)
    override fun expired(callId: UUID) = insert(callId, false, CallStatus.EXPIRED)
    override fun alarmStarted(callId: UUID) = set(callId, CallStatus.RINGING, "alarm_at")
    override fun alarmFailed(callId: UUID) = set(callId, CallStatus.ALARM_FAILED, null)
    override fun acknowledged(callId: UUID) = set(callId, CallStatus.ANSWERED, "ack_at")
    override fun duplicate(callId: UUID) = countDuplicate(callId)
    override fun repeated(callId: UUID, ringing: UUID) = countDuplicate(ringing)
    fun missed(callId: UUID) = set(callId, CallStatus.MISSED, null)

    fun latest(limit: Int = 200): List<CallRecord> = guard(emptyList()) {
        database.readableDatabase.rawQuery(
            "SELECT call_id, test, received_at, alarm_at, ack_at, status, duplicates FROM calls ORDER BY received_at DESC LIMIT $limit",
            null,
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        CallRecord(
                            callId = rows.getString(0),
                            test = rows.getInt(1) == 1,
                            receivedAt = rows.getLong(2),
                            alarmStartedAt = if (rows.isNull(3)) null else rows.getLong(3),
                            acknowledgedAt = if (rows.isNull(4)) null else rows.getLong(4),
                            status = CallStatus.entries.firstOrNull { it.name == rows.getString(5) } ?: CallStatus.RECEIVED,
                            duplicates = rows.getInt(6),
                        ),
                    )
                }
            }
        }
    }

    fun find(callId: UUID): CallRecord? = latest().firstOrNull { it.callId == callId.toString() }

    fun clear() = change { it.delete("calls", null, null) }

    private fun insert(callId: UUID, test: Boolean, status: CallStatus) = change {
        val row = ContentValues().apply {
            put("call_id", callId.toString())
            put("test", if (test) 1 else 0)
            put("received_at", System.currentTimeMillis())
            put("status", status.name)
        }
        it.insertWithOnConflict("calls", null, row, SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun set(callId: UUID, status: CallStatus, timeColumn: String?) = change {
        val row = ContentValues().apply {
            put("status", status.name)
            if (timeColumn != null) put(timeColumn, System.currentTimeMillis())
        }
        it.update("calls", row, "call_id = ?", arrayOf(callId.toString()))
    }

    private fun countDuplicate(callId: UUID) = change {
        it.execSQL("UPDATE calls SET duplicates = duplicates + 1 WHERE call_id = ?", arrayOf(callId.toString()))
    }

    private fun change(action: (SQLiteDatabase) -> Unit) {
        guard(Unit) { action(database.writableDatabase) }
        synchronized(this) { _version.value += 1 }
    }

    private fun <T> guard(fallback: T, action: () -> T): T = try {
        action()
    } catch (e: SQLiteException) {
        log.add("History error: ${e.message}")
        fallback
    }
}
