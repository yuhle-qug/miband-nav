package com.example.minav

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var logView: TextView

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
                refreshUi()
            }
        })

        root.addView(Button(this).apply {
            text = "Làm mới log"
            setOnClickListener { refreshUi() }
        })

        logView = TextView(this).apply {
            textSize = 12f
            setTextIsSelectable(true)
        }
        root.addView(ScrollView(this).apply { addView(logView) })

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        val listeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        val hasListener = listeners.contains(packageName)
        if (hasListener) {
            try {
                NotificationListenerService.requestRebind(ComponentName(this, MapsNavListener::class.java))
            } catch (_: Throwable) {
            }
        }

        val nm = getSystemService(NotificationManager::class.java)
        val hasPost = nm.areNotificationsEnabled() && (
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            )

        statusView.text = """
            Quyền đọc thông báo: ${if (hasListener) "ĐÃ BẬT" else "CHƯA BẬT"}
            Quyền gửi thông báo: ${if (hasPost) "ĐÃ BẬT" else "CHƯA BẬT"}
        """.trimIndent()
        logView.text = MapsNavListener.getLogsText()
    }
}
