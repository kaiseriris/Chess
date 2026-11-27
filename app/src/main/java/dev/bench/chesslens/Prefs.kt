package dev.bench.chesslens

import android.content.Context
import android.graphics.RectF

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("chesslens", Context.MODE_PRIVATE)

    var userWhite: Boolean
        get() = sp.getBoolean("userWhite", true)
        set(v) {
            sp.edit().putBoolean("userWhite", v).apply()
        }

    var moveTimeMs: Int
        get() = sp.getInt("moveTimeMs", 1500)
        set(v) {
            sp.edit().putInt("moveTimeMs", v).apply()
        }

    fun loadRect(): RectF? {
        val s = sp.getFloat("bs", 0f)
        if (s <= 0f) return null
        val x = sp.getFloat("bx", 0f)
        val y = sp.getFloat("by", 0f)
        return RectF(x, y, x + s, y + s)
    }

    fun saveRect(r: RectF) {
        sp.edit()
            .putFloat("bx", r.left)
            .putFloat("by", r.top)
            .putFloat("bs", minOf(r.width(), r.height()))
            .apply()
    }
}
