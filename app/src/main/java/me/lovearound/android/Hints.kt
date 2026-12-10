package me.lovearound.android

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import java.time.Duration
import java.time.Instant

/**
 * What quietly keeps hearts away, for the hints at the top of the home
 * screen: what the phone itself forbids, and devices that have gone quiet.
 */
object Hints {
    /** A device that takes hearts by itself counts as lost after this long out of touch. */
    val LOST_AFTER: Duration = Duration.ofHours(6)

    /**
     * Battery settings say «Ограничено»: Android does not wake the app for a
     * heart, so its notification is never written while the app is closed.
     */
    fun backgroundRestricted(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 28 &&
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true

    /** No Google Play services: no push at all, only the open app. */
    fun noGoogle(context: Context): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS
    }.getOrDefault(false)

    /** The app's page in the phone's settings, where its battery use is. */
    fun appSettings(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun bluetoothSettings(): Intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Lamps, boards and other things that take hearts over their own
 * connection and have been out of touch for [Hints.LOST_AFTER]: a changed
 * Wi-Fi password, a plug pulled. Not apps or watches (a closed laptop is
 * normal), not toys a phone talks for (Bluetooth has its own hint).
 */
fun lostDevices(devices: List<Device>, now: Instant = Instant.now()): List<Device> = devices.filter { device ->
    val seen = device.lastSeenAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
    device.receives && device.online == false && !device.throughPhone && !device.isWatch &&
        kindInfo(device.kind).group == DeviceGroup.Things &&
        seen != null && Duration.between(seen, now) >= Hints.LOST_AFTER
}

/** Telegram that stopped taking hearts because the person blocked the bot. */
fun blockedTelegram(devices: List<Device>): Device? = devices.firstOrNull { it.isTelegram && it.blocked == true }
