package dev.bench.chesslens

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "dev.bench.chesslens.START"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "chesslens"
        private const val HIDE_MS = 120L
        private const val TICK_FAST_MS = 400L
        private const val TICK_SLOW_MS = 800L

        @Volatile
        var isRunning = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var wm: WindowManager? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val frameLock = Any()
    private var latestImage: Image? = null
    private var screenW = 0
    private var screenH = 0
    private var down = false

    private lateinit var prefs: Prefs
    private var overlay: BoardOverlayView? = null
    private var overlayLp: WindowManager.LayoutParams? = null
    private var panel: LinearLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var status: TextView? = null
    private var lockBtn: Button? = null
    private var sideBtn: Button? = null
    private var panelOnTop = true

    private val boardReader = BoardReader()
    private val tracker = GameTracker()
    private var engine: Engine? = null

    private val busy = AtomicBoolean(false)
    private var tracking = false
    private var awaitingUser = false

    @Volatile
    private var lockedRect: RectF? = null

    @Volatile
    private var lockedWhite = true

    // worker-thread state
    private var lastSeen: CharArray? = null
    private var stable = 0

    private var modeLine = "adjust the box over the board, put the board at the start position, press LOCK"
    private var oppLine = ""
    private var evalLine = ""
    private var altLine = ""
    private var engineLine = ""

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    private fun extraData(i: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else i.getParcelableExtra(EXTRA_DATA)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "ChessLens", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, CHANNEL)
            .setContentTitle("ChessLens")
            .setContentText("Screen capture active")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        if (intent?.action != ACTION_START) {
            shutdown()
            return START_NOT_STICKY
        }
        if (isRunning) return START_NOT_STICKY
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "ChessLens: overlay permission missing", Toast.LENGTH_LONG).show()
            shutdown()
            return START_NOT_STICKY
        }
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data = extraData(intent)
        if (data == null) {
            shutdown()
            return START_NOT_STICKY
        }
        try {
            setup(code, data)
        } catch (e: Exception) {
            Toast.makeText(this, "ChessLens: ${e.message}", Toast.LENGTH_LONG).show()
            shutdown()
        }
        return START_NOT_STICKY
    }

    private fun setup(code: Int, data: Intent) {
        prefs = Prefs(this)
        val w = getSystemService(WindowManager::class.java)
        wm = w
        val b = w.currentWindowMetrics.bounds
        screenW = b.width()
        screenH = b.height()

        val t = HandlerThread("chesslens-worker")
        t.start()
        worker = t
        workerHandler = Handler(t.looper)

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { shutdown() }
            }
        }, main)

        val rd = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 3)
        rd.setOnImageAvailableListener(object : ImageReader.OnImageAvailableListener {
            override fun onImageAvailable(r: ImageReader) {
                val img = r.acquireLatestImage() ?: return
                synchronized(frameLock) {
                    latestImage?.close()
                    latestImage = img
                }
            }
        }, workerHandler)
        reader = rd
        display = p.createVirtualDisplay(
            "chesslens", screenW, screenH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rd.surface, null, null
        )

        buildUi(w)
        startEngine()
        isRunning = true
        renderStatus()
    }

    // ---------- UI ----------

    private fun overlayParams(touchable: Boolean): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(
            screenW, screenH, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        return lp
    }

    private fun smallButton(label: String, onClick: () -> Unit): Button {
        val btn = Button(this)
        btn.text = label
        btn.textSize = 11f
        btn.isAllCaps = false
        btn.minWidth = 0
        btn.minimumWidth = 0
        btn.minHeight = 0
        btn.minimumHeight = 0
        val pad = (8 * resources.displayMetrics.density).toInt()
        btn.setPadding(pad, pad / 2, pad, pad / 2)
        btn.setOnClickListener { onClick() }
        return btn
    }

    private fun buildUi(w: WindowManager) {
        val d = resources.displayMetrics.density

        val ov = BoardOverlayView(this)
        val saved = prefs.loadRect()
        if (saved != null) {
            ov.rect.set(saved)
        } else {
            val s = screenW.toFloat()
            ov.rect.set(0f, (screenH - s) / 2f, s, (screenH + s) / 2f)
        }
        ov.whiteAtBottom = prefs.userWhite
        ov.onRectChanged = { r -> prefs.saveRect(r) }
        val olp = overlayParams(true)
        w.addView(ov, olp)
        overlay = ov
        overlayLp = olp

        val st = TextView(this)
        st.setTextColor(Color.WHITE)
        st.textSize = 12f
        st.typeface = Typeface.MONOSPACE
        st.maxLines = 6
        status = st

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val lock = smallButton("LOCK") { onLockClicked() }
        lockBtn = lock
        val side = smallButton(if (prefs.userWhite) "W" else "B") { onSideClicked() }
        sideBtn = side
        row.addView(lock)
        row.addView(smallButton("RESET") { onResetClicked() })
        row.addView(side)
        row.addView(smallButton("POS") { onPosClicked() })
        row.addView(smallButton("STOP") { shutdown() })

        val pn = LinearLayout(this)
        pn.orientation = LinearLayout.VERTICAL
        pn.setBackgroundColor(Color.argb(190, 0, 0, 0))
        val pad = (6 * d).toInt()
        pn.setPadding(pad, pad, pad, pad)
        pn.addView(st)
        pn.addView(row)

        val plp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        plp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        plp.y = (24 * d).toInt()
        w.addView(pn, plp)
        panel = pn
        panelLp = plp
    }

    private fun setTouchable(t: Boolean) {
        val lp = overlayLp ?: return
        val ov = overlay ?: return
        lp.flags = if (t) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        wm?.updateViewLayout(ov, lp)
    }

    private fun renderStatus() {
        val sb = StringBuilder(modeLine)
        for (s in listOf(oppLine, evalLine, altLine, engineLine)) {
            if (s.isNotEmpty()) sb.append('\n').append(s)
        }
        status?.text = sb.toString()
    }

    private fun sideName(white: Boolean) = if (white) "White" else "Black"

    private fun onPosClicked() {
        val lp = panelLp ?: return
        val pn = panel ?: return
        panelOnTop = !panelOnTop
        lp.gravity = (if (panelOnTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        lp.y = (24 * resources.displayMetrics.density).toInt()
        wm?.updateViewLayout(pn, lp)
    }

    private fun onSideClicked() {
        prefs.userWhite = !prefs.userWhite
        sideBtn?.text = if (prefs.userWhite) "W" else "B"
        overlay?.whiteAtBottom = prefs.userWhite
        enterEditMode("side is now ${sideName(prefs.userWhite)}: re-align, set the start position, LOCK")
    }

    private fun onResetClicked() {
        if (!tracking) return
        workerHandler?.post {
            tracker.reset()
            lastSeen = null
            stable = 0
        }
        engine?.cancel()
        overlay?.arrows = emptyList()
        overlay?.setOpp(-1, -1)
        oppLine = ""
        evalLine = ""
        altLine = ""
        modeLine = "tracking as ${sideName(lockedWhite)}  (reset to start position)"
        awaitingUser = lockedWhite
        if (lockedWhite) engine?.analyse(emptyList(), prefs.moveTimeMs)
        renderStatus()
    }

    private fun enterEditMode(msg: String) {
        tracking = false
        main.removeCallbacks(tick)
        engine?.cancel()
        awaitingUser = false
        overlay?.arrows = emptyList()
        overlay?.setOpp(-1, -1)
        overlay?.editing = true
        setTouchable(true)
        lockBtn?.text = "LOCK"
        modeLine = msg
        oppLine = ""
        evalLine = ""
        altLine = ""
        renderStatus()
    }

    // ---------- capture ----------

    private fun snapshot(): Bitmap? {
        synchronized(frameLock) {
            val img = latestImage ?: return null
            return try {
                val plane = img.planes[0]
                val rowPixels = plane.rowStride / plane.pixelStride
                val bmp = Bitmap.createBitmap(rowPixels, img.height, Bitmap.Config.ARGB_8888)
                plane.buffer.rewind()
                bmp.copyPixelsFromBuffer(plane.buffer)
                if (rowPixels == img.width) bmp else Bitmap.createBitmap(bmp, 0, 0, img.width, img.height)
            } catch (_: Exception) {
                null
            }
        }
    }

    // The overlay is part of the captured frame, so it is hidden briefly while a frame is taken.
    private fun grabFrame(hide: Boolean, cb: (Bitmap?) -> Unit) {
        val ov = overlay ?: return
        if (hide) ov.visibility = View.INVISIBLE
        main.postDelayed({
            val bmp = snapshot()
            ov.visibility = View.VISIBLE
            cb(bmp)
        }, if (hide) HIDE_MS else 0L)
    }

    private fun onLockClicked() {
        val ov = overlay ?: return
        if (tracking) {
            enterEditMode("re-align the box, put the board at the start position, press LOCK")
            return
        }
        val r = RectF(ov.rect)
        val white = prefs.userWhite
        prefs.saveRect(r)
        modeLine = "calibrating..."
        renderStatus()
        grabFrame(true) { bmp ->
            if (bmp == null) {
                modeLine = "no frame from capture yet, press LOCK again"
                renderStatus()
            } else {
                workerHandler?.post {
                    val err = try {
                        boardReader.calibrate(bmp, r, white)
                    } catch (e: Exception) {
                        "calibration error: ${e.message}"
                    }
                    bmp.recycle()
                    main.post {
                        if (err != null) {
                            modeLine = "calibration failed: $err"
                            renderStatus()
                        } else {
                            onCalibrated(r, white)
                        }
                    }
                }
            }
        }
    }

    private fun onCalibrated(r: RectF, white: Boolean) {
        lockedRect = r
        lockedWhite = white
        tracking = true
        overlay?.whiteAtBottom = white
        overlay?.editing = false
        setTouchable(false)
        lockBtn?.text = "RECAL"
        workerHandler?.post {
            tracker.reset()
            lastSeen = null
            stable = 0
        }
        oppLine = ""
        evalLine = ""
        altLine = ""
        modeLine = "tracking as ${sideName(white)}"
        awaitingUser = white
        if (white) engine?.analyse(emptyList(), prefs.moveTimeMs)
        main.removeCallbacks(tick)
        main.post(tick)
        renderStatus()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!tracking) return
            val ov = overlay ?: return
            if (busy.compareAndSet(false, true)) {
                grabFrame(ov.hasContent()) { bmp ->
                    val wh = workerHandler
                    if (bmp == null || wh == null) {
                        busy.set(false)
                    } else {
                        wh.post {
                            try {
                                processFrame(bmp)
                            } catch (e: Exception) {
                                postMode("frame error: ${e.message}")
                            } finally {
                                bmp.recycle()
                                busy.set(false)
                            }
                        }
                    }
                }
            }
            main.postDelayed(this, if (ov.hasContent()) TICK_SLOW_MS else TICK_FAST_MS)
        }
    }

    private fun postMode(s: String) {
        main.post {
            if (tracking && modeLine != s) {
                modeLine = s
                renderStatus()
            }
        }
    }

    // Worker thread.
    private fun processFrame(bmp: Bitmap) {
        val rect = lockedRect ?: return
        val white = lockedWhite
        val base = "tracking as ${sideName(white)}"
        val seen = boardReader.read(bmp, rect, white)
        if (seen == null) {
            lastSeen = null
            stable = 0
            postMode("$base: cannot read board (animation, popup or box moved)")
            return
        }
        val prev = lastSeen
        stable = if (prev != null && prev.contentEquals(seen)) stable + 1 else 1
        lastSeen = seen
        if (stable < 2) return

        val played = tracker.observe(seen)
        if (played == null) {
            postMode("$base: board matches no legal continuation (RESET if the game restarted)")
            return
        }
        if (played.isEmpty()) return

        val moves = tracker.uciMoves.toList()
        val userToMove = tracker.position.whiteToMove == white
        val over = tracker.isOver()
        main.post { onAdvanced(played, moves, userToMove, over) }
    }

    private fun onAdvanced(played: List<Played>, moves: List<String>, userToMove: Boolean, over: Boolean) {
        if (!tracking) return
        val ov = overlay ?: return
        val white = lockedWhite
        val last = played.last()
        val oppPly = if (last.byWhite != white) last else null

        modeLine = "tracking as ${sideName(white)}  ply ${moves.size}"
        ov.setOpp(oppPly?.move?.from ?: -1, oppPly?.move?.to ?: -1)
        ov.arrows = emptyList()
        oppLine = if (oppPly != null) "opp: ${oppPly.text}" else "you: ${last.text}"
        evalLine = ""
        altLine = ""
        awaitingUser = userToMove && !over
        if (over) {
            engine?.cancel()
            evalLine = "game over"
        } else if (userToMove) {
            engine?.analyse(moves, prefs.moveTimeMs)
        } else {
            engine?.cancel()
        }
        renderStatus()
    }

    // ---------- engine ----------

    private fun startEngine() {
        val path = File(applicationInfo.nativeLibraryDir, "libstockfish.so").path
        val e = Engine(
            path,
            { lines -> main.post { onEngineLines(lines) } },
            { _ -> },
            { msg -> main.post { engineLine = msg; renderStatus() } }
        )
        val err = e.start()
        if (err != null) {
            engineLine = err
            renderStatus()
        } else {
            engine = e
        }
    }

    private fun onEngineLines(lines: List<PvLine>) {
        val ov = overlay ?: return
        if (!tracking || !awaitingUser || lines.isEmpty()) return
        val colors = intArrayOf(
            Color.argb(210, 0, 230, 118), Color.argb(150, 255, 193, 7), Color.argb(130, 79, 195, 247)
        )
        val widths = floatArrayOf(0.18f, 0.12f, 0.09f)
        val arrows = ArrayList<Arrow>()
        for (l in lines.sortedByDescending { it.rank }) {
            if (l.move.length < 4) continue
            arrows.add(
                Arrow(
                    sqFromName(l.move.substring(0, 2)),
                    sqFromName(l.move.substring(2, 4)),
                    colors[l.rank - 1],
                    widths[l.rank - 1]
                )
            )
        }
        ov.arrows = arrows
        val best = lines.minByOrNull { it.rank } ?: return
        evalLine = "best ${best.move}  eval ${best.scoreText()}  d${best.depth}"
        altLine = lines.filter { it.rank > 1 }.sortedBy { it.rank }
            .joinToString("  ") { "${it.move} ${it.scoreText()}" }
        renderStatus()
    }

    // ---------- teardown (single path) ----------

    private fun shutdown() {
        if (down) return
        down = true
        tracking = false
        main.removeCallbacksAndMessages(null)
        engine?.close()
        engine = null
        val w = wm
        if (w != null) {
            overlay?.let { try { w.removeView(it) } catch (_: Exception) { } }
            panel?.let { try { w.removeView(it) } catch (_: Exception) { } }
        }
        try { display?.release() } catch (_: Exception) { }
        synchronized(frameLock) {
            latestImage?.close()
            latestImage = null
        }
        try { reader?.close() } catch (_: Exception) { }
        try { projection?.stop() } catch (_: Exception) { }
        worker?.quitSafely()
        isRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}
