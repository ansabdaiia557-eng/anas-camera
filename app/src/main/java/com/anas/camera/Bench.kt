package com.anas.camera

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build

/**
 * The measurement screen. It runs the real pipeline on a fixed synthetic photo at camera
 * resolution and prints where the time actually goes, plus what this device reports about
 * itself. It never touches his photos and never saves anything: it exists so a speed claim
 * can be checked on his phone instead of believed.
 */
object Bench {

    class Result(val text: String, val totalMs: Long, val peakMb: Long)

    fun device(ctx: Context): String {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val gles = try {
            val v = am.deviceConfigurationInfo.reqGlEsVersion
            (v shr 16).toString() + "." + (v and 0xFFFF)
        } catch (t: Throwable) { "?" }
        val vulkan = if (Build.VERSION.SDK_INT >= 24 &&
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)
        ) "yes" else "no"
        val abi = Build.SUPPORTED_ABIS.joinToString(",")
        return listOf(
            "device: " + Build.MANUFACTURER + " " + Build.MODEL,
            "soc: " + (if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE),
            "android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
            "cores: " + Runtime.getRuntime().availableProcessors(),
            "ram total: " + (mi.totalMem / (1024 * 1024)) + " MB, free now: " + (mi.availMem / (1024 * 1024)) + " MB",
            "gl es: " + gles,
            "vulkan: " + vulkan,
            "abi: " + abi
        ).joinToString("\n")
    }

    /** A fixed test frame: gradients, hard edges, fine texture and noise, so every stage works. */
    private fun testFrame(w: Int, h: Int): Bitmap {
        val px = IntArray(w * h)
        var seed = 12345
        var y = 0
        while (y < h) {
            val base = y * w
            var x = 0
            while (x < w) {
                seed = seed * 1103515245 + 12345
                val n = ((seed ushr 16) and 0x1F) - 16
                val sky = (200 - 40 * y / h).coerceIn(60, 235)
                val ground = (90 + 40 * x / w).coerceIn(30, 200)
                val v = (if (y < h / 3) sky else ground) + n
                val edge = if ((x / 40 + y / 40) % 2 == 0) 14 else -14
                val r = (v + edge).coerceIn(0, 255)
                val g = (v + edge / 2 + 6).coerceIn(0, 255)
                val b = (v - edge / 3).coerceIn(0, 255)
                px[base + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                x++
            }
            y++
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun run(ctx: Context, w: Int, h: Int): Result {
        val rt = Runtime.getRuntime()
        val peakRef = longArrayOf(0L)
        val sampler = Thread {
            while (!Thread.currentThread().isInterrupted) {
                val used = rt.totalMemory() - rt.freeMemory()
                if (used > peakRef[0]) peakRef[0] = used
                try { Thread.sleep(20) } catch (e: InterruptedException) { return@Thread }
            }
        }
        sampler.isDaemon = true
        sampler.start()

        val marks = ArrayList<Pair<String, Long>>()
        var last = System.currentTimeMillis()
        var lastLabel = "start"
        val src = testFrame(w, h)
        val t0 = System.currentTimeMillis()
        var out: EnhanceResult? = null
        try {
            out = Enhance.run(src, false, { _, label ->
                val now = System.currentTimeMillis()
                marks.add(lastLabel to (now - last))
                last = now
                lastLabel = label
            }, null, null)
        } catch (t: Throwable) {
            marks.add(("FAILED: " + (t.message ?: "error")) to 0L)
        }
        val total = System.currentTimeMillis() - t0
        marks.add(lastLabel to (System.currentTimeMillis() - last))
        sampler.interrupt()

        val sb = StringBuilder()
        sb.append("frame: ").append(w).append("x").append(h).append(" (").append(w * h / 1000000.0).append(" MP)\n\n")
        for ((label, ms) in marks) if (ms > 0) sb.append(String.format("%6d ms  %s\n", ms, label))
        sb.append("\ntotal: ").append(total).append(" ms\n")
        sb.append("peak java heap: ").append(peakRef[0] / (1024 * 1024)).append(" MB of ")
            .append(rt.maxMemory() / (1024 * 1024)).append(" MB\n")
        if (out != null) sb.append("pipeline reported: ").append(out.ms).append(" ms, rejected=")
            .append(out.rejected).append(", unchanged=").append(out.unchanged).append("\n")
        sb.append("\n").append(device(ctx))
        return Result(sb.toString(), total, peakRef[0] / (1024 * 1024))
    }
}
