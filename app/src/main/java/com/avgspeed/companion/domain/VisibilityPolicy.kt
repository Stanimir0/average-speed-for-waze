package com.avgspeed.companion.domain

/**
 * User override. [MANUAL_HIDDEN] lasts until Waze is next opened; [MANUAL_VISIBLE] only matters
 * when Waze cannot be detected. A new Start resets it to [AUTO].
 */
enum class VisibilityOverride { AUTO, MANUAL_HIDDEN, MANUAL_VISIBLE }

/** Heuristic foreground classification; names of other apps are never exposed. */
enum class ForegroundApp { WAZE, OTHER, UNKNOWN }

data class VisibilityInput(
    val trackingActive: Boolean,
    val override: VisibilityOverride,
    val autoShowEnabled: Boolean,
    val usageAccessGranted: Boolean,
    val foreground: ForegroundApp,
    val overlayPermission: Boolean,
    val screenInteractive: Boolean,
    val deviceLocked: Boolean,
)

object VisibilityPolicy {
    /** Automatic mode is in charge: the widget is on screen only while Waze is. */
    fun followsWaze(autoShowEnabled: Boolean, usageAccessGranted: Boolean) =
        autoShowEnabled && usageAccessGranted

    fun shouldShow(i: VisibilityInput): Boolean {
        // Restrictions always win over both manual and automatic visibility.
        if (!i.trackingActive || !i.overlayPermission || !i.screenInteractive || i.deviceLocked) return false
        if (i.override == VisibilityOverride.MANUAL_HIDDEN) return false
        if (followsWaze(i.autoShowEnabled, i.usageAccessGranted)) return i.foreground == ForegroundApp.WAZE
        // Waze cannot be detected (or automatic mode is off): only an explicit Show displays it.
        return i.override == VisibilityOverride.MANUAL_VISIBLE
    }
}
