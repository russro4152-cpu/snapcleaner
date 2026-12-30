package com.example.snapcleaner

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(56, 96, 56, 56)
        }

        val tvTitle = TextView(this).apply {
            text = "Snap Gönderilmiş İstek Temizleyici"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, 24)
        }

        val tvInfo = TextView(this).apply {
            text = "1. Erişilebilirlik iznini aç.\n" +
                "2. Başlat'a bas.\n" +
                "3. Snapchat > Profil > Arkadaş Ekle > (⋮) > Son Eklenenler ekranını aç.\n\n" +
                "Uygulama önce listenin en altına iner, ardından en eski isteklerden başlayarak yukarı doğru temizler."
            textSize = 14f
            setPadding(0, 0, 0, 32)
        }
        }

        tvStatus = TextView(this).apply {
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, 40)
        }

        val btnSettings = Button(this).apply {
            text = "1. Erişilebilirlik İznini Aç"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        btnToggle = Button(this).apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 24
            }
            layoutParams = lp
            setOnClickListener {
                if (!isAccessibilityServiceEnabled()) {
                    Toast.makeText(
                        this@MainActivity,
                        "Önce Erişilebilirlik iznini etkinleştirin.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }

                if (SnapchatCleanerService.isRunning) {
                    SnapchatCleanerService.stop()
                    Toast.makeText(this@MainActivity, "Durduruldu", Toast.LENGTH_SHORT).show()
                } else {
                    SnapchatCleanerService.start()
                    Toast.makeText(
                        this@MainActivity,
                        "En alta inilecek, sonra en eskiden silinecek.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                refreshUi()
            }
        }

        btnSettings.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        layout.addView(tvTitle)
        layout.addView(tvInfo)
        layout.addView(tvStatus)
        layout.addView(btnSettings)
        layout.addView(btnToggle)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        val enabled = isAccessibilityServiceEnabled()
        val running = SnapchatCleanerService.isRunning
        val removed = SnapchatCleanerService.removedCount

        tvStatus.text = when {
            !enabled -> "Durum: Erişilebilirlik izni kapalı"
            running -> "Durum: Çalışıyor (${SnapchatCleanerService.modeLabel()}) • Tıklanan: $removed"
            else -> "Durum: Hazır • Tıklanan: $removed"
        }

        btnToggle.text = if (running) "2. Durdur" else "2. En Eskiden Başlat"
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedService = "$packageName/${SnapchatCleanerService::class.java.canonicalName}"
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentName = splitter.next()
            if (componentName.equals(expectedService, ignoreCase = true)) {
                return true
            }
        }
        return false
    }
}
