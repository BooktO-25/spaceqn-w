package com.spaceq.kiosk

import android.content.Intent
import android.app.Activity
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    private lateinit var overlayStatus: TextView

    override fun onResume() {
        super.onResume()
        Foreground.onResume()
        val ok = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)
        overlayStatus.text = if (ok) {
            "Display over other apps: ALLOWED"
        } else {
            "Display over other apps: NOT ALLOWED - boot start and keep-on-top will not work on Android 10+"
        }
    }

    override fun onPause() {
        Foreground.onPause()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun label(t: String) = TextView(this).apply {
            text = t
            textSize = 14f
            setPadding(0, pad, 0, 4)
        }

        col.addView(TextView(this).apply {
            text = "SpaceQ Kiosk"
            textSize = 24f
        })

        col.addView(label("Page URL"))
        val urlInput = EditText(this).apply {
            setText(Prefs.url(this@SettingsActivity))
            hint = "https://your-display-url"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        col.addView(urlInput)

        col.addView(label("Auto-reload every N minutes (0 = off)"))
        val reloadInput = EditText(this).apply {
            setText(Prefs.reloadMinutes(this@SettingsActivity).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        col.addView(reloadInput)

        col.addView(label("Settings PIN (blank = no PIN)"))
        val pinInput = EditText(this).apply {
            setText(Prefs.pin(this@SettingsActivity))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setSingleLine()
        }
        col.addView(pinInput)

        col.addView(label("Offline media limit in MB (default 1024 = 1 GB)"))
        val limitInput = EditText(this).apply {
            setText(Prefs.cacheLimitMb(this@SettingsActivity).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        col.addView(limitInput)

        val cacheInfo = TextView(this).apply {
            textSize = 13f
            text = "Stored offline: ${MediaCache.usedBytes() / (1024 * 1024)} MB in " +
                "${MediaCache.fileCount()} files"
        }
        col.addView(cacheInfo)
        col.addView(Button(this).apply {
            text = "Device & stored media"
            setOnClickListener { startActivity(Intent(this@SettingsActivity, StoredMediaActivity::class.java)) }
        })

        col.addView(label("Known Wi-Fi networks (joined automatically when there is no internet)"))
        val wifiBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(wifiBox)
        val wifiStatus = TextView(this).apply { textSize = 13f }

        fun refreshWifi() {
            wifiBox.removeAllViews()
            for (n in WifiHelper.list(this)) {
                wifiBox.addView(Button(this).apply {
                    text = "Remove: ${n.ssid}"
                    setOnClickListener {
                        val rest = WifiHelper.list(this@SettingsActivity).filter { it.ssid != n.ssid }
                        WifiHelper.save(this@SettingsActivity, rest)
                        refreshWifi()
                    }
                })
            }
            wifiStatus.text = WifiHelper.lastStatus
        }

        val ssidInput = EditText(this).apply {
            hint = "Wi-Fi name (SSID)"
            setSingleLine()
        }
        val passInput = EditText(this).apply {
            hint = "Password (blank = open network)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        col.addView(ssidInput)
        col.addView(passInput)
        col.addView(Button(this).apply {
            text = "Add Wi-Fi"
            setOnClickListener {
                val s = ssidInput.text.toString().trim()
                val p = passInput.text.toString()
                if (s.isEmpty()) {
                    ssidInput.error = "Enter the Wi-Fi name"
                    return@setOnClickListener
                }
                if (p.isNotEmpty() && p.length < 8) {
                    passInput.error = "At least 8 characters"
                    return@setOnClickListener
                }
                val next = WifiHelper.list(this@SettingsActivity).filter { it.ssid != s } + KnownWifi(s, p)
                WifiHelper.save(this@SettingsActivity, next)
                ssidInput.setText("")
                passInput.setText("")
                refreshWifi()
            }
        })
        col.addView(wifiStatus)
        col.addView(Button(this).apply {
            text = "Open Android Wi-Fi settings"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                } catch (_: Exception) {
                }
            }
        })
        refreshWifi()

        val bootBox = CheckBox(this).apply {
            text = "Start automatically on boot"
            isChecked = Prefs.startOnBoot(this@SettingsActivity)
        }
        col.addView(bootBox)

        val keepBox = CheckBox(this).apply {
            text = "Keep on top (relaunch if someone opens another app)"
            isChecked = Prefs.keepOnTop(this@SettingsActivity)
        }
        col.addView(keepBox)

        val setupBox = CheckBox(this).apply {
            text = "Setup mode: pause keep-on-top for 15 minutes (resumes by itself)"
            isChecked = Prefs.setupActive(this@SettingsActivity)
            setOnCheckedChangeListener { _, on ->
                Prefs.setSetupMinutes(this@SettingsActivity, if (on) 15 else 0)
                Toast.makeText(
                    this@SettingsActivity,
                    if (on) "Setup mode ON for 15 min" else "Setup mode OFF - kiosk will take over again",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        col.addView(setupBox)

        overlayStatus = TextView(this).apply { textSize = 13f }
        col.addView(overlayStatus)

        val save = Button(this).apply { text = "Save & Start" }
        col.addView(save)

        if (Build.VERSION.SDK_INT >= 23) {
            col.addView(Button(this).apply {
                text = "Allow 'Display over other apps' (needed for boot start on Android 10+)"
                setOnClickListener {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            })
        }

        col.addView(Button(this).apply {
            text = "Clear offline media (re-downloads what is assigned)"
            setOnClickListener {
                MediaCache.clearAll()
                cacheInfo.text = "Stored offline: 0 MB in 0 files"
                Toast.makeText(this@SettingsActivity, "Offline media cleared", Toast.LENGTH_SHORT).show()
            }
        })

        col.addView(Button(this).apply {
            text = "Reset web data (cache, cookies; the screen must be re-paired)"
            setOnClickListener {
                WebView(this@SettingsActivity).apply { clearCache(true); destroy() }
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                Toast.makeText(this@SettingsActivity, "Cleared", Toast.LENGTH_SHORT).show()
            }
        })

        save.setOnClickListener {
            var u = urlInput.text.toString().trim()
            if (u.isEmpty()) {
                urlInput.error = "Enter a URL"
                return@setOnClickListener
            }
            if (!u.contains("://")) u = "https://$u"
            val minutes = reloadInput.text.toString().toIntOrNull() ?: 0
            Prefs.save(
                this, u, minutes, pinInput.text.toString(),
                bootBox.isChecked, keepBox.isChecked
            )
            Prefs.setCacheLimitMb(this, (limitInput.text.toString().toIntOrNull() ?: 1024).coerceAtLeast(64))
            Foreground.syncService(this)
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
            finish()
        }

        setContentView(
            ScrollView(this).apply {
                addView(
                    col,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
        )
    }
}
