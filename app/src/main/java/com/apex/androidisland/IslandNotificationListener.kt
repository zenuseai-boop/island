package com.apex.androidisland

import android.app.Notification
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.io.ByteArrayOutputStream

class IslandNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notif = sbn?.notification ?: return
        if (sbn.packageName == packageName) return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val msg = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (sender.isEmpty() && msg.isEmpty()) return

        val appName = runCatching {
            val ai = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault("App")

        val avatarBytes = extractLargeIconBytes(notif)

        val intent = Intent(this, IslandOverlayService::class.java).apply {
            action = IslandOverlayService.ACTION_SHOW_NOTIF
            putExtra(IslandOverlayService.EXTRA_APP, appName)
            putExtra(IslandOverlayService.EXTRA_SENDER, sender.ifEmpty { appName })
            putExtra(IslandOverlayService.EXTRA_MESSAGE, msg)
            if (avatarBytes != null) putExtra(IslandOverlayService.EXTRA_AVATAR, avatarBytes)
        }
        startForegroundService(intent)
    }

    private fun extractLargeIconBytes(notif: Notification): ByteArray? {
        val icon: Icon = notif.getLargeIcon() ?: return null
        val drawable = icon.loadDrawable(this) ?: return null
        val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null) {
            drawable.bitmap
        } else {
            val w = drawable.intrinsicWidth.coerceAtLeast(64)
            val h = drawable.intrinsicHeight.coerceAtLeast(64)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it)
                drawable.setBounds(0, 0, w, h)
                drawable.draw(c)
            }
        }
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            out.toByteArray()
        }
    }
}
