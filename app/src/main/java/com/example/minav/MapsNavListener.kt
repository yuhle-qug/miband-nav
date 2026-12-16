package com.example.minav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MapsNavListener : NotificationListenerService() {

    companion object {
        const val CHANNEL_ID = "minav_channel"
        private const val MAX_LOGS = 40
        private val logs = ArrayDeque<String>()
        private var nextNotifId = 1001

        @Synchronized
        fun addLog(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            if (logs.size >= MAX_LOGS) logs.removeFirst()
            logs.addLast("[$time] $msg")
        }

        @Synchronized
        fun getLogsText(): String =
            if (logs.isEmpty()) "(Chưa có log nào từ Maps)" else logs.reversed().joinToString("\n")

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Chỉ đường Mi Band", NotificationManager.IMPORTANCE_HIGH)
            )
        }

        fun sendAlert(context: Context, title: String, body: String) {
            ensureChannel(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            // Xóa thông báo trước đó và đổi ID để Android + Mi Fitness luôn báo mới
            nm.cancel(nextNotifId)
            nextNotifId = if (nextNotifId >= 1099) 1001 else nextNotifId + 1

            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_directions)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(false)
                .setAutoCancel(true)
                .build()
            nm.notify(nextNotifId, n)
        }
    }

    private val mapsPkg = "com.google.android.apps.maps"
    private val buckets = listOf(50, 200, 500) // mốc gửi thông báo (mét)

    // Hỗ trợ km, m, mét và tránh khớp nhầm từ tiếng Việt/Anh như "min", "mùa"
    private val distRe = Regex("""(\d+(?:[.,]\d+)?)\s*(km|mét|m)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val etaLineRe = Regex("""\b(phút|giờ|min|hr|hrs|eta)\b|·""", RegexOption.IGNORE_CASE)

    private var lastKey = ""
    private var lastBucket = Int.MAX_VALUE

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        addLog("Service onCreate")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        addLog("Listener CONNECTED")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != mapsPkg) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        handle(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == mapsPkg && sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
            lastKey = ""
            lastBucket = Int.MAX_VALUE
            addLog("Maps notif removed -> reset")
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        val parts = extractAllTexts(sbn.notification)
        if (parts.isEmpty()) {
            addLog("Maps notif trống (0 text)")
            return
        }

        // Bỏ các dòng ETA tổng (vd: "12 phút (3,4 km) · 23:15") khi tìm khoảng cách rẽ
        val primaryParts = parts.filterNot { etaLineRe.containsMatchIn(it) }
        val candidates = if (primaryParts.isNotEmpty()) primaryParts else parts
        val all = candidates.joinToString(" ")

        val m = distRe.find(all)
        if (m == null) {
            addLog("Không thấy khoảng cách | raw=${parts.joinToString(" | ").take(120)}")
            return
        }

        val num = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return
        val unit = m.groupValues[2].lowercase(Locale.ROOT)
        val meters = if (unit == "km") (num * 1000).toInt() else num.toInt()

        val instruction = all.replaceFirst(m.value, "").replace(Regex("\\s+"), " ").trim()
        val key = instruction.lowercase(Locale.ROOT)

        if (key != lastKey) {
            lastKey = key
            lastBucket = Int.MAX_VALUE
        }

        val bucket = buckets.firstOrNull { meters <= it }
        if (bucket == null) {
            addLog("Bỏ qua (>500m): ${meters}m | $instruction")
            return
        }
        if (bucket >= lastBucket) return
        lastBucket = bucket

        val title = "${arrow(instruction)} ${meters}m"
        val body = shorten(instruction)
        addLog("GỬI: $title - $body")
        sendAlert(this, title, body)
    }

    private fun extractAllTexts(n: Notification): List<String> {
        val raw = mutableListOf<String>()
        val ex = n.extras

        listOf(
            Notification.EXTRA_TITLE,
            Notification.EXTRA_TITLE_BIG,
            Notification.EXTRA_TEXT,
            Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_SUB_TEXT,
            Notification.EXTRA_INFO_TEXT
        ).forEach { key ->
            ex.getCharSequence(key)?.toString()?.let { raw.add(it) }
        }

        ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { line ->
            raw.add(line.toString())
        }

        // Đọc text từ RemoteViews tùy biến của Google Maps
        @Suppress("DEPRECATION")
        val remoteViews = listOfNotNull(n.bigContentView, n.contentView)
        for (rv in remoteViews) {
            try {
                val root = FrameLayout(this)
                val inflated = rv.apply(this, root)
                collectTextViews(inflated, raw)
            } catch (t: Throwable) {
                addLog("Lỗi đọc RemoteViews: ${t.javaClass.simpleName}")
            }
        }

        return raw
            .map { it.replace('\u00A0', ' ').replace('\u202F', ' ').replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun collectTextViews(v: View, out: MutableList<String>) {
        if (v is TextView) {
            v.text?.toString()?.let { out.add(it) }
        } else if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectTextViews(v.getChildAt(i), out)
            }
        }
    }

    private fun arrow(s: String): String {
        val t = s.lowercase(Locale.ROOT)
        return when {
            "quay đầu" in t || "u-turn" in t -> "↩"
            "vòng xuyến" in t || "vòng xoay" in t || "roundabout" in t -> "⟳"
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
}
