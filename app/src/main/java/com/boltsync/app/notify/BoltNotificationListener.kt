package com.boltsync.app.notify

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.boltsync.app.ble.WatchBleManager

class BoltNotificationListener : NotificationListenerService() {

    companion object {
        val DEFAULT_ALLOWED = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "com.instagram.android",
            "com.discord",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.google.android.dialer",
            "com.android.dialer",
            "com.google.android.gm"
        )
    }

    private var lastKey = ""
    private var lastTime = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = getSharedPreferences("boltsync_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("fwd_notifs", true)) return
        if (sbn.packageName == packageName) return

        val allowAll = prefs.getBoolean("notif_allow_all", false)
        if (!allowAll) {
            val allowed = prefs.getStringSet("notif_allowed_pkgs", DEFAULT_ALLOWED) ?: DEFAULT_ALLOWED
            if (!allowed.contains(sbn.packageName)) return
        }

        val n = sbn.notification ?: return
        if ((n.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val ble = WatchBleManager.getInstance(applicationContext)
        if (!ble.isConnected.value) return

        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val combined = listOf(title, text).filter { it.isNotEmpty() }.joinToString(": ")
        if (combined.isBlank()) return

        val now = System.currentTimeMillis()
        val dedup = "${sbn.packageName}|$combined"
        if (dedup == lastKey && now - lastTime < 3000L) return
        lastKey = dedup
        lastTime = now

        val msgType = mapPackageToType(sbn.packageName)
        ble.pushNotification(msgType, combined.take(120))
    }

    private fun mapPackageToType(pkg: String): Int = when {
        pkg.contains("dialer") || pkg.contains("telecom") || pkg.contains("incallui") -> 0
        pkg.contains("mms") || pkg.contains("messaging") -> 1
        pkg.contains("whatsapp") -> 6
        pkg.contains("facebook") || pkg.contains("orca") -> 5
        pkg.contains("twitter") -> 7
        pkg.contains("instagram") -> 11
        pkg.contains("snapchat") -> 13
        pkg.contains("telegram") -> 16
        pkg.contains("discord") -> 17
        else -> 14
    }
}
