package com.example.minav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

class MapsNavListener : NotificationListenerService() {

    private val mapsPkg = "com.google.android.apps.maps"
    private val channelId = "minav_channel"
    private val notifId = 1001
    private val buckets = listOf(50, 200, 500)   // mốc gửi thông báo (mét)

    private var lastKey = ""
    private var lastBucket = Int.MAX_VALUE

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Chỉ đường Mi Band", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = handle(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == mapsPkg) { lastKey = ""; lastBucket = Int.MAX_VALUE }
    }

    private fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName != mapsPkg) return
        val ex = sbn.notification.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val all = "$title $text"

        val distRe = Regex("(\\d+(?:[.,]\\d+)?)\\s*(km|m)\\b", RegexOption.IGNORE_CASE)
        val m = distRe.find(all) ?: return
        val num = m.groupValues[1].replace(',', '.').toDouble()
        val meters = if (m.groupValues[2].equals("km", true)) (num * 1000).toInt() else num.toInt()

        val instruction = all.replace(distRe, "").trim()
        val key = instruction.lowercase()

        if (key != lastKey) { lastKey = key; lastBucket = Int.MAX_VALUE }

        val bucket = buckets.firstOrNull { meters <= it } ?: return   // xa hơn 500m thì bỏ qua
        if (bucket >= lastBucket) return
        lastBucket = bucket

        send("${arrow(instruction)} ${meters}m", shorten(instruction))
    }

    private fun arrow(s: String): String {
        val t = s.lowercase()
        return when {
            "quay đầu" in t || "u-turn" in t -> "↩"
            "vòng xuyến" in t || "roundabout" in t -> "⟳"
            "phải" in t || "right" in t -> "→"
            "trái" in t || "left" in t -> "←"
            else -> "↑"
        }
    }

    private fun shorten(s: String): String {
        var r = s.replace(Regex("(?i)(rẽ|quẹo|đi|chếch|hơi|turn|slight|keep|head|onto|toward|vào|sang|về)\\s*"), " ")
            .replace(Regex("(?i)\\b(phải|trái|thẳng|right|left|straight)\\b"), " ")
            .replace(Regex("(?i)\\b(đường|phố|street|st\\.?|road)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (r.length > 16) {
            val w = r.split(" ")
            r = if (w.size > 2) w.takeLast(2).joinToString(" ") else r
        }
        return if (r.length > 16) r.take(15) + "…" else r.ifEmpty { s.take(16) }
    }

    private fun send(title: String, body: String) {
        val n = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(notifId, n)
    }
}
