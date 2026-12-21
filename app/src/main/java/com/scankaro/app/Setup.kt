package com.scankaro.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.appcompat.app.AlertDialog

/**
 * On opening the app: asks once for the phone settings Scan Karo needs to work without interruption
 * (battery and mobile data, so Gemini reading is not cut off). Asks again only if something is still off,
 * at most once a day.
 */
object Setup {
    private fun prefs(c: Context) = c.getSharedPreferences("setup", Context.MODE_PRIVATE)

    private fun batteryOk(c: Context): Boolean {
        val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(c.packageName)
    }

    private fun dataOk(c: Context): Boolean {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }

    fun check(a: Activity) {
        val missing = mutableListOf<Pair<String, () -> Unit>>()
        if (!batteryOk(a)) missing += "Battery: let Scan Karo keep working while it reads bills" to { askBattery(a) }
        if (!dataOk(a)) missing += "Mobile data: allow Scan Karo to use data while Data Saver is on" to { askData(a) }
        if (missing.isEmpty()) return
        val last = prefs(a).getLong("asked", 0L)
        if (System.currentTimeMillis() - last < 24 * 3600_000L) return
        prefs(a).edit().putLong("asked", System.currentTimeMillis()).apply()
        AlertDialog.Builder(a)
            .setTitle("Allow Scan Karo to work smoothly")
            .setMessage(
                "Scan Karo needs:\n\n" + missing.joinToString("\n\n") { "• " + it.first } +
                    "\n\nWithout this, the phone can cut the internet while handwritten bills are being read with Gemini."
            )
            .setPositiveButton("Allow") { _, _ -> missing.first().second() }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun askBattery(a: Activity) {
        try {
            a.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + a.packageName)))
        } catch (e: Exception) {
            try { a.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) { }
        }
        // after coming back from the battery screen, ask for data too if needed
        if (!dataOk(a)) pendingData = true
    }

    private var pendingData = false

    /** Call from onResume: continues with the next setting after the user returns */
    fun resume(a: Activity) {
        if (pendingData) {
            pendingData = false
            if (!dataOk(a)) askData(a)
        }
    }

    private fun askData(a: Activity) {
        try {
            a.startActivity(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, Uri.parse("package:" + a.packageName)))
        } catch (e: Exception) {
            try {
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.packageName)))
            } catch (e2: Exception) { }
        }
    }

    /** Used before Gemini reads bills: true if nothing will block it */
    fun ready(c: Context) = batteryOk(c) && dataOk(c) || Build.VERSION.SDK_INT < Build.VERSION_CODES.N
}
