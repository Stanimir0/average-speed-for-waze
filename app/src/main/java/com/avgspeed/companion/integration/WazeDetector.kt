package com.avgspeed.companion.integration

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import com.avgspeed.companion.domain.ForegroundApp
import com.avgspeed.companion.domain.ForegroundReducer

interface WazeDetector {
    fun poll(): ForegroundApp
    fun reset()
}

/**
 * Best-effort detection from UsageStats events (needs user-granted Usage Access). Wall-clock time
 * is used only for the query window. Nothing about other apps is stored.
 */
class UsageStatsWazeDetector(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis,
) : WazeDetector {
    private val usage = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
    private val reducer = ForegroundReducer()
    private var queriedUntil = 0L

    override fun poll(): ForegroundApp {
        val manager = usage ?: return ForegroundApp.UNKNOWN
        val end = now()
        // Overlap covers late events; replaying an ordered suffix gives the same state.
        val begin = if (queriedUntil == 0L) end - INITIAL_LOOKBACK else queriedUntil - OVERLAP
        val events = try {
            manager.queryEvents(begin, end)
        } catch (e: SecurityException) {
            null
        } ?: return ForegroundApp.UNKNOWN
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            val packageName = event.packageName ?: continue
            val activity = event.className ?: ""
            when (event.eventType) {
                RESUMED -> reducer.onResumed(packageName, activity)
                PAUSED, STOPPED -> reducer.onPaused(packageName, activity)
            }
        }
        queriedUntil = end
        return reducer.poll()
    }

    override fun reset() {
        queriedUntil = 0L
        reducer.clear()
    }

    private companion object {
        /** ACTIVITY_RESUMED (MOVE_TO_FOREGROUND before API 29). */
        const val RESUMED = 1
        /** ACTIVITY_PAUSED (MOVE_TO_BACKGROUND before API 29). */
        const val PAUSED = 2
        /** ACTIVITY_STOPPED, API 29+. */
        const val STOPPED = 23
        const val INITIAL_LOOKBACK = 60 * 60 * 1000L
        const val OVERLAP = 10_000L
    }
}
