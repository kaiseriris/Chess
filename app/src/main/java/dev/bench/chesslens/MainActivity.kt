package dev.bench.chesslens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var info: TextView
    private val reqProjection = 1001
    private val reqNotif = 1002

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(pad, pad * 2, pad, pad)

        val title = TextView(this)
        title.text = "ChessLens"
        title.textSize = 26f
        title.typeface = Typeface.DEFAULT_BOLD
        col.addView(title)

        info = TextView(this)
        info.textSize = 13f
        info.setPadding(0, pad / 2, 0, pad / 2)
        col.addView(info)

        val side = RadioGroup(this)
        side.orientation = RadioGroup.HORIZONTAL
        val rw = RadioButton(this)
        rw.text = "I play White"
        rw.id = View.generateViewId()
        val rb = RadioButton(this)
        rb.text = "I play Black"
        rb.id = View.generateViewId()
        side.addView(rw)
        side.addView(rb)
        side.check(if (prefs.userWhite) rw.id else rb.id)
        side.setOnCheckedChangeListener { _, id -> prefs.userWhite = (id == rw.id) }
        col.addView(side)

        val timeLabel = TextView(this)
        timeLabel.setPadding(0, pad, 0, 0)
        val seek = SeekBar(this)
        seek.max = 47
        seek.progress = ((prefs.moveTimeMs - 300) / 100).coerceIn(0, 47)
        timeLabel.text = "Think time: ${prefs.moveTimeMs} ms"
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                prefs.moveTimeMs = 300 + p * 100
                timeLabel.text = "Think time: ${prefs.moveTimeMs} ms"
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        col.addView(timeLabel)
        col.addView(seek)

        val perm = Button(this)
        perm.text = "1. Allow display over other apps"
        perm.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        col.addView(perm)

        val start = Button(this)
        start.text = "2. Start (pick \"Entire screen\")"
        start.setOnClickListener { onStartClicked() }
        col.addView(start)

        val stop = Button(this)
        stop.text = "Stop"
        stop.setOnClickListener {
            stopService(Intent(this, CaptureService::class.java))
            refresh()
        }
        col.addView(stop)

        val help = TextView(this)
        help.textSize = 12f
        help.setPadding(0, pad, 0, 0)
        help.text = "Open the game with the board at the starting position, press LOCK on the floating panel " +
            "after fitting the cyan box to the board. Side (W/B) must match the board orientation on screen."
        col.addView(help)

        val sv = ScrollView(this)
        sv.addView(col)
        setContentView(sv)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val engine = File(applicationInfo.nativeLibraryDir, "libstockfish.so").exists()
        val lines = listOf(
            "engine binary: " + (if (engine) "present" else "MISSING (build with the workflow)"),
            "overlay permission: " + (if (Settings.canDrawOverlays(this)) "granted" else "not granted"),
            "service: " + (if (CaptureService.isRunning) "running" else "stopped")
        )
        info.text = lines.joinToString("\n")
    }

    private fun onStartClicked() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant the overlay permission first", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), reqNotif)
            return
        }
        launchProjection()
    }

    private fun launchProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), reqProjection)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqNotif) launchProjection()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqProjection) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen capture was not allowed", Toast.LENGTH_LONG).show()
            return
        }
        val svc = Intent(this, CaptureService::class.java)
            .setAction(CaptureService.ACTION_START)
            .putExtra(CaptureService.EXTRA_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_DATA, data)
        startForegroundService(svc)
        moveTaskToBack(true)
    }
}
