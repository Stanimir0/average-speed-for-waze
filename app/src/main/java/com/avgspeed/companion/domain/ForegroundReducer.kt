package com.avgspeed.companion.domain

/**
 * Turns activity resume/pause events into "is Waze in front". Only Waze's own activity class
 * names are remembered; other apps are reduced to a single flag.
 */
class ForegroundReducer(
    private val targetPackage: String = WAZE_PACKAGE,
    private val hideAfterPolls: Int = 2,
) {
    private val resumedTargetActivities = mutableSetOf<String>()
    private var otherInFront = false
    private var seenAnything = false
    private var reported = ForegroundApp.UNKNOWN
    private var notWazePolls = 0

    fun onResumed(packageName: String, activity: String) {
        seenAnything = true
        if (packageName == targetPackage) {
            resumedTargetActivities.add(activity)
            otherInFront = false
        } else {
            resumedTargetActivities.clear()
            otherInFront = true
        }
    }

    fun onPaused(packageName: String, activity: String) {
        if (packageName != targetPackage) return
        seenAnything = true
        resumedTargetActivities.remove(activity)
    }

    private fun current(): ForegroundApp = when {
        resumedTargetActivities.isNotEmpty() -> ForegroundApp.WAZE
        otherInFront -> ForegroundApp.OTHER
        seenAnything -> ForegroundApp.OTHER
        else -> ForegroundApp.UNKNOWN
    }

    /** Call once per poll after feeding events. Shows at once, hides after a short debounce. */
    fun poll(): ForegroundApp {
        val now = current()
        if (now == ForegroundApp.WAZE) {
            notWazePolls = 0
            reported = now
        } else if (reported != ForegroundApp.WAZE || ++notWazePolls >= hideAfterPolls) {
            notWazePolls = 0
            reported = now
        }
        return reported
    }

    fun clear() {
        resumedTargetActivities.clear()
        otherInFront = false
        seenAnything = false
        notWazePolls = 0
        reported = ForegroundApp.UNKNOWN
    }

    companion object {
        const val WAZE_PACKAGE = "com.waze"
    }
}
