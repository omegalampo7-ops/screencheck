package com.omega.screencheck

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The update path, the same shape as Egypt Guide's: a small version.json sits next to the APK,
 * we read it once on launch, and if it names a newer versionCode we offer the download. Nothing
 * installs silently, the file is checked against its sha256, and the system installer does the
 * install so the app's data stays.
 */
object Update {
  val MANIFEST: String = BuildConfig.UPDATE_MANIFEST
  private const val TAG = "ScreenCheck"
  private const val PREFS = "sc"

  data class Info(
    val versionCode: Int,
    val versionName: String,
    val url: String,
    val sha256: String,
    val notes: String
  )

  private fun get(url: String, timeoutMs: Int = 8000): ByteArray {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = timeoutMs
    c.readTimeout = timeoutMs
    c.requestMethod = "GET"
    try {
      if (c.responseCode !in 200..299) throw IllegalStateException("HTTP " + c.responseCode)
      return c.inputStream.use { it.readBytes() }
    } finally {
      c.disconnect()
    }
  }

  /** Null on any failure: offline, bad JSON, nothing newer. Never throws. */
  fun check(currentCode: Int): Info? = try {
    val o = JSONObject(String(get(MANIFEST), Charsets.UTF_8))
    val code = o.optInt("versionCode", 0)
    if (code <= currentCode) null else Info(
      versionCode = code,
      versionName = o.optString("versionName", ""),
      url = o.optString("apk"),
      sha256 = o.optString("sha256"),
      notes = o.optString("notes")
    )
  } catch (e: Throwable) {
    Log.i(TAG, "update check failed: " + e.message)
    null
  }

  fun sha256(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { ins ->
      val buf = ByteArray(1 shl 16)
      while (true) {
        val n = ins.read(buf)
        if (n <= 0) break
        md.update(buf, 0, n)
      }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
  }

  var error: String? = null
    private set

  /** Downloads and verifies. Returns the file, or null with the reason in [error]. */
  fun download(ctx: Context, info: Info): File? {
    val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
    val out = File(dir, "screencheck-" + info.versionCode + ".apk")
    return try {
      out.writeBytes(get(info.url, 60000))
      val got = sha256(out)
      if (info.sha256.isNotBlank() && !got.equals(info.sha256, ignoreCase = true)) {
        out.delete()
        error = "The downloaded file does not match the published one, so it will not be installed."
        null
      } else {
        error = null
        out
      }
    } catch (e: Throwable) {
      Log.i(TAG, "update download failed: " + e.message)
      out.delete()
      error = "The download stopped part way. Try again on wifi."
      null
    }
  }

  /** Hands the verified file to the system installer as an update of this package. */
  fun install(ctx: Context, apk: File) {
    val uri: Uri = FileProvider.getUriForFile(ctx, "com.omega.screencheck.updates", apk)
    val i = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, "application/vnd.android.package-archive")
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    ctx.startActivity(i)
  }

  // ---- "Later" silences the prompt for a day ----
  private const val KEY_SNOOZE = "upd_snooze"
  private const val DAY_MS = 24L * 60 * 60 * 1000

  fun snoozed(ctx: Context): Boolean =
    System.currentTimeMillis() < ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SNOOZE, 0L)

  fun snooze(ctx: Context) {
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putLong(KEY_SNOOZE, System.currentTimeMillis() + DAY_MS).apply()
  }
}
