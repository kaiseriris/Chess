package dev.bench.chesslens

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Screen cell (col, row) for a square. col 0 = left, row 0 = top.
object Geometry {
    fun col(sq: Int, whiteAtBottom: Boolean): Int = if (whiteAtBottom) sq and 7 else 7 - (sq and 7)
    fun row(sq: Int, whiteAtBottom: Boolean): Int = if (whiteAtBottom) 7 - (sq shr 3) else (sq shr 3)
}

object Tuning {
    // Fraction of each square cropped away on every side before sampling (labels, borders).
    const val MARGIN = 0.18f

    // Samples per axis per square.
    const val GRID = 20

    // Minimum normalized correlation to accept a piece match. Uncalibrated: tune per theme.
    const val MIN_NCC = 0.40f
}

class BoardReader {
    private class Region(val px: IntArray, val size: Int)

    // piece char -> [dark-square template, light-square template], each unit-norm zero-mean.
    private val templates = HashMap<Char, Array<FloatArray?>>()
    private var emptySdLimit = 0f

    val isCalibrated: Boolean get() = templates.isNotEmpty()

    private fun isLight(sq: Int): Boolean = (((sq and 7) + (sq shr 3)) and 1) == 1

    private fun loadRegion(bmp: Bitmap, rect: RectF): Region? {
        val size = min(rect.width(), rect.height()).toInt()
        val x = rect.left.roundToInt()
        val y = rect.top.roundToInt()
        if (size < 8 * 24 || x < 0 || y < 0 || x + size > bmp.width || y + size > bmp.height) return null
        val px = IntArray(size * size)
        bmp.getPixels(px, 0, size, x, y, size, size)
        return Region(px, size)
    }

    private fun sampleSquare(reg: Region, col: Int, row: Int, out: FloatArray) {
        val g = Tuning.GRID
        val cell = reg.size / 8f
        val m = cell * Tuning.MARGIN
        val inner = cell - 2f * m
        val ox = col * cell + m
        val oy = row * cell + m
        for (j in 0 until g) {
            for (i in 0 until g) {
                var acc = 0f
                for (sj in 0 until 3) {
                    for (si in 0 until 3) {
                        val x = (ox + (i + (si + 0.5f) / 3f) * inner / g).toInt().coerceIn(0, reg.size - 1)
                        val y = (oy + (j + (sj + 0.5f) / 3f) * inner / g).toInt().coerceIn(0, reg.size - 1)
                        val c = reg.px[y * reg.size + x]
                        acc += ((c shr 16) and 0xFF) * 0.299f +
                            ((c shr 8) and 0xFF) * 0.587f +
                            (c and 0xFF) * 0.114f
                    }
                }
                out[j * g + i] = acc / 9f
            }
        }
    }

    // In place: subtract mean, scale to unit norm. Returns the standard deviation before scaling.
    private fun normalize(v: FloatArray): Float {
        var mean = 0f
        for (x in v) mean += x
        mean /= v.size
        var ss = 0f
        for (i in v.indices) {
            v[i] -= mean
            ss += v[i] * v[i]
        }
        val norm = sqrt(ss)
        if (norm > 1e-6f) {
            for (i in v.indices) v[i] /= norm
        }
        return sqrt(ss / v.size)
    }

    // Board must be at the starting position and the box aligned. Returns null on success, else a reason.
    fun calibrate(bmp: Bitmap, rect: RectF, whiteAtBottom: Boolean): String? {
        val reg = loadRegion(bmp, rect) ?: return "board box is outside the screen or too small"
        val g = Tuning.GRID
        val start = Position.start().board
        val sums = HashMap<Char, Array<FloatArray?>>()
        val counts = HashMap<Char, IntArray>()
        var maxEmptySd = 0f
        var minPieceSd = Float.MAX_VALUE
        val v = FloatArray(g * g)

        for (sq in 0 until 64) {
            sampleSquare(reg, Geometry.col(sq, whiteAtBottom), Geometry.row(sq, whiteAtBottom), v)
            val sd = normalize(v)
            val c = start[sq]
            if (c == '.') {
                maxEmptySd = max(maxEmptySd, sd)
                continue
            }
            minPieceSd = min(minPieceSd, sd)
            val ci = if (isLight(sq)) 1 else 0
            val arr = sums.getOrPut(c) { arrayOfNulls<FloatArray>(2) }
            val cnt = counts.getOrPut(c) { IntArray(2) }
            val acc = arr[ci] ?: FloatArray(g * g).also { arr[ci] = it }
            for (i in v.indices) acc[i] += v[i]
            cnt[ci]++
        }

        val limit = maxEmptySd * 1.5f + 2f
        if (minPieceSd <= limit) {
            return "start position not detected (piece sd %.1f vs empty sd %.1f): align the box, side must match".format(
                minPieceSd, maxEmptySd
            )
        }

        templates.clear()
        for ((piece, arr) in sums) {
            val out = arrayOfNulls<FloatArray>(2)
            for (ci in 0..1) {
                val s = arr[ci] ?: continue
                normalize(s)
                out[ci] = s
            }
            templates[piece] = out
        }
        emptySdLimit = limit
        return null
    }

    // Returns the 64-square piece map, or null when anything is unreadable.
    fun read(bmp: Bitmap, rect: RectF, whiteAtBottom: Boolean): CharArray? {
        if (templates.isEmpty()) return null
        val reg = loadRegion(bmp, rect) ?: return null
        val g = Tuning.GRID
        val out = CharArray(64)
        val v = FloatArray(g * g)
        var whiteKings = 0
        var blackKings = 0

        for (sq in 0 until 64) {
            sampleSquare(reg, Geometry.col(sq, whiteAtBottom), Geometry.row(sq, whiteAtBottom), v)
            val sd = normalize(v)
            if (sd < emptySdLimit) {
                out[sq] = '.'
                continue
            }
            val ci = if (isLight(sq)) 1 else 0
            var best = '.'
            var bestScore = -2f
            for ((piece, arr) in templates) {
                val t = arr[ci] ?: arr[1 - ci] ?: continue
                var dot = 0f
                for (i in v.indices) dot += v[i] * t[i]
                if (dot > bestScore) {
                    bestScore = dot
                    best = piece
                }
            }
            if (best == '.' || bestScore < Tuning.MIN_NCC) return null
            out[sq] = best
            if (best == 'K') whiteKings++
            if (best == 'k') blackKings++
        }
        if (whiteKings != 1 || blackKings != 1) return null
        return out
    }
}
