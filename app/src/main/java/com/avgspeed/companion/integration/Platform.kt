package com.avgspeed.companion.integration

import android.Manifest
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.avgspeed.companion.domain.ForegroundReducer
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

/** Permission, device-state and intent queries in one place. */
object Platform {
    fun hasFineLocation(c: Context) = granted(c, Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasCoarseLocation(c: Context) = granted(c, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun canDrawOverlays(c: Context) = Settings.canDrawOverlays(c)

    fun notificationsEnabled(c: Context) = NotificationManagerCompat.from(c).areNotificationsEnabled()

    fun isLocationEnabled(c: Context): Boolean {
        val manager = c.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return LocationManagerCompat.isLocationEnabled(manager)
    }

    fun hasUsageAccess(c: Context): Boolean {
        val ops = c.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        }
        return when (mode) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT -> granted(c, Manifest.permission.PACKAGE_USAGE_STATS)
            else -> false
        }
    }

    fun hasPlayServices(c: Context): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    fun isScreenInteractive(c: Context) =
        (c.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

    fun isDeviceLocked(c: Context) =
        (c.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked ?: false

    fun isWazeInstalled(c: Context): Boolean = try {
        c.packageManager.getPackageInfo(ForegroundReducer.WAZE_PACKAGE, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** Official Waze deep link; opens a browser page when Waze is absent. */
    fun openWaze(c: Context): Boolean = startSafely(c, Intent(Intent.ACTION_VIEW, Uri.parse(WAZE_URL)))

    fun overlaySettings(c: Context) =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${c.packageName}"))

    fun usageAccessSettings() = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)

    fun locationSettings() = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)

    fun appSettings(c: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))

    fun startSafely(c: Context, intent: Intent): Boolean = try {
        c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    private fun granted(c: Context, permission: String) =
        ContextCompat.checkSelfPermission(c, permission) == PackageManager.PERMISSION_GRANTED

    const val WAZE_URL = "https://waze.com/ul"
}
