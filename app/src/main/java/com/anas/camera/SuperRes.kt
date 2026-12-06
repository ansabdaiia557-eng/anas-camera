package com.anas.camera

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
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

    const val KIND_PLAIN = 0
    const val KIND_CUGAN = 1
    const val KIND_SRMD = 2

    /**
     * One bundled network. They are not interchangeable: the scale differs, and RealCUGAN and
     * SRMD need their input prepared differently. Everything the engine needs is here, so a
     * new model is a line in this list and two files in assets/models/.
     */
    class Model(
        val id: String,
        val label: String,
        val scale: Int,
        val kind: Int,
        val inBlob: String,
        val outBlob: String
    ) {
        val param: String get() = "models/" + id + ".param"
        val bin: String get() = "models/" + id + ".bin"
    }

    val MODELS = listOf(
        Model("realesrgan-x4plus", "Real-ESRGAN x4plus · 33MB", 4, KIND_PLAIN, "data", "output"),
        Model("nomos8k", "Nomos8k x4 · 33MB", 4, KIND_PLAIN, "data", "output"),
        Model("sourcebook", "Real-ESRGAN SourceBook x2 · 33MB", 2, KIND_PLAIN, "data", "output"),
        Model("v3gen", "Real-ESRGAN v3 عام · 2.4MB", 4, KIND_PLAIN, "data", "output"),
        Model("cugan2x", "RealCUGAN 2x · 2.6MB", 2, KIND_CUGAN, "in0", "out0"),
        Model("srmd", "SRMD x4 · 3.1MB", 4, KIND_SRMD, "input", "output"),
        Model("esrgan_anime", "Real-ESRGAN أنمي · 8.9MB", 4, KIND_PLAIN, "data", "output"),
        Model("v3anime", "Real-ESRGAN v3 أنمي · 1.2MB", 4, KIND_PLAIN, "data", "output")
    )

    fun byId(id: String): Model? = MODELS.firstOrNull { it.id == id }

    /**
     * The networks that are actually inside this APK. The full build ships all eight; the small
     * build ships the six that ever won a comparison, and this is what keeps the menu honest
     * instead of offering a model whose file is not there.
     */
    fun available(am: AssetManager): List<Model> = MODELS.filter { has(am, it.param) && has(am, it.bin) }

    private fun has(am: AssetManager, path: String): Boolean = try {
        am.open(path, AssetManager.ACCESS_STREAMING).close()
        true
    } catch (t: Throwable) {
        false
    }

    /** A saved choice that this build does not carry falls back to the automatic pick. */
    fun byId(am: AssetManager, id: String): Model? = byId(id)?.takeIf { has(am, it.bin) }

    /**
     * The working frame a deliberate restore may use: as many pixels as the result can hold at
     * this model's scale, so a 4x network works on 0.5 MP and a 2x network on 2 MP, and both
     * come back as an 8 MP picture.
     */
    fun restoreTiles(scale: Int): Int =
        (MAX_OUT / (scale.toLong() * scale) / (TILE.toLong() * TILE)).toInt().coerceAtLeast(1)

    /** How long that restore will take on this phone, from its own measured tile. Capped at 20 min. */
    fun restoreBudgetMs(probeMs: Long, scale: Int): Long {
        val cap = 20 * 60 * 1000L
        if (probeMs <= 0L) return cap
        return minOf((restoreTiles(scale) / 0.8 * probeMs).toLong(), cap)
    }

    /**
     * The automatic pick, and it only claims what was measured on his own two photos.
     *
     * RealCUGAN 2x is the default because it is the cheapest network that still puts detail
     * back: on his night photo its detail added to the full frame measured 2.37 against 2.14
     * for the frame as it came, and on his wall 2.70 against 2.04, which is as good as the
     * 33 MB network manages while costing roughly a thirtieth of the time. v3gen and v3anime
     * are cheaper still and added nothing measurable, and SRMD's extra energy was noise.
     * x4plus stays as the deliberate restore, not the default: it needs about twenty minutes
     * on this phone to work at a useful size.
     */
    fun pick(am: AssetManager, scene: String?): Model {
        val list = available(am)
        return list.firstOrNull { it.id == "cugan2x" }
            ?: list.firstOrNull { it.id == "realesrgan-x4plus" }
            ?: list.firstOrNull()
            ?: MODELS[0]
    }
    private const val PAD = 12

    /** The biggest result the phone is asked to hold: 8 MP of bitmap plus the pipeline's arrays. */
    private const val MAX_OUT = 8_000_000L

    /**
     * The smallest working frame worth running. Below this the network is guessing from so few
     * pixels that what it hands back is blocky edges rather than detail, and adding that to the
     * photo invents structure that was never there. Measured on his wall: at a working frame of
     * 0.003 MP the frame edge came back as visible steps.
     */
    private const val MIN_WORK = 100_000L

    class Out(
        /** The network's own output, at its own scale. Never scaled back to the source size. */
        val bmp: Bitmap,
        val ms: Long,
        val proxyW: Int,
        val proxyH: Int,
        val tiles: Int,
        val calMs: Long,
        /** True when the network ran at the frame's own resolution, so its output is the picture. */
        val atFull: Boolean
    )

    @Volatile
    var lastReason: String = ""
        private set

    fun run(
        am: AssetManager,
        src: Bitmap,
        budgetMs: Long,
        model: Model,
        probeMs: Long = 0L,
        onProgress: (Int, String) -> Unit
    ): Out? {
        lastReason = ""
        if (!SrEngine.ensure(am, model)) {
            lastReason = "المحرك مش محمّل (" + SrEngine.reason() + ")"
            return null
        }
        val t0 = System.currentTimeMillis()

        // One tile, twice. The first pays for paging the weights in; the second is the
        // steady state we can actually budget against.
        // Calibrate at the size the real work runs at. The old 96 was cheaper to measure and
        // then every estimate was low by (128/96)^2 = 1.78x, so a 30 s budget ran for 53 s.
        val cal = minOf(TILE, src.width, src.height)
        var calMs = probeMs
        // One tile measured once per model on this phone is enough. Re-measuring on every photo
        // cost two tiles of the budget, which on his hardware is most of the photo.
        for (round in 0 until (if (calMs > 0L) 0 else 2)) {
            var crop: Bitmap? = null
            var tileOut: Bitmap? = null
            try {
                crop = Bitmap.createBitmap(src, 0, 0, cal, cal)
                tileOut = Bitmap.createBitmap(cal * model.scale, cal * model.scale, Bitmap.Config.ARGB_8888)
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
        if (calMs <= 0L) {
            lastReason = "المحرك مش قادر يقيس النموذج"
            return null
        }
        onProgress(5, "النموذج: " + calMs + " مللي لكل بلاطة")

        val maxTiles = ((budgetMs * 0.8) / calMs.toDouble()).toInt()
        if (maxTiles < 1) {
            lastReason = "النموذج بطيء جداً على الجهاز (" + calMs + " مللي للبلاطة)"
            return null
        }
        val maxPixels = maxTiles.toLong() * TILE * TILE
        if (maxPixels < MIN_WORK) {
            lastReason = "الوقت مش كافي للموديل على الصورة دي (" + calMs + " مللي للبلاطة)"
            return null
        }
        val srcPixels = src.width.toLong() * src.height
        val scale = sqrt(minOf(1.0, maxPixels.toDouble() / srcPixels.toDouble()))
        var pw = (src.width * scale).toInt().coerceAtLeast(48)
        var ph = (src.height * scale).toInt().coerceAtLeast(48)
        // The output is the network's own frame now, so a 4x network on a 2 MP working frame
        // would ask for 32 MP of bitmap. Cap what the result may occupy and shrink the working
        // frame to fit, instead of finding out at allocation time.
        val outPix = pw.toLong() * ph * model.scale * model.scale
        if (outPix > MAX_OUT) {
            val f = sqrt(MAX_OUT.toDouble() / outPix)
            pw = (pw * f).toInt().coerceAtLeast(48)
            ph = (ph * f).toInt().coerceAtLeast(48)
        }

        val proxy: Bitmap
        val big: Bitmap
        try {
            proxy = Bitmap.createScaledBitmap(src, pw, ph, true)
            big = Bitmap.createBitmap(pw * model.scale, ph * model.scale, Bitmap.Config.ARGB_8888)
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
                    subOut = Bitmap.createBitmap(sw * model.scale, sh * model.scale, Bitmap.Config.ARGB_8888)
                    if (SrEngine.nativeTile(sub, subOut)) {
                        val sc = model.scale
                        val srcRect = Rect((x0 - sx) * sc, (y0 - sy) * sc, (x0 - sx + tw) * sc, (y0 - sy + th) * sc)
                        val dstRect = Rect(x0 * sc, y0 * sc, (x0 + tw) * sc, (y0 + th) * sc)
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

        onProgress(88, "النموذج: تجهيز النتيجة")
        // The network's output is the result. Scaling it back down to the source size is what
        // threw its detail away: the frame it can afford on this phone is small, so the detail
        // it produces only exists at its own scale.
        if (!plausible(src, big)) {
            try { big.recycle() } catch (e: Throwable) {}
            lastReason = "النموذج رجّع صورة مختلفة"
            return null
        }
        return Out(big, System.currentTimeMillis() - t0, pw, ph, total, calMs,
            pw == src.width && ph == src.height)
    }

    /** A model that returns a different photograph is a bug, not an enhancement. */
    private fun plausible(a: Bitmap, b: Bitmap): Boolean {
        if (b.width < a.width || b.height < a.height) return false
        val same = b.width == a.width && b.height == a.height
        val cmp = if (same) b else try {
            Bitmap.createScaledBitmap(b, a.width, a.height, true)
        } catch (t: Throwable) {
            return false
        }
        try {
            return sameLuma(a, cmp)
        } finally {
            if (cmp !== b) try { cmp.recycle() } catch (e: Throwable) {}
        }
    }

    private fun sameLuma(a: Bitmap, b: Bitmap): Boolean {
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

    private var loadedId = ""

    /**
     * Load the chosen network, and load a different one if he switches in the settings.
     *
     * A failed load is not remembered as final: the next photo tries again, because the usual
     * cause is the phone being short of memory at that moment, not a broken file. The reason is
     * kept in plain words for the card, and the raw code goes to the log.
     */
    fun ensure(am: AssetManager, model: SuperRes.Model): Boolean {
        if (tried && loadedId == model.id) return loaded
        tried = true
        try {
            System.loadLibrary("sr")
            val r = nativeLoad(am, model.param, model.bin, model.inBlob, model.outBlob, model.scale, model.kind)
            loaded = r == 0
            loadedId = if (loaded) model.id else ""
            if (!loaded) why = "المحرك مش قادر يحمّل الموديل (" + r + ")"
        } catch (t: Throwable) {
            loaded = false
            loadedId = ""
            why = "المحرك مش قادر يحمّل الموديل (" + (t.message ?: "خطأ") + ")"
        }
        if (!loaded) Log.w("sr", "load failed for " + model.id + ": " + why)
        return loaded
    }

    fun reason(): String = why

    /** True when the network is running on the GPU. His phone prints which one it used. */
    fun gpu(): Boolean = try { nativeGpu() } catch (t: Throwable) { false }

    external fun nativeLoad(am: AssetManager, param: String, bin: String, inBlob: String, outBlob: String, scale: Int, kind: Int): Int
    external fun nativeTile(inBmp: Bitmap, outBmp: Bitmap): Boolean
    external fun nativeGpu(): Boolean
}
