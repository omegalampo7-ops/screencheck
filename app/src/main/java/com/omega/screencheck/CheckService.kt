package com.omega.screencheck

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CheckService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var panel: LinearLayout? = null
    private var logView: TextView? = null
    private var lastPkg: String = "?"
    private val lines = ArrayDeque<String>()
    private var stopped = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        showPanel()
        log("service connected, API " + Build.VERSION.SDK_INT)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val p = e?.packageName?.toString() ?: return
        if (p != packageName && p != lastPkg) { lastPkg = p; log("foreground: " + p) }
    }

    override fun onInterrupt() {}

    override fun onDestroy() { removePanel(); super.onDestroy() }

    private fun showPanel() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(200, 20, 20, 20))
            setPadding(8, 8, 8, 8)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, f: () -> Unit) = Button(this).apply {
            text = t; textSize = 11f; setOnClickListener { f() }
        }
        row.addView(btn("SHOT 5s") { log("shot in 5s: leave the screen alone"); main.postDelayed({ shot() }, 5000) })
        row.addView(btn("NODES") { nodes() })
        row.addView(btn("TAP") { tapTest() })
        row.addView(btn("STOP") { stopped = true; log("stopped"); removePanel() })
        val tv = TextView(this).apply { setTextColor(Color.WHITE); textSize = 11f; text = "" }
        val sv = ScrollView(this).apply { addView(tv) }
        box.addView(row)
        box.addView(sv, LinearLayout.LayoutParams(560, 330))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 80 }
        wm.addView(box, lp)
        panel = box; logView = tv
    }

    private fun removePanel() {
        val p = panel ?: return
        try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(p) } catch (_: Exception) {}
        panel = null
    }

    private fun log(s: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        lines.addLast("$t $s")
        while (lines.size > 40) lines.removeFirst()
        main.post { logView?.text = lines.joinToString("\n") }
    }

    private fun countNodes(n: AccessibilityNodeInfo?, depth: Int = 0): Int {
        if (n == null || depth > 40) return 0
        var c = 1
        for (i in 0 until n.childCount) c += countNodes(n.getChild(i), depth + 1)
        return c
    }

    private fun nodes() {
        val root = rootInActiveWindow
        if (root == null) { log("NODES: no window content exposed (null)"); return }
        val c = countNodes(root)
        log("NODES: pkg=" + root.packageName + " count=" + c +
            (if (c <= 3) "  -> tree empty, need image matching" else "  -> tree has content"))
    }

    private fun tapTest() {
        val dm = resources.displayMetrics
        val path = android.graphics.Path().apply { moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.9f) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 80)).build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: android.accessibilityservice.GestureDescription?) { log("TAP completed (bottom center)") }
            override fun onCancelled(d: android.accessibilityservice.GestureDescription?) { log("TAP cancelled") }
        }, null)
        log("TAP dispatched=$ok (taps bottom center of screen)")
    }

    private fun shot() {
        if (stopped) return
        if (Build.VERSION.SDK_INT < 30) { log("SHOT: needs Android 11+"); return }
        nodes()
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                try {
                    val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                    val bmp = hw!!.copy(Bitmap.Config.ARGB_8888, false)
                    r.hardwareBuffer.close()
                    analyze(bmp)
                } catch (e: Exception) { log("SHOT analyze error: " + e.message) }
            }
            override fun onFailure(code: Int) { log("SHOT failed, code=$code (3 = too frequent, 5 = secure window)") }
        })
    }

    private fun analyze(b: Bitmap) {
        val w = b.width; val h = b.height
        var black = 0; var total = 0
        val colors = HashSet<Int>()
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = b.getPixel(x, y)
                val lum = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
                if (lum < 12) black++
                colors.add((c and 0xF0F0F0))
                total++
                x += 24
            }
            y += 24
        }
        val pct = black * 100 / total
        val verdict = if (pct >= 95 || colors.size < 6) "BLACK/BLOCKED (secure window?)" else "OK, real picture"
        log("SHOT ${w}x$h black=$pct% colors=${colors.size} -> $verdict")
        try {
            val f = File(getExternalFilesDir(null), "shot_" + System.currentTimeMillis() + ".png")
            FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
            log("saved " + f.name)
        } catch (e: Exception) { log("save failed: " + e.message) }
    }
}
