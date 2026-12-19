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
        private const val PREFS = "minav_logs"
        private const val KEY_LOGS = "lines"
        private const val MAX_LOGS = 40

        private val logs = ArrayDeque<String>()
        private var loaded = false
        private var nextNotifId = 1001

        @Volatile var isConnected = false
        @Volatile var totalPosted = 0
        @Volatile var mapsPosted = 0

        private fun ensureLoadedLocked(context: Context) {
            if (loaded) return
            loaded = true
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LOGS, "") ?: ""
            if (saved.isNotEmpty()) {
                saved.split("\n").filter { it.isNotBlank() }.takeLast(MAX_LOGS).forEach {
                    logs.addLast(it)
                }
            }
        }

        @Synchronized
        fun addLog(context: Context, msg: String) {
            ensureLoadedLocked(context)
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            while (logs.size >= MAX_LOGS) logs.removeFirst()
            logs.addLast("[$time] $msg")
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LOGS, logs.joinToString("\n"))
                .apply()
        }

        @Synchronized
        fun getLogsText(context: Context): String {
            ensureLoadedLocked(context)
            return if (logs.isEmpty()) "(Chưa có log nào)" else logs.reversed().joinToString("\n")
        }

        @Synchronized
        fun clearLogs(context: Context) {
            logs.clear()
            loaded = true
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_LOGS)
                .apply()
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Chỉ đường Mi Band", NotificationManager.IMPORTANCE_HIGH)
            )
        }

        fun sendAlert(context: Context, title: String, body: String) {
            ensureChannel(context)
            val nm = context.getSystemService(NotificationManager::class.java)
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

    private val distRe = Regex("""(\d+(?:[.,]\d+)?)\s*(km|mét|m)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val arriveRe = Regex(
        """^\s*(arriving|arrived|you have arrived|đang đến|đã đến(?:\s+nơi)?|đến nơi)(?!\p{L})""",
        RegexOption.IGNORE_CASE
    )
    private val etaLineRe = Regex(
        """^\s*(arrive|đến)(?!\p{L})|\d+\s*(phút|giờ|min|mins|hr|hrs)(?!\p{L})""",
        RegexOption.IGNORE_CASE
    )
    private val edgeSepRe = Regex("""^[\s·•\-–—,:|]+|[\s·•\-–—,:|]+$""")

    private var lastKey = ""
    private var lastBucket = Int.MAX_VALUE
    private var lastSentTime = 0L
    private var announcedArrival = false

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        addLog(this, "Service onCreate")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        addLog(this, "Listener CONNECTED")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
        addLog(this, "Listener DISCONNECTED")
    }

    override fun onDestroy() {
        isConnected = false
        addLog(this, "Service onDestroy")
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        totalPosted++
        if (sbn.packageName != mapsPkg) return
        mapsPosted++
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) {
            addLog(this, "Bỏ qua Maps GROUP_SUMMARY")
            return
        }
        handle(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == mapsPkg && sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
            lastKey = ""
            lastBucket = Int.MAX_VALUE
            lastSentTime = 0L
            announcedArrival = false
            addLog(this, "Maps notif removed -> reset")
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        val parts = extractAllTexts(sbn.notification)
        if (parts.isEmpty()) {
            addLog(this, "Maps notif trống (0 text)")
            return
        }

        // Báo khi đã/đang tới đích (Maps bỏ số mét)
        val arrivePart = parts.firstOrNull { arriveRe.containsMatchIn(it) }
        if (arrivePart != null) {
            if (!announcedArrival) {
                announcedArrival = true
                val place = parts
                    .filter { it != arrivePart && !etaLineRe.containsMatchIn(it) }
                    .joinToString(" ")
                    .replace(Regex("(?i)^\\s*(at|tại)\\s+"), "")
                    .replace(edgeSepRe, "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                val body = shortenPlace(place)
                addLog(this, "GỬI: Đã đến nơi" + if (body.isNotEmpty()) " - $body" else "")
                sendAlert(this, "Đã đến nơi", body)
            }
            return
        }

        val nonEtaParts = parts.filterNot { etaLineRe.containsMatchIn(it) }
        val candidates = if (nonEtaParts.isNotEmpty()) nonEtaParts else parts

        var distPart: String? = null
        var m: MatchResult? = null
        for (p in candidates) {
            val found = distRe.find(p)
            if (found != null) {
                distPart = p
                m = found
                break
            }
        }

        if (m == null || distPart == null) {
            addLog(this, "Không thấy khoảng cách | raw=${parts.joinToString(" | ").take(120)}")
            return
        }

        announcedArrival = false

        val num = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return
        val unit = m.groupValues[2].lowercase(Locale.ROOT)
        val meters = if (unit == "km") (num * 1000).toInt() else num.toInt()

        var instruction = distPart.replaceFirst(m.value, "")
            .replace(edgeSepRe, "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (instruction.isEmpty()) {
            instruction = candidates.filter { it != distPart }
                .joinToString(" ")
                .replace(edgeSepRe, "")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        val key = instruction.lowercase(Locale.ROOT)
        if (key != lastKey) {
            lastKey = key
            lastBucket = Int.MAX_VALUE
            lastSentTime = 0L
        }

        val bucket = buckets.firstOrNull { meters <= it }
        if (bucket == null) {
            addLog(this, "Bỏ qua (>500m): ${meters}m | $instruction")
            return
        }
        if (bucket >= lastBucket) return

        // Chống rung 2 lần liên tiếp trong vòng 10 giây cho cùng một khúc rẽ
        val now = System.currentTimeMillis()
        if (now - lastSentTime < 10_000L) return

        lastBucket = bucket
        lastSentTime = now

        val dir = directionLabel(instruction)
        val title = if (dir == "đi thẳng") {
            "Đi thẳng tiếp ${meters}m"
        } else {
            "${meters}m nữa $dir"
        }
        val body = shorten(instruction)
        addLog(this, "GỬI: $title" + if (body.isNotEmpty()) " - $body" else "")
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

        @Suppress("DEPRECATION")
        val remoteViews = listOfNotNull(n.bigContentView, n.contentView)
        for (rv in remoteViews) {
            try {
                val root = FrameLayout(this)
                val inflated = rv.apply(this, root)
                collectTextViews(inflated, raw)
            } catch (t: Throwable) {
                addLog(this, "Lỗi đọc RemoteViews: ${t.javaClass.simpleName}")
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

    private fun directionLabel(s: String): String {
        val t = s.lowercase(Locale.ROOT)
        return when {
            "quay đầu" in t || "u-turn" in t -> "quay đầu"
            "vòng xuyến" in t || "vòng xoay" in t || "roundabout" in t -> "vào vòng xuyến"
            "đến nơi" in t || "destination" in t -> "đến nơi"
            ("chếch" in t || "slight" in t || "keep" in t) && ("phải" in t || "right" in t) -> "chếch phải"
            ("chếch" in t || "slight" in t || "keep" in t) && ("trái" in t || "left" in t) -> "chếch trái"
            "phải" in t || "right" in t -> "rẽ phải"
            "trái" in t || "left" in t -> "rẽ trái"
            else -> "đi thẳng"
        }
    }

    private fun shorten(s: String): String {
        val hasPast = Regex("(?i)(?<!\\p{L})(past|qua)(?!\\p{L})").containsMatchIn(s)

        var r = s.replace(Regex("(?i)(?<!\\p{L})(rẽ|quẹo|đi|chếch|hơi|turn|slight|keep|head|onto|towards?|past|continue|vào|sang|về|qua)(?!\\p{L})"), " ")
            .replace(Regex("(?i)(?<!\\p{L})(phải|trái|thẳng|right|left|straight)(?!\\p{L})"), " ")
            .replace(Regex("(?i)(?<!\\p{L})(đường|phố|street|st\\.?|road)(?!\\p{L})"), " ")
            .replace(Regex("[·•|]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (r.length > 16) {
            val w = r.split(" ")
            r = if (w.size > 2) w.takeLast(2).joinToString(" ") else r
        }
        if (r.length > 16) {
            r = r.take(15) + "…"
        }
        return if (hasPast && r.isNotEmpty()) "Qua $r" else r
    }

    private fun shortenPlace(s: String): String {
        var r = s.replace(Regex("[·•|]+"), " ").replace(Regex("\\s+"), " ").trim()
        if (r.length > 18) {
            val w = r.split(" ")
            r = if (w.size > 2) w.takeLast(2).joinToString(" ") else r
        }
        return if (r.length > 18) r.take(17) + "…" else r
    }
}
