package dev.bench.chesslens

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

class Arrow(val from: Int, val to: Int, val color: Int, val widthFactor: Float)

// Full-screen overlay. Editing mode: draggable/resizable board box. Run mode: arrows and highlights.
class BoardOverlayView(ctx: Context) : View(ctx) {
    val rect = RectF()

    var editing = true
        set(v) {
            field = v
            invalidate()
        }
    var whiteAtBottom = true
        set(v) {
            field = v
            invalidate()
        }
    var arrows: List<Arrow> = emptyList()
        set(v) {
            field = v
            invalidate()
        }
    var onRectChanged: ((RectF) -> Unit)? = null

    private var oppFrom = -1
    private var oppTo = -1

    private enum class Drag { NONE, MOVE, RESIZE }

    private var drag = Drag.NONE
    private var lastX = 0f
    private var lastY = 0f
    private val density = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
    }
    private val head = Path()

    fun setOpp(from: Int, to: Int) {
        oppFrom = from
        oppTo = to
        invalidate()
    }

    fun hasContent(): Boolean = !editing && (arrows.isNotEmpty() || oppFrom >= 0)

    private fun cx(sq: Int): Float = rect.left + (Geometry.col(sq, whiteAtBottom) + 0.5f) * rect.width() / 8f
    private fun cy(sq: Int): Float = rect.top + (Geometry.row(sq, whiteAtBottom) + 0.5f) * rect.height() / 8f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editing) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val near = hypot(e.x - rect.right, e.y - rect.bottom) < 36f * density
                drag = when {
                    near -> Drag.RESIZE
                    rect.contains(e.x, e.y) -> Drag.MOVE
                    else -> Drag.NONE
                }
                lastX = e.x
                lastY = e.y
                return drag != Drag.NONE
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - lastX
                val dy = e.y - lastY
                lastX = e.x
                lastY = e.y
                when (drag) {
                    Drag.MOVE -> rect.offset(dx, dy)
                    Drag.RESIZE -> {
                        val s = max(8f * 24f, rect.width() + (dx + dy) / 2f)
                        rect.right = rect.left + s
                        rect.bottom = rect.top + s
                    }
                    Drag.NONE -> Unit
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drag != Drag.NONE) onRectChanged?.invoke(RectF(rect))
                drag = Drag.NONE
                return true
            }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        if (rect.width() <= 0f) return
        if (editing) {
            drawEditor(c)
            return
        }
        drawOpp(c)
        for (a in arrows) drawArrow(c, a)
    }

    private fun drawEditor(c: Canvas) {
        stroke.color = Color.CYAN
        stroke.strokeWidth = 3f * density
        c.drawRect(rect, stroke)
        stroke.color = Color.argb(110, 0, 255, 255)
        stroke.strokeWidth = 1f * density
        val cell = rect.width() / 8f
        for (i in 1 until 8) {
            c.drawLine(rect.left + i * cell, rect.top, rect.left + i * cell, rect.bottom, stroke)
            c.drawLine(rect.left, rect.top + i * cell, rect.right, rect.top + i * cell, stroke)
        }
        fill.color = Color.CYAN
        c.drawCircle(rect.right, rect.bottom, 14f * density, fill)
        c.drawText("drag box / corner to fit the board", rect.left + 8f * density, rect.top - 8f * density, label)
    }

    private fun drawOpp(c: Canvas) {
        if (oppFrom < 0 || oppTo < 0) return
        val half = rect.width() / 16f
        stroke.color = Color.argb(220, 255, 82, 82)
        stroke.strokeWidth = 3f * density
        for (sq in intArrayOf(oppFrom, oppTo)) {
            c.drawRect(cx(sq) - half, cy(sq) - half, cx(sq) + half, cy(sq) + half, stroke)
        }
    }

    private fun drawArrow(c: Canvas, a: Arrow) {
        val cell = rect.width() / 8f
        val x1 = cx(a.from)
        val y1 = cy(a.from)
        val x2 = cx(a.to)
        val y2 = cy(a.to)
        val len = hypot(x2 - x1, y2 - y1)
        if (len < 1f) return
        val ux = (x2 - x1) / len
        val uy = (y2 - y1) / len
        val headLen = cell * 0.42f
        val shaftEndX = x2 - ux * headLen
        val shaftEndY = y2 - uy * headLen

        stroke.color = a.color
        stroke.strokeWidth = cell * a.widthFactor
        stroke.strokeCap = Paint.Cap.BUTT
        c.drawLine(x1, y1, shaftEndX, shaftEndY, stroke)

        val nx = -uy
        val ny = ux
        val half = headLen * 0.62f
        head.reset()
        head.moveTo(x2, y2)
        head.lineTo(shaftEndX + nx * half, shaftEndY + ny * half)
        head.lineTo(shaftEndX - nx * half, shaftEndY - ny * half)
        head.close()
        fill.color = a.color
        c.drawPath(head, fill)
    }
}
