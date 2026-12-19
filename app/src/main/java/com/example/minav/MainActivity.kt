package com.example.minav

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private var didAutoRebind = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapsNavListener.ensureChannel(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        statusView = TextView(this)
        root.addView(statusView)

        root.addView(Button(this).apply {
            text = "1) Cấp quyền đọc thông báo"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        })

        root.addView(Button(this).apply {
            text = "2) Cấp quyền gửi thông báo"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                }
            }
        })

        root.addView(Button(this).apply {
            text = "3) Test gửi thông báo ngay"
            setOnClickListener {
                MapsNavListener.sendAlert(this@MainActivity, "50m nữa rẽ phải", "Đ. Lĩnh Nam")
                MapsNavListener.addLog(this@MainActivity, "TEST: đã gọi sendAlert()")
                refreshUi()
            }
        })

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(Button(this).apply {
            text = "Làm mới"
            setOnClickListener { refreshUi() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(Button(this).apply {
            text = "Copy log"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("MiNav log", MapsNavListener.getLogsText(this@MainActivity)))
                Toast.makeText(this@MainActivity, "Đã copy log", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(Button(this).apply {
            text = "Xóa log"
            setOnClickListener {
                MapsNavListener.clearLogs(this@MainActivity)
                refreshUi()
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(actionRow)

        logView = TextView(this).apply { textSize = 12f }
        root.addView(
            ScrollView(this).apply { addView(logView) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        val listeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        val hasListener = listeners.contains(packageName)
        if (!hasListener) didAutoRebind = false

        if (hasListener && !MapsNavListener.isConnected && !didAutoRebind) {
            didAutoRebind = true
            try {
                NotificationListenerService.requestRebind(ComponentName(this, MapsNavListener::class.java))
                MapsNavListener.addLog(this, "UI: gọi requestRebind()")
                logView.postDelayed({
                    if (!isFinishing && !isDestroyed) updateText(hasListener)
                }, 700L)
            } catch (t: Throwable) {
                MapsNavListener.addLog(this, "UI: lỗi requestRebind: ${t.javaClass.simpleName}")
            }
        }

        updateText(hasListener)
    }

    private fun updateText(hasListener: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        val hasPost = nm.areNotificationsEnabled() && (
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            )

        statusView.text = """
            Quyền đọc thông báo: ${if (hasListener) "ĐÃ BẬT" else "CHƯA BẬT"}
            Quyền gửi thông báo: ${if (hasPost) "ĐÃ BẬT" else "CHƯA BẬT"}
            Listener đang nối: ${if (MapsNavListener.isConnected) "CÓ" else "CHƯA"}
            Thông báo đã nhận: tất cả=${MapsNavListener.totalPosted}, Maps=${MapsNavListener.mapsPosted}
        """.trimIndent()
        logView.text = MapsNavListener.getLogsText(this)
    }
}
