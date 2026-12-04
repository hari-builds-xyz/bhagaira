package xyz.haribuilds.governor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Bare control panel for the Day 0 spike. The real app is screenless; this is only for setup. */
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView

    private val perms = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.ACCESS_FINE_LOCATION,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 96, 32, 32) }
        fun button(label: String, onClick: () -> Unit) =
            root.addView(Button(this).apply { text = label; setOnClickListener { onClick() } })

        button("1. Grant permissions") { requestPermissions(perms, 1) }
        button("2. Battery: unrestricted") { askBatteryExemption() }
        button("Start session") { startSession() }
        button("Stop session") {
            startForegroundService(Intent(this, SpikeService::class.java).setAction(SpikeService.ACTION_STOP))
        }
        status = TextView(this).apply { textSize = 12f; setTextIsSelectable(true) }
        root.addView(ScrollView(this).apply { addView(status) })
        setContentView(root)
    }

    private fun missing() = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private fun startSession() {
        if (missing().isNotEmpty()) { requestPermissions(perms, 1); return }
        startForegroundService(Intent(this, SpikeService::class.java).setAction(SpikeService.ACTION_START))
    }

    private fun askBatteryExemption() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Status.post("battery: already unrestricted"); return
        }
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private val refresh = object : Runnable {
        override fun run() {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            val header = "running=${Status.running}  missing perms=${missing().map { it.substringAfterLast('.') }}  " +
                "battery exempt=${pm.isIgnoringBatteryOptimizations(packageName)}\n\n"
            status.text = header + Status.snapshot()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }
}
