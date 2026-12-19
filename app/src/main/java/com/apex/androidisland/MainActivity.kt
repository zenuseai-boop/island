package com.apex.androidisland

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var config: IslandConfig
    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Float): Int = (v * density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = IslandConfig.load(this)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F4F2EF"))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(24f), dp(18f), dp(40f))
        }

        col.addView(TextView(this).apply {
            text = "AndroidIsland"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#111111"))
        })
        col.addView(TextView(this).apply {
            text = "Smooth spring physics, compact Volume pill, two-way Drag & Drop Clipboard & staggered blur notifications."
            textSize = 13f
            setTextColor(Color.parseColor("#767676"))
            setPadding(0, dp(4f), 0, dp(16f))
        })

        col.addView(makeCard("PERMISSIONS") { card ->
            card.addView(makeButtonRow(listOf(
                "Overlay Access" to Color.parseColor("#111111") to {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                },
                "Notification Access" to Color.parseColor("#2563EB") to {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                },
                "Accessibility" to Color.parseColor("#7360F2") to {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            )))
        })

        col.addView(makeCard("TEST ISLAND MODES") { card ->
            card.addView(makeButtonRow(listOf(
                "Test Notification" to Color.parseColor("#2563EB") to {
                    startForegroundService(Intent(this, IslandOverlayService::class.java).apply {
                        action = IslandOverlayService.ACTION_SHOW_NOTIF
                        putExtra(IslandOverlayService.EXTRA_APP, "Telegram")
                        putExtra(IslandOverlayService.EXTRA_SENDER, "Zayar Lin")
                        putExtra(IslandOverlayService.EXTRA_MESSAGE, "ငါရောက်ပြီ၊ အပြင်မှာ စောင့်နေတယ်နော် 👍")
                    })
                },
                "Vol −" to Color.parseColor("#3F3F46") to { IslandOverlayService.stepVolume(this, -10) },
                "Vol +" to Color.parseColor("#3F3F46") to { IslandOverlayService.stepVolume(this, +10) },
                "Clipboard" to Color.parseColor("#111111") to {
                    startForegroundService(Intent(this, IslandOverlayService::class.java).apply {
                        action = IslandOverlayService.ACTION_TOGGLE_CLIPBOARD
                    })
                }
            )))
        })

        col.addView(makeCard("ISLAND PHYSICS & GEOMETRY") { card ->
            fun pushConfig() {
                config.save(this)
                if (Settings.canDrawOverlays(this)) {
                    startForegroundService(Intent(this, IslandOverlayService::class.java).apply {
                        action = IslandOverlayService.ACTION_CONFIG_UPDATED
                    })
                }
            }

            card.addView(StepSliderView(this, "Horizontal", -80, 80, 2, 0, config.xDp, "dp") {
                config.xDp = it; pushConfig()
            })
            card.addView(StepSliderView(this, "Top distance", 0, 36, 1, 8, config.yDp, "dp") {
                config.yDp = it; pushConfig()
            })
            card.addView(StepSliderView(this, "Compact width", 100, 220, 10, 156, config.compactWidthDp, "dp") {
                config.compactWidthDp = it; pushConfig()
            })
            card.addView(StepSliderView(this, "Compact height", 24, 52, 2, 34, config.compactHeightDp, "dp") {
                config.compactHeightDp = it; pushConfig()
            })
            card.addView(StepSliderView(this, "Corner radius", 4, 38, 1, 24, config.cornerRadiusDp, "dp") {
                config.cornerRadiusDp = it; pushConfig()
            })
            card.addView(StepSliderView(
                this, "Speed", 0, 4, 1, 2, config.speedIdx,
                labels = arrayOf("Calm", "Soft", "Normal", "Snappy", "Quick")
            ) {
                config.speedIdx = it; pushConfig()
            })
            card.addView(StepSliderView(
                this, "Bounce", 0, 4, 1, 2, config.bounceIdx,
                labels = arrayOf("None", "Low", "Medium", "High", "Max")
            ) {
                config.bounceIdx = it; pushConfig()
            })
            card.addView(StepSliderView(this, "Display time", 2, 8, 1, 4, config.displaySecs, "s") {
                config.displaySecs = it; pushConfig()
            })
        })

        root.addView(col)
        setContentView(root)

        if (Settings.canDrawOverlays(this)) {
            startForegroundService(Intent(this, IslandOverlayService::class.java))
        }
    }

    private fun makeCard(title: String, fill: (LinearLayout) -> Unit): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14f) }
            background = GradientDrawable().apply {
                cornerRadius = dp(20f).toFloat()
                setColor(Color.WHITE)
            }
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#767676"))
            setPadding(0, 0, 0, dp(10f))
        })
        fill(card)
        return card
    }

    private fun makeButtonRow(items: List<Pair<Pair<String, Int>, () -> Unit>>): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        var currentLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEachIndexed { idx, (meta, action) ->
            val (label, bgColor) = meta
            val btn = TextView(this).apply {
                text = label
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply {
                    marginEnd = if (idx % 2 == 0) dp(8f) else 0
                    bottomMargin = dp(8f)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(99f).toFloat()
                    setColor(bgColor)
                }
                setOnClickListener { action() }
            }
            currentLine.addView(btn)
            if (idx % 2 == 1 || idx == items.lastIndex) {
                row.addView(currentLine)
                currentLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            }
        }
        return row
    }
}
