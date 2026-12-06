package com.anas.camera

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * The bundled model, and the honest account of what it costs.
 *
 * It is a real super-resolution network (Real-ESRGAN x4plus, 33 MB) running on the phone.
 * A 12 megapixel frame through a network this size is minutes of work on a mid-range chip,
 * not seconds, so the app does not pretend otherwise: it measures one tile first, works out
 * how much of the frame fits in the time budget, runs the model on a proxy that size, and
 * prints both the seconds and the resolution on the card. If the phone cannot afford even
 * one tile, the model is skipped and the classical pipeline does the whole job.
 */
object SuperRes {

    private const val TILE = 128
    private const val PAD = 12

    class Out(
        val bmp: Bitmap,
        val ms: Long,
        val proxyW: Int,
        val proxyH: Int,
        val tiles: Int,
        val calMs: Long
    )

    @Volatile
    var lastReason: String = ""
        private set

    fun run(am: AssetManager, src: Bitmap, budgetMs: Long, onProgress: (Int, String) -> Unit): Out? {
        lastReason = ""
        if (!SrEngine.ensure(am)) {
            lastReason = "المحرك مش محمّل (" + SrEngine.reason() + ")"
            return null
        }
        val t0 = System.currentTimeMillis()

        // One tile, twice. The first pays for paging the weights in; the second is the
        // steady state we can actually budget against.
        // Calibrate at the size the real work runs at. The old 96 was cheaper to measure and
        // then every estimate was low by (128/96)^2 = 1.78x, so a 30 s budget ran for 53 s.
        val cal = minOf(TILE, src.width, src.height)
        var calMs = 0L
        for (round in 0 until 2) {
            var crop: Bitmap? = null
            var tileOut: Bitmap? = null
            try {
                crop = Bitmap.createBitmap(src, 0, 0, cal, cal)
                tileOut = Bitmap.createBitmap(cal * 4, cal * 4, Bitmap.Config.ARGB_8888)
                val t1 = System.currentTimeMillis()
                val good = SrEngine.nativeTile(crop, tileOut)
                calMs = (System.currentTimeMillis() - t1).coerceAtLeast(1L)
                if (!good) {
                    lastReason = "النموذج مش بيشتغل على الجهاز"
                    return null
                }
            } catch (t: Throwable) {
                lastReason = "النموذج فشل: " + (t.message ?: "خطأ")
                return null
            } finally {
                if (crop != null) try { crop.recycle() } catch (e: Throwable) {}
                if (tileOut != null) try { tileOut.recycle() } catch (e: Throwable) {}
            }
        }
        onProgress(5, "النموذج: " + calMs + " مللي لكل بلاطة")

        val maxTiles = ((budgetMs * 0.8) / calMs.toDouble()).toInt()
        if (maxTiles < 1) {
            lastReason = "النموذج بطيء جداً على الجهاز (" + calMs + " مللي للبلاطة)"
            return null
        }
        val maxPixels = maxTiles.toLong() * TILE * TILE
        val srcPixels = src.width.toLong() * src.height
        val scale = sqrt(minOf(1.0, maxPixels.toDouble() / srcPixels.toDouble()))
        val pw = (src.width * scale).toInt().coerceAtLeast(48)
        val ph = (src.height * scale).toInt().coerceAtLeast(48)

        val proxy: Bitmap
        val big: Bitmap
        try {
            proxy = Bitmap.createScaledBitmap(src, pw, ph, true)
            big = Bitmap.createBitmap(pw * 4, ph * 4, Bitmap.Config.ARGB_8888)
        } catch (oom: Throwable) {
            lastReason = "مفيش ذاكرة كفاية للنموذج"
            return null
        }

        val canvas = Canvas(big)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val cols = ceil(pw / TILE.toDouble()).toInt()
        val rows = ceil(ph / TILE.toDouble()).toInt()
        val total = cols * rows
        var done = 0
        var failed = false

        for (ry in 0 until rows) {
            if (failed) break
            for (rx in 0 until cols) {
                val x0 = rx * TILE
                val y0 = ry * TILE
                val tw = minOf(TILE, pw - x0)
                val th = minOf(TILE, ph - y0)
                val sx = (x0 - PAD).coerceAtLeast(0)
                val sy = (y0 - PAD).coerceAtLeast(0)
                val sw = (x0 + tw + PAD).coerceAtMost(pw) - sx
                val sh = (y0 + th + PAD).coerceAtMost(ph) - sy
                var sub: Bitmap? = null
                var subOut: Bitmap? = null
                try {
                    sub = Bitmap.createBitmap(proxy, sx, sy, sw, sh)
                    subOut = Bitmap.createBitmap(sw * 4, sh * 4, Bitmap.Config.ARGB_8888)
                    if (SrEngine.nativeTile(sub, subOut)) {
                        val srcRect = Rect((x0 - sx) * 4, (y0 - sy) * 4, (x0 - sx + tw) * 4, (y0 - sy + th) * 4)
                        val dstRect = Rect(x0 * 4, y0 * 4, (x0 + tw) * 4, (y0 + th) * 4)
                        canvas.drawBitmap(subOut, srcRect, dstRect, paint)
                    } else {
                        failed = true
                    }
                } catch (t: Throwable) {
                    failed = true
                } finally {
                    if (sub != null) try { sub.recycle() } catch (e: Throwable) {}
                    if (subOut != null) try { subOut.recycle() } catch (e: Throwable) {}
                }
                done++
                if (total > 0) onProgress(5 + (done * 80 / total), "النموذج: " + (done * 100 / total) + "%")
                if (failed) break
            }
        }
        try { proxy.recycle() } catch (e: Throwable) {}
        if (failed) {
            try { big.recycle() } catch (e: Throwable) {}
            lastReason = "النموذج فشل في بلاطة"
            return null
        }

        onProgress(88, "النموذج: تركيب الصورة")
        val full: Bitmap
        try {
            full = Bitmap.createScaledBitmap(big, src.width, src.height, true)
        } catch (t: Throwable) {
            try { big.recycle() } catch (e: Throwable) {}
            lastReason = "مفيش ذاكرة كفاية للنموذج"
            return null
        }
        try { big.recycle() } catch (e: Throwable) {}

        if (!plausible(src, full)) {
            try { full.recycle() } catch (e: Throwable) {}
            lastReason = "النموذج رجّع صورة مختلفة"
            return null
        }
        return Out(full, System.currentTimeMillis() - t0, pw, ph, total, calMs)
    }

    /** A model that returns a different photograph is a bug, not an enhancement. */
    private fun plausible(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        val n = 1500
        var la = 0.0
        var lb = 0.0
        var count = 0
        val step = (a.width * a.height / n).coerceAtLeast(1)
        var i = 0
        while (i < a.width * a.height) {
            val x = i % a.width
            val y = i / a.width
            val pa = a.getPixel(x, y)
            val pb = b.getPixel(x, y)
            la += 0.299 * ((pa shr 16) and 0xff) + 0.587 * ((pa shr 8) and 0xff) + 0.114 * (pa and 0xff)
            lb += 0.299 * ((pb shr 16) and 0xff) + 0.587 * ((pb shr 8) and 0xff) + 0.114 * (pb and 0xff)
            count++
            i += step
        }
        if (count == 0) return false
        return Math.abs(la / count - lb / count) < 45.0
    }
}

object SrEngine {
    private var tried = false
    private var loaded = false
    private var why = ""

    fun ensure(am: AssetManager): Boolean {
        if (tried) return loaded
        tried = true
        try {
            System.loadLibrary("sr")
            val r = nativeLoad(am)
            loaded = r == 0
            if (!loaded) why = "load=" + r
        } catch (t: Throwable) {
            loaded = false
            why = t.message ?: "load failed"
        }
        return loaded
    }

    fun reason(): String = why

    /** True when the network is running on the GPU. His phone prints which one it used. */
    fun gpu(): Boolean = try { nativeGpu() } catch (t: Throwable) { false }

    external fun nativeLoad(am: AssetManager): Int
    external fun nativeTile(inBmp: Bitmap, outBmp: Bitmap): Boolean
    external fun nativeGpu(): Boolean
}
