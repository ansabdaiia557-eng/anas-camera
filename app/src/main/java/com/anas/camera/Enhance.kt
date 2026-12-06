package com.anas.camera

import android.graphics.Bitmap
import android.media.FaceDetector
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One photo's worth of work, spread over the phone's cores.
 *
 * Every pass here walks whole rows and never shares a pixel between threads, so the
 * result does not depend on how many cores the phone has - only how long it takes.
 */
internal object Par {
    private val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    private val pool = Executors.newFixedThreadPool(threads) { r ->
        Thread(r, "enhance").also { it.isDaemon = true }
    }

    fun rows(h: Int, body: (Int) -> Unit) {
        if (h < 96 || threads == 1) {
            for (row in 0 until h) body(row)
            return
        }
        val latch = CountDownLatch(threads)
        val band = (h + threads - 1) / threads
        for (t in 0 until threads) {
            val from = t * band
            val to = min(h, from + band)
            if (from >= to) {
                latch.countDown()
                continue
            }
            pool.execute {
                try {
                    for (row in from until to) body(row)
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
    }
}

internal fun cl8(v: Int): Byte = (if (v < 0) 0 else if (v > 255) 255 else v).toByte()

/**
 * Chroma is 0..255 and lives in a ShortArray, never a ByteArray.
 *
 * A signed Byte wraps at 128, so half of every chroma plane (everything above neutral)
 * came back negative and the picture came out as one flat hue. The short keeps the range
 * honest, which is what this whole colour path depends on.
 */
internal fun cl8s(v: Int): Short = (if (v < 0) 0 else if (v > 255) 255 else v).toShort()

internal fun cl8fs(v: Float): Short = cl8s(v.roundToInt())

/** Spatial weights for the 5-tap filters, index = distance from the centre pixel. */
private val SPAT = floatArrayOf(1f, 0.78f, 0.42f)

/** What the analysis measured. Kept so the app can say what it actually changed. */
class Measure(
    var mean: Double = 0.0,
    var sd: Double = 0.0,
    var p1: Int = 0,
    var p50: Int = 128,
    var p99: Int = 255,
    var noise: Double = 0.0,
    var sharp: Double = 0.0,
    var dark: Double = 0.0,
    var bright: Double = 0.0,
    var block: Double = 1.0
)

/**
 * Where the photo holds a face, or skin, as a 0..1 protection strength.
 *
 * Faces and skin get less sharpening, less saturation push and a gentler denoise, so a
 * portrait does not come out with crunchy pores and orange cheeks.
 */
private class Protect(
    private val boxes: FloatArray,
    private val count: Int,
    val skinMul: Float = 1f,
    val faces: Int = 0
) {

    fun at(x: Int, y: Int, cbv: Int, crv: Int, yv: Int): Float {
        var p = 0f
        var i = 0
        while (i < count) {
            val dx = (x - boxes[i * 4]) / boxes[i * 4 + 2]
            val dy = (y - boxes[i * 4 + 1]) / boxes[i * 4 + 3]
            val d2 = dx * dx + dy * dy
            if (d2 < 1f) {
                val v = 1f - d2
                if (v > p) p = v
            }
            i++
        }
        var s = 0f
        if (yv in 45..250) {
            val dcb = (cbv - 105) / 24f
            val dcr = (crv - 155) / 24f
            val d2 = dcb * dcb + dcr * dcr
            if (d2 < 1f) s = (1f - d2) * 0.6f
        }
        s *= skinMul
        return if (s > p) s else p
    }
}

class EnhanceResult(
    val bmp: Bitmap,
    val notes: List<String>,
    val ms: Long,
    val rejected: Boolean = false,
    val unchanged: Boolean = false,
    val details: List<String> = emptyList()
)

/**
 * The pipeline he asked for, in his order, on the phone and with no network involved.
 *
 *  1 analysis          5 tone           9 face protection
 *  2 denoise           6 white balance 10 upscaling (only when it is worth it)
 *  3 JPEG artifacts    7 colour        11 final check
 *  4 exposure          8 detail        12 export at quality 95
 *
 * The source bitmap is never modified: the work happens in integer arrays and the result
 * comes back as a new bitmap.
 */
object Enhance {

    fun run(src: Bitmap, allowUpscale: Boolean, onStage: (Int, String) -> Unit, model: Bitmap? = null, plan: Plan? = null): EnhanceResult {
        val first = pass(src, allowUpscale, onStage, false, model, plan)
        if (first.unchanged) {
            // nothing worth writing: hand the original back and say so rather than save a
            // second file that looks the same
            val notes = ArrayList<String>()
            notes.add("مفيش تحسين واضح في الصورة دي، فالأصل هو اللي هيتحفظ")
            notes.addAll(first.notes)
            return EnhanceResult(src, notes, first.ms, false, true, first.details)
        }
        if (!first.suspect) return EnhanceResult(first.bmp, first.notes, first.ms, false, false, first.details)

        // The result moved far enough from the original that it is not a fix any more.
        // Redo it with the colour path switched off: tone and detail only, hue untouched.
        onStage(90, "نسخة أهدى")
        val safe = pass(src, false, onStage, true, null, plan)
        if (!safe.suspect) {
            val notes = ArrayList<String>()
            notes.add("النسخة الكاملة بعّدت عن الأصل، فاتعملت نسخة أهدى")
            notes.addAll(safe.notes)
            return EnhanceResult(safe.bmp, notes, first.ms + safe.ms, false, false, safe.details)
        }

        // Still wrong: hand the original back rather than write a ruined file.
        val notes = ArrayList<String>()
        notes.add("الصورة دي مش مناسبة للتحسين، الأصل اتحفظ زي ما هو")
        return EnhanceResult(src, notes, first.ms + safe.ms, true, false, first.details)
    }

    private class Pass(
        val bmp: Bitmap,
        val notes: List<String>,
        val ms: Long,
        val suspect: Boolean,
        val unchanged: Boolean,
        val details: List<String>
    )

    /** How much of the network's high-frequency detail is added back. */
    private const val DETAIL = 0.85f

    private fun pass(
        src: Bitmap,
        allowUpscale: Boolean,
        onStage: (Int, String) -> Unit,
        conservative: Boolean,
        model: Bitmap? = null,
        plan: Plan? = null
    ): Pass {
        val t0 = System.currentTimeMillis()
        val notes = ArrayList<String>()
        val w = src.width
        val h = src.height
        val n = w * h

        onStage(4, "قراءة الصورة")
        val pix = IntArray(n)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val before = means(pix, w, h)

        val det = ArrayList<String>()
        onStage(8, "تحليل الصورة")
        val y = ShortArray(n)
        val cb = ShortArray(n)
        val cr = ShortArray(n)
        split(pix, y, cb, cr, w, h)
        val m0 = analyze(y, w, h)
        notes.add("إضاءة " + pct(m0.mean) + " · تباين " + pct(m0.sd))
        det.add(
            "تحليل: وسيط " + m0.p50 + " · تشويش " + Math.round(m0.noise) +
                " · بلوكات " + (Math.round(m0.block * 100) / 100.0) + " · حدة " + Math.round(m0.sharp)
        )
        val light = when {
            m0.p50 < 60 -> "ليلية"
            m0.p50 < 110 -> "داخلية أو إضاءة ضعيفة"
            m0.p99 > 250 -> "نهار قوي"
            else -> "نهار عادي"
        }
        det.add("تصنيف الإضاءة: " + light + " (من الوسيط، مش من المتوسط)")
        if (m0.dark > 0.02) notes.add("ظلال مقفولة " + Math.round(m0.dark * 100) + "%")
        if (m0.bright > 0.02) notes.add("أضواء محروقة " + Math.round(m0.bright * 100) + "%")

        onStage(14, "حماية الوجوه")
        val prot = findFaces(pix, w, h)

        onStage(20, "إزالة التشويش")
        // the tone curve is known before the denoise runs, so the denoise can work at the
        // size the noise will have after the lift instead of before it
        val lut = toneCurve(m0, conservative)
        val midGain = if (m0.p50 > 1) lut[m0.p50].toFloat() / m0.p50 else 1f
        det.add(
            "تفتيح الظلال: الوسيط " + m0.p50 + " ← " + lut[m0.p50] +
                " (×" + (Math.round(midGain * 100) / 100.0) + ")"
        )
        val rawGain = if (m0.p50 > 1) lut[m0.p50].toFloat() / m0.p50 else 1f
        // Layer 2's cap. The analyst never picks a number: it says what the scene is, and the
        // policy decides how far a frame like that may be lifted, so a night frame stays night.
        val gain = if (plan != null) minOf(rawGain, plan.gainCap) else rawGain
        if (plan != null && gain < rawGain - 0.01f) {
            det.add("سقف التفتيح: ×" + (Math.round(gain * 100) / 100.0) + " بدل ×" + (Math.round(rawGain * 100) / 100.0))
        }
        denoiseChroma(cb, cr, w, h, m0.noise.toFloat())
        denoiseLuma(y, w, h, m0.noise, prot, cb, cr, gain, m0.sd)
        deblock(y, w, h)
        det.add("تشويش: نزل بالعتبة " + Math.round(max(6.0, m0.noise * gain * 2.6)) + " مع مراعاة التفتيح")
        if (m0.block > 1.15) {
            det.add("بلوكات JPEG: " + (Math.round(m0.block * 100) / 100.0) + " فاتخففت")
        }

        onStage(40, "تصحيح الإضاءة")
        applyLut(y, w, h, lut)

        // a fallback still has to look like a photograph, so it keeps the two colour steps
        // that only remove a cast and skips the one that adds saturation
        skyRolloff(y, cb, cr, w, h)

        onStage(50, "توازن الأبيض")
        if (plan?.skipCast == true) {
            // a dark frame has nothing neutral to measure, so the cast estimate is skipped
            det.add("توازن الأبيض اتخطى: مفيش لون محايد في إطار غامق")
        } else {
            whiteBalance(cb, cr, y, w, h)
            shadowNeutral(cb, cr, y, w, h)
        }

        if (!conservative) {
            onStage(58, "ضبط الألوان")
            colorGrade(cb, cr, y, w, h, prot)
        }

        onStage(68, "التفاصيل")
        // a soft or motion-blurred frame has no fine detail to find, and cranking the
        // sharpener on it only invents halos
        var amount = if (conservative) {
            0.62f
        } else when {
            m0.sharp < 5.0 -> 0.90f
            m0.sharp < 9.0 -> 1.15f
            else -> 0.85f
        }
        // a heavily compressed frame has its edges on an 8-pixel grid; sharpening those
        // makes the blocks louder instead of the picture clearer
        if (!conservative && m0.sd < 45.0) amount += 0.25f
        val blocky = ((m0.block - 1.10) / 0.60).coerceIn(0.0, 1.0)
        amount *= (1.0 - 0.35 * blocky).toFloat()
        if (plan != null && plan.sharpenMul < 1f) {
            amount *= plan.sharpenMul
            det.add("سقف الحدة: ×" + (Math.round(plan.sharpenMul * 100) / 100.0))
        }
        sharpen(y, w, h, prot, cb, cr, amount, m0.noise)

        onStage(80, "دمج الصورة")
        merge(pix, y, cb, cr, w, h)

        // The bundled network never gets to see a whole camera frame on this phone, so what
        // arrives here is its result at the frame's own size, and only its high frequencies are
        // used: the detail it found is added to the frame, the frame keeps its own colour and
        // tone. The old fixed 35% blend averaged a smooth guide over the result, which measured
        // softer than doing nothing at all, and that is what he saw.
        if (model != null && model.width == w && model.height == h) {
            onStage(86, "دمج تفاصيل النموذج")
            val dp = IntArray(n)
            model.getPixels(dp, 0, w, 0, 0, w, h)
            for (py in 0 until h) {
                val row = py * w
                for (px in 0 until w) {
                    val i = row + px
                    // 3x3 box blur of the guide, computed on the fly with clamped edges: no
                    // second full-frame buffer, which matters at twelve megapixels
                    var sr = 0
                    var sg = 0
                    var sb = 0
                    for (dy in -1..1) {
                        val yy = (py + dy).coerceIn(0, h - 1) * w
                        for (dx in -1..1) {
                            val c = dp[yy + (px + dx).coerceIn(0, w - 1)]
                            sr += (c shr 16) and 0xff
                            sg += (c shr 8) and 0xff
                            sb += c and 0xff
                        }
                    }
                    val c = dp[i]
                    val dr = ((c shr 16) and 0xff) - sr / 9
                    val dg = ((c shr 8) and 0xff) - sg / 9
                    val db = (c and 0xff) - sb / 9
                    val a = pix[i]
                    val rr = (((a shr 16) and 0xff) + dr * DETAIL).toInt().coerceIn(0, 255)
                    val rg = (((a shr 8) and 0xff) + dg * DETAIL).toInt().coerceIn(0, 255)
                    val rb = ((a and 0xff) + db * DETAIL).toInt().coerceIn(0, 255)
                    pix[i] = (0xff shl 24) or (rr shl 16) or (rg shl 8) or rb
                }
            }
            split(pix, y, cb, cr, w, h)
            det.add("تفاصيل النموذج: +" + Math.round(DETAIL * 100) + "%")
        }

        var outW = w
        var outH = h
        var outPix = pix
        if (allowUpscale) {
            val mp = w.toDouble() * h / 1_000_000.0
            if (mp < 6.5) {
                var f = if (mp < 2.5) 2.0 else 1.6
                if (mp * f * f > 16.0) f = sqrt(16.0 / mp)
                if (f > 1.05) {
                    onStage(88, "تكبير الدقة")
                    val nw = (w * f).toInt()
                    val nh = (h * f).toInt()
                    outPix = resize(pix, w, h, nw, nh)
                    notes.add("التكبير: " + w + "×" + h + " ← " + nw + "×" + nh)
                    outW = nw
                    outH = nh
                }
            } else {
                notes.add("التكبير اتخطى: الصورة كبيرة أصلاً")
            }
        }

        val classes = classify(y, cb, cr, w, h, prot)
        notes.add(classes)
        det.add(classes)

        onStage(94, "المراجعة الأخيرة")
        finalCheck(outPix, outW, outH)

        // Did this actually do anything? Noise down, compression seams down, or structure
        // clearer. If none of that moved, the honest answer is that the photo is as good
        // as this build can make it, not a second copy that looks the same.
        val m1 = analyze(y, w, h)
        val better = m1.noise < m0.noise * 0.85 ||
            m1.block < m0.block * 0.92 ||
            m1.sharp > m0.sharp * 1.15
        if (!better && !conservative) {
            notes.add("التشويش " + Math.round(m0.noise) + " ← " + Math.round(m1.noise) +
                " · الحدة " + Math.round(m0.sharp) + " ← " + Math.round(m1.sharp))
        }
        if (conservative) det.add("النسخة الكاملة اترفضت، دي نسخة أهدى")
        if (better) det.add("النتيجة أحسن: التشويش أو البلوكات أو الحدة اتحسنوا") else det.add("مفيش تحسن واضح")

        // The guard: a photo that comes back a different colour is a bug, not an edit.
        // A dark frame is judged differently from a bright one: opening a night shot moves
        // the average by more than any fixed number, and holding dark frames to a bright
        // frame's limit was what pushed every night photo onto the flat fallback path.
        val suspect = suspect(before, means(pix, w, h), m0, m1)

        onStage(97, "حفظ النسخة")
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        out.setPixels(outPix, 0, outW, 0, 0, outW, outH)
        return Pass(out, notes, System.currentTimeMillis() - t0, suspect, !better, det)
    }

    /**
     * Is this result a different photograph, or the same one improved?
     *
     * The failure worth catching is a frame that came back one saturated hue - that is
     * what the green frame was - and it shows in chromaticity. Brightness is not evidence
     * of a fault: a night frame that gains a stop and a half is the job. So the tests are
     * hue drift, saturation exploding, the structure being gone, and the blacks lifted
     * into a veil. A frame that keeps its hue, its detail and its black point may take as
     * large a tone change as the scene needs.
     */
    private fun suspect(before: FloatArray, after: FloatArray, m0: Measure, m1: Measure): Boolean {
        val bl = before[0] * 0.299f + before[1] * 0.587f + before[2] * 0.114f
        val al = after[0] * 0.299f + after[1] * 0.587f + after[2] * 0.114f
        val sb = before[0] + before[1] + before[2]
        val sa = after[0] + after[1] + after[2]
        var hue = 0f
        if (sb > 1f && sa > 1f) {
            hue = max(
                max(abs(after[0] / sa - before[0] / sb), abs(after[1] / sa - before[1] / sb)),
                abs(after[2] / sa - before[2] / sb)
            )
        }
        // an explosion in colour, not a small gain on a frame that had almost none
        val satRan = after[3] > before[3] * 1.5f && after[3] > before[3] + 5f
        val hueBroken = hue > 0.12f || (hue > 0.04f && satRan)
        val rel = if (bl > 1f) al / bl else 1f
        val structureLost = m1.sharp < m0.sharp * 0.70
        val veiled = m1.p1 > max(8, m0.p1 + 10)
        return hueBroken || rel < 0.55f || rel > 2.4f || structureLost || veiled
    }

    /** Mean red, green, blue and mean colour spread, for the guard. */
    private fun means(pix: IntArray, w: Int, h: Int): FloatArray {
        val n = w * h
        var r = 0.0
        var g = 0.0
        var b = 0.0
        var spread = 0.0
        var i = 0
        while (i < n) {
            val c = pix[i]
            val rr = (c ushr 16) and 0xFF
            val gg = (c ushr 8) and 0xFF
            val bb = c and 0xFF
            r += rr
            g += gg
            b += bb
            spread += (maxOf(rr, gg, bb) - minOf(rr, gg, bb))
            i++
        }
        return floatArrayOf(
            (r / n).toFloat(),
            (g / n).toFloat(),
            (b / n).toFloat(),
            (spread / n).toFloat()
        )
    }

    private fun pct(v: Double): String = Math.round(v / 255.0 * 100).toString() + "%"

    // ---------------------------------------------------------------- 1. analysis

    private fun split(pix: IntArray, y: ShortArray, cb: ShortArray, cr: ShortArray, w: Int, h: Int) {
        Par.rows(h) { row ->
            val base = row * w
            var i = base
            val end = base + w
            while (i < end) {
                val c = pix[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val l = (r * 77 + g * 150 + b * 29) shr 8
                y[i] = l.toShort()
                cb[i] = cl8s(128 + ((b - l) * 564) / 1000)
                cr[i] = cl8s(128 + ((r - l) * 713) / 1000)
                i++
            }
        }
    }

    private fun analyze(y: ShortArray, w: Int, h: Int): Measure {
        val n = w * h
        val hist = IntArray(256)
        var sum = 0.0
        var sum2 = 0.0
        var low = 0L
        var high = 0L
        var i = 0
        while (i < n) {
            val v = y[i].toInt()
            hist[v]++
            sum += v
            sum2 += v.toDouble() * v
            if (v < 3) low++
            if (v > 252) high++
            i++
        }
        val m = Measure()
        m.mean = sum / n
        val var0 = sum2 / n - m.mean * m.mean
        m.sd = if (var0 > 0.0) sqrt(var0) else 0.0
        var acc = 0L
        var p1set = false
        var p50set = false
        var v = 0
        while (v < 256) {
            acc += hist[v]
            if (!p1set && acc >= n * 0.01) {
                m.p1 = v
                p1set = true
            }
            if (!p50set && acc >= n * 0.5) {
                m.p50 = v
                p50set = true
            }
            if (acc >= n * 0.99) {
                m.p99 = v
                break
            }
            v++
        }
        m.dark = low.toDouble() / n
        m.bright = high.toDouble() / n

        // noise: how far a pixel sits from its four neighbours, only where nothing is going on
        var nsum = 0.0
        var ncnt = 0L
        var gsum = 0.0
        var gcnt = 0L
        var row = 1
        while (row < h - 1) {
            val base = row * w
            var x = 1
            while (x < w - 1) {
                val i2 = base + x
                val c = y[i2].toInt()
                val gx = abs(y[i2 + 1].toInt() - y[i2 - 1].toInt())
                val gy = abs(y[i2 + w].toInt() - y[i2 - w].toInt())
                gsum += (gx + gy).toDouble()
                gcnt++
                if (gx + gy < 10) {
                    val avg = (y[i2 - 1].toInt() + y[i2 + 1].toInt() +
                        y[i2 - w].toInt() + y[i2 + w].toInt()) / 4.0
                    nsum += abs(c - avg)
                    ncnt++
                }
                x += 2
            }
            row += 2
        }
        m.noise = if (ncnt > 50) nsum / ncnt * 1.4 else 0.0
        m.sharp = if (gcnt > 0) gsum / gcnt else 0.0

        // JPEG leaves its seams on an 8-pixel grid. If those seams carry more edge energy
        // than the pixels beside them, the file has been through heavy compression and the
        // sharpener has to back off or it sharpens the blocks themselves.
        var onGrid = 0.0
        var onCnt = 0L
        var offGrid = 0.0
        var offCnt = 0L
        var r2 = 1
        while (r2 < h) {
            val base2 = r2 * w
            var x2 = 8
            while (x2 < w) {
                val d = abs(y[base2 + x2].toInt() - y[base2 + x2 - 1].toInt()).toDouble()
                if (x2 % 8 == 0) {
                    onGrid += d
                    onCnt++
                } else {
                    offGrid += d
                    offCnt++
                }
                x2 += 2
            }
            r2 += 2
        }
        m.block = if (onCnt > 32 && offCnt > 32 && offGrid > 0.0) {
            (onGrid / onCnt) / (offGrid / offCnt)
        } else 1.0
        return m
    }

    /**
     * A colour that covers a quarter of the frame is the wall, not a person.
     *
     * The skin test is colour only, so a beige wall under warm light lands inside it: on his
     * own photo a wall with no face in it scored 89%. Coverage is the honest discriminator
     * that needs no model: skin in a real photo is a minority of the pixels.
     */
    private fun skinMul(pix: IntArray, w: Int, h: Int): Float {
        val n = w * h
        val step = (n / 4000).coerceAtLeast(1)
        var hit = 0
        var seen = 0
        var i = 0
        while (i < n) {
            val c = pix[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val l = (r * 77 + g * 150 + b * 29) shr 8
            if (l in 45..250) {
                val cbv = 128 + ((b - l) * 564) / 1000
                val crv = 128 + ((r - l) * 713) / 1000
                val dcb = (cbv - 105) / 24f
                val dcr = (crv - 155) / 24f
                if (dcb * dcb + dcr * dcr < 1f) hit++
            }
            seen++
            i += step
        }
        if (seen == 0) return 1f
        return if (hit.toFloat() / seen > 0.25f) 0f else 1f
    }

    private fun findFaces(pix: IntArray, w: Int, h: Int): Protect {
        val tw = 480
        if (w < 200 || h < 200) return Protect(FloatArray(0), 0, skinMul(pix, w, h), 0)
        var fw = (w * (tw.toFloat() / w)).toInt()
        var fh = (h * (tw.toFloat() / w)).toInt()
        if (fw > w) fw = w
        if (fh > h) fh = h
        if (fw < 64 || fh < 64) return Protect(FloatArray(0), 0, skinMul(pix, w, h), 0)
        if (fw % 2 != 0) fw -= 1
        if (fh % 2 != 0) fh -= 1
        val sx = w.toFloat() / fw
        val sy = h.toFloat() / fh
        val small = IntArray(fw * fh)
        for (yy in 0 until fh) {
            val srcRow = (yy * sy).toInt() * w
            val dstRow = yy * fw
            for (xx in 0 until fw) {
                small[dstRow + xx] = pix[srcRow + (xx * sx).toInt()]
            }
        }
        var bmp: Bitmap? = null
        var r565: Bitmap? = null
        try {
            bmp = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888)
            bmp.setPixels(small, 0, fw, 0, 0, fw, fh)
            r565 = bmp.copy(Bitmap.Config.RGB_565, false)
        } catch (e: Throwable) {
            r565 = null
        } finally {
            bmp?.recycle()
        }
        val face565 = r565 ?: return Protect(FloatArray(0), 0, skinMul(pix, w, h), 0)
        val found = try {
            val det = FaceDetector(fw, fh, 6)
            val faces = arrayOfNulls<FaceDetector.Face>(6)
            val c = det.findFaces(face565, faces)
            if (c <= 0) 0 else {
                val out = FloatArray(c * 4)
                val mid = android.graphics.PointF()
                var k = 0
                var i = 0
                while (i < c) {
                    val f = faces[i]
                    if (f != null) {
                        f.getMidPoint(mid)
                        val e = f.eyesDistance()
                        if (e > 0f) {
                            out[k * 4] = mid.x * sx
                            out[k * 4 + 1] = mid.y * sy
                            out[k * 4 + 2] = e * 1.25f * sx
                            out[k * 4 + 3] = e * 1.75f * sy
                            k++
                        }
                    }
                    i++
                }
                if (k == 0) 0 else {
                    face565.recycle()
                    return Protect(out.copyOf(k * 4), k, skinMul(pix, w, h), k)
                }
            }
        } catch (e: Throwable) {
            0
        }
        try { face565.recycle() } catch (e: Throwable) {}
        return Protect(FloatArray(0), 0, skinMul(pix, w, h), 0)
    }

    // ------------------------------------------------------- 2 + 3. denoise, artifacts

    private fun denoiseChroma(cb: ShortArray, cr: ShortArray, w: Int, h: Int, noise: Float) {
        // a noisy frame carries colour speckle: smooth it harder, and leave a clean frame alone
        val sig = 9f * (1f + 0.55f * max(0f, noise - 5f) / 10f)
        val lut = FloatArray(256) { exp(-it / sig).toFloat() }
        val n = w * h
        val cbT = ShortArray(n)
        val crT = ShortArray(n)

        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                val i = base + x
                val baseC = cb[i].toInt()
                val baseR = cr[i].toInt()
                var wsum = 0f
                var acb = 0f
                var acr = 0f
                var k = -2
                while (k <= 2) {
                    val xx = x + k
                    if (xx >= 0 && xx < w) {
                        val j = i + k
                        val sw = SPAT[abs(k)] * lut[abs(cb[j].toInt() - baseC)] * lut[abs(cr[j].toInt() - baseR)]
                        wsum += sw
                        acb += sw * cb[j].toInt()
                        acr += sw * cr[j].toInt()
                    }
                    k++
                }
                cbT[i] = if (wsum > 0f) cl8fs(acb / wsum) else cb[i]
                crT[i] = if (wsum > 0f) cl8fs(acr / wsum) else cr[i]
            }
        }

        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                val i = base + x
                val baseC = cbT[i].toInt()
                val baseR = crT[i].toInt()
                var wsum = 0f
                var acb = 0f
                var acr = 0f
                var k = -2
                while (k <= 2) {
                    val yy = row + k
                    if (yy >= 0 && yy < h) {
                        val j = i + k * w
                        val sw = SPAT[abs(k)] * lut[abs(cbT[j].toInt() - baseC)] * lut[abs(crT[j].toInt() - baseR)]
                        wsum += sw
                        acb += sw * cbT[j].toInt()
                        acr += sw * crT[j].toInt()
                    }
                    k++
                }
                cb[i] = if (wsum > 0f) cl8fs(acb / wsum) else cbT[i]
                cr[i] = if (wsum > 0f) cl8fs(acr / wsum) else crT[i]
            }
        }
    }

    private fun denoiseLuma(
        y: ShortArray,
        w: Int,
        h: Int,
        noise: Double,
        prot: Protect,
        cb: ShortArray,
        cr: ShortArray,
        gain: Float,
        sd: Double
    ) {
        // Whatever survives this pass gets multiplied by the tone curve, so the noise
        // floor is measured at the size it will have afterwards. Shadows carry the worst
        // signal-to-noise and the biggest lift, so they get their own, stronger pair.
        val g = max(1f, gain).toDouble()
        val sigM = max(5f, (noise * g * 2.0).toFloat())
        val sigS = max(5f, (noise * g * 2.0 * 1.35).toFloat())
        val lutM = FloatArray(256) { exp(-it / sigM).toFloat() }
        val lutS = FloatArray(256) { exp(-it / sigS).toFloat() }
        // a flat, low-contrast frame is not all noise: scale the threshold by how much
        // texture the picture actually has, or the fog comes back as a smudge
        val scale = (0.55 + 1.6 * noise / max(1.0, sd)).coerceIn(0.55, 1.0)
        val thrM = max(6.0, noise * g * 2.6 * scale)
        val thrS = max(6.0, noise * g * 2.6 * scale * 1.35)
        val out = ShortArray(w * h)

        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                val i = base + x
                val c = y[i].toInt()
                if (x < 1 || x >= w - 1 || row < 1 || row >= h - 1) {
                    out[i] = c.toShort()
                    continue
                }
                var s = 0
                var s2 = 0
                var dy = -1
                while (dy <= 1) {
                    val b2 = i + dy * w
                    var dx = -1
                    while (dx <= 1) {
                        val v = y[b2 + dx].toInt()
                        s += v
                        s2 += v * v
                        dx++
                    }
                    dy++
                }
                val mean = s / 9.0
                val varr = s2 / 9.0 - mean * mean
                val p = prot.at(x, row, cb[i].toInt(), cr[i].toInt(), c)
                val thr = if (c < 90) thrS else thrM
                if (varr >= thr * thr * (1.0 + 3.0 * p)) {
                    out[i] = c.toShort()
                    continue
                }
                val lut = if (c < 90) lutS else lutM
                var wsum = 0f
                var acc = 0f
                dy = -1
                while (dy <= 1) {
                    val b2 = i + dy * w
                    var dx = -1
                    while (dx <= 1) {
                        val v = y[b2 + dx].toInt()
                        val sw = lut[abs(v - c)]
                        wsum += sw
                        acc += sw * v
                        dx++
                    }
                    dy++
                }
                out[i] = (if (wsum > 0f) (acc / wsum).roundToInt() else c).toShort()
            }
        }
        System.arraycopy(out, 0, y, 0, y.size)
    }

    /** JPEG leaves a faint 8-pixel grid; a light blend across those seams takes it out. */
    private fun deblock(y: ShortArray, w: Int, h: Int) {
        Par.rows(h) { row ->
            val base = row * w
            for (x in 1 until w - 1) {
                val i = base + x
                val c = y[i].toInt()
                if (x % 8 == 0) {
                    val a = y[i - 1].toInt()
                    val b = y[i + 1].toInt()
                    if (abs(a - b) < 26) y[i] = ((a + b + c * 2) / 4).toShort()
                } else if (row % 8 == 0 && row > 0 && row < h - 1) {
                    val a = y[i - w].toInt()
                    val b = y[i + w].toInt()
                    if (abs(a - b) < 26) y[i] = ((a + b + c * 2) / 4).toShort()
                }
            }
        }
    }

    // ------------------------------------------------------------ 4. exposure, tone

    private fun toneCurve(m: Measure, conservative: Boolean): IntArray {
        // A dark frame needs its shadows opened, and the way that was done before was a
        // constant added near black - which is a grey veil over the whole picture and a
        // straight multiply of every bit of grain in it. This lifts with a gamma that
        // keeps 0 at 0: the toe is taken off first, then everything above it comes up.
        // A photo that is already exposed has dark = 0, so its curve is the identity.
        val bp = min(m.p1, 8)
        val wp = max(m.p99, 240)
        val span = max(1, wp - bp).toDouble()
        val dark = ((115.0 - m.p50) / 115.0).coerceIn(0.0, 1.0)
        val gam = 1.0 + (if (conservative) 0.40 else 0.62) * dark
        val toe = min(0.030, max(0.0, bp / 255.0 + 0.008))
        val s = (0.10 + max(0.0, 40.0 - m.sd) / 260.0).coerceIn(0.08, 0.20)
        val lut = IntArray(256)
        for (v in 0..255) {
            var t = ((v - bp) / span).coerceIn(0.0, 1.0)
            t = ((t - toe) / (1.0 - toe)).coerceIn(0.0, 1.0)
            t = Math.pow(t, 1.0 / gam)
            if (t > 0.86) t = 0.86 + (t - 0.86) / (1.0 + (t - 0.86) * 2.5)
            t += s * (t - 0.5) * (1.0 - abs(2.0 * t - 1.0))
            lut[v] = (t * 255.0).roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    private fun applyLut(y: ShortArray, w: Int, h: Int, lut: IntArray) {
        Par.rows(h) { row ->
            val base = row * w
            var i = base
            val end = base + w
            while (i < end) {
                y[i] = lut[y[i].toInt()].toShort()
                i++
            }
        }
    }

    // ------------------------------------------------- 5 + 6. white balance, colour

    private fun whiteBalance(cb: ShortArray, cr: ShortArray, y: ShortArray, w: Int, h: Int) {
        val n = w * h
        var sb = 0.0
        var sr = 0.0
        var cnt = 0L
        var i = 0
        while (i < n) {
            val v = y[i].toInt()
            val cbv = cb[i].toInt()
            val crv = cr[i].toInt()
            // a blue sky and green leaves are the subject, not a cast: leaving them out of
            // the average is what stops the sky being neutralised into grey
            val isSky = v > 138 && cbv > 124 && crv < 134
            val isVeg = cbv < 126 && crv < 124 && v > 25 && v < 205
            if (v in 40..225 && !isSky && !isVeg) {
                sb += cbv
                sr += crv
                cnt++
            }
            i++
        }
        if (cnt < 1000) return
        val mb = sb / cnt
        val mr = sr / cnt
        // a scene that is honestly neutral is left alone; a real cast gets a small,
        // partial correction rather than a full one, which is what turns grass magenta
        if (abs(mb - 128.0) < 3.0 && abs(mr - 128.0) < 3.0) return
        val gb = (1.0 + ((128.0 / max(1.0, mb)).coerceIn(0.95, 1.07) - 1.0) * 0.6).toFloat()
        val gr = (1.0 + ((128.0 / max(1.0, mr)).coerceIn(0.95, 1.07) - 1.0) * 0.6).toFloat()
        if (abs(gb - 1f) < 0.008f && abs(gr - 1f) < 0.008f) return
        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                val j = base + x
                cb[j] = cl8fs((cb[j].toInt() - 128) * gb + 128)
                cr[j] = cl8fs((cr[j].toInt() - 128) * gr + 128)
            }
        }
    }

    /** A sky that is nearly white has no cloud left in it; pull the top end back down. */
    /**
     * Only genuine clipping is compressed. The earlier version started at 190 for anything
     * bright and low in colour, which caught a white petal, a cheek in flash and a pale wall
     * and squashed them into a flat band. A pixel that is not clipped has nothing to recover.
     */
    private fun skyRolloff(y: ShortArray, cb: ShortArray, cr: ShortArray, w: Int, h: Int) {
        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                val i = base + x
                val yv = y[i].toInt()
                if (yv >= 250) y[i] = (250f + (yv - 250f) * 0.5f).roundToInt().toShort()
            }
        }
    }

    /**
     * Shade on a phone comes out blue, and lifting it without touching the colour is what
     * made an earlier build look like it had a blue filter on. This measures the cast where
     * the picture is dark and pulls it toward neutral there, fading out by mid-grey.
     */
    private fun shadowNeutral(cb: ShortArray, cr: ShortArray, y: ShortArray, w: Int, h: Int) {
        val n = w * h
        var wsum = 0.0
        var sb = 0.0
        var sr = 0.0
        var i = 0
        while (i < n) {
            val v = y[i].toInt()
            if (v < 110) {
                val wgt = (110 - v) / 110.0
                wsum += wgt
                sb += cb[i].toInt() * wgt
                sr += cr[i].toInt() * wgt
            }
            i++
        }
        if (wsum < 500.0) return
        val gb0 = (128.0 / max(1.0, sb / wsum)).coerceIn(0.90, 1.12)
        val gr0 = (128.0 / max(1.0, sr / wsum)).coerceIn(0.90, 1.12)
        val gb = (1.0 + (gb0 - 1.0) * 0.85).toFloat()
        val gr = (1.0 + (gr0 - 1.0) * 0.85).toFloat()
        if (abs(gb - 1f) < 0.005f && abs(gr - 1f) < 0.005f) return
        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                val i2 = base + x
                val v = y[i2].toInt()
                if (v < 110) {
                    val wgt = ((110 - v) / 60f).coerceAtMost(1f)
                    cb[i2] = cl8fs((cb[i2].toInt() - 128) * (1f + (gb - 1f) * wgt) + 128)
                    cr[i2] = cl8fs((cr[i2].toInt() - 128) * (1f + (gr - 1f) * wgt) + 128)
                }
            }
        }
    }

    private fun colorGrade(cb: ShortArray, cr: ShortArray, y: ShortArray, w: Int, h: Int, prot: Protect) {
        Par.rows(h) { row ->
            val base = row * w
            val rowFrac = row.toFloat() / h
            for (x in 0 until w) {
                val j = base + x
                val cbv = cb[j].toInt()
                val crv = cr[j].toInt()
                val yv = y[j].toInt()
                val b = cbv - 128
                val r = crv - 128
                val sat = sqrt((b * b + r * r).toDouble()).toFloat()
                if (sat < 2.5f) continue
                val p = prot.at(x, row, cbv, crv, yv)
                val sky = skyWeight(yv, cbv, crv, rowFrac)
                val water = waterWeight(yv, cbv, crv, sky)
                val veg = vegWeight(yv, cbv, crv)
                var boost = 1f + 0.15f * (1f - min(1f, sat / 60f))
                boost *= 1f - 0.35f * p
                // a sky pushed as hard as grass goes electric, but pulling every sky back
                // is just a global desaturation: only a sky that is already strong is held
                // a region is only held back once its colour is already strong: pulling
                // every sky, lake and hedge back is a global desaturation in three hats
                val strong = ((sat - 35f) / 40f).coerceIn(0f, 1f)
                boost *= 1f - 0.10f * sky * ((sat - 40f) / 40f).coerceIn(0f, 1f)
                boost *= 1f - 0.12f * water * strong
                boost *= 1f - 0.15f * veg * strong
                // the deepest shade is where a cast lives; above it the colour is his
                val keep = 0.70f + 0.30f * min(1f, yv / 110f)
                cb[j] = cl8fs(128 + b * boost * keep)
                cr[j] = cl8fs(128 + r * boost * keep)
            }
        }
    }

    // Which part of the picture a pixel belongs to, from colour and height alone. No model
    // ships in the APK, so these are the honest cues: a sky is bright, blue and high in the
    // frame; water is blue and not a sky; vegetation is the one region that is low in red.

    private fun skyWeight(y: Int, cb: Int, cr: Int, rowFrac: Float): Float =
        if (y > 138 && cb > 124 && cr < 134 && rowFrac < 0.62f) 1f else 0f

    private fun waterWeight(y: Int, cb: Int, cr: Int, sky: Float): Float =
        if (sky < 0.5f && cb > 132 && cr < 126 && y > 40 && y < 190) 1f else 0f

    private fun vegWeight(y: Int, cb: Int, cr: Int): Float =
        if (cb < 126 && cr < 124 && y > 25 && y < 205) 1f else 0f

    // ------------------------------------------------------------- 7. detail, faces

    private fun sharpen(
        y: ShortArray,
        w: Int,
        h: Int,
        prot: Protect,
        cb: ShortArray,
        cr: ShortArray,
        amount: Float,
        noise: Double
    ) {
        val hw = (w + 1) / 2
        val hh = (h + 1) / 2
        val small = ShortArray(hw * hh)
        Par.rows(hh) { row ->
            val sbase = row * 2 * w
            val dbase = row * hw
            for (x in 0 until hw) {
                small[dbase + x] = y[sbase + min(w - 1, x * 2)]
            }
        }
        val tmp = ShortArray(hw * hh)
        var pass = 0
        while (pass < 2) {
            boxH(small, tmp, hw, hh, 1)
            boxV(tmp, small, hw, hh, 1)
            pass++
        }

        val thr = 10f
        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                val i = base + x
                val o = y[i].toInt()
                val blur = sampleBilinear(small, hw, hh, x / 2f, row / 2f)
                val d = o - blur
                val p = prot.at(x, row, cb[i].toInt(), cr[i].toInt(), o)
                val sky = skyWeight(o, cb[i].toInt(), cr[i].toInt(), row.toFloat() / h)
                val water = waterWeight(o, cb[i].toInt(), cr[i].toInt(), sky)
                // sharpening a flat sky or a still surface only sharpens its noise
                var a = amount * (1f - 0.82f * p) * (1f - 0.50f * sky) * (1f - 0.30f * water)
                // shadow detail recovery: the blur this pass already computed is the local
                // average, so the difference from it is the structure the dark is hiding.
                // Boosting it there brings detail back without lifting the whole frame.
                val sh = ((95f - o) / 95f).coerceIn(0f, 1f)
                if (sh > 0f) a *= 1f + 0.75f * sh
                val mag = abs(d)
                // in the dark, only structure clearly above the grain is worth boosting
                if (mag < max(2.5f, (noise * 2.0).toFloat()) && sh > 0.25f) a *= 0.25f
                if (a <= 0.01f) continue
                val g = if (mag <= thr) mag else thr + (mag - thr) * 0.30f
                val nd = if (d < 0f) -g else g
                var v = o + a * nd
                if (v < 0f) v = 0f
                if (v > 255f) v = 255f
                y[i] = v.roundToInt().toShort()
            }
        }
    }

    private fun boxH(src: ShortArray, dst: ShortArray, w: Int, h: Int, r: Int) {
        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                var s = 0
                var c = 0
                var k = -r
                while (k <= r) {
                    val xx = x + k
                    if (xx >= 0 && xx < w) {
                        s += src[base + xx].toInt()
                        c++
                    }
                    k++
                }
                dst[base + x] = (s / c).toShort()
            }
        }
    }

    private fun boxV(src: ShortArray, dst: ShortArray, w: Int, h: Int, r: Int) {
        Par.rows(h) { row ->
            val base = row * w
            for (x in 0 until w) {
                var s = 0
                var c = 0
                var k = -r
                while (k <= r) {
                    val yy = row + k
                    if (yy >= 0 && yy < h) {
                        s += src[yy * w + x].toInt()
                        c++
                    }
                    k++
                }
                dst[base + x] = (s / c).toShort()
            }
        }
    }

    private fun sampleBilinear(a: ShortArray, w: Int, h: Int, fx: Float, fy: Float): Float {
        val x0 = fx.toInt().coerceIn(0, w - 1)
        val y0 = fy.toInt().coerceIn(0, h - 1)
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val tx = fx - x0
        val ty = fy - y0
        val v00 = a[y0 * w + x0].toFloat()
        val v10 = a[y0 * w + x1].toFloat()
        val v01 = a[y1 * w + x0].toFloat()
        val v11 = a[y1 * w + x1].toFloat()
        val top = v00 + (v10 - v00) * tx
        val bot = v01 + (v11 - v01) * tx
        return top + (bot - top) * ty
    }

    // -------------------------------------------------------------- 8. upscaling

    private fun crv(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val a = -0.5f * p0 + 1.5f * p1 - 1.5f * p2 + 0.5f * p3
        val b = p0 - 2.5f * p1 + 2f * p2 - 0.5f * p3
        val c = -0.5f * p0 + 0.5f * p2
        return ((a * t + b) * t + c) * t + p1
    }

    private fun chan(p: Int, shift: Int): Float = ((p ushr shift) and 0xFF).toFloat()

    private fun catmullPix(p0: Int, p1: Int, p2: Int, p3: Int, t: Float): Int {
        val r = crv(chan(p0, 16), chan(p1, 16), chan(p2, 16), chan(p3, 16), t)
        val g = crv(chan(p0, 8), chan(p1, 8), chan(p2, 8), chan(p3, 8), t)
        val b = crv(chan(p0, 0), chan(p1, 0), chan(p2, 0), chan(p3, 0), t)
        return (0xFF shl 24) or
            (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or
            b.roundToInt().coerceIn(0, 255)
    }

    private fun resize(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int): IntArray {
        val tmp = IntArray(dw * sh)
        Par.rows(sh) { row ->
            val sbase = row * sw
            val dbase = row * dw
            for (x in 0 until dw) {
                val sx = (x + 0.5f) * sw / dw - 0.5f
                val x0 = sx.toInt()
                val t = sx - x0
                val p0 = src[sbase + (x0 - 1).coerceIn(0, sw - 1)]
                val p1 = src[sbase + x0.coerceIn(0, sw - 1)]
                val p2 = src[sbase + (x0 + 1).coerceIn(0, sw - 1)]
                val p3 = src[sbase + (x0 + 2).coerceIn(0, sw - 1)]
                tmp[dbase + x] = catmullPix(p0, p1, p2, p3, t)
            }
        }
        val out = IntArray(dw * dh)
        Par.rows(dh) { row ->
            val sy = (row + 0.5f) * sh / dh - 0.5f
            val y0 = sy.toInt()
            val t = sy - y0
            val r0 = (y0 - 1).coerceIn(0, sh - 1) * dw
            val r1 = y0.coerceIn(0, sh - 1) * dw
            val r2 = (y0 + 1).coerceIn(0, sh - 1) * dw
            val r3 = (y0 + 2).coerceIn(0, sh - 1) * dw
            val dbase = row * dw
            for (x in 0 until dw) {
                out[dbase + x] = catmullPix(tmp[r0 + x], tmp[r1 + x], tmp[r2 + x], tmp[r3 + x], t)
            }
        }
        return out
    }

    // ---------------------------------------------------------------- 9. merge, check

    private fun merge(pix: IntArray, y: ShortArray, cb: ShortArray, cr: ShortArray, w: Int, h: Int) {
        Par.rows(h) { row ->
            val base = row * w
            var i = base
            val end = base + w
            while (i < end) {
                val l = y[i].toInt()
                val cbv = cb[i].toInt() - 128
                val crv = cr[i].toInt() - 128
                val r = l + ((1436 * crv) shr 10)
                val g = l - ((352 * cbv + 731 * crv) shr 10)
                val b = l + ((1815 * cbv) shr 10)
                pix[i] = (0xFF shl 24) or
                    (r.coerceIn(0, 255) shl 16) or
                    (g.coerceIn(0, 255) shl 8) or
                    b.coerceIn(0, 255)
                i++
            }
        }
    }

    /**
     * Last check, and it only ever pulls a frame down.
     *
     * It used to judge the mean: anything darker than 72 was multiplied up toward 88 and
     * anything brighter was pulled toward 152. On a night shot that was a second, blind
     * brightness multiply on top of the tone curve - brightness with no processing behind
     * it - and on a white page it greyed the paper. Clipping is the real fault, so that is
     * what this looks at now, and a frame with no clipped highlights comes back untouched.
     */
    private fun finalCheck(pix: IntArray, w: Int, h: Int) {
        val n = w * h
        val hist = IntArray(256)
        var i = 0
        while (i < n) {
            val c = pix[i]
            val l = (chan(c, 16) * 0.299f + chan(c, 8) * 0.587f + chan(c, 0) * 0.114f).toInt()
            hist[l.coerceIn(0, 255)]++
            i++
        }
        var clipped = 0L
        var v = 253
        while (v < 256) {
            clipped += hist[v]
            v++
        }
        if (clipped.toDouble() / n < 0.01) return
        var acc = 0L
        var hi = 255
        v = 0
        while (v < 256) {
            acc += hist[v]
            if (acc >= n * 0.995) {
                hi = v
                break
            }
            v++
        }
        if (hi <= 250) return
        val k = (250.0 / hi).coerceIn(0.75, 1.0)
        // Compress only the pixels that are actually clipped. The old version multiplied the
        // whole frame by k, which greyed and darkened every bright photo by up to 12 levels.
        val kf = k.toFloat()
        Par.rows(h) { row ->
            val base = row * w
            var j = base
            val end = base + w
            while (j < end) {
                val c = pix[j]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = r * 0.299f + g * 0.587f + b * 0.114f
                if (lum >= 250f) {
                    val nr = (250f + (r - 250f) * kf).roundToInt().coerceIn(0, 255)
                    val ng = (250f + (g - 250f) * kf).roundToInt().coerceIn(0, 255)
                    val nb = (250f + (b - 250f) * kf).roundToInt().coerceIn(0, 255)
                    pix[j] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
                j++
            }
        }
    }

    /**
     * What this build can actually recognise, in coverage terms, so the app can say it out
     * loud instead of implying it understands the whole scene. These are colour and
     * position cues, not a model: faces and skin, sky, vegetation. Everything else -
     * animals, buildings, vehicles, furniture, food, materials, reflections - is what the
     * analyst model is for, and the UI says so.
     */
    private fun classify(y: ShortArray, cb: ShortArray, cr: ShortArray, w: Int, h: Int, prot: Protect): String {
        val faces = prot.faces
        val n = w * h
        var sky = 0
        var veg = 0
        var skin = 0
        var i = 0
        while (i < n) {
            val yv = y[i].toInt()
            val cbv = cb[i].toInt()
            val crv = cr[i].toInt()
            val row = i / w
            if (skyWeight(yv, cbv, crv, row.toFloat() / h) > 0.5f) sky++
            if (vegWeight(yv, cbv, crv) > 0.5f) veg++
            if (prot.at(i % w, row, cbv, crv, yv) > 0.35f) skin++
            i++
        }
        val sb = StringBuilder()
        if (sky > n / 200) sb.append("سما ").append(sky * 100 / n).append("%")
        if (veg > n / 200) {
            if (sb.isNotEmpty()) sb.append(" · ")
            sb.append("نبات ").append(veg * 100 / n).append("%")
        }
        if (skin > n / 400) {
            if (sb.isNotEmpty()) sb.append(" · ")
            // only call it a face when a face was actually found: a colour test alone
            // scored a bare wall as 89% skin in v28
            sb.append(if (faces > 0) "بشرة/وجوه " else "لون بشرة ").append(skin * 100 / n).append("%")
        }
        if (sb.isEmpty()) sb.append("مفيش مناطق معروفة")
        return "التصنيف المحلي: " + sb
    }
}
