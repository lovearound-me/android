package me.lovearound.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Notifications: Android's permission, this phone's Firebase Cloud Messaging
 * token, and what a heart does. The server sends each heart as a bare data
 * message, only while this phone takes hearts, outside its pause and quiet
 * hours; the phone writes the notification the way Settings say, or glows
 * if the app is in front.
 */
object Push {
    private const val PREFS = "push"
    /** Hearts with the phone's sound and buzz. */
    const val CHANNEL = "hearts"
    /** «Вибрация» off: no sound, no buzz. */
    const val QUIET_CHANNEL = "hearts-quiet"
    const val EXTRA_TAPPED = "me.lovearound.android.TAPPED"

    fun init(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
                .setApplicationId(Config.FIREBASE_ANDROID_APP)
                .setApiKey(Config.FIREBASE_ANDROID_KEY)
                .setProjectId(Config.FIREBASE_PROJECT)
                .setGcmSenderId(Config.FIREBASE_SENDER)
                .build())
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Сердечки"), NotificationManager.IMPORTANCE_HIGH).apply {
            description = tr("Когда кто-то думает о тебе")
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 60, 120, 60)
        })
        manager.createNotificationChannel(NotificationChannel(QUIET_CHANNEL, tr("Сердечки без вибрации"), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = tr("Когда кто-то думает о тебе")
            setSound(null, null)
            enableVibration(false)
        })
    }

    /** A heart can show: the permission, the app's notifications and the channel a heart goes to are all on. */
    fun allowed(context: Context): Boolean {
        if (!permitted(context)) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return !channelOff(context)
    }

    private fun permitted(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun channel(context: Context) = if (NotifyLook.vibrates(context)) CHANNEL else QUIET_CHANNEL

    /** «Сердечки» (or the quiet one) switched off on its own in the phone's settings. */
    private fun channelOff(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(channel(context))?.importance == NotificationManager.IMPORTANCE_NONE

    /**
     * Android's own question can still be put: never asked yet, or once
     * declined. After that Android stays silent and only its settings help.
     */
    fun canAsk(activity: android.app.Activity): Boolean {
        if (Build.VERSION.SDK_INT < 33 || permitted(activity)) return false
        val asked = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("asked", false)
        return !asked || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("asked", true).apply()
    }

    /** The phone's settings page where they are off: the channel's, or the app's. */
    fun settingsIntent(context: Context): Intent =
        if (permitted(context) && NotificationManagerCompat.from(context).areNotificationsEnabled() && channelOff(context))
            Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, channel(context))
        else
            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)

    /** The token, once Firebase gives it; kept for signing out. */
    fun token(done: () -> Unit) {
        try {
            FirebaseMessaging.getInstance().isAutoInitEnabled = true
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                val context = FirebaseApp.getInstance().applicationContext
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("token", token).apply()
                done()
            }
        } catch (e: Exception) {
            // No Google Play services: the app still glows while open.
        }
    }

    fun lastToken(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("token", null)

    fun gotToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("token", token).apply()
    }

    /** Signed out: Firebase forgets this phone's token, whatever the server still holds. */
    fun forget(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("token").apply()
        try {
            FirebaseMessaging.getInstance().isAutoInitEnabled = false
            FirebaseMessaging.getInstance().deleteToken()
        } catch (e: Exception) {}
    }

    /** A heart as a notification: new emoji each time, never who. */
    fun notify(context: Context) {
        if (!allowed(context)) return
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_TAPPED, true)
        val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = NotifyLook.current(context).text(NotifyLook.withWords(context))
        val notification = NotificationCompat.Builder(context, if (NotifyLook.vibrates(context)) CHANNEL else QUIET_CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFFE0596B.toInt())
            .setContentTitle("Love Around")
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        try {
            NotificationManagerCompat.from(context).notify((System.currentTimeMillis() % 100000).toInt(), notification)
        } catch (e: SecurityException) {}
    }
}

/** Where Firebase Cloud Messaging hands a heart and a new token. */
class Messaging : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        Push.gotToken(this, token)
        LoveAround.model?.let { model -> model.scope.launchMain { model.syncPush() } }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["kind"] != "signal") return
        val model = LoveAround.model
        if (model != null && model.inFront) {
            // In front: glow instead of a notification.
            model.scope.launchMain { model.receive() }
        } else {
            Push.notify(this)
            heartForToys()
        }
    }

    /**
     * The app is not in front, or not running at all: a Bluetooth-only toy
     * of this phone's still gets its heart. Android has nothing that passes
     * a notification on to a toy by itself, so the app connects and writes
     * the event here, in the few seconds Android gives a message.
     */
    private fun heartForToys() {
        if (!ToyCenter.hasToys(this)) return
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            val model = LoveAround.model ?: AppModel(applicationContext, null).also { LoveAround.model = it }
            model.heartForToysBehind(wait = 7000) { done.countDown() }
        }
        // Android may stop the app once this returns.
        done.await(9, TimeUnit.SECONDS)
    }
}
