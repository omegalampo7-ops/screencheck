package com.omega.screencheck

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var root: LinearLayout
    private var adView: AdView? = null
    private var rewarded: RewardedAd? = null
    private lateinit var unlock: Button

    private val prefs by lazy { getSharedPreferences("sc", Context.MODE_PRIVATE) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 60, 40, 40)
        }
        status = TextView(this).apply { textSize = 16f }
        val open = Button(this).apply {
            text = "1) Open Accessibility settings (turn ScreenCheck ON)"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val help = TextView(this).apply {
            textSize = 14f
            text = "\nAfter it is ON, a small panel appears on top of every app.\n" +
                "2) Open the game. 3) In the panel press SHOT in 5s, then do nothing for 5 seconds.\n" +
                "The panel prints: the app on screen, how many UI nodes it exposes, and what % of the screenshot is black.\n" +
                "Press STOP to remove the panel at any time."
        }
        root.addView(status)
        root.addView(open)
        root.addView(help)
        setContentView(root)

        showUpdateIfAny()
        setupAds()
    }

    override fun onResume() {
        super.onResume()
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val on = am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.packageName == packageName }
        status.text = "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n" +
            "Service: " + (if (on) "ON" else "OFF") + "\n" +
            "takeScreenshot supported: " + (if (Build.VERSION.SDK_INT >= 30) "yes" else "NO (needs Android 11+)")
    }

    // ---------- update prompt ----------

    private fun showUpdateIfAny() {
        if (Update.snoozed(this)) return
        thread {
            val info = Update.check(BuildConfig.VERSION_CODE) ?: return@thread
            runOnUiThread { addUpdateRow(info) }
        }
    }

    private fun addUpdateRow(info: Update.Info) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FFF4D6"))
            setPadding(24, 24, 24, 24)
        }
        card.addView(TextView(this).apply {
            text = "A new version is here ${info.versionName}"
            textSize = 16f
            setTextColor(Color.parseColor("#7A5B00"))
        })
        if (info.notes.isNotBlank()) card.addView(TextView(this).apply {
            text = info.notes
            textSize = 13f
        })
        val err = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#B00020")) }
        card.addView(err)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        val go = Button(this).apply {
            text = "Update now"
            setOnClickListener {
                isEnabled = false
                text = "..."
                thread {
                    val f = Update.download(this@MainActivity, info)
                    runOnUiThread {
                        if (f == null) {
                            err.text = Update.error ?: "Could not download the update right now."
                            isEnabled = true
                            text = "Update now"
                        } else {
                            Update.install(this@MainActivity, f)
                        }
                    }
                }
            }
        }
        val later = Button(this).apply {
            text = "Later"
            setOnClickListener {
                Update.snooze(this@MainActivity)
                root.removeView(card)
            }
        }
        row.addView(later)
        row.addView(go)
        card.addView(row)
        // added after the content and raised, so it is on top rather than behind the screen
        root.addView(card, 2)
        card.elevation = 8f
    }

    // ---------- ads ----------

    private fun unlocked(): Boolean = prefs.getLong("noads_until", 0L) > System.currentTimeMillis()

    private fun setupAds() {
        if (BuildConfig.NO_ADS || unlocked()) return
        MobileAds.initialize(this) {}
        val banner = AdView(this).apply {
            setAdSize(AdSize.BANNER)
            adUnitId = BuildConfig.AD_BANNER_UNIT
        }
        adView = banner
        root.addView(banner)
        banner.loadAd(AdRequest.Builder().build())

        unlock = Button(this).apply {
            text = "Remove ads for 24 hours (watch one video)"
            setOnClickListener { loadRewarded() }
        }
        root.addView(unlock)
    }

    private fun loadRewarded() {
        unlock.isEnabled = false
        unlock.text = "Loading..."
        RewardedAd.load(this, BuildConfig.REWARDED_UNIT, AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewarded = ad
                    unlock.isEnabled = true
                    unlock.text = "Remove ads for 24 hours (watch one video)"
                    ad.show(this@MainActivity) {
                        prefs.edit().putLong("noads_until", System.currentTimeMillis() + 24L * 60 * 60 * 1000).apply()
                        adView?.let { root.removeView(it) }
                        adView = null
                        unlock.visibility = View.GONE
                        Toast.makeText(this@MainActivity, "Ads are off for 24 hours.", Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onAdFailedToLoad(e: LoadAdError) {
                    unlock.isEnabled = true
                    unlock.text = "Remove ads for 24 hours (watch one video)"
                    Toast.makeText(this@MainActivity, "No ad available right now (" + e.code + ").", Toast.LENGTH_LONG).show()
                }
            })
    }
}
